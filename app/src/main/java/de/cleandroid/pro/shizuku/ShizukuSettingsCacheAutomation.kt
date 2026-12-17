package de.cleandroid.pro.shizuku

import de.cleandroid.pro.accessibility.AccessibilityCacheAutomationBus
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

interface ShizukuUiAutomationGateway {
    suspend fun openAppDetailsSettings(packageName: String): Boolean
    suspend fun executeStep(stepAction: String): String
    suspend fun bringAppToForeground(): Boolean
    suspend fun readCacheBytes(packageName: String): Long?
}

/**
 * Automated per-app Settings cache cleaner driven through Shizuku UID 2000
 * (`am start` + uncompressed `uiautomator dump` + label/bounds-verified `input tap`),
 * waiting until `StorageStatsManager` and UI metrics confirm the cache has been emptied.
 */
class ShizukuSettingsCacheAutomation(
    private val gateway: ShizukuUiAutomationGateway,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onProgress: ((completed: Int, total: Int, label: String) -> Unit)? = null,
    private val onDiagnostic: (String) -> Unit = { AccessibilityCacheAutomationBus.appendDiagnostic(it) }
) {

    suspend fun runQueue(
        planId: String,
        packages: List<String>
    ): AccessibilityCacheAutomationBus.AutomationResult {
        val distinctPackages = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleared = mutableListOf<String>()
        val alreadyEmpty = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val diagnosticLogs = mutableListOf<String>()
        var abortedByUser = false

        fun log(message: String) {
            if (diagnosticLogs.size < MAX_DIAGNOSTIC_LOGS) {
                diagnosticLogs.add(message)
            }
            onDiagnostic(message)
        }

        for ((index, pkg) in distinctPackages.withIndex()) {
            coroutineContext.ensureActive()
            onProgress?.invoke(index, distinctPackages.size, pkg)

            val preCacheBytes = gateway.readCacheBytes(pkg)
            if (preCacheBytes != null && preCacheBytes <= 0L) {
                log("SHIZUKU-AUTO ($pkg): Cache bereits 0 B")
                alreadyEmpty.add(pkg)
                continue
            }

            if (!gateway.openAppDetailsSettings(pkg)) {
                log("SHIZUKU-AUTO ($pkg): App-Info konnte nicht geöffnet werden")
                failed.add(pkg)
                continue
            }

            delayFn(APP_INFO_SETTLE_MS)

            // Phase 1: Open "Speicher & Cache" row
            var phase1Ok = false
            var alreadyOnStorage = false
            var scrolledOnce = false
            for (attempt in 1..PHASE_MAX_ATTEMPTS) {
                coroutineContext.ensureActive()
                val res = gateway.executeStep("OPEN_STORAGE")
                val code = res.substringBefore(';')
                when (code) {
                    "TAPPED_STORAGE" -> {
                        log("SHIZUKU-AUTO ($pkg): Speicher & Cache angetippt ($res)")
                        phase1Ok = true
                        break
                    }
                    "ALREADY_ON_STORAGE" -> {
                        log("SHIZUKU-AUTO ($pkg): Bereits in Speicher-Ansicht")
                        phase1Ok = true
                        alreadyOnStorage = true
                        break
                    }
                    "LEFT_SETTINGS" -> {
                        val leftPkg = parseParam(res, "pkg")
                        val inOwnTransition = attempt == 1 && isCleanDroidOrSettingsPackage(leftPkg)
                        if (inOwnTransition) {
                            delayFn(TRANSITION_RETRY_MS)
                        } else {
                            log("SHIZUKU-AUTO ($pkg): Einstellungen verlassen ($leftPkg) – Abbruch")
                            abortedByUser = true
                            break
                        }
                    }
                    "STORAGE_ROW_NOT_FOUND" -> {
                        if (!scrolledOnce) {
                            scrolledOnce = true
                            val scrollRes = gateway.executeStep("SCROLL_DOWN")
                            if (scrollRes.startsWith("LEFT_SETTINGS")) {
                                log("SHIZUKU-AUTO ($pkg): Einstellungen beim Scrollen verlassen – Abbruch")
                                abortedByUser = true
                                break
                            }
                            delayFn(SCROLL_SETTLE_MS)
                        } else {
                            log("SHIZUKU-AUTO ($pkg): Speicherzeile nicht gefunden ($res)")
                            delayFn(SCROLL_SETTLE_MS)
                        }
                    }
                    "UI_DUMP_RETRYABLE" -> {
                        log("SHIZUKU-AUTO ($pkg): UI-Dump Wiederholung ($res)")
                        delayFn(DUMP_RETRY_MS)
                    }
                    else -> {
                        log("SHIZUKU-AUTO ($pkg): Schritt OPEN_STORAGE fehlgeschlagen ($res)")
                        delayFn(TRANSITION_RETRY_MS)
                    }
                }
            }

            if (abortedByUser) break
            if (!phase1Ok) {
                failed.add(pkg)
                continue
            }

            // Phase 2: Click verified "Cache leeren" button
            if (!alreadyOnStorage) {
                delayFn(STORAGE_SCREEN_SETTLE_MS)
            }

            var tapSent = false
            var resolvedInPhase2 = false
            for (attempt in 1..PHASE_MAX_ATTEMPTS) {
                coroutineContext.ensureActive()
                val res = gateway.executeStep("CLICK_CLEAR_CACHE")
                val code = res.substringBefore(';')
                when (code) {
                    "TAPPED_CLEAR_CACHE" -> {
                        log("SHIZUKU-AUTO ($pkg): Cache leeren angetippt ($res)")
                        tapSent = true
                        break
                    }
                    "ALREADY_EMPTY" -> {
                        val liveNow = gateway.readCacheBytes(pkg)
                        if (liveNow != null && liveNow > VERIFIED_EMPTY_STAT_THRESHOLD_BYTES) {
                            delayFn(COMPUTING_RECHECK_MS)
                            val insp = gateway.executeStep("INSPECT_CACHE_STATE")
                            if (parseParam(insp, "btn") == "CLICKABLE") {
                                val delayedTap = gateway.executeStep("CLICK_CLEAR_CACHE")
                                if (delayedTap.startsWith("TAPPED_CLEAR_CACHE")) {
                                    log("SHIZUKU-AUTO ($pkg): Cache leeren angetippt ($delayedTap)")
                                    tapSent = true
                                    break
                                } else if (delayedTap.startsWith("LEFT_SETTINGS")) {
                                    log("SHIZUKU-AUTO ($pkg): Einstellungen verlassen – Abbruch")
                                    abortedByUser = true
                                    break
                                }
                                continue
                            }
                        }
                        log("SHIZUKU-VERIFIED ($pkg): Cache bereits leer")
                        alreadyEmpty.add(pkg)
                        resolvedInPhase2 = true
                        break
                    }
                    "LEFT_SETTINGS" -> {
                        log("SHIZUKU-AUTO ($pkg): Einstellungen verlassen – Abbruch")
                        abortedByUser = true
                        break
                    }
                    "UI_DUMP_RETRYABLE" -> {
                        log("SHIZUKU-AUTO ($pkg): UI-Dump Wiederholung ($res)")
                        delayFn(DUMP_RETRY_MS)
                    }
                    else -> {
                        log("SHIZUKU-AUTO ($pkg): Cache leeren noch nicht bereit ($res)")
                        if (attempt < PHASE_MAX_ATTEMPTS) {
                            delayFn(NOT_FOUND_RETRY_MS)
                        }
                    }
                }
            }

            if (abortedByUser) break
            if (resolvedInPhase2) continue

            if (!tapSent) {
                val clearedByUser = waitForManualCacheClear(pkg, preCacheBytes)
                if (clearedByUser) {
                    log("SHIZUKU-VERIFIED ($pkg): Cache nach manuellem Tipp geleert")
                    cleared.add(pkg)
                } else {
                    log("SHIZUKU-AUTO ($pkg): Cache leeren nicht ausgelöst")
                    failed.add(pkg)
                }
                continue
            }

            // Phase 3: Wait & verify that Cache reached 0 B / disabled state
            delayFn(POST_CLICK_SETTLE_MS)
            var verifyStartMs = clockMs()
            var stableLowTicks = 0
            var nextInspectAtMs = FIRST_INSPECT_AFTER_MS
            var retriedTap = false
            var lastLiveBytes: Long? = null

            while (true) {
                coroutineContext.ensureActive()
                val live = gateway.readCacheBytes(pkg)
                lastLiveBytes = live
                if (isCacheVerifiedLow(preCacheBytes, live)) {
                    stableLowTicks++
                } else {
                    stableLowTicks = 0
                }

                if (stableLowTicks >= REQUIRED_STABLE_LOW_TICKS) {
                    log("SHIZUKU-VERIFIED ($pkg): Cache sicher leer (liveBytes=${live ?: -1})")
                    cleared.add(pkg)
                    break
                }

                val elapsed = clockMs() - verifyStartMs
                if (elapsed >= nextInspectAtMs) {
                    nextInspectAtMs = elapsed + SUBSEQUENT_INSPECT_INTERVAL_MS
                    val inspectRes = gateway.executeStep("INSPECT_CACHE_STATE")
                    if (inspectRes.startsWith("CACHE_STATE")) {
                        val inspPkg = parseParam(inspectRes, "pkg")
                        if (inspPkg.isNotBlank() && inspPkg != SETTINGS_PACKAGE) {
                            log("SHIZUKU-AUTO ($pkg): Einstellungen verlassen ($inspPkg) – Abbruch")
                            abortedByUser = true
                            break
                        }
                        val computing = parseParam(inspectRes, "computing") == "true"
                        val uiZero = parseParam(inspectRes, "uiZero").toBooleanStrictOrNull()
                        val btn = parseParam(inspectRes, "btn")
                        if (!computing && (uiZero == true || btn == "DISABLED")) {
                            log("SHIZUKU-VERIFIED ($pkg): Cache sicher leer (uiZero=$uiZero, btn=$btn, liveBytes=${live ?: -1})")
                            cleared.add(pkg)
                            break
                        }
                        if (!computing && btn == "CLICKABLE" && !retriedTap && elapsed >= RETRY_TAP_AFTER_MS) {
                            val retryRes = gateway.executeStep("CLICK_CLEAR_CACHE")
                            when (retryRes.substringBefore(';')) {
                                "TAPPED_CLEAR_CACHE" -> {
                                    retriedTap = true
                                    verifyStartMs = clockMs()
                                    stableLowTicks = 0
                                    nextInspectAtMs = FIRST_INSPECT_AFTER_MS
                                    log("SHIZUKU-RETRY ($pkg): Cache leeren erneut angetippt ($retryRes)")
                                    delayFn(POST_CLICK_SETTLE_MS)
                                    continue
                                }
                                "ALREADY_EMPTY" -> {
                                    log("SHIZUKU-VERIFIED ($pkg): Cache sicher leer nach Klick")
                                    cleared.add(pkg)
                                    break
                                }
                                "LEFT_SETTINGS" -> {
                                    log("SHIZUKU-AUTO ($pkg): Einstellungen verlassen – Abbruch")
                                    abortedByUser = true
                                    break
                                }
                            }
                        }
                    }
                }

                if (elapsed >= VERIFY_MAX_WAIT_MS) {
                    val reduced = preCacheBytes != null &&
                        lastLiveBytes != null &&
                        lastLiveBytes < preCacheBytes
                    if (reduced) {
                        log("SHIZUKU-VERIFIED ($pkg): Cache reduziert ($preCacheBytes -> $lastLiveBytes)")
                        cleared.add(pkg)
                    } else {
                        log("SHIZUKU-TIMEOUT ($pkg): Cache-Verifikation abgelaufen (liveBytes=${lastLiveBytes ?: -1})")
                        failed.add(pkg)
                    }
                    break
                }

                delayFn(VERIFY_POLL_INTERVAL_MS)
            }

            if (abortedByUser) break
        }

        if (abortedByUser) {
            val recorded = (cleared + alreadyEmpty + failed).toSet()
            distinctPackages.filterTo(failed) { it !in recorded }
        } else {
            gateway.bringAppToForeground()
        }

        return AccessibilityCacheAutomationBus.AutomationResult(
            planId = planId,
            requestedPackages = distinctPackages,
            clearedPackages = cleared,
            alreadyEmptyPackages = alreadyEmpty,
            failedPackages = failed,
            abortedByUser = abortedByUser,
            diagnosticLogs = diagnosticLogs
        )
    }

    private suspend fun waitForManualCacheClear(pkg: String, preCacheBytes: Long?): Boolean {
        val waitStart = clockMs()
        var lowTicks = 0
        while (clockMs() - waitStart < MANUAL_FALLBACK_WAIT_MS) {
            coroutineContext.ensureActive()
            delayFn(VERIFY_POLL_INTERVAL_MS)
            val live = gateway.readCacheBytes(pkg)
            if (isCacheVerifiedLow(preCacheBytes, live)) {
                lowTicks++
                if (lowTicks >= REQUIRED_STABLE_LOW_TICKS) return true
            } else {
                lowTicks = 0
            }
        }
        return false
    }

    private fun isCacheVerifiedLow(preCacheBytes: Long?, liveBytes: Long?): Boolean {
        liveBytes ?: return false
        if (liveBytes <= VERIFIED_EMPTY_STAT_THRESHOLD_BYTES) return true
        return preCacheBytes != null &&
            preCacheBytes >= SIGNIFICANT_CACHE_THRESHOLD_BYTES &&
            liveBytes <= preCacheBytes / 10L
    }

    private fun parseParam(payload: String, key: String): String {
        val prefix = "$key="
        return payload.split(';')
            .firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)
            ?.trim()
            .orEmpty()
    }

    private fun isCleanDroidOrSettingsPackage(pkg: String): Boolean =
        pkg == SETTINGS_PACKAGE ||
            pkg.startsWith("de.cleandroid.pro") ||
            pkg.isBlank()

    companion object {
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val MAX_DIAGNOSTIC_LOGS = 60
        private const val PHASE_MAX_ATTEMPTS = 4
        private const val REQUIRED_STABLE_LOW_TICKS = 2

        private const val APP_INFO_SETTLE_MS = 350L
        private const val STORAGE_SCREEN_SETTLE_MS = 400L
        private const val TRANSITION_RETRY_MS = 400L
        private const val SCROLL_SETTLE_MS = 450L
        private const val DUMP_RETRY_MS = 500L
        private const val NOT_FOUND_RETRY_MS = 600L
        private const val COMPUTING_RECHECK_MS = 700L
        private const val POST_CLICK_SETTLE_MS = 400L
        private const val FIRST_INSPECT_AFTER_MS = 700L
        private const val SUBSEQUENT_INSPECT_INTERVAL_MS = 1_400L
        private const val RETRY_TAP_AFTER_MS = 2_000L
        private const val VERIFY_POLL_INTERVAL_MS = 250L
        private const val VERIFY_MAX_WAIT_MS = 10_000L
        private const val MANUAL_FALLBACK_WAIT_MS = 10_000L

        private const val VERIFIED_EMPTY_STAT_THRESHOLD_BYTES = 64L * 1024L
        private const val SIGNIFICANT_CACHE_THRESHOLD_BYTES = 512L * 1024L

        fun computeDeduplicatedSucceededCount(
            baseSucceededCount: Int,
            baseLogs: List<String>,
            clearedPackages: Collection<String>,
            alreadyEmptyPackages: Collection<String>
        ): Int {
            val autoSucceeded = (clearedPackages + alreadyEmptyPackages).toSet()
            val alreadyCountedExternal = autoSucceeded.count { pkg ->
                val prefix = "OK [Shizuku Ext.-Cache]: $pkg "
                baseLogs.any { it.startsWith(prefix) }
            }.coerceAtMost(baseSucceededCount.coerceAtLeast(0))
            return (baseSucceededCount - alreadyCountedExternal).coerceAtLeast(0) + autoSucceeded.size
        }
    }
}
