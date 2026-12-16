package de.cleandroid.pro.data.local

import de.cleandroid.pro.domain.model.ScheduleFrequency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupCodecTest {

    @Test
    fun `encode and decode preserve all settings and valid exclusions`() {
        val settings = CleanDroidSettings(
            scheduleFrequency = ScheduleFrequency.WEEKLY,
            notificationsEnabled = false,
            excludeWorkProfileByDefault = false,
            largeFileThresholdMb = 250L,
            oldApkDaysThreshold = 30L,
            onboardingCompleted = true,
            scheduleRequireCharging = true,
            scheduleCleanAppCaches = false,
            scheduleCleanTempFiles = true,
            scheduleCleanOldApks = false,
            scheduleCleanIncompleteDownloads = true,
            tempFileMinAgeHours = 72L,
            trashModeEnabled = false,
            quarantineRetentionDays = 14L
        )
        val exclusions = listOf(
            ExclusionRuleEntity(
                targetValue = "com.whatsapp",
                ruleType = "PACKAGE",
                displayLabel = "WhatsApp",
                addedAtMillis = 1_700_000_000_000L
            ),
            ExclusionRuleEntity(
                targetValue = "/storage/emulated/0/Backups",
                ruleType = "PATH",
                displayLabel = "Backups",
                addedAtMillis = 1_700_000_123_000L
            )
        )

        val json = SettingsBackupCodec.encode(settings, exclusions)
        val decoded = SettingsBackupCodec.decode(json)

        assertTrue(decoded.isSuccess)
        val payload = decoded.getOrThrow()
        assertEquals(settings, payload.settings)
        assertEquals(exclusions, payload.exclusions)
    }

    @Test
    fun `decode clamps out-of-range numeric settings and falls back on unknown schedule frequency`() {
        val rawJson = """
            {
              "schema": "cleandroid.pro.backup",
              "schemaVersion": 1,
              "settings": {
                "scheduleFrequency": "HOURLY_UNKNOWN",
                "largeFileThresholdMb": 5,
                "oldApkDaysThreshold": 9999,
                "tempFileMinAgeHours": 0,
                "quarantineRetentionDays": 90
              },
              "exclusions": []
            }
        """.trimIndent()

        val result = SettingsBackupCodec.decode(rawJson)
        assertTrue(result.isSuccess)
        val settings = result.getOrThrow().settings
        assertEquals(ScheduleFrequency.OFF, settings.scheduleFrequency)
        assertEquals(CleanDroidSettings.MIN_LARGE_FILE_MB, settings.largeFileThresholdMb)
        assertEquals(CleanDroidSettings.MAX_OLD_APK_DAYS, settings.oldApkDaysThreshold)
        assertEquals(CleanDroidSettings.MIN_TEMP_AGE_HOURS, settings.tempFileMinAgeHours)
        assertEquals(CleanDroidSettings.MAX_QUARANTINE_DAYS, settings.quarantineRetentionDays)

        val upperBoundJson = """
            {
              "schema": "cleandroid.pro.backup",
              "schemaVersion": 1,
              "settings": {
                "largeFileThresholdMb": 100000,
                "oldApkDaysThreshold": -10,
                "tempFileMinAgeHours": 500,
                "quarantineRetentionDays": -3
              }
            }
        """.trimIndent()
        val upperResult = SettingsBackupCodec.decode(upperBoundJson).getOrThrow().settings
        assertEquals(CleanDroidSettings.MAX_LARGE_FILE_MB, upperResult.largeFileThresholdMb)
        assertEquals(CleanDroidSettings.MIN_OLD_APK_DAYS, upperResult.oldApkDaysThreshold)
        assertEquals(CleanDroidSettings.MAX_TEMP_AGE_HOURS, upperResult.tempFileMinAgeHours)
        assertEquals(CleanDroidSettings.MIN_QUARANTINE_DAYS, upperResult.quarantineRetentionDays)
    }

    @Test
    fun `decode filters invalid ruleTypes empty targets and duplicate targets`() {
        val rawJson = """
            {
              "schema": "cleandroid.pro.backup",
              "schemaVersion": 1,
              "settings": {},
              "exclusions": [
                {"targetValue": "com.example.keep", "ruleType": "package", "displayLabel": "Keep App", "addedAtMillis": 100},
                {"targetValue": "", "ruleType": "PATH", "displayLabel": "Empty Target", "addedAtMillis": 200},
                {"targetValue": "   ", "ruleType": "PACKAGE", "displayLabel": "Blank Target", "addedAtMillis": 300},
                {"targetValue": "/storage/emulated/0/Secret", "ruleType": "REGEX", "displayLabel": "Bad Type", "addedAtMillis": 400},
                {"targetValue": "/storage/emulated/0/Safe", "ruleType": "PATH", "displayLabel": "", "addedAtMillis": 500},
                {"targetValue": "com.example.keep", "ruleType": "PACKAGE", "displayLabel": "Duplicate", "addedAtMillis": 600}
              ]
            }
        """.trimIndent()

        val payload = SettingsBackupCodec.decode(rawJson).getOrThrow()
        assertEquals(2, payload.exclusions.size)
        assertEquals("com.example.keep", payload.exclusions[0].targetValue)
        assertEquals("PACKAGE", payload.exclusions[0].ruleType)
        assertEquals("/storage/emulated/0/Safe", payload.exclusions[1].targetValue)
        assertEquals("/storage/emulated/0/Safe", payload.exclusions[1].displayLabel)
    }

    @Test
    fun `decode rejects malformed json and invalid schema`() {
        assertTrue(SettingsBackupCodec.decode("").isFailure)
        assertTrue(SettingsBackupCodec.decode("{broken json").isFailure)
        assertTrue(
            SettingsBackupCodec.decode("""{"schema":"other.app","schemaVersion":1,"settings":{}}""").isFailure
        )
        assertTrue(
            SettingsBackupCodec.decode("""{"schema":"cleandroid.pro.backup","schemaVersion":2,"settings":{}}""").isFailure
        )
        assertTrue(
            SettingsBackupCodec.decode("""{"schema":"cleandroid.pro.backup","schemaVersion":1}""").isFailure
        )
        assertTrue(
            SettingsBackupCodec.decode("""{"schema":"cleandroid.pro.backup","schemaVersion":1,"settings":{},"exclusions":"invalid"}""").isFailure
        )
        assertTrue(
            SettingsBackupCodec.decode("""{"schema":"cleandroid.pro.backup","schemaVersion":1,"settings":{}} trailing""").isFailure
        )
    }

    @Test
    fun `encode and decode preserve escaped strings and unicode labels`() {
        val settings = CleanDroidSettings()
        val exclusions = listOf(
            ExclusionRuleEntity(
                targetValue = "/storage/emulated/0/Ordner \"Test\"\\Pfad",
                ruleType = "PATH",
                displayLabel = "Büro\nNotizen\t\"ÄÖÜ\"",
                addedAtMillis = 42L
            )
        )

        val encoded = SettingsBackupCodec.encode(settings, exclusions)
        val decoded = SettingsBackupCodec.decode(encoded).getOrThrow()
        assertEquals(exclusions, decoded.exclusions)
    }
}
