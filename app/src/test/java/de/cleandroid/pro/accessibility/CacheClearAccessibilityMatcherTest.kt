package de.cleandroid.pro.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheClearAccessibilityMatcherTest {

    @Test
    fun `matches German and English Speicher & Cache row on App-Info screen like Pixel Android 17`() {
        val nodes = listOf(
            UiNodeSnapshot(0, "", "", "com.android.settings:id/recycler", isClickable = false, isEnabled = true, parentId = null),
            UiNodeSnapshot(1, "Deaktivieren", "", "", isClickable = true, isEnabled = true, parentId = 0, subtreeTexts = listOf("Deaktivieren")),
            UiNodeSnapshot(2, "Beenden erzwingen", "", "", isClickable = true, isEnabled = true, parentId = 0, subtreeTexts = listOf("Beenden erzwingen")),
            UiNodeSnapshot(
                3,
                "",
                "",
                "com.android.settings:id/storage_row",
                isClickable = true,
                isEnabled = true,
                parentId = 0,
                subtreeTexts = listOf("Speicher & Cache", "1,24 GB interner Speicher belegt")
            ),
            UiNodeSnapshot(4, "Speicher & Cache", "", "android:id/title", isClickable = false, isEnabled = true, parentId = 3),
            UiNodeSnapshot(5, "1,24 GB interner Speicher belegt", "", "android:id/summary", isClickable = false, isEnabled = true, parentId = 3),
            UiNodeSnapshot(
                6,
                "",
                "",
                "com.android.settings:id/mobile_data_row",
                isClickable = true,
                isEnabled = true,
                parentId = 0,
                subtreeTexts = listOf("Mobile Datennutzung", "153 MB seit 3. Sept. genutzt")
            )
        )

        assertEquals(3, CacheClearAccessibilityMatcher.findStorageAndCacheRow(nodes))
        assertEquals(SettingsScreenType.APP_INFO, CacheClearAccessibilityMatcher.classifyScreen(nodes))

        val englishNodes = listOf(
            UiNodeSnapshot(10, "", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Storage & cache", "666 MB used")),
            UiNodeSnapshot(11, "Storage & cache", "", "", isClickable = false, isEnabled = true, parentId = 10)
        )
        assertEquals(10, CacheClearAccessibilityMatcher.findStorageAndCacheRow(englishNodes))
    }

    @Test
    fun `never matches destructive rows or actions for Storage row or Clear Cache button`() {
        val destructiveAppInfoNodes = listOf(
            UiNodeSnapshot(0, "", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Speicherinhalt löschen")),
            UiNodeSnapshot(1, "Speicherinhalt löschen", "", "", isClickable = false, isEnabled = true, parentId = 0),
            UiNodeSnapshot(2, "", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Mobile Datennutzung")),
            UiNodeSnapshot(3, "Mobile Datennutzung", "", "", isClickable = false, isEnabled = true, parentId = 2),
            UiNodeSnapshot(4, "Deinstallieren", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Deinstallieren")),
            UiNodeSnapshot(5, "Deaktivieren", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Deaktivieren")),
            UiNodeSnapshot(6, "Beenden erzwingen", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Beenden erzwingen")),
            UiNodeSnapshot(7, "Archivieren", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Archivieren")),
            UiNodeSnapshot(8, "Clear storage", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Clear storage")),
            UiNodeSnapshot(9, "Clear data", "", "", isClickable = true, isEnabled = true, parentId = null, subtreeTexts = listOf("Clear data"))
        )

        assertNull(CacheClearAccessibilityMatcher.findStorageAndCacheRow(destructiveAppInfoNodes))
        assertEquals(ClearCacheMatch.NotFound, CacheClearAccessibilityMatcher.findClearCacheButton(destructiveAppInfoNodes))
        assertEquals(SettingsScreenType.UNKNOWN, CacheClearAccessibilityMatcher.classifyScreen(destructiveAppInfoNodes))
    }

    @Test
    fun `finds Clear Cache button safely and rejects shared parent containing Speicherinhalt löschen`() {
        // Safe separate button containers
        val safeStorageNodes = listOf(
            UiNodeSnapshot(0, "Speicher & Cache", "", "", isClickable = false, isEnabled = true, parentId = null),
            UiNodeSnapshot(1, "", "", "", isClickable = false, isEnabled = true, parentId = null),
            UiNodeSnapshot(2, "Speicherinhalt löschen", "", "btn_clear_data", isClickable = true, isEnabled = true, parentId = 1, subtreeTexts = listOf("Speicherinhalt löschen")),
            UiNodeSnapshot(3, "", "", "btn_clear_cache_container", isClickable = true, isEnabled = true, parentId = 1, subtreeTexts = listOf("Cache leeren")),
            UiNodeSnapshot(4, "Cache leeren", "", "android:id/text1", isClickable = false, isEnabled = true, parentId = 3)
        )

        assertEquals(ClearCacheMatch.Clickable(3), CacheClearAccessibilityMatcher.findClearCacheButton(safeStorageNodes))
        assertEquals(SettingsScreenType.STORAGE_CACHE, CacheClearAccessibilityMatcher.classifyScreen(safeStorageNodes))
        // When already on STORAGE_CACHE screen, do NOT click toolbar title "Speicher & Cache"
        assertNull(CacheClearAccessibilityMatcher.findStorageAndCacheRow(safeStorageNodes))

        // Unsafe shared clickable parent containing both buttons -> MUST be rejected!
        val unsafeSharedParentNodes = listOf(
            UiNodeSnapshot(
                10,
                "",
                "",
                "",
                isClickable = true,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Speicherinhalt löschen", "Cache leeren")
            ),
            UiNodeSnapshot(11, "Cache leeren", "", "", isClickable = false, isEnabled = true, parentId = 10)
        )
        assertEquals(ClearCacheMatch.NotFound, CacheClearAccessibilityMatcher.findClearCacheButton(unsafeSharedParentNodes))
    }

    @Test
    fun `detects disabled Clear Cache button and Computing status`() {
        val disabledNodes = listOf(
            UiNodeSnapshot(0, "Wird berechnet…", "", "", isClickable = false, isEnabled = true, parentId = null),
            UiNodeSnapshot(1, "Clear cache", "", "", isClickable = true, isEnabled = false, parentId = null, subtreeTexts = listOf("Clear cache"))
        )

        assertTrue(CacheClearAccessibilityMatcher.isComputingStorage(disabledNodes))
        assertEquals(ClearCacheMatch.DisabledAlreadyEmpty, CacheClearAccessibilityMatcher.findClearCacheButton(disabledNodes))

        val settledEmptyNodes = listOf(
            UiNodeSnapshot(0, "0 B", "", "", isClickable = false, isEnabled = true, parentId = null),
            UiNodeSnapshot(1, "Cache leeren", "", "", isClickable = true, isEnabled = false, parentId = null, subtreeTexts = listOf("Cache leeren"))
        )
        assertFalse(CacheClearAccessibilityMatcher.isComputingStorage(settledEmptyNodes))
        assertEquals(ClearCacheMatch.DisabledAlreadyEmpty, CacheClearAccessibilityMatcher.findClearCacheButton(settledEmptyNodes))
    }
}
