package de.cleandroid.pro.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import de.cleandroid.pro.BuildConfig
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

enum class PermissionRequestOutcome {
    REQUESTED,
    RATIONALE_NEEDED,
    UNAVAILABLE
}

data class ShizukuExecutionResult(
    val success: Boolean,
    val exitCode: Int,
    val output: String,
    val requiresNativeFallback: Boolean
)

data class ShizukuCapabilities(
    val probed: Boolean = false,
    val cacheOnlySupported: Boolean = false,
    val trimCachesSupported: Boolean = false,
    val externalCacheSupported: Boolean = false,
    val uiAutomationSupported: Boolean = false,
    val uid: Int = -1
)

/**
 * Manages Shizuku lifecycle, permission state, UserService binding, and safe allowlisted execution.
 * Gracefully degrades to native Android dialogs whenever Shizuku is unavailable or incompatible.
 */
class ShizukuBridge(private val context: Context) {

    companion object {
        const val SHIZUKU_PERMISSION_REQUEST_CODE = 1801
        private const val SHIZUKU_MANAGER_PKG = "moe.shizuku.privileged.api"
        private const val BIND_TIMEOUT_MS = 4_000L

        internal fun parseServiceResponse(raw: String): ShizukuExecutionResult {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                return ShizukuExecutionResult(
                    success = false,
                    exitCode = 1,
                    output = "Leere Antwort vom Shizuku UserService",
                    requiresNativeFallback = true
                )
            }

            val parts = trimmed.split("|", limit = 2)
            val prefix = parts.firstOrNull().orEmpty()
            val parsedExit = if (prefix.startsWith("EXIT:", ignoreCase = true)) {
                prefix.substring(5).trim().toIntOrNull()
            } else {
                null
            }
            val rawBody = if (parsedExit != null) {
                parts.getOrNull(1).orEmpty()
            } else {
                trimmed
            }

            val isDenied = parsedExit == 126 || rawBody.startsWith("DENIED:", ignoreCase = true)
            val isTimeout = parsedExit == 124 || rawBody.startsWith("TIMEOUT:", ignoreCase = true)
            val exitCode = when {
                parsedExit != null -> parsedExit
                isDenied -> 126
                isTimeout -> 124
                else -> 1
            }

            val unsupportedOrSecurityError = rawBody.contains("Unknown option", ignoreCase = true) ||
                rawBody.contains("IllegalArgumentException", ignoreCase = true) ||
                rawBody.contains("SecurityException", ignoreCase = true)

            val success = exitCode == 0 && !unsupportedOrSecurityError && !isDenied && !isTimeout
            // Policy rejections (`DENIED`) must not ask the user to manually clear a protected/excluded app.
            val requiresNativeFallback = !success && !isDenied

            return ShizukuExecutionResult(
                success = success,
                exitCode = exitCode,
                output = rawBody.ifBlank { if (success) "Success" else "Exit $exitCode" },
                requiresNativeFallback = requiresNativeFallback
            )
        }
    }

    private val _connectionState = MutableStateFlow(ShizukuConnectionState.BINDER_NOT_RUNNING)
    val connectionState: StateFlow<ShizukuConnectionState> = _connectionState.asStateFlow()

    private val _capabilities = MutableStateFlow(ShizukuCapabilities())
    val capabilities: StateFlow<ShizukuCapabilities> = _capabilities.asStateFlow()

    private val bindMutex = Mutex()
    private val probeMutex = Mutex()
    private val uiAutomationMutex = Mutex()
    private val connectionLock = Any()

    @Volatile
    private var boundService: ICleanDroidShellService? = null

    @Volatile
    private var activeConnection: ServiceConnection? = null

    @Volatile
    private var activeUserServiceArgs: Shizuku.UserServiceArgs? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshConnectionState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        synchronized(connectionLock) {
            boundService = null
            activeConnection = null
            activeUserServiceArgs = null
        }
        _capabilities.value = ShizukuCapabilities()
        refreshConnectionState()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                refreshConnectionState()
            }
        }

    fun registerListeners() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refreshConnectionState()
    }

    fun unregisterListeners() {
        unbindService()
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
    }

    fun isShizukuAppInstalled(): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_MANAGER_PKG, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun refreshConnectionState(): ShizukuConnectionState {
        val state = when {
            !isShizukuAppInstalled() -> ShizukuConnectionState.NOT_INSTALLED
            !Shizuku.pingBinder() -> ShizukuConnectionState.BINDER_NOT_RUNNING
            Shizuku.isPreV11() -> ShizukuConnectionState.UNSUPPORTED_VERSION
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                ShizukuConnectionState.PERMISSION_REQUIRED
            else -> ShizukuConnectionState.CONNECTED_READY
        }
        _connectionState.value = state
        if (state != ShizukuConnectionState.CONNECTED_READY) {
            _capabilities.value = ShizukuCapabilities()
        }
        return state
    }

    /**
     * Checks Shizuku binder availability and requests permission when appropriate.
     *
     * Returns [PermissionRequestOutcome.RATIONALE_NEEDED] when Shizuku reports that a rationale
     * should be shown first (e.g. after a previous denial) so the UI can explain why Shizuku is
     * needed and subsequently call [forceRequestPermission] if the user confirms.
     */
    fun requestPermission(): PermissionRequestOutcome {
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
            refreshConnectionState()
            return PermissionRequestOutcome.UNAVAILABLE
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            refreshConnectionState()
            return PermissionRequestOutcome.REQUESTED
        }
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            return PermissionRequestOutcome.RATIONALE_NEEDED
        }
        Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        return PermissionRequestOutcome.REQUESTED
    }

    /**
     * Explicitly triggers [Shizuku.requestPermission] even when
     * [Shizuku.shouldShowRequestPermissionRationale] is true (after the UI rationale was confirmed).
     */
    fun forceRequestPermission(): PermissionRequestOutcome {
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
            refreshConnectionState()
            return PermissionRequestOutcome.UNAVAILABLE
        }
        Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        return PermissionRequestOutcome.REQUESTED
    }

    suspend fun clearPackageCacheOnly(
        packageName: String,
        excludedPackages: Set<String>,
        managedProfilePackages: Set<String>
    ): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        val validation = ShellCommandValidator.validatePackageForCacheClear(
            packageName = packageName,
            excludedPackages = excludedPackages,
            managedProfilePackages = managedProfilePackages
        )
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return@withContext ShizukuExecutionResult(
                success = false,
                exitCode = 126,
                output = validation.reason,
                requiresNativeFallback = false
            )
        }

        val result = executeOnBoundService { service -> service.clearAppCacheOnly(packageName) }
        if (!result.success && (
                result.exitCode == 124 ||
                    result.output.contains("INTERNAL_DELETE_CACHE_FILES", ignoreCase = true) ||
                    result.output.contains("SecurityException", ignoreCase = true) ||
                    result.output.contains("Unknown option", ignoreCase = true)
                )
        ) {
            _capabilities.update { it.copy(probed = true, cacheOnlySupported = false) }
        }
        result
    }

    suspend fun clearExternalAppCache(
        packageName: String,
        excludedPackages: Set<String>,
        managedProfilePackages: Set<String>
    ): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        val validation = ShellCommandValidator.validatePackageForCacheClear(
            packageName = packageName,
            excludedPackages = excludedPackages,
            managedProfilePackages = managedProfilePackages
        )
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return@withContext ShizukuExecutionResult(
                success = false,
                exitCode = 126,
                output = validation.reason,
                requiresNativeFallback = false
            )
        }

        executeOnBoundService { service -> service.clearExternalAppCache(packageName) }
    }

    suspend fun trimSystemCaches(targetBytes: Long): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        val validation = ShellCommandValidator.validateTrimCaches(targetBytes)
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return@withContext ShizukuExecutionResult(
                success = false,
                exitCode = 126,
                output = validation.reason,
                requiresNativeFallback = false
            )
        }

        executeOnBoundService { service -> service.trimSystemCaches(targetBytes) }
    }

    suspend fun openAppDetailsSettings(
        packageName: String,
        excludedPackages: Set<String> = emptySet(),
        managedProfilePackages: Set<String> = emptySet()
    ): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        val validation = ShellCommandValidator.validatePackageForCacheClear(
            packageName = packageName,
            excludedPackages = excludedPackages,
            managedProfilePackages = managedProfilePackages
        )
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return@withContext ShizukuExecutionResult(
                success = false,
                exitCode = 126,
                output = validation.reason,
                requiresNativeFallback = false
            )
        }
        executeOnBoundService { service -> service.openAppDetailsSettings(packageName.trim()) }
    }

    suspend fun executeVerifiedSettingsCacheStep(stepAction: String): ShizukuExecutionResult =
        withContext(Dispatchers.IO) {
            uiAutomationMutex.withLock {
                executeOnBoundService { service -> service.executeVerifiedSettingsCacheStep(stepAction) }
            }
        }

    suspend fun bringCleanDroidToForeground(): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        executeOnBoundService { service -> service.bringCleanDroidToForeground() }
    }

    fun isCacheOnlyKnownBlocked(): Boolean = _capabilities.value.let { it.probed && !it.cacheOnlySupported }

    fun isTrimCachesSupported(): Boolean = _capabilities.value.let { it.probed && it.trimCachesSupported }

    fun isExternalCacheSupported(): Boolean = _capabilities.value.let { it.probed && it.externalCacheSupported }

    fun isUiAutomationSupported(): Boolean = _capabilities.value.let { it.probed && it.uiAutomationSupported }

    suspend fun ensureCapabilitiesProbed(): ShizukuCapabilities = withContext(Dispatchers.IO) {
        if (refreshConnectionState() != ShizukuConnectionState.CONNECTED_READY) {
            return@withContext ShizukuCapabilities()
        }
        val current = _capabilities.value
        if (current.probed) {
            return@withContext current
        }
        probeMutex.withLock {
            val rechecked = _capabilities.value
            if (rechecked.probed) {
                return@withLock rechecked
            }
            if (refreshConnectionState() != ShizukuConnectionState.CONNECTED_READY) {
                return@withLock ShizukuCapabilities()
            }
            runDiagnosticProbe()
            _capabilities.value
        }
    }

    suspend fun runDiagnosticProbe(): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        val result = executeOnBoundService(unavailableOutput = "Shizuku-Dienst nicht aktiv.") { service ->
            service.runDiagnosticProbe()
        }
        if (result.success) {
            val flags = parseProbeKeyValues(result.output)
            _capabilities.value = ShizukuCapabilities(
                probed = true,
                cacheOnlySupported = flags["CACHE_ONLY_FLAG"]?.toBooleanStrictOrNull() ?: false,
                trimCachesSupported = flags["TRIM_CACHES"]?.toBooleanStrictOrNull() ?: false,
                externalCacheSupported = flags["EXT_CACHE_ACCESS"]?.toBooleanStrictOrNull() ?: false,
                uiAutomationSupported = flags["UI_AUTOMATOR"]?.toBooleanStrictOrNull() ?: false,
                uid = flags["UID"]?.toIntOrNull() ?: -1
            )
        } else if (result.exitCode == 124 ||
            result.output.contains("INTERNAL_DELETE_CACHE_FILES", ignoreCase = true)
        ) {
            _capabilities.update { it.copy(probed = true, cacheOnlySupported = false) }
        }
        result
    }

    private fun parseProbeKeyValues(output: String): Map<String, String> =
        output.split(';')
            .mapNotNull { entry ->
                val sepIdx = entry.indexOf('=')
                if (sepIdx <= 0) null
                else entry.substring(0, sepIdx).trim() to entry.substring(sepIdx + 1).trim()
            }
            .toMap()

    fun unbindService() {
        val args: Shizuku.UserServiceArgs?
        val conn: ServiceConnection?
        synchronized(connectionLock) {
            args = activeUserServiceArgs
            conn = activeConnection
            boundService = null
            activeConnection = null
            activeUserServiceArgs = null
        }
        if (args != null && conn != null) {
            runCatching {
                Shizuku.unbindUserService(args, conn, true)
            }
        }
    }

    private suspend fun executeOnBoundService(
        unavailableOutput: String = "Shizuku UserService nicht verbunden – nativer Android-Dialog als Fallback erforderlich.",
        call: (ICleanDroidShellService) -> String
    ): ShizukuExecutionResult {
        val service = ensureBoundService()
            ?: return ShizukuExecutionResult(
                success = false,
                exitCode = -1,
                output = unavailableOutput,
                requiresNativeFallback = true
            )

        val rawResponse = try {
            call(service)
        } catch (e: Exception) {
            synchronized(connectionLock) {
                boundService = null
            }
            return ShizukuExecutionResult(
                success = false,
                exitCode = -1,
                output = "Binder-Fehler: ${e.message}",
                requiresNativeFallback = true
            )
        }

        return parseServiceResponse(rawResponse)
    }

    private suspend fun ensureBoundService(): ICleanDroidShellService? = bindMutex.withLock {
        if (refreshConnectionState() != ShizukuConnectionState.CONNECTED_READY) {
            return@withLock null
        }
        boundService?.takeIf { it.asBinder().isBinderAlive }?.let { return@withLock it }

        // Clean up any stale prior connection before binding a fresh UserService instance.
        unbindService()

        val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, CleanDroidShizukuUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_cache_worker")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        val service = withTimeoutOrNull(BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        val stub = service?.let { ICleanDroidShellService.Stub.asInterface(it) }
                        synchronized(connectionLock) {
                            boundService = stub
                            activeConnection = this
                            activeUserServiceArgs = userServiceArgs
                        }
                        if (cont.isActive) cont.resume(stub)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        synchronized(connectionLock) {
                            boundService = null
                        }
                    }

                    override fun onBindingDied(name: ComponentName?) {
                        synchronized(connectionLock) {
                            boundService = null
                        }
                        if (cont.isActive) cont.resume(null)
                    }
                }

                synchronized(connectionLock) {
                    activeConnection = connection
                    activeUserServiceArgs = userServiceArgs
                }

                cont.invokeOnCancellation {
                    if (boundService == null) {
                        unbindService()
                    }
                }

                try {
                    Shizuku.bindUserService(userServiceArgs, connection)
                } catch (_: Exception) {
                    synchronized(connectionLock) {
                        activeConnection = null
                        activeUserServiceArgs = null
                    }
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

        if (service == null) {
            unbindService()
        }
        service
    }
}
