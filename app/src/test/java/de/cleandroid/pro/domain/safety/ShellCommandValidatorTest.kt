package de.cleandroid.pro.domain.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCommandValidatorTest {

    @Test
    fun `allows pm clear with --cache-only for regular app`() {
        val result = ShellCommandValidator.validatePackageForCacheClear("com.spotify.music")
        assertTrue(result is ShellCommandValidator.ValidationResult.Allowed)
        val allowed = result as ShellCommandValidator.ValidationResult.Allowed
        assertEquals(
            listOf("pm", "clear", "--user", "0", "--cache-only", "com.spotify.music"),
            allowed.argv
        )
    }

    @Test
    fun `denies raw pm clear without --cache-only`() {
        val result = ShellCommandValidator.validateRawCommand("pm clear com.whatsapp")
        assertTrue(result is ShellCommandValidator.ValidationResult.Denied)
        val denied = result as ShellCommandValidator.ValidationResult.Denied
        assertTrue(denied.reason.contains("--cache-only"))
    }

    @Test
    fun `denies command injection and shell metacharacters`() {
        val payloads = listOf(
            "pm clear --cache-only com.foo.bar; rm -rf /sdcard",
            "pm clear --cache-only com.foo.bar && id",
            "pm clear --cache-only \$(whoami)",
            "rm -rf /data/data/com.whatsapp"
        )
        payloads.forEach { cmd ->
            val result = ShellCommandValidator.validateRawCommand(cmd)
            assertTrue("Expected denied for: $cmd", result is ShellCommandValidator.ValidationResult.Denied)
        }
    }

    @Test
    fun `denies protected system packages and managed work profile apps`() {
        val sysResult = ShellCommandValidator.validatePackageForCacheClear("com.android.systemui")
        assertTrue(sysResult is ShellCommandValidator.ValidationResult.Denied)

        val workResult = ShellCommandValidator.validatePackageForCacheClear(
            packageName = "com.microsoft.teams",
            managedProfilePackages = setOf("com.microsoft.teams")
        )
        assertTrue(workResult is ShellCommandValidator.ValidationResult.Denied)

        val workUserFlag = ShellCommandValidator.validateRawCommand(
            "pm clear --user 10 --cache-only com.microsoft.teams"
        )
        assertTrue(workUserFlag is ShellCommandValidator.ValidationResult.Denied)
    }

    @Test
    fun `honors user exclusion list`() {
        val result = ShellCommandValidator.validatePackageForCacheClear(
            packageName = "org.thoughtcrime.securesms",
            excludedPackages = setOf("org.thoughtcrime.securesms")
        )
        assertTrue(result is ShellCommandValidator.ValidationResult.Denied)
    }
}
