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

    private val bindMutex = Mutex()
    private val connectionLock = Any()

    @Volatile
    private var boundService: ICleanDroidShellService? = null

    @Volatile
    private var activeConnection: ServiceConnection? = null

    @Volatile
    private var activeUserServiceArgs: Shizuku.UserServiceArgs? = null

    @Volatile
    private var cachedCacheOnlySupported: Boolean? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshConnectionState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        synchronized(connectionLock) {
            boundService = null
            activeConnection = null
            activeUserServiceArgs = null
            cachedCacheOnlySupported = null
        }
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

        executeOnBoundService { service -> service.clearAppCacheOnly(packageName) }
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

    fun isCacheOnlyKnownBlocked(): Boolean = cachedCacheOnlySupported == false

    suspend fun runDiagnosticProbe(): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        val result = executeOnBoundService(unavailableOutput = "Shizuku-Dienst nicht aktiv.") { service ->
            service.runDiagnosticProbe()
        }
        if (result.success) {
            cachedCacheOnlySupported = when {
                result.output.contains("CACHE_ONLY_FLAG=false", ignoreCase = true) -> false
                result.output.contains("CACHE_ONLY_FLAG=true", ignoreCase = true) -> true
                else -> cachedCacheOnlySupported
            }
        } else if (result.exitCode == 124 ||
            result.output.contains("INTERNAL_DELETE_CACHE_FILES", ignoreCase = true)
        ) {
            cachedCacheOnlySupported = false
        }
        result
    }

    fun unbindService() {
        val args: Shizuku.UserServiceArgs?
        val conn: ServiceConnection?
        synchronized(connectionLock) {
            args = activeUserServiceArgs
            conn = activeConnection
            boundService = null
            activeConnection = null
            activeUserServiceArgs = null
            cachedCacheOnlySupported = null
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
