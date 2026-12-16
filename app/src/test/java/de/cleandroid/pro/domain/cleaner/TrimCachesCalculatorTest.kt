package de.cleandroid.pro.domain.cleaner

import de.cleandroid.pro.domain.safety.ShellCommandValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimCachesCalculatorTest {

    @Test
    fun `computes valid desiredFreeBytes across 6GB emulator, 256GB Pixel, and 1TB Pixel`() {
        val gib = 1024L * 1024L * 1024L
        val mib = 1024L * 1024L

        // 1. Small 6 GB emulator with 2 GB free and 350 MB app caches
        val (emuTarget, emuEstimate) = TrimCachesCalculator.compute(
            availableBytes = 2L * gib,
            totalBytes = 6L * gib,
            allAppCacheBytes = 350L * mib
        )
        assertTrue(emuTarget > 2L * gib)
        assertTrue(emuTarget <= 6L * gib - 256L * mib)
        assertEquals(350L * mib, emuEstimate)
        assertTrue(ShellCommandValidator.validateTrimCaches(emuTarget) is ShellCommandValidator.ValidationResult.Allowed)

        // 2. 256 GB Pixel 8 Pro with 120 GB free and 2.5 GB app caches
        val (pixel256Target, pixel256Estimate) = TrimCachesCalculator.compute(
            availableBytes = 120L * gib,
            totalBytes = 256L * gib,
            allAppCacheBytes = 2560L * mib
        )
        assertTrue(pixel256Target >= 120L * gib + 2560L * mib + 2L * gib)
        assertEquals(2560L * mib, pixel256Estimate)
        assertTrue(ShellCommandValidator.validateTrimCaches(pixel256Target) is ShellCommandValidator.ValidationResult.Allowed)

        // 3. 1 TB Pixel device (previously rejected by old 512 GiB limit)
        val (pixel1TbTarget, pixel1TbEstimate) = TrimCachesCalculator.compute(
            availableBytes = 750L * gib,
            totalBytes = 1000L * gib,
            allAppCacheBytes = 4L * gib
        )
        assertTrue(pixel1TbTarget > 750L * gib)
        assertTrue(pixel1TbTarget <= ShellCommandValidator.MAX_TRIM_CACHES_BYTES)
        assertEquals(4L * gib, pixel1TbEstimate)
        assertTrue(ShellCommandValidator.validateTrimCaches(pixel1TbTarget) is ShellCommandValidator.ValidationResult.Allowed)
    }

    @Test
    fun `never drops desiredFreeBytes below 1 GiB even when storage metrics are zero`() {
        val gib = 1024L * 1024L * 1024L
        val (target, estimate) = TrimCachesCalculator.compute(
            availableBytes = 0L,
            totalBytes = 0L,
            allAppCacheBytes = 0L
        )
        assertTrue(target >= gib)
        assertEquals(0L, estimate)
        assertTrue(ShellCommandValidator.validateTrimCaches(target) is ShellCommandValidator.ValidationResult.Allowed)
    }
}
