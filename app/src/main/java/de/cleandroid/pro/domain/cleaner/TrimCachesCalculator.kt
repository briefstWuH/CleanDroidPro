package de.cleandroid.pro.domain.cleaner

import de.cleandroid.pro.domain.safety.ShellCommandValidator

/**
 * Computes realistic `pm trim-caches <desiredFreeBytes>` targets and UI reclaim estimates
 * across small test storage devices and large 512 GB / 1 TB Pixel devices.
 */
object TrimCachesCalculator {

    private const val MIN_TRIM_TARGET_BYTES = 1024L * 1024L * 1024L // 1 GiB
    private const val MIN_RECLAIM_BUDGET_BYTES = 512L * 1024L * 1024L // 512 MiB
    private const val TRIM_HEADROOM_BYTES = 2L * 1024L * 1024L * 1024L // 2 GiB
    private const val RESERVE_TOTAL_HEADROOM_BYTES = 256L * 1024L * 1024L // 256 MiB

    fun compute(
        availableBytes: Long,
        totalBytes: Long,
        allAppCacheBytes: Long
    ): Pair<Long, Long> {
        val safeAvailable = availableBytes.coerceAtLeast(0L)
        val safeTotal = totalBytes.coerceAtLeast(safeAvailable)
        val estimatedReclaim = allAppCacheBytes.coerceAtLeast(0L)

        // 2 GiB headroom encourages installd::free_cache to evict trimmable caches reliably.
        val requested = safeAvailable +
            estimatedReclaim.coerceAtLeast(MIN_RECLAIM_BUDGET_BYTES) +
            TRIM_HEADROOM_BYTES
        val maxAllowed = (safeTotal - RESERVE_TOTAL_HEADROOM_BYTES)
            .coerceAtLeast(safeAvailable + MIN_RECLAIM_BUDGET_BYTES)
            .coerceAtMost(ShellCommandValidator.MAX_TRIM_CACHES_BYTES)

        val desiredFreeBytes = requested
            .coerceAtMost(maxAllowed)
            .coerceAtLeast(MIN_TRIM_TARGET_BYTES)
            .coerceAtMost(ShellCommandValidator.MAX_TRIM_CACHES_BYTES)

        return desiredFreeBytes to estimatedReclaim
    }
}
