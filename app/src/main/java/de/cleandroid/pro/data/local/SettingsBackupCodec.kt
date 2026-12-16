package de.cleandroid.pro.data.local

import de.cleandroid.pro.domain.model.ScheduleFrequency

data class SettingsBackupPayload(
    val settings: CleanDroidSettings,
    val exclusions: List<ExclusionRuleEntity>
)

/**
 * Offline JSON serializer/deserializer for CleanDroid Pro settings and exclusion rules.
 * Implemented in pure Kotlin so production code and local JVM unit tests share identical behavior
 * without Android `org.json` stubs or third-party dependencies.
 */
object SettingsBackupCodec {

    const val SCHEMA_ID = "cleandroid.pro.backup"
    const val SCHEMA_VERSION = 1

    private val VALID_RULE_TYPES = setOf("PACKAGE", "PATH")

    fun encode(settings: CleanDroidSettings, exclusions: List<ExclusionRuleEntity>): String {
        val safe = settings.clamped()
        val filteredExclusions = exclusions.mapNotNull { rule ->
            val cleanType = rule.ruleType.trim().uppercase()
            val cleanTarget = rule.targetValue.trim()
            if (cleanType in VALID_RULE_TYPES && cleanTarget.isNotEmpty() && !cleanTarget.contains('\u0000')) {
                ExclusionRuleEntity(
                    targetValue = cleanTarget,
                    ruleType = cleanType,
                    displayLabel = rule.displayLabel.trim().ifEmpty { cleanTarget },
                    addedAtMillis = rule.addedAtMillis.coerceAtLeast(0L)
                )
            } else {
                null
            }
        }

        return buildString {
            append("{\n")
            append("  \"schema\": ").append(quote(SCHEMA_ID)).append(",\n")
            append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n")
            append("  \"settings\": {\n")
            append("    \"scheduleFrequency\": ").append(quote(safe.scheduleFrequency.name)).append(",\n")
            append("    \"notificationsEnabled\": ").append(safe.notificationsEnabled).append(",\n")
            append("    \"excludeWorkProfileByDefault\": ").append(safe.excludeWorkProfileByDefault).append(",\n")
            append("    \"largeFileThresholdMb\": ").append(safe.largeFileThresholdMb).append(",\n")
            append("    \"oldApkDaysThreshold\": ").append(safe.oldApkDaysThreshold).append(",\n")
            append("    \"onboardingCompleted\": ").append(safe.onboardingCompleted).append(",\n")
            append("    \"scheduleRequireCharging\": ").append(safe.scheduleRequireCharging).append(",\n")
            append("    \"scheduleCleanAppCaches\": ").append(safe.scheduleCleanAppCaches).append(",\n")
            append("    \"scheduleCleanTempFiles\": ").append(safe.scheduleCleanTempFiles).append(",\n")
            append("    \"scheduleCleanOldApks\": ").append(safe.scheduleCleanOldApks).append(",\n")
            append("    \"scheduleCleanIncompleteDownloads\": ").append(safe.scheduleCleanIncompleteDownloads).append(",\n")
            append("    \"tempFileMinAgeHours\": ").append(safe.tempFileMinAgeHours).append(",\n")
            append("    \"trashModeEnabled\": ").append(safe.trashModeEnabled).append(",\n")
            append("    \"quarantineRetentionDays\": ").append(safe.quarantineRetentionDays).append("\n")
            append("  },\n")
            append("  \"exclusions\": [")
            if (filteredExclusions.isNotEmpty()) {
                append("\n")
                filteredExclusions.forEachIndexed { index, rule ->
                    append("    {\n")
                    append("      \"targetValue\": ").append(quote(rule.targetValue)).append(",\n")
                    append("      \"ruleType\": ").append(quote(rule.ruleType)).append(",\n")
                    append("      \"displayLabel\": ").append(quote(rule.displayLabel)).append(",\n")
                    append("      \"addedAtMillis\": ").append(rule.addedAtMillis).append("\n")
                    append("    }")
                    if (index < filteredExclusions.lastIndex) append(",")
                    append("\n")
                }
                append("  ")
            }
            append("]\n")
            append("}")
        }
    }

    fun decode(rawJson: String): Result<SettingsBackupPayload> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "Leere Backup-Datei." }

        val root = JsonParser(trimmed).parseRootObject()
        val schema = root.optString("schema", "")
        require(schema == SCHEMA_ID) { "Ungültiges Backup-Schema: '$schema'." }

        val schemaVersion = root.optExactInt("schemaVersion")
        require(schemaVersion == SCHEMA_VERSION) {
            "Nicht unterstützte Backup-Schema-Version: $schemaVersion."
        }

        val settingsMap = root.optObject("settings")
            ?: throw IllegalArgumentException("Feld 'settings' fehlt oder ist kein JSON-Objekt.")

        val defaults = CleanDroidSettings()
        val parsedSettings = CleanDroidSettings(
            scheduleFrequency = settingsMap.optString("scheduleFrequency", defaults.scheduleFrequency.name)
                .trim()
                .let { raw -> runCatching { ScheduleFrequency.valueOf(raw) }.getOrNull() }
                ?: defaults.scheduleFrequency,
            notificationsEnabled = settingsMap.optBoolean("notificationsEnabled", defaults.notificationsEnabled),
            excludeWorkProfileByDefault = settingsMap.optBoolean(
                "excludeWorkProfileByDefault",
                defaults.excludeWorkProfileByDefault
            ),
            largeFileThresholdMb = settingsMap.optLong("largeFileThresholdMb", defaults.largeFileThresholdMb),
            oldApkDaysThreshold = settingsMap.optLong("oldApkDaysThreshold", defaults.oldApkDaysThreshold),
            onboardingCompleted = settingsMap.optBoolean("onboardingCompleted", defaults.onboardingCompleted),
            scheduleRequireCharging = settingsMap.optBoolean(
                "scheduleRequireCharging",
                defaults.scheduleRequireCharging
            ),
            scheduleCleanAppCaches = settingsMap.optBoolean(
                "scheduleCleanAppCaches",
                defaults.scheduleCleanAppCaches
            ),
            scheduleCleanTempFiles = settingsMap.optBoolean(
                "scheduleCleanTempFiles",
                defaults.scheduleCleanTempFiles
            ),
            scheduleCleanOldApks = settingsMap.optBoolean(
                "scheduleCleanOldApks",
                defaults.scheduleCleanOldApks
            ),
            scheduleCleanIncompleteDownloads = settingsMap.optBoolean(
                "scheduleCleanIncompleteDownloads",
                defaults.scheduleCleanIncompleteDownloads
            ),
            tempFileMinAgeHours = settingsMap.optLong("tempFileMinAgeHours", defaults.tempFileMinAgeHours),
            trashModeEnabled = settingsMap.optBoolean("trashModeEnabled", defaults.trashModeEnabled),
            quarantineRetentionDays = settingsMap.optLong(
                "quarantineRetentionDays",
                defaults.quarantineRetentionDays
            )
        ).clamped()

        val parsedExclusions = mutableListOf<ExclusionRuleEntity>()
        if (root.containsKey("exclusions") && root["exclusions"] != null) {
            val array = root.optArray("exclusions")
                ?: throw IllegalArgumentException("Feld 'exclusions' muss ein JSON-Array sein.")
            val seenTargets = mutableSetOf<String>()
            for (element in array) {
                val obj = element as? Map<*, *> ?: continue
                val ruleType = obj.optString("ruleType", "").trim().uppercase()
                val targetValue = obj.optString("targetValue", "").trim()
                if (ruleType !in VALID_RULE_TYPES || targetValue.isEmpty() || targetValue.contains('\u0000')) {
                    continue
                }
                if (!seenTargets.add(targetValue)) continue
                val displayLabel = obj.optString("displayLabel", "").trim().ifEmpty { targetValue }
                val addedAtMillis = obj.optLong("addedAtMillis", 0L).coerceAtLeast(0L)
                parsedExclusions.add(
                    ExclusionRuleEntity(
                        targetValue = targetValue,
                        ruleType = ruleType,
                        displayLabel = displayLabel,
                        addedAtMillis = addedAtMillis
                    )
                )
            }
        }

        SettingsBackupPayload(
            settings = parsedSettings,
            exclusions = parsedExclusions
        )
    }

    private fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }

    private fun Map<*, *>.optString(key: String, default: String): String {
        return (this[key] as? String) ?: default
    }

    private fun Map<*, *>.optBoolean(key: String, default: Boolean): Boolean {
        return (this[key] as? Boolean) ?: default
    }

    private fun Map<*, *>.optLong(key: String, default: Long): Long {
        return when (val v = this[key]) {
            is Long -> v
            is Int -> v.toLong()
            is Double -> v.toLong()
            is Number -> v.toLong()
            else -> default
        }
    }

    private fun Map<*, *>.optExactInt(key: String): Int? {
        return when (val v = this[key]) {
            is Int -> v
            is Long -> if (v in Int.MIN_VALUE..Int.MAX_VALUE) v.toInt() else null
            else -> null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<*, *>.optObject(key: String): Map<String, Any?>? {
        return this[key] as? Map<String, Any?>
    }

    private fun Map<*, *>.optArray(key: String): List<Any?>? {
        return this[key] as? List<Any?>
    }

    private class JsonParser(private val input: String) {
        private var pos = 0

        fun parseRootObject(): Map<String, Any?> {
            skipWhitespace()
            val value = parseObject()
            skipWhitespace()
            if (pos != input.length) {
                throw IllegalArgumentException("Unerwartete Zeichen nach JSON-Objekt an Position $pos.")
            }
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) {
                throw IllegalArgumentException("Unerwartetes Ende der JSON-Eingabe.")
            }
            return when (val ch = input[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unerwartetes Zeichen '$ch' an Position $pos.")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val map = linkedMapOf<String, Any?>()
            if (peek('}')) {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (pos >= input.length || input[pos] != '"') {
                    throw IllegalArgumentException("Erwarteter JSON-Schlüssel an Position $pos.")
                }
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek('}') -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Erwartetes ',' oder '}' an Position $pos.")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val list = mutableListOf<Any?>()
            if (peek(']')) {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek(']') -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Erwartetes ',' oder ']' an Position $pos.")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= input.length) {
                            throw IllegalArgumentException("Unvollständige Escape-Sequenz am Ende.")
                        }
                        when (val esc = input[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > input.length) {
                                    throw IllegalArgumentException("Unvollständiger Unicode-Escape an Position $pos.")
                                }
                                val hex = input.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Ungültiger Unicode-Escape '\\u$hex'.")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Ungültiger Escape '\\$esc' an Position $pos.")
                        }
                    }
                    ch.code < 0x20 -> {
                        throw IllegalArgumentException("Unzulässiges Steuerzeichen in JSON-String an Position $pos.")
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Nicht geschlossener JSON-String.")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek('-')) pos++
            if (pos >= input.length) throw IllegalArgumentException("Ungültige Zahl an Position $start.")

            if (input[pos] == '0') {
                pos++
            } else if (input[pos] in '1'..'9') {
                while (pos < input.length && input[pos] in '0'..'9') pos++
            } else {
                throw IllegalArgumentException("Ungültige Zahl an Position $start.")
            }

            var isFloating = false
            if (pos < input.length && input[pos] == '.') {
                isFloating = true
                pos++
                if (pos >= input.length || input[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Ungültige Nachkommastellen an Position $start.")
                }
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }

            if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
                isFloating = true
                pos++
                if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
                if (pos >= input.length || input[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Ungültiger Exponent an Position $start.")
                }
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }

            val token = input.substring(start, pos)
            return if (!isFloating) {
                token.toLongOrNull() ?: token.toDouble()
            } else {
                token.toDouble()
            }
        }

        private fun <T> parseLiteral(literal: String, result: T): T {
            if (!input.startsWith(literal, pos)) {
                throw IllegalArgumentException("Ungültiges JSON-Token an Position $pos.")
            }
            pos += literal.length
            return result
        }

        private fun skipWhitespace() {
            while (pos < input.length) {
                val ch = input[pos]
                if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
                    pos++
                } else {
                    break
                }
            }
        }

        private fun peek(expected: Char): Boolean = pos < input.length && input[pos] == expected

        private fun expect(expected: Char) {
            if (pos >= input.length || input[pos] != expected) {
                throw IllegalArgumentException("Erwartetes '$expected' an Position $pos.")
            }
            pos++
        }
    }
}
