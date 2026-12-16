package de.cleandroid.pro.domain.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `protects release and debug CleanDroid packages from cache clearing`() {
        assertTrue(ShellCommandValidator.isProtectedPackage("de.cleandroid.pro"))
        assertTrue(ShellCommandValidator.isProtectedPackage("de.cleandroid.pro.debug"))
        assertTrue(ShellCommandValidator.isProtectedPackage(" com.android.systemui "))
        assertTrue(ShellCommandValidator.isProtectedPackage("com.google.android.apps.nexuslauncher"))
        assertTrue(ShellCommandValidator.isProtectedPackage("com.google.android.inputmethod.latin"))
        assertTrue(ShellCommandValidator.isProtectedPackage("com.android.vending"))
        assertTrue(ShellCommandValidator.isProtectedPackage("com.android.foo.auto_generated_rro_vendor__"))
        assertTrue(ShellCommandValidator.isProtectedPackage("com.android.internal.systemui.navbar"))
        assertFalse(ShellCommandValidator.isProtectedPackage("com.spotify.music"))
        assertFalse(ShellCommandValidator.isProtectedPackage(""))

        assertTrue(
            ShellCommandValidator.validatePackageForCacheClear("de.cleandroid.pro.debug")
                is ShellCommandValidator.ValidationResult.Denied
        )
        assertTrue(
            ShellCommandValidator.validateRawCommand("pm clear --cache-only de.cleandroid.pro.debug")
                is ShellCommandValidator.ValidationResult.Denied
        )
        assertTrue(
            ShellCommandValidator.validateRawCommand("pm clear --user 0 --cache-only de.cleandroid.pro")
                is ShellCommandValidator.ValidationResult.Denied
        )
    }

    @Test
    fun `validates pm trim-caches bounds and read-only getprop allowlist`() {
        val validTrim = ShellCommandValidator.validateTrimCaches(1_073_741_824L)
        assertTrue(validTrim is ShellCommandValidator.ValidationResult.Allowed)
        assertEquals(
            listOf("pm", "trim-caches", "1073741824"),
            (validTrim as ShellCommandValidator.ValidationResult.Allowed).argv
        )

        assertTrue(
            ShellCommandValidator.validateRawCommand("pm trim-caches 1048576")
                is ShellCommandValidator.ValidationResult.Allowed
        )
        assertTrue(ShellCommandValidator.validateTrimCaches(0L) is ShellCommandValidator.ValidationResult.Denied)
        assertTrue(ShellCommandValidator.validateTrimCaches(-500L) is ShellCommandValidator.ValidationResult.Denied)
        assertTrue(
            ShellCommandValidator.validateTrimCaches(1024L * 1024L * 1024L * 1024L)
                is ShellCommandValidator.ValidationResult.Allowed
        )
        assertTrue(
            ShellCommandValidator.validateTrimCaches(5L * 1024L * 1024L * 1024L * 1024L)
                is ShellCommandValidator.ValidationResult.Denied
        )

        assertTrue(
            ShellCommandValidator.validateRawCommand("getprop ro.build.version.release")
                is ShellCommandValidator.ValidationResult.Allowed
        )
        assertTrue(
            ShellCommandValidator.validateRawCommand("getprop ro.boot.serialno")
                is ShellCommandValidator.ValidationResult.Denied
        )
        assertTrue(
            ShellCommandValidator.validateRawCommand("pm list packages")
                is ShellCommandValidator.ValidationResult.Denied
        )
        assertTrue(
            ShellCommandValidator.validatePackageForCacheClear("invalid")
                is ShellCommandValidator.ValidationResult.Denied
        )
    }
}
