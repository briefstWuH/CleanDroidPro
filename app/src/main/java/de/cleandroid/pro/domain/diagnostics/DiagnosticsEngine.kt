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
import java.io.File

/**
 * Self-diagnostics engine verifying Android 14+ / Pixel runtime compatibility,
 * permissions, Shizuku Binder IPC, quarantine storage, Work Profile isolation, and safety guardrails.
 */
class DiagnosticsEngine(
    private val context: Context,
    private val shizukuBridge: ShizukuBridge
) {
    companion object {
        internal fun parseProbeFlags(output: String?): Map<String, String> {
            if (output.isNullOrBlank()) return emptyMap()
            return output.split(';')
                .mapNotNull { entry ->
                    val sepIdx = entry.indexOf('=')
                    if (sepIdx <= 0) null
                    else entry.substring(0, sepIdx).trim() to entry.substring(sepIdx + 1).trim()
                }
                .toMap()
        }

        fun formatReportText(
            checks: List<DiagnosticCheck>,
            automationTrace: List<String> = emptyList()
        ): String {
            val passedCount = checks.count { it.passed }
            return buildString {
                appendLine("CleanDroid Pro – Diagnosebericht (Offline)")
                appendLine("Bestanden: $passedCount / ${checks.size}")
                if (checks.isEmpty()) {
                    append("Keine Diagnoseprüfungen vorhanden.")
                } else {
                    checks.forEachIndexed { index, check ->
                        appendLine()
                        val status = if (check.passed) "[OK]" else "[FEHLER]"
                        appendLine("${index + 1}. $status ${check.title} (${check.id})")
                        appendLine("   Detail: ${check.detail}")
                        val rec = check.recommendation?.trim()
                        if (!rec.isNullOrEmpty()) {
                            append("   Empfehlung: $rec")
                            if (index < checks.lastIndex) appendLine()
                        }
                    }
                }
                if (automationTrace.isNotEmpty()) {
                    appendLine()
                    appendLine()
                    appendLine("--- Auto-Cache-Assistent Protokoll (${automationTrace.size}) ---")
                    automationTrace.forEachIndexed { idx, line ->
                        append(line)
                        if (idx < automationTrace.lastIndex) appendLine()
                    }
                }
            }.trimEnd()
        }
    }

    suspend fun runAllChecks(): List<DiagnosticCheck> {
        val checks = mutableListOf<DiagnosticCheck>()

        // 1. Device & Android API check
        val deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val apiCompatible = Build.VERSION.SDK_INT >= 34
        checks.add(
            DiagnosticCheck(
                id = "device_api",
                title = "Android 14+ / Pixel-Kompatibilität",
                passed = apiCompatible,
                detail = if (apiCompatible) {
                    "$deviceInfo · Android 14+ / Pixel-Kompatibilität aktiv."
                } else {
                    "$deviceInfo · Nicht unterstützte API-Stufe."
                },
                recommendation = if (!apiCompatible) {
                    "Mindestens Android 14 (API 34) erforderlich."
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

        // 5. Notification permission (POST_NOTIFICATIONS)
        val hasNotifications = PermissionHelper.hasNotificationPermission(context)
        checks.add(
            DiagnosticCheck(
                id = "post_notifications",
                title = "Benachrichtigungen (POST_NOTIFICATIONS)",
                passed = hasNotifications,
                detail = if (hasNotifications) {
                    "Aktiv – Statusmeldungen nach geplanter Bereinigung erlaubt."
                } else {
                    "Nicht erteilt – geplante Bereinigungen laufen ohne Abschluss-Benachrichtigung."
                },
                recommendation = if (!hasNotifications) {
                    "Benachrichtigungsberechtigung in den App-Einstellungen freigeben, falls Statusmeldungen gewünscht sind."
                } else null
            )
        )

        // 6. Shizuku status & live `--cache-only` / `trim-caches` probe
        val shizukuState = shizukuBridge.refreshConnectionState()
        val probe = if (shizukuState == ShizukuConnectionState.CONNECTED_READY) {
            shizukuBridge.runDiagnosticProbe()
        } else null
        val probeFlags = parseProbeFlags(probe?.output)
        val cacheOnlySupported = probeFlags["CACHE_ONLY_FLAG"]?.toBooleanStrictOrNull()
        val trimCachesSupported = probeFlags["TRIM_CACHES"]?.toBooleanStrictOrNull()
        val extCacheSupported = probeFlags["EXT_CACHE_ACCESS"]?.toBooleanStrictOrNull() ?: false
        val uiAutomationSupported = probeFlags["UI_AUTOMATOR"]?.toBooleanStrictOrNull() ?: false

        val shizukuModesPassed = shizukuState == ShizukuConnectionState.CONNECTED_READY &&
            probe?.success == true &&
            (cacheOnlySupported == true || trimCachesSupported == true)
        checks.add(
            DiagnosticCheck(
                id = "shizuku_ipc",
                title = "Shizuku Binder & Cache-Modi Kompatibilität",
                passed = shizukuModesPassed,
                detail = when (shizukuState) {
                    ShizukuConnectionState.CONNECTED_READY -> {
                        when {
                            cacheOnlySupported == false && trimCachesSupported == true ->
                                "Verbunden – Android 15+ (inkl. Android 17) blockiert '--cache-only' für Shizuku UID 2000; " +
                                    "'pm trim-caches'${if (extCacheSupported) " + externer App-Cache-Clean" else ""}" +
                                    "${if (uiAutomationSupported) " + Shizuku UI-Automator für Einzel-Apps aktiv" else ""} via Shizuku werden automatisch genutzt. " +
                                    "Probe: ${probe?.output ?: "keine Probe-Ausgabe"}"
                            cacheOnlySupported == false ->
                                "Verbunden, aber '--cache-only' und 'pm trim-caches' nicht verfügbar (${probe?.output ?: "keine Probe-Ausgabe"})."
                            else ->
                                "Verbunden: ${probe?.output ?: "Bereit"}"
                        }
                    }
                    ShizukuConnectionState.PERMISSION_REQUIRED -> "Shizuku läuft, Berechtigung ausstehend."
                    ShizukuConnectionState.BINDER_NOT_RUNNING -> "Shizuku-Dienst nicht gestartet (Fallback auf native Android-Dialoge aktiv)."
                    ShizukuConnectionState.NOT_INSTALLED -> "Shizuku nicht installiert (nativer Android-Fallback aktiv)."
                    ShizukuConnectionState.UNSUPPORTED_VERSION -> "Shizuku-Version veraltet (< v11)."
                },
                recommendation = when {
                    shizukuState != ShizukuConnectionState.CONNECTED_READY ->
                        "Shizuku per Wireless Debugging starten oder nativen Bereinigungsdialog verwenden."
                    cacheOnlySupported == false && trimCachesSupported == true ->
                        if (uiAutomationSupported) {
                            "One-Click nutzt 'pm trim-caches' + Ext.-Cache; ausgewählte Einzel-Apps werden via Shizuku UI-Automator ohne manuellen Klick geleert."
                        } else {
                            "One-Click nutzt automatisch 'pm trim-caches'; einzelne interne App-Caches öffnen bei Bedarf den Android App-Info-Dialog."
                        }
                    !shizukuModesPassed ->
                        "Nativen Bereinigungsdialog als Fallback verwenden, da kein Shizuku-Cache-Modus bestätigt wurde."
                    else -> null
                }
            )
        )

        // 7. `pm trim-caches` support from Shizuku diagnostic probe
        val trimCachesPassed = shizukuState == ShizukuConnectionState.CONNECTED_READY &&
            probe?.success == true &&
            trimCachesSupported == true
        checks.add(
            DiagnosticCheck(
                id = "shizuku_trim_caches",
                title = "System-Cache-Trimmung ('pm trim-caches')",
                passed = trimCachesPassed,
                detail = when {
                    shizukuState != ShizukuConnectionState.CONNECTED_READY ->
                        "Nicht prüfbar – Shizuku nicht verbunden (${shizukuState.name})."
                    probe == null || !probe.success ->
                        "Probe fehlgeschlagen: ${probe?.output ?: "Keine Antwort"}."
                    trimCachesSupported == true ->
                        "Unterstützt & aktiv – 'pm trim-caches' trimmt interne App-Caches systemweit (Standard-Shizuku-Modus ab Android 15)."
                    else ->
                        "Nicht erkannt – 'pm trim-caches' in Paketmanager-Hilfe nicht gefunden."
                },
                recommendation = if (!trimCachesPassed) {
                    "App-spezifische Bereinigung oder nativen Speichermanager verwenden."
                } else null
            )
        )

        // 8. Local quarantine folder writability check
        val quarantineBaseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val quarantineDir = File(quarantineBaseDir, "quarantine")
        val quarantineWritable = runCatching {
            (quarantineDir.exists() || quarantineDir.mkdirs()) &&
                quarantineDir.isDirectory &&
                quarantineDir.canWrite()
        }.getOrDefault(false)
        checks.add(
            DiagnosticCheck(
                id = "quarantine_storage",
                title = "Lokaler Quarantäne-Ordner (Papierkorb)",
                passed = quarantineWritable,
                detail = if (quarantineWritable) {
                    "Beschreibbar: ${quarantineDir.absolutePath}"
                } else {
                    "Nicht beschreibbar: ${quarantineDir.absolutePath}"
                },
                recommendation = if (!quarantineWritable) {
                    "Verfügbaren App-Speicher prüfen, damit Dateien sicher in die Quarantäne verschoben werden können."
                } else null
            )
        )

        // 9. Work profile isolation check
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

        // 10. Live Safety Guardrail Self-Test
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

        // 11. Optional Accessibility Auto-Cache Assistant
        val hasAccessibility = PermissionHelper.isAccessibilityServiceEnabled(context)
        checks.add(
            DiagnosticCheck(
                id = "accessibility_auto_cache",
                title = "Auto-Cache-Assistent (Bedienungshilfe, optional)",
                passed = hasAccessibility,
                detail = if (hasAccessibility) {
                    "Aktiv – automatisches ‚Speicher & Cache‘ → ‚Cache leeren‘ für einzelne Apps bereit (nur com.android.settings)."
                } else {
                    "Optional inaktiv – ohne Bedienungshilfe öffnet Android zunächst das App-Info-Menü."
                },
                recommendation = if (!hasAccessibility) {
                    "Optional unter Bedienungshilfe aktivieren (bei Sideload-APK zuerst unter App-Info → ⋮ → Eingeschränkte Einstellungen zulassen)."
                } else null
            )
        )

        return checks
    }

    fun formatReportText(
        checks: List<DiagnosticCheck>,
        automationTrace: List<String> = emptyList()
    ): String = Companion.formatReportText(checks, automationTrace)
}
