package de.cleandroid.pro.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiAutomatorXmlParserTest {

    @Test
    fun `parses Compose-merged Android 17 App-Info XML and selects Speicher and Cache row`() {
        val xml = """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <hierarchy rotation="0">
              <node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[0,0][1008,2244]">
                <node index="0" text="App-Info" resource-id="" class="android.widget.TextView" package="com.android.settings" clickable="false" enabled="true" bounds="[180,145][420,206]" />
                <node index="1" text="" resource-id="com.android.settings:id/recycler_view" class="androidx.recyclerview.widget.RecyclerView" package="com.android.settings" clickable="false" enabled="true" bounds="[0,239][1008,2136]">
                  <node index="0" text="Benachrichtigungen&#10;Etwa 1 Benachrichtigung pro Woche" resource-id="" class="android.view.ViewGroup" package="com.android.settings" clickable="true" enabled="true" bounds="[36,860][972,1020]" />
                  <node index="1" text="Speicher &amp; Cache&#10;1,24 GB interner Speicher belegt" resource-id="" class="android.view.ViewGroup" package="com.android.settings" clickable="true" enabled="true" bounds="[36,1200][972,1380]" />
                </node>
              </node>
            </hierarchy>
        """.trimIndent()

        val tree = UiAutomatorXmlParser.parse(xml)
        assertNotNull(tree)
        assertEquals("com.android.settings", tree!!.activePackage)

        val decision = UiAutomatorXmlParser.selectSafeStorageRowTapTarget(tree)
        assertTrue(decision is UiAutomatorTapDecision.Tap)
        val tap = decision as UiAutomatorTapDecision.Tap
        assertEquals(504, tap.x)
        assertEquals(1290, tap.y)
        assertEquals("36,1200,972,1380", tap.bounds)
    }

    @Test
    fun `selects ONLY Cache leeren pill center on Material 3 Expressive Speicher XML`() {
        val xml = """
            <hierarchy rotation="0">
              <node text="" class="android.widget.FrameLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[0,0][1008,2244]">
                <node text="Speicher" class="android.widget.TextView" package="com.android.settings" clickable="false" enabled="true" bounds="[180,145][400,206]" />
                <node text="" resource-id="com.android.settings:id/recycler_view" class="androidx.recyclerview.widget.RecyclerView" package="com.android.settings" clickable="false" enabled="true" bounds="[0,239][1008,2136]">
                  <node text="" class="android.widget.LinearLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[36,635][972,850]">
                    <node text="" class="android.widget.LinearLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[60,645][480,840]">
                      <node text="" resource-id="com.android.settings:id/button1" class="android.widget.Button" package="com.android.settings" clickable="true" enabled="true" bounds="[195,650][355,770]" />
                      <node text="Speicherinhalt löschen" class="android.widget.TextView" package="com.android.settings" clickable="false" enabled="true" bounds="[90,785][460,835]" />
                    </node>
                    <node text="" class="android.widget.LinearLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[520,645][948,840]">
                      <node text="" resource-id="com.android.settings:id/button2" class="android.widget.Button" package="com.android.settings" clickable="true" enabled="true" bounds="[645,650][805,770]" />
                      <node text="Cache leeren" class="android.widget.TextView" package="com.android.settings" clickable="false" enabled="true" bounds="[600,785][850,835]" />
                    </node>
                  </node>
                  <node text="App-Größe&#10;491 MB" class="android.view.ViewGroup" package="com.android.settings" clickable="false" enabled="true" bounds="[36,980][972,1140]" />
                  <node text="Cache&#10;233 MB" class="android.view.ViewGroup" package="com.android.settings" clickable="false" enabled="true" bounds="[36,1318][972,1481]" />
                </node>
              </node>
            </hierarchy>
        """.trimIndent()

        val tree = UiAutomatorXmlParser.parse(xml)!!
        val decision = UiAutomatorXmlParser.selectSafeClearCacheTapTarget(tree)
        assertTrue(decision is UiAutomatorTapDecision.Tap)
        val tap = decision as UiAutomatorTapDecision.Tap
        assertEquals(725, tap.x)
        assertEquals(710, tap.y)
        assertEquals("645,650,805,770", tap.bounds)
    }

    @Test
    fun `rejects target when coordinates overlap Speicherinhalt loeschen rect`() {
        val fakeTarget = UiNodeSnapshot(
            id = 2,
            text = "Cache leeren",
            contentDescription = "",
            viewIdResourceName = "",
            isClickable = true,
            isEnabled = true,
            parentId = 0,
            boundsLeft = 100,
            boundsTop = 650,
            boundsRight = 460,
            boundsBottom = 830
        )
        val destructive = UiNodeSnapshot(
            id = 1,
            text = "Speicherinhalt löschen",
            contentDescription = "",
            viewIdResourceName = "",
            isClickable = false,
            isEnabled = true,
            parentId = 0,
            boundsLeft = 150,
            boundsTop = 680,
            boundsRight = 420,
            boundsBottom = 800
        )
        val tree = UiAutomatorTree(
            activePackage = UiAutomatorXmlParser.SETTINGS_PACKAGE,
            nodes = listOf(
                UiNodeSnapshot(0, "", "", "", false, true, null, boundsLeft = 0, boundsTop = 0, boundsRight = 1008, boundsBottom = 2244),
                destructive,
                fakeTarget
            ),
            rootBounds = RectBounds(0, 0, 1008, 2244),
            nodePackages = mapOf(
                0 to UiAutomatorXmlParser.SETTINGS_PACKAGE,
                1 to UiAutomatorXmlParser.SETTINGS_PACKAGE,
                2 to UiAutomatorXmlParser.SETTINGS_PACKAGE
            )
        )

        val decision = UiAutomatorXmlParser.selectSafeClearCacheTapTarget(tree)
        assertTrue(decision is UiAutomatorTapDecision.SafetyRejected)
    }

    @Test
    fun `returns AlreadyEmpty when Cache leeren button is disabled`() {
        val xml = """
            <hierarchy rotation="0">
              <node text="" class="android.widget.FrameLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[0,0][1008,2244]">
                <node text="Speicherinhalt löschen" class="android.widget.Button" package="com.android.settings" clickable="true" enabled="true" bounds="[80,650][460,770]" />
                <node text="Cache leeren" class="android.widget.Button" package="com.android.settings" clickable="true" enabled="false" bounds="[540,650][920,770]" />
                <node text="Cache&#10;0 B" class="android.view.ViewGroup" package="com.android.settings" clickable="false" enabled="true" bounds="[36,1318][972,1481]" />
              </node>
            </hierarchy>
        """.trimIndent()

        val tree = UiAutomatorXmlParser.parse(xml)!!
        assertEquals(UiAutomatorTapDecision.AlreadyEmpty, UiAutomatorXmlParser.selectSafeClearCacheTapTarget(tree))
    }

    @Test
    fun `returns WrongPackage when active package is not com_android_settings`() {
        val xml = """
            <hierarchy rotation="0">
              <node text="Home" class="android.widget.FrameLayout" package="com.google.android.apps.nexuslauncher" clickable="false" enabled="true" bounds="[0,0][1008,2244]">
                <node text="Cache leeren" class="android.widget.Button" package="com.google.android.apps.nexuslauncher" clickable="true" enabled="true" bounds="[540,650][920,770]" />
              </node>
            </hierarchy>
        """.trimIndent()

        val tree = UiAutomatorXmlParser.parse(xml)!!
        assertEquals(
            UiAutomatorTapDecision.WrongPackage("com.google.android.apps.nexuslauncher"),
            UiAutomatorXmlParser.selectSafeStorageRowTapTarget(tree)
        )
        assertEquals(
            UiAutomatorTapDecision.WrongPackage("com.google.android.apps.nexuslauncher"),
            UiAutomatorXmlParser.selectSafeClearCacheTapTarget(tree)
        )
    }

    @Test
    fun `rejects DOCTYPE and ENTITY XXE payloads up front`() {
        val xxDoctype = """<?xml version="1.0"?><!DOCTYPE foo [ <!ENTITY xxe "bar"> ]><hierarchy><node text="&xxe;" package="com.android.settings" /></hierarchy>"""
        assertNull(UiAutomatorXmlParser.parse(xxDoctype))

        val xxEntityOnly = """<!entity secret "abc"><hierarchy><node package="com.android.settings" /></hierarchy>"""
        assertNull(UiAutomatorXmlParser.parse(xxEntityOnly))
    }

    @Test
    fun `inspectCacheState reports zero bytes and computing indicator accurately`() {
        val zeroXml = """
            <hierarchy rotation="0">
              <node text="" class="android.widget.FrameLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[0,0][1008,2244]">
                <node text="Cache leeren" class="android.widget.Button" package="com.android.settings" clickable="true" enabled="false" bounds="[540,650][920,770]" />
                <node text="Cache&#10;0 B" class="android.view.ViewGroup" package="com.android.settings" clickable="false" enabled="true" bounds="[36,1318][972,1481]" />
              </node>
            </hierarchy>
        """.trimIndent()
        val zeroState = UiAutomatorXmlParser.inspectCacheState(UiAutomatorXmlParser.parse(zeroXml)!!)
        assertEquals("com.android.settings", zeroState.activePackage)
        assertFalse(zeroState.isComputing)
        assertEquals(true, zeroState.displayedCacheZero)
        assertEquals("DISABLED", zeroState.clearButtonState)

        val computingXml = """
            <hierarchy rotation="0">
              <node text="" class="android.widget.FrameLayout" package="com.android.settings" clickable="false" enabled="true" bounds="[0,0][1008,2244]">
                <node text="Wird berechnet…" class="android.widget.TextView" package="com.android.settings" clickable="false" enabled="true" bounds="[36,1318][972,1481]" />
              </node>
            </hierarchy>
        """.trimIndent()
        val computingState = UiAutomatorXmlParser.inspectCacheState(UiAutomatorXmlParser.parse(computingXml)!!)
        assertTrue(computingState.isComputing)
        assertNull(computingState.displayedCacheZero)
        assertEquals("NOT_FOUND", computingState.clearButtonState)
    }
}
