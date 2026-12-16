package de.cleandroid.pro.ui.viewmodel

import de.cleandroid.pro.data.local.AppSizeSnapshotEntity
import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.ui.CleanDroidFormatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppGrowthCalculatorTest {

    private fun app(
        pkg: String,
        name: String,
        appBytes: Long,
        dataBytes: Long = 0L,
        cacheBytes: Long = 0L
    ) = AppStorageInfo(
        packageName = pkg,
        appName = name,
        appBytes = appBytes,
        dataBytes = dataBytes,
        cacheBytes = cacheBytes,
        isSystemApp = false,
        isWorkProfileOrManaged = false,
        isExcluded = false
    )

    private fun snapshot(
        pkg: String,
        name: String,
        totalBytes: Long,
        ts: Long
    ) = AppSizeSnapshotEntity(
        snapshotTimestampMillis = ts,
        packageName = pkg,
        appName = name,
        totalBytes = totalBytes,
        cacheBytes = 0L
    )

    @Test
    fun `computeTopGrowingApps compares against earliest snapshot regardless of input order`() {
        val current = listOf(
            app("com.chat.app", "Chat", appBytes = 100_000L, dataBytes = 400_000L, cacheBytes = 50_000L), // 550_000
            app("com.maps.app", "Maps", appBytes = 200_000L, dataBytes = 100_000L) // 300_000
        )
        val past = listOf(
            // Unsorted timestamps: latest first, earliest second
            snapshot("com.chat.app", "Chat", totalBytes = 500_000L, ts = 6_000L),
            snapshot("com.chat.app", "Chat", totalBytes = 250_000L, ts = 1_000L),
            snapshot("com.maps.app", "Maps", totalBytes = 220_000L, ts = 2_000L),
            snapshot("com.maps.app", "Maps", totalBytes = 280_000L, ts = 5_000L)
        )

        val result = AppGrowthCalculator.computeTopGrowingApps(current, past)

        assertEquals(2, result.size)
        assertEquals("com.chat.app", result[0].packageName)
        assertEquals(550_000L, result[0].currentBytes)
        assertEquals(300_000L, result[0].deltaBytes)
        assertEquals("com.maps.app", result[1].packageName)
        assertEquals(80_000L, result[1].deltaBytes)
    }

    @Test
    fun `computeTopGrowingApps filters out shrinking unchanged and missing-baseline apps`() {
        val current = listOf(
            app("com.grew", "Grew", appBytes = 500L),
            app("com.shrunk", "Shrunk", appBytes = 300L),
            app("com.same", "Same", appBytes = 400L),
            app("com.newapp", "NewApp", appBytes = 10_000L)
        )
        val past = listOf(
            snapshot("com.grew", "Grew", totalBytes = 200L, ts = 100L),
            snapshot("com.shrunk", "Shrunk", totalBytes = 450L, ts = 100L),
            snapshot("com.same", "Same", totalBytes = 400L, ts = 100L)
        )

        val result = AppGrowthCalculator.computeTopGrowingApps(current, past)

        assertEquals(1, result.size)
        assertEquals("com.grew", result.single().packageName)
        assertEquals(300L, result.single().deltaBytes)
    }

    @Test
    fun `computeTopGrowingApps sorts descending and enforces limit`() {
        val current = listOf(
            app("com.a", "Alpha", appBytes = 110L),
            app("com.b", "Beta", appBytes = 500L),
            app("com.c", "Gamma", appBytes = 350L),
            app("com.d", "Delta", appBytes = 350L, dataBytes = 100L)
        )
        val past = listOf(
            snapshot("com.a", "Alpha", totalBytes = 100L, ts = 1L), // +10
            snapshot("com.b", "Beta", totalBytes = 100L, ts = 1L),  // +400
            snapshot("com.c", "Gamma", totalBytes = 150L, ts = 1L), // +200
            snapshot("com.d", "Delta", totalBytes = 150L, ts = 1L)  // +300
        )

        val top2 = AppGrowthCalculator.computeTopGrowingApps(current, past, limit = 2)
        assertEquals(listOf("com.b", "com.d"), top2.map { it.packageName })
        assertEquals(listOf(400L, 300L), top2.map { it.deltaBytes })

        assertTrue(AppGrowthCalculator.computeTopGrowingApps(current, past, limit = 0).isEmpty())
        assertTrue(AppGrowthCalculator.computeTopGrowingApps(emptyList(), past).isEmpty())
        assertTrue(AppGrowthCalculator.computeTopGrowingApps(current, emptyList()).isEmpty())
    }

    @Test
    fun `formatters format bytes and gb using German locale`() {
        assertEquals("0 B", CleanDroidFormatters.formatBytes(-10L))
        assertEquals("512 B", CleanDroidFormatters.formatBytes(512L))
        assertEquals("2 KB", CleanDroidFormatters.formatBytes(2L * 1024L))
        assertEquals("1,5 MB", CleanDroidFormatters.formatBytes(1_572_864L))
        assertEquals("2,50 GB", CleanDroidFormatters.formatBytes(2_684_354_560L))
        assertEquals("1,5 GB", CleanDroidFormatters.formatGb(1_610_612_736L))
    }

    @Test
    fun `formatters format datetime lastUsed and daysRemaining accurately`() {
        val sampleMillis = 1_765_890_000_000L
        val expectedDate = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(sampleMillis))
        assertEquals(expectedDate, CleanDroidFormatters.formatDateTime(sampleMillis))

        val now = 2_000_000_000_000L
        val hour = 3_600_000L
        val day = 24L * hour

        assertEquals("Unbekannt", CleanDroidFormatters.formatLastUsed(null, now))
        assertEquals("Unbekannt", CleanDroidFormatters.formatLastUsed(0L, now))
        assertEquals("Heute", CleanDroidFormatters.formatLastUsed(now - 3 * hour, now))
        assertEquals("vor 1 Tag", CleanDroidFormatters.formatLastUsed(now - day, now))
        assertEquals("vor 5 Tagen", CleanDroidFormatters.formatLastUsed(now - 5 * day, now))

        assertEquals("Abgelaufen", CleanDroidFormatters.formatDaysRemaining(now, now))
        assertEquals("Abgelaufen", CleanDroidFormatters.formatDaysRemaining(now - 1_000L, now))
        assertEquals("Noch < 1 Tag", CleanDroidFormatters.formatDaysRemaining(now + 12 * hour, now))
        assertEquals("Noch 1 Tag", CleanDroidFormatters.formatDaysRemaining(now + day, now))
        assertEquals("Noch 7 Tage", CleanDroidFormatters.formatDaysRemaining(now + 7 * day, now))
    }
}
