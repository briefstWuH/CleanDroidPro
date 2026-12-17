package de.cleandroid.pro.shizuku

import android.os.Build
import de.cleandroid.pro.BuildConfig
import de.cleandroid.pro.accessibility.UiAutomatorTapDecision
import de.cleandroid.pro.accessibility.UiAutomatorTree
import de.cleandroid.pro.accessibility.UiAutomatorXmlParser
import de.cleandroid.pro.domain.safety.ExternalAppCacheCleaner
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell process (UID 2000) via Shizuku.bindUserService().
 * Avoids deprecated hidden APIs and re-validates every request server-side against ShellCommandValidator.
 */
class CleanDroidShizukuUserService : ICleanDroidShellService.Stub() {

    private sealed interface CaptureResult {
        data class Parsed(val tree: UiAutomatorTree) : CaptureResult
        data class Retryable(val reason: String) : CaptureResult
    }

    companion object {
        private const val MAX_OUTPUT_BYTES = 64 * 1024
        private const val MAX_XML_DUMP_BYTES = 2 * 1024 * 1024L
        private const val DEFAULT_TIMEOUT_SECONDS = 15L
        private const val CACHE_ONLY_TIMEOUT_SECONDS = 3L
        private const val PROBE_TIMEOUT_SECONDS = 3L
        private const val AM_START_TIMEOUT_SECONDS = 5L
        private const val UI_DUMP_TIMEOUT_SECONDS = 12L
        private const val INPUT_TIMEOUT_SECONDS = 4L
        private const val UI_DUMP_PATH = "/data/local/tmp/cleandroid_ui_dump.xml"
        private const val MIN_SWIPE_COORD = 50
        private const val MAX_SWIPE_COORD = 4000
    }

    override fun clearAppCacheOnly(packageName: String?): String {
        val pkg = packageName.orEmpty()
        val validation = ShellCommandValidator.validatePackageForCacheClear(pkg)
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return "EXIT:126|DENIED:${validation.reason}"
        }
        val argv = (validation as ShellCommandValidator.ValidationResult.Allowed).argv
        return executeAllowlistedProcess(argv, timeoutSeconds = CACHE_ONLY_TIMEOUT_SECONDS)
    }

    override fun trimSystemCaches(targetBytes: Long): String {
        val validation = ShellCommandValidator.validateTrimCaches(targetBytes)
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return "EXIT:126|DENIED:${validation.reason}"
        }
        val argv = (validation as ShellCommandValidator.ValidationResult.Allowed).argv
        return executeAllowlistedProcess(argv)
    }

    override fun runDiagnosticProbe(): String {
        val sdkInt = Build.VERSION.SDK_INT
        val release = Build.VERSION.RELEASE ?: "unknown"
        // Read-only probe checking `cmd package help` (with `pm help` fallback) for `--cache-only` and `trim-caches`.
        val cmdHelpRaw = executeAllowlistedProcess(listOf("cmd", "package", "help"))
        val cmdHelpBody = extractValidHelpOutput(cmdHelpRaw)
        val needsPmFallback = !cmdHelpRaw.startsWith("EXIT:0|") ||
            cmdHelpBody.isBlank() ||
            !cmdHelpBody.contains("--cache-only", ignoreCase = true) ||
            !cmdHelpBody.contains("trim-caches", ignoreCase = true)

        val pmHelpBody = if (needsPmFallback) {
            extractValidHelpOutput(executeAllowlistedProcess(listOf("pm", "help")))
        } else {
            ""
        }

        val combinedHelp = "$cmdHelpBody\n$pmHelpBody"
        val helpSupportsCacheOnly = combinedHelp.contains("--cache-only", ignoreCase = true)
        val supportsTrimCaches = combinedHelp.contains("trim-caches", ignoreCase = true)

        // On Android 15+ (API 35), shell UID 2000 lacks INTERNAL_DELETE_CACHE_FILES and `pm clear --cache-only`
        // silently hangs or fails; verify via non-destructive probe against a nonexistent package.
        var supportsCacheOnly = helpSupportsCacheOnly
        var cacheOnlyNote = ""
        if (helpSupportsCacheOnly) {
            val activeProbe = executeAllowlistedProcess(
                listOf("pm", "clear", "--user", "0", "--cache-only", "de.cleandroid.pro.nonexistent.probe"),
                timeoutSeconds = PROBE_TIMEOUT_SECONDS
            )
            val blockedOnApi35 = activeProbe.startsWith("EXIT:124|") ||
                activeProbe.contains("SecurityException", ignoreCase = true) ||
                activeProbe.contains("INTERNAL_DELETE_CACHE_FILES", ignoreCase = true)
            if (blockedOnApi35) {
                supportsCacheOnly = false
                cacheOnlyNote = ";CACHE_ONLY_NOTE=UID_2000_BLOCKED_ON_API35"
            }
        }

        val extCacheAccess = runCatching {
            val dataDir = File("/storage/emulated/0/Android/data")
            dataDir.exists() && dataDir.isDirectory && dataDir.canRead()
        }.getOrDefault(false)

        val uiAutomatorAvailable = runCatching {
            File("/system/bin/uiautomator").canExecute() && File("/system/bin/input").canExecute()
        }.getOrDefault(false)

        return "EXIT:0|SDK=$sdkInt;RELEASE=$release;UID=${android.os.Process.myUid()};" +
            "CACHE_ONLY_FLAG=$supportsCacheOnly;TRIM_CACHES=$supportsTrimCaches$cacheOnlyNote;" +
            "EXT_CACHE_ACCESS=$extCacheAccess;UI_AUTOMATOR=$uiAutomatorAvailable"
    }

    override fun clearExternalAppCache(packageName: String?): String {
        val res = ExternalAppCacheCleaner.clearExternalAppCache(
            androidDataRoot = File("/storage/emulated/0/Android/data"),
            packageName = packageName.orEmpty()
        )
        return when {
            res.detail.startsWith("DENIED:") -> "EXIT:126|${res.detail}"
            res.success -> "EXIT:0|${res.detail}"
            else -> "EXIT:1|${res.detail}"
        }
    }

    override fun openAppDetailsSettings(packageName: String?): String {
        val pkg = packageName.orEmpty().trim()
        val validation = ShellCommandValidator.validatePackageForCacheClear(pkg)
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return "EXIT:126|DENIED:${validation.reason}"
        }
        val argv = listOf(
            "am",
            "start",
            "--user",
            "0",
            "-a",
            "android.settings.APPLICATION_DETAILS_SETTINGS",
            "-d",
            "package:$pkg",
            "-f",
            "0x14000000"
        )
        return executeAllowlistedProcess(argv, timeoutSeconds = AM_START_TIMEOUT_SECONDS)
    }

    override fun executeVerifiedSettingsCacheStep(stepAction: String?): String {
        val action = stepAction.orEmpty().trim()
        if (action !in setOf("OPEN_STORAGE", "SCROLL_DOWN", "CLICK_CLEAR_CACHE", "INSPECT_CACHE_STATE")) {
            return "EXIT:126|DENIED:Unzulässige Settings-Aktion"
        }

        val capture = captureAndParseUiTree()
        val tree = when (capture) {
            is CaptureResult.Retryable -> return "EXIT:0|UI_DUMP_RETRYABLE;err=${capture.reason}"
            is CaptureResult.Parsed -> capture.tree
        }

        return when (action) {
            "OPEN_STORAGE" -> when (val decision = UiAutomatorXmlParser.selectSafeStorageRowTapTarget(tree)) {
                UiAutomatorTapDecision.AlreadyOnStorage -> "EXIT:0|ALREADY_ON_STORAGE"
                UiAutomatorTapDecision.AlreadyEmpty -> "EXIT:0|ALREADY_ON_STORAGE"
                is UiAutomatorTapDecision.WrongPackage -> "EXIT:0|LEFT_SETTINGS;pkg=${sanitizeField(decision.detectedPackage)}"
                is UiAutomatorTapDecision.SafetyRejected -> "EXIT:0|SAFETY_REJECTED;reason=${sanitizeField(decision.reason)}"
                is UiAutomatorTapDecision.NotFound -> "EXIT:0|STORAGE_ROW_NOT_FOUND;diag=${sanitizeField(decision.diagnostic)}"
                is UiAutomatorTapDecision.Tap -> {
                    val tapRaw = executeAllowlistedProcess(
                        listOf("input", "tap", decision.x.toString(), decision.y.toString()),
                        timeoutSeconds = INPUT_TIMEOUT_SECONDS
                    )
                    if (tapRaw.startsWith("EXIT:0|")) {
                        "EXIT:0|TAPPED_STORAGE;x=${decision.x};y=${decision.y};label=${sanitizeField(decision.label)};b=${sanitizeField(decision.bounds)}"
                    } else {
                        "EXIT:1|TAP_FAILED;err=${sanitizeField(tapRaw.substringAfter('|', tapRaw))}"
                    }
                }
            }

            "SCROLL_DOWN" -> {
                if (tree.activePackage != UiAutomatorXmlParser.SETTINGS_PACKAGE) {
                    return "EXIT:0|LEFT_SETTINGS;pkg=${sanitizeField(tree.activePackage)}"
                }
                val bounds = tree.rootBounds
                val midX = if (bounds != null && bounds.isValid) {
                    ((bounds.left + bounds.right) / 2).coerceIn(MIN_SWIPE_COORD, MAX_SWIPE_COORD)
                } else {
                    500
                }
                val startY = if (bounds != null && bounds.isValid) {
                    (bounds.top + (bounds.height * 72 / 100)).coerceIn(MIN_SWIPE_COORD, MAX_SWIPE_COORD)
                } else {
                    1500
                }
                val endY = if (bounds != null && bounds.isValid) {
                    (bounds.top + (bounds.height * 28 / 100)).coerceIn(MIN_SWIPE_COORD, MAX_SWIPE_COORD)
                } else {
                    650
                }
                val swipeRaw = executeAllowlistedProcess(
                    listOf("input", "swipe", midX.toString(), startY.toString(), midX.toString(), endY.toString(), "260"),
                    timeoutSeconds = INPUT_TIMEOUT_SECONDS
                )
                if (swipeRaw.startsWith("EXIT:0|")) {
                    "EXIT:0|SCROLLED;x=$midX;y1=$startY;y2=$endY"
                } else {
                    "EXIT:1|SCROLL_FAILED;err=${sanitizeField(swipeRaw.substringAfter('|', swipeRaw))}"
                }
            }

            "CLICK_CLEAR_CACHE" -> when (val decision = UiAutomatorXmlParser.selectSafeClearCacheTapTarget(tree)) {
                UiAutomatorTapDecision.AlreadyEmpty -> "EXIT:0|ALREADY_EMPTY"
                UiAutomatorTapDecision.AlreadyOnStorage -> "EXIT:0|CLEAR_CACHE_NOT_FOUND"
                is UiAutomatorTapDecision.WrongPackage -> "EXIT:0|LEFT_SETTINGS;pkg=${sanitizeField(decision.detectedPackage)}"
                is UiAutomatorTapDecision.SafetyRejected -> "EXIT:0|SAFETY_REJECTED;reason=${sanitizeField(decision.reason)}"
                is UiAutomatorTapDecision.NotFound -> "EXIT:0|CLEAR_CACHE_NOT_FOUND;diag=${sanitizeField(decision.diagnostic)}"
                is UiAutomatorTapDecision.Tap -> {
                    val tapRaw = executeAllowlistedProcess(
                        listOf("input", "tap", decision.x.toString(), decision.y.toString()),
                        timeoutSeconds = INPUT_TIMEOUT_SECONDS
                    )
                    if (tapRaw.startsWith("EXIT:0|")) {
                        "EXIT:0|TAPPED_CLEAR_CACHE;x=${decision.x};y=${decision.y};label=${sanitizeField(decision.label)};b=${sanitizeField(decision.bounds)}"
                    } else {
                        "EXIT:1|TAP_FAILED;err=${sanitizeField(tapRaw.substringAfter('|', tapRaw))}"
                    }
                }
            }

            "INSPECT_CACHE_STATE" -> {
                val state = UiAutomatorXmlParser.inspectCacheState(tree)
                "EXIT:0|CACHE_STATE;pkg=${sanitizeField(state.activePackage)};computing=${state.isComputing};uiZero=${state.displayedCacheZero};btn=${state.clearButtonState}"
            }

            else -> "EXIT:126|DENIED:Unzulässige Settings-Aktion"
        }
    }

    override fun bringCleanDroidToForeground(): String {
        val appId = BuildConfig.APPLICATION_ID
        if (!appId.startsWith("de.cleandroid.pro")) {
            return "EXIT:126|DENIED:Ungültige App-ID"
        }
        val component = "$appId/de.cleandroid.pro.MainActivity"
        val argv = listOf(
            "am",
            "start",
            "--user",
            "0",
            "-n",
            component,
            "-f",
            "0x34000000"
        )
        return executeAllowlistedProcess(argv, timeoutSeconds = AM_START_TIMEOUT_SECONDS)
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun captureAndParseUiTree(): CaptureResult {
        val dumpFile = File(UI_DUMP_PATH)
        runCatching { if (dumpFile.exists()) dumpFile.delete() }
        return try {
            val dumpRaw = executeAllowlistedProcess(
                listOf("uiautomator", "dump", dumpFile.absolutePath),
                timeoutSeconds = UI_DUMP_TIMEOUT_SECONDS
            )
            val dumpBody = dumpRaw.substringAfter('|', "")
            if (dumpRaw.startsWith("EXIT:124|") ||
                !dumpRaw.startsWith("EXIT:0|") ||
                dumpBody.contains("could not get idle state", ignoreCase = true) ||
                dumpBody.contains("ERROR:", ignoreCase = true)
            ) {
                return CaptureResult.Retryable(sanitizeField(dumpBody.ifBlank { dumpRaw }, maxLen = 180))
            }

            if (!dumpFile.exists() || !dumpFile.isFile) {
                return CaptureResult.Retryable("dump_file_missing")
            }
            val size = dumpFile.length()
            if (size <= 0L || size > MAX_XML_DUMP_BYTES) {
                return CaptureResult.Retryable("dump_size_invalid_$size")
            }
            val xml = runCatching { dumpFile.readText(Charsets.UTF_8) }.getOrElse { err ->
                return CaptureResult.Retryable(sanitizeField(err.message ?: err.javaClass.simpleName, maxLen = 180))
            }
            val tree = UiAutomatorXmlParser.parse(xml)
                ?: return CaptureResult.Retryable("xml_parse_empty")
            CaptureResult.Parsed(tree)
        } finally {
            runCatching { dumpFile.delete() }
        }
    }

    private fun sanitizeField(raw: String, maxLen: Int = 520): String =
        raw.trim()
            .replace('|', ' ')
            .replace(';', ',')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .take(maxLen)

    private fun extractValidHelpOutput(raw: String): String {
        if (raw.startsWith("EXIT:124|TIMEOUT:", ignoreCase = true) ||
            raw.startsWith("EXIT:1|EXCEPTION:", ignoreCase = true)
        ) {
            return ""
        }
        return raw.substringAfter('|', "")
    }

    private fun executeAllowlistedProcess(
        argv: List<String>,
        timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS
    ): String {
        var process: Process? = null
        return try {
            val proc = ProcessBuilder(argv)
                .redirectErrorStream(true)
                .start()
            process = proc

            val outputLock = Any()
            val outputStream = ByteArrayOutputStream()
            var truncated = false
            val readerThread = Thread({
                try {
                    val buffer = ByteArray(4096)
                    proc.inputStream.use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            if (read == 0) continue
                            synchronized(outputLock) {
                                val remaining = MAX_OUTPUT_BYTES - outputStream.size()
                                if (remaining > 0) {
                                    val toWrite = minOf(read, remaining)
                                    outputStream.write(buffer, 0, toWrite)
                                    if (read > remaining) {
                                        truncated = true
                                    }
                                } else {
                                    truncated = true
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Stream closed on timeout or process termination.
                }
            }, "cleandroid-proc-reader").apply {
                isDaemon = true
                start()
            }

            val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                runCatching { proc.inputStream.close() }
                runCatching { readerThread.join(500L) }
                return "EXIT:124|TIMEOUT:Prozess nach ${timeoutSeconds}s abgebrochen"
            }

            runCatching { readerThread.join(2_000L) }
            val exitCode = proc.exitValue()
            val (rawText, wasTruncated) = synchronized(outputLock) {
                String(outputStream.toByteArray(), Charsets.UTF_8).trim() to truncated
            }
            val output = if (wasTruncated && rawText.isNotEmpty()) {
                "$rawText [truncated]"
            } else {
                rawText
            }
            "EXIT:$exitCode|$output"
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            process?.destroyForcibly()
            "EXIT:1|EXCEPTION:${e.javaClass.simpleName}:${e.message}"
        } catch (e: Exception) {
            process?.destroyForcibly()
            "EXIT:1|EXCEPTION:${e.javaClass.simpleName}:${e.message}"
        }
    }
}
