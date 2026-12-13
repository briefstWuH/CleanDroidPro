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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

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
    }

    private val _connectionState = MutableStateFlow(ShizukuConnectionState.BINDER_NOT_RUNNING)
    val connectionState: StateFlow<ShizukuConnectionState> = _connectionState.asStateFlow()

    @Volatile
    private var boundService: ICleanDroidShellService? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshConnectionState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        boundService = null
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

    fun requestPermission() {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11() && !Shizuku.shouldShowRequestPermissionRationale()) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        } else if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        }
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

        val service = ensureBoundService()
            ?: return@withContext ShizukuExecutionResult(
                success = false,
                exitCode = -1,
                output = "Shizuku UserService nicht verbunden – nativer Android-Dialog als Fallback erforderlich.",
                requiresNativeFallback = true
            )

        val rawResponse = try {
            service.clearAppCacheOnly(packageName)
        } catch (e: Exception) {
            boundService = null
            return@withContext ShizukuExecutionResult(
                success = false,
                exitCode = -1,
                output = "Binder-Fehler: ${e.message}",
                requiresNativeFallback = true
            )
        }

        parseServiceResponse(rawResponse)
    }

    suspend fun runDiagnosticProbe(): ShizukuExecutionResult = withContext(Dispatchers.IO) {
        val service = ensureBoundService()
            ?: return@withContext ShizukuExecutionResult(
                success = false,
                exitCode = -1,
                output = "Shizuku-Dienst nicht aktiv.",
                requiresNativeFallback = true
            )
        val raw = try {
            service.runDiagnosticProbe()
        } catch (e: Exception) {
            "EXIT:1|${e.message}"
        }
        parseServiceResponse(raw)
    }

    private suspend fun ensureBoundService(): ICleanDroidShellService? {
        if (refreshConnectionState() != ShizukuConnectionState.CONNECTED_READY) {
            return null
        }
        boundService?.takeIf { it.asBinder().isBinderAlive }?.let { return it }

        val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, CleanDroidShizukuUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_cache_worker")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        return withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine { cont ->
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        val stub = service?.let { ICleanDroidShellService.Stub.asInterface(it) }
                        boundService = stub
                        if (cont.isActive) cont.resume(stub)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        boundService = null
                    }
                }
                try {
                    Shizuku.bindUserService(userServiceArgs, connection)
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun parseServiceResponse(raw: String): ShizukuExecutionResult {
        val parts = raw.split("|", limit = 2)
        val exitCode = parts.firstOrNull()?.removePrefix("EXIT:")?.toIntOrNull() ?: 1
        val output = parts.getOrNull(1).orEmpty()
        val unsupportedFlag = output.contains("Unknown option", ignoreCase = true) ||
            output.contains("IllegalArgumentException", ignoreCase = true) ||
            output.contains("SecurityException", ignoreCase = true)
        return ShizukuExecutionResult(
            success = exitCode == 0 && !unsupportedFlag,
            exitCode = exitCode,
            output = output.ifBlank { if (exitCode == 0) "Success" else "Exit $exitCode" },
            requiresNativeFallback = exitCode != 0 || unsupportedFlag
        )
    }
}
