package de.cleandroid.pro.shizuku

import android.os.Build
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell process (UID 2000) via Shizuku.bindUserService().
 * Avoids deprecated hidden APIs and re-validates every request server-side against ShellCommandValidator.
 */
class CleanDroidShizukuUserService : ICleanDroidShellService.Stub() {

    override fun clearAppCacheOnly(packageName: String?): String {
        val pkg = packageName.orEmpty()
        val validation = ShellCommandValidator.validatePackageForCacheClear(pkg)
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return "EXIT:126|DENIED:${validation.reason}"
        }
        val argv = (validation as ShellCommandValidator.ValidationResult.Allowed).argv
        return executeAllowlistedProcess(argv)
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
        // Read-only probe checking pm clear help text for `--cache-only` availability on this Android build
        val helpOutput = executeAllowlistedProcess(listOf("pm", "clear"))
        val supportsCacheOnly = helpOutput.contains("--cache-only", ignoreCase = true) || sdkInt >= 34
        return "EXIT:0|SDK=$sdkInt;RELEASE=$release;UID=${android.os.Process.myUid()};CACHE_ONLY_FLAG=$supportsCacheOnly"
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun executeAllowlistedProcess(argv: List<String>): String {
        return try {
            val process = ProcessBuilder(argv)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                reader.readText().trim()
            }
            val exitCode = process.waitFor()
            "EXIT:$exitCode|$output"
        } catch (e: Exception) {
            "EXIT:1|EXCEPTION:${e.javaClass.simpleName}:${e.message}"
        }
    }
}
