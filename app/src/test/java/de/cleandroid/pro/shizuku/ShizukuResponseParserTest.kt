package de.cleandroid.pro.shizuku

import de.cleandroid.pro.domain.diagnostics.DiagnosticsEngine
import de.cleandroid.pro.domain.model.DiagnosticCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuResponseParserTest {

    @Test
    fun `parses zero exit code with payload as success without native fallback`() {
        val result = ShizukuBridge.parseServiceResponse("EXIT:0|Cleared cache for com.example.app")
        assertTrue(result.success)
        assertEquals(0, result.exitCode)
        assertEquals("Cleared cache for com.example.app", result.output)
        assertFalse(result.requiresNativeFallback)
    }

    @Test
    fun `parses zero exit code with blank payload as Success`() {
        val result = ShizukuBridge.parseServiceResponse("EXIT:0|")
        assertTrue(result.success)
        assertEquals(0, result.exitCode)
        assertEquals("Success", result.output)
        assertFalse(result.requiresNativeFallback)
    }

    @Test
    fun `parses nonzero exit code as failure requiring native fallback`() {
        val result = ShizukuBridge.parseServiceResponse("EXIT:2|Package manager unavailable")
        assertFalse(result.success)
        assertEquals(2, result.exitCode)
        assertEquals("Package manager unavailable", result.output)
        assertTrue(result.requiresNativeFallback)
    }

    @Test
    fun `treats Unknown option as unsupported flag requiring native fallback even on exit 0`() {
        val result = ShizukuBridge.parseServiceResponse("EXIT:0|Error: Unknown option: --cache-only")
        assertFalse(result.success)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.contains("Unknown option"))
        assertTrue(result.requiresNativeFallback)
    }

    @Test
    fun `treats SecurityException and IllegalArgumentException as failure requiring native fallback`() {
        val security = ShizukuBridge.parseServiceResponse("EXIT:1|java.lang.SecurityException: Permission denial")
        assertFalse(security.success)
        assertEquals(1, security.exitCode)
        assertTrue(security.requiresNativeFallback)

        val illegalArg = ShizukuBridge.parseServiceResponse("EXIT:0|IllegalArgumentException: bad argument")
        assertFalse(illegalArg.success)
        assertEquals(0, illegalArg.exitCode)
        assertTrue(illegalArg.requiresNativeFallback)
    }

    @Test
    fun `parses TIMEOUT response with exit 124 and requires native fallback`() {
        val result = ShizukuBridge.parseServiceResponse("EXIT:124|TIMEOUT:Prozess nach 15s abgebrochen")
        assertFalse(result.success)
        assertEquals(124, result.exitCode)
        assertEquals("TIMEOUT:Prozess nach 15s abgebrochen", result.output)
        assertTrue(result.requiresNativeFallback)
    }

    @Test
    fun `parses DENIED response with exit 126 without requesting native fallback`() {
        val result = ShizukuBridge.parseServiceResponse(
            "EXIT:126|DENIED:Geschütztes Systempaket 'com.android.systemui' darf nicht bereinigt werden."
        )
        assertFalse(result.success)
        assertEquals(126, result.exitCode)
        assertTrue(result.output.startsWith("DENIED:"))
        assertFalse(result.requiresNativeFallback)
    }

    @Test
    fun `handles empty or malformed responses gracefully`() {
        val emptyResult = ShizukuBridge.parseServiceResponse("   ")
        assertFalse(emptyResult.success)
        assertEquals(1, emptyResult.exitCode)
        assertTrue(emptyResult.requiresNativeFallback)

        val malformed = ShizukuBridge.parseServiceResponse("EXIT:notanumber|broken")
        assertFalse(malformed.success)
        assertEquals(1, malformed.exitCode)
        assertTrue(malformed.requiresNativeFallback)
    }

    @Test
    fun `parses diagnostic probe flags accurately`() {
        val probe = ShizukuBridge.parseServiceResponse(
            "EXIT:0|SDK=37;RELEASE=17;UID=2000;CACHE_ONLY_FLAG=false;TRIM_CACHES=true;CACHE_ONLY_NOTE=UID_2000_BLOCKED_ON_API35;EXT_CACHE_ACCESS=true;UI_AUTOMATOR=true"
        )
        assertTrue(probe.success)
        val flags = DiagnosticsEngine.parseProbeFlags(probe.output)
        assertEquals("37", flags["SDK"])
        assertEquals("17", flags["RELEASE"])
        assertEquals("2000", flags["UID"])
        assertEquals("false", flags["CACHE_ONLY_FLAG"])
        assertEquals("true", flags["TRIM_CACHES"])
        assertEquals("UID_2000_BLOCKED_ON_API35", flags["CACHE_ONLY_NOTE"])
        assertEquals("true", flags["EXT_CACHE_ACCESS"])
        assertEquals("true", flags["UI_AUTOMATOR"])
    }

    @Test
    fun `formats diagnostics report as deterministic offline plaintext`() {
        val checks = listOf(
            DiagnosticCheck(
                id = "device_api",
                title = "Android 14+ / Pixel-Kompatibilität",
                passed = true,
                detail = "Google Pixel 8 Pro · Android 15 (API 35)"
            ),
            DiagnosticCheck(
                id = "shizuku_trim_caches",
                title = "System-Cache-Trimmung ('pm trim-caches')",
                passed = false,
                detail = "Probe fehlgeschlagen",
                recommendation = "Nativen Speichermanager verwenden."
            )
        )

        val report = DiagnosticsEngine.formatReportText(checks)
        assertTrue(report.contains("CleanDroid Pro – Diagnosebericht (Offline)"))
        assertTrue(report.contains("Bestanden: 1 / 2"))
        assertTrue(report.contains("1. [OK] Android 14+ / Pixel-Kompatibilität (device_api)"))
        assertTrue(report.contains("   Detail: Google Pixel 8 Pro · Android 15 (API 35)"))
        assertTrue(report.contains("2. [FEHLER] System-Cache-Trimmung ('pm trim-caches') (shizuku_trim_caches)"))
        assertTrue(report.contains("   Empfehlung: Nativen Speichermanager verwenden."))

        val emptyReport = DiagnosticsEngine.formatReportText(emptyList())
        assertTrue(emptyReport.contains("Bestanden: 0 / 0"))
        assertTrue(emptyReport.contains("Keine Diagnoseprüfungen vorhanden."))

        val withTrace = DiagnosticsEngine.formatReportText(
            checks = checks,
            automationTrace = listOf(
                "AUTO-START: plan=test1, pkgs=com.google.android.googlequicksearchbox",
                "AUTO-STEP: Cache leeren angetippt"
            )
        )
        assertTrue(withTrace.contains("--- Auto-Cache-Assistent Protokoll (2) ---"))
        assertTrue(withTrace.contains("AUTO-STEP: Cache leeren angetippt"))
    }
}
