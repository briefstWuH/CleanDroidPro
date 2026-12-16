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

    @Test
    fun `matches Android 16-18 Compose-merged nodes and rejects multi-line destructive buttons`() {
        // Compose SpaPreference merges title + subtitle onto a single clickable node
        val mergedAppInfoNodes = listOf(
            UiNodeSnapshot(
                id = 1,
                text = "Mobile Datennutzung\n153 MB seit 3. Sept. genutzt",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Mobile Datennutzung\n153 MB seit 3. Sept. genutzt")
            ),
            UiNodeSnapshot(
                id = 2,
                text = "Speicher & Cache\n1,24 GB interner Speicher belegt",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Speicher & Cache\n1,24 GB interner Speicher belegt")
            ),
            UiNodeSnapshot(
                id = 3,
                text = "Speicher & Cache\n120 MB App-Daten und Cache",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Speicher & Cache\n120 MB App-Daten und Cache")
            )
        )

        assertEquals(2, CacheClearAccessibilityMatcher.findStorageAndCacheRow(mergedAppInfoNodes))
        assertEquals(
            3,
            CacheClearAccessibilityMatcher.findStorageAndCacheRow(listOf(mergedAppInfoNodes[0], mergedAppInfoNodes[2]))
        )

        // Two-line Expressive pill button "Cache\nleeren"
        val twoLineClearButtons = listOf(
            UiNodeSnapshot(
                id = 10,
                text = "Speicherinhalt\nlöschen",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Speicherinhalt\nlöschen")
            ),
            UiNodeSnapshot(
                id = 11,
                text = "Speicherplatz\nverwalten",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Speicherplatz\nverwalten")
            ),
            UiNodeSnapshot(
                id = 12,
                text = "Cache\nleeren",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Cache\nleeren")
            )
        )
        assertEquals(
            ClearCacheMatch.Clickable(12),
            CacheClearAccessibilityMatcher.findClearCacheButton(twoLineClearButtons)
        )
        // Destructive two-line buttons alone must never match either Step 1 or Step 2
        assertNull(CacheClearAccessibilityMatcher.findStorageAndCacheRow(twoLineClearButtons.take(2)))
        assertEquals(
            ClearCacheMatch.NotFound,
            CacheClearAccessibilityMatcher.findClearCacheButton(twoLineClearButtons.take(2))
        )

        // Disabled Compose button often has isClickable=false and isEnabled=false with no clickable ancestor
        val disabledComposeButton = listOf(
            UiNodeSnapshot(
                id = 20,
                text = "Cache leeren",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = false,
                parentId = null
            )
        )
        assertEquals(
            ClearCacheMatch.DisabledAlreadyEmpty,
            CacheClearAccessibilityMatcher.findClearCacheButton(disabledComposeButton)
        )
    }
}
