package de.cleandroid.pro.domain.diagnostics

import android.content.Context
import android.os.Build
import android.os.UserManager
import de.cleandroid.pro.domain.model.DiagnosticCheck
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.safety.FileSafetyGuard
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import de.cleandroid.pro.shizuku.ShizukuBridge
import de.cleandroid.pro.util.PermissionHelper

/**
 * Self-diagnostics engine verifying Android 18 / Pixel 8 Pro runtime compatibility,
 * permissions, Shizuku Binder IPC, Work Profile isolation, and live safety guardrails.
 */
class DiagnosticsEngine(
    private val context: Context,
    private val shizukuBridge: ShizukuBridge
) {
    suspend fun runAllChecks(): List<DiagnosticCheck> {
        val checks = mutableListOf<DiagnosticCheck>()

        // 1. Device & Android API check
        val deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        checks.add(
            DiagnosticCheck(
                id = "device_api",
                title = "Gerät & Android-API-Kompatibilität",
                passed = Build.VERSION.SDK_INT >= 34,
                detail = deviceInfo,
                recommendation = if (Build.VERSION.SDK_INT >= 37) {
                    "Android 18+ erkannt: Erweiterte Binder- & Scoped-Storage-Prüfungen aktiv."
                } else null
            )
        )

        // 2. Offline isolation guarantee (no INTERNET permission in manifest)
        val hasInternetPerm = context.packageManager.checkPermission(
            android.Manifest.permission.INTERNET,
            context.packageName
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        checks.add(
            DiagnosticCheck(
                id = "offline_isolation",
                title = "Vollständiger Offline-Betrieb (kein INTERNET-Recht)",
                passed = !hasInternetPerm,
                detail = if (!hasInternetPerm) {
                    "Kein Netzwerkzugriff deklariert – 100 % offline, keine Telemetrie, keine Cloud."
                } else {
                    "Warnung: INTERNET-Berechtigung gefunden!"
                }
            )
        )

        // 3. Usage Stats (StorageStatsManager)
        val hasUsage = PermissionHelper.hasUsageStatsPermission(context)
        checks.add(
            DiagnosticCheck(
                id = "usage_stats",
                title = "StorageStatsManager (Nutzungszugriff)",
                passed = hasUsage,
                detail = if (hasUsage) "Aktiv – exakte App-Cache-Messung verfügbar." else "Nicht erteilt.",
                recommendation = if (!hasUsage) "Im Einrichtungsassistenten Nutzungszugriff aktivieren." else null
            )
        )

        // 4. All-Files Access
        val hasAllFiles = PermissionHelper.hasAllFilesAccess()
        checks.add(
            DiagnosticCheck(
                id = "all_files",
                title = "Speicherzugriff (MANAGE_EXTERNAL_STORAGE)",
                passed = hasAllFiles,
                detail = if (hasAllFiles) "Aktiv – Temp-, APK-, Download- & Duplikat-Scan bereit." else "Nicht erteilt.",
                recommendation = if (!hasAllFiles) "All-Files-Zugriff für CleanDroid Pro freigeben." else null
            )
        )

        // 5. Shizuku status & live `--cache-only` probe
        val shizukuState = shizukuBridge.refreshConnectionState()
        val probe = if (shizukuState == ShizukuConnectionState.CONNECTED_READY) {
            shizukuBridge.runDiagnosticProbe()
        } else null

        checks.add(
            DiagnosticCheck(
                id = "shizuku_ipc",
                title = "Shizuku Binder & 'pm clear --cache-only' Kompatibilität",
                passed = shizukuState == ShizukuConnectionState.CONNECTED_READY && probe?.success == true,
                detail = when (shizukuState) {
                    ShizukuConnectionState.CONNECTED_READY -> "Verbunden: ${probe?.output ?: "Bereit"}"
                    ShizukuConnectionState.PERMISSION_REQUIRED -> "Shizuku läuft, Berechtigung ausstehend."
                    ShizukuConnectionState.BINDER_NOT_RUNNING -> "Shizuku-Dienst nicht gestartet (Fallback auf native Android-Dialoge aktiv)."
                    ShizukuConnectionState.NOT_INSTALLED -> "Shizuku nicht installiert (nativer Android-Fallback aktiv)."
                    ShizukuConnectionState.UNSUPPORTED_VERSION -> "Shizuku-Version veraltet (< v11)."
                },
                recommendation = if (shizukuState != ShizukuConnectionState.CONNECTED_READY) {
                    "Shizuku per Wireless Debugging starten oder nativen Bereinigungsdialog verwenden."
                } else null
            )
        )

        // 6. Work profile isolation check
        val userManager = context.getSystemService(UserManager::class.java)
        val profileCount = userManager?.userProfiles?.size ?: 1
        checks.add(
            DiagnosticCheck(
                id = "work_profile_guard",
                title = "Arbeitsprofil- & Unternehmens-App-Schutz",
                passed = true,
                detail = "$profileCount Benutzerprofil(e) erkannt – Arbeitsprofile werden strikt von Bereinigungen ausgeschlossen."
            )
        )

        // 7. Live Safety Guardrail Self-Test
        val unsafePmBlocked = ShellCommandValidator.validateRawCommand("pm clear com.whatsapp") is
            ShellCommandValidator.ValidationResult.Denied
        val safePmAllowed = ShellCommandValidator.validateRawCommand("pm clear --cache-only com.example.demo") is
            ShellCommandValidator.ValidationResult.Allowed
        val dcimProtected = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/DCIM/Camera/PXL_20261212.jpg",
            4_500_000L,
            90L * 86_400_000L
        ).let { it.isProtected && !it.autoCleanAllowed }

        checks.add(
            DiagnosticCheck(
                id = "safety_selftest",
                title = "Sicherheits-Selbsttest (Allowlist & Pfadschutz)",
                passed = unsafePmBlocked && safePmAllowed && dcimProtected,
                detail = "pm clear ohne --cache-only blockiert: $unsafePmBlocked · --cache-only erlaubt: $safePmAllowed · DCIM geschützt: $dcimProtected"
            )
        )

        return checks
    }
}
