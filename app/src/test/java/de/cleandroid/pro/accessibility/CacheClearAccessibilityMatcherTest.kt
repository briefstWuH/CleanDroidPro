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

    @Test
    fun `matches Material 3 Expressive sibling pill above Cache leeren and verifies displayed Cache bytes`() {
        // Case A: Non-clickable Row with dedicated Columns for Speicherinhalt löschen & Cache leeren
        val expressiveRowNodes = listOf(
            UiNodeSnapshot(
                id = 0,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Speicherinhalt löschen", "Cache leeren")
            ),
            UiNodeSnapshot(
                id = 10,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = 0,
                subtreeTexts = listOf("Speicherinhalt löschen")
            ),
            UiNodeSnapshot(id = 11, text = "", contentDescription = "", viewIdResourceName = "", isClickable = true, isEnabled = true, parentId = 10),
            UiNodeSnapshot(id = 12, text = "Speicherinhalt löschen", contentDescription = "", viewIdResourceName = "", isClickable = false, isEnabled = true, parentId = 10),
            UiNodeSnapshot(
                id = 20,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = 0,
                subtreeTexts = listOf("Cache leeren")
            ),
            UiNodeSnapshot(id = 21, text = "", contentDescription = "", viewIdResourceName = "", isClickable = true, isEnabled = true, parentId = 20),
            UiNodeSnapshot(id = 22, text = "Cache leeren", contentDescription = "", viewIdResourceName = "", isClickable = false, isEnabled = true, parentId = 20)
        )
        assertEquals(
            ClearCacheMatch.Clickable(21),
            CacheClearAccessibilityMatcher.findClearCacheButton(expressiveRowNodes)
        )

        // Case B: Disabled right sibling pill -> DisabledAlreadyEmpty
        val expressiveDisabledNodes = expressiveRowNodes.map { node ->
            if (node.id == 21) node.copy(isEnabled = false) else node
        }
        assertEquals(
            ClearCacheMatch.DisabledAlreadyEmpty,
            CacheClearAccessibilityMatcher.findClearCacheButton(expressiveDisabledNodes)
        )

        // Case C: Flat ConstraintLayout with spatial bounds above labels (Strategy 3)
        val flatLayoutNodes = listOf(
            UiNodeSnapshot(
                id = 0,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Speicherinhalt löschen", "Cache leeren")
            ),
            UiNodeSnapshot(
                id = 11,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 200,
                boundsTop = 500,
                boundsRight = 450,
                boundsBottom = 620
            ),
            UiNodeSnapshot(
                id = 12,
                text = "Speicherinhalt löschen",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 150,
                boundsTop = 640,
                boundsRight = 500,
                boundsBottom = 700
            ),
            UiNodeSnapshot(
                id = 21,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 850,
                boundsTop = 500,
                boundsRight = 1100,
                boundsBottom = 620
            ),
            UiNodeSnapshot(
                id = 22,
                text = "Cache leeren",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 820,
                boundsTop = 640,
                boundsRight = 1130,
                boundsBottom = 700
            )
        )
        assertEquals(
            ClearCacheMatch.Clickable(21),
            CacheClearAccessibilityMatcher.findClearCacheButton(flatLayoutNodes)
        )
        val flatDisabledPillNodes = flatLayoutNodes.map { node ->
            if (node.id == 21) node.copy(isClickable = false, isEnabled = false) else node
        }
        assertEquals(
            ClearCacheMatch.DisabledAlreadyEmpty,
            CacheClearAccessibilityMatcher.findClearCacheButton(flatDisabledPillNodes)
        )

        // Case D: readDisplayedCacheZero & parseDisplayedZeroBytes matching screenshot values
        assertEquals(false, CacheClearAccessibilityMatcher.parseDisplayedZeroBytes("233 MB"))
        assertEquals(false, CacheClearAccessibilityMatcher.parseDisplayedZeroBytes("0,15 MB"))
        assertEquals(true, CacheClearAccessibilityMatcher.parseDisplayedZeroBytes("0 B"))
        assertEquals(true, CacheClearAccessibilityMatcher.parseDisplayedZeroBytes("0 KB"))
        assertEquals(true, CacheClearAccessibilityMatcher.parseDisplayedZeroBytes("0,00 B"))
        assertNull(CacheClearAccessibilityMatcher.parseDisplayedZeroBytes("Wird berechnet…"))

        val mergedCache233 = listOf(
            UiNodeSnapshot(1, "App-Größe\n491 MB", "", "", false, true, null),
            UiNodeSnapshot(2, "Nutzerdaten\n527 MB", "", "", false, true, null),
            UiNodeSnapshot(3, "Cache\n233 MB", "", "", false, true, null),
            UiNodeSnapshot(4, "Insgesamt\n1,25 GB", "", "", false, true, null)
        )
        assertEquals(false, CacheClearAccessibilityMatcher.readDisplayedCacheZero(mergedCache233))

        val siblingCacheZero = listOf(
            UiNodeSnapshot(10, "", "", "", false, true, null, subtreeTexts = listOf("App-Größe", "491 MB")),
            UiNodeSnapshot(11, "App-Größe", "", "", false, true, 10),
            UiNodeSnapshot(12, "491 MB", "", "", false, true, 10),
            UiNodeSnapshot(20, "", "", "", false, true, null, subtreeTexts = listOf("Cache", "0 B")),
            UiNodeSnapshot(21, "Cache", "", "", false, true, 20),
            UiNodeSnapshot(22, "0 B", "", "", false, true, 20)
        )
        assertEquals(true, CacheClearAccessibilityMatcher.readDisplayedCacheZero(siblingCacheZero))

        val mergedCacheComputing = listOf(
            UiNodeSnapshot(1, "Cache\nWird berechnet…", "", "", false, true, null)
        )
        assertNull(CacheClearAccessibilityMatcher.readDisplayedCacheZero(mergedCacheComputing))
    }

    @Test
    fun `vertical-band guard ignores lower Nutzerdaten rows and hop-0 matches clickable child pill`() {
        // Vertical band test matching Android 18 Beta 1 Speicher screen with full-width rows below buttons
        val fullSpeicherScreen = listOf(
            UiNodeSnapshot(0, "", "", "", false, true, null),
            UiNodeSnapshot(
                id = 11,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 180,
                boundsTop = 480,
                boundsRight = 430,
                boundsBottom = 600
            ),
            UiNodeSnapshot(
                id = 12,
                text = "Speicherinhalt löschen",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 100,
                boundsTop = 620,
                boundsRight = 520,
                boundsBottom = 680
            ),
            UiNodeSnapshot(
                id = 21,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 820,
                boundsTop = 480,
                boundsRight = 1070,
                boundsBottom = 600
            ),
            UiNodeSnapshot(
                id = 22,
                text = "Cache leeren",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 790,
                boundsTop = 620,
                boundsRight = 1100,
                boundsBottom = 680
            ),
            // Full-width row far below (y=1200..1380) spanning right under x=945 — must NOT block Strategy 3!
            UiNodeSnapshot(
                id = 30,
                text = "Nutzerdaten\n527 MB",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 60,
                boundsTop = 1200,
                boundsRight = 1280,
                boundsBottom = 1380
            ),
            UiNodeSnapshot(
                id = 31,
                text = "Zugriff löschen",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = 0,
                boundsLeft = 80,
                boundsTop = 1900,
                boundsRight = 500,
                boundsBottom = 2020
            )
        )
        assertEquals(
            ClearCacheMatch.Clickable(21),
            CacheClearAccessibilityMatcher.findClearCacheButton(fullSpeicherScreen)
        )

        // hop=0 test: non-clickable label container holding clickable pill child directly underneath it
        val hop0ChildPillNodes = listOf(
            UiNodeSnapshot(
                id = 50,
                text = "Cache leeren",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = false,
                isEnabled = true,
                parentId = null,
                subtreeTexts = listOf("Cache leeren")
            ),
            UiNodeSnapshot(
                id = 51,
                text = "",
                contentDescription = "",
                viewIdResourceName = "",
                isClickable = true,
                isEnabled = true,
                parentId = 50
            )
        )
        assertEquals(
            ClearCacheMatch.Clickable(51),
            CacheClearAccessibilityMatcher.findClearCacheButton(hop0ChildPillNodes)
        )
    }

    @Test
    fun `isStorageMetricsScreen identifies Android 17 Speicher screen even without buttons and isSafeClearCacheText guards labels`() {
        val storageScreenWithoutButtons = listOf(
            UiNodeSnapshot(1, "Belegter Speicherplatz", "", "", false, true, null),
            UiNodeSnapshot(2, "App-Größe", "", "", false, true, null),
            UiNodeSnapshot(3, "Nutzerdaten", "", "", false, true, null),
            UiNodeSnapshot(4, "Cache", "", "", false, true, null)
        )
        assertTrue(CacheClearAccessibilityMatcher.isStorageMetricsScreen(storageScreenWithoutButtons))

        val appInfoNodes = listOf(
            UiNodeSnapshot(1, "Speicher & Cache", "", "", true, true, null),
            UiNodeSnapshot(2, "Mobile Datennutzung", "", "", true, true, null)
        )
        assertFalse(CacheClearAccessibilityMatcher.isStorageMetricsScreen(appInfoNodes))

        assertTrue(CacheClearAccessibilityMatcher.isSafeClearCacheText("Cache leeren"))
        assertTrue(CacheClearAccessibilityMatcher.isSafeClearCacheText("Clear cache"))
        assertFalse(CacheClearAccessibilityMatcher.isSafeClearCacheText("Speicherinhalt löschen"))
        assertFalse(CacheClearAccessibilityMatcher.isSafeClearCacheText("Speicherplatz verwalten"))
        assertFalse(CacheClearAccessibilityMatcher.isSafeClearCacheText("Daten löschen"))
        assertFalse(CacheClearAccessibilityMatcher.isSafeClearCacheText("Clear storage"))
    }
}
