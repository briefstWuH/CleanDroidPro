package de.cleandroid.pro.shizuku

import android.os.Build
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

    companion object {
        private const val MAX_OUTPUT_BYTES = 64 * 1024
        private const val DEFAULT_TIMEOUT_SECONDS = 15L
        private const val CACHE_ONLY_TIMEOUT_SECONDS = 3L
        private const val PROBE_TIMEOUT_SECONDS = 3L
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

        return "EXIT:0|SDK=$sdkInt;RELEASE=$release;UID=${android.os.Process.myUid()};CACHE_ONLY_FLAG=$supportsCacheOnly;TRIM_CACHES=$supportsTrimCaches$cacheOnlyNote;EXT_CACHE_ACCESS=$extCacheAccess"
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

    override fun destroy() {
        exitProcess(0)
    }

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
