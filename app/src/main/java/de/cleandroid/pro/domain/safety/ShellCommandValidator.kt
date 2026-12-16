package de.cleandroid.pro.domain.safety

/**
 * Strict shell command validator enforcing CleanDroid Pro's zero-destructive-command policy.
 *
 * Security invariants:
 * 1. NEVER allow `pm clear` without `--cache-only`.
 * 2. NEVER allow shell metacharacters, pipes, redirections, command chaining, or subshells.
 * 3. NEVER allow `rm`, `su`, `sh`, `dd`, `chmod`, `chown`, or arbitrary commands.
 * 4. NEVER target protected system packages or managed/work profiles.
 */
object ShellCommandValidator {

    const val MAX_TRIM_CACHES_BYTES: Long = 4L * 1024L * 1024L * 1024L * 1024L

    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    private val FORBIDDEN_METACHARS = listOf(";", "|", "&", "$", "`", ">", "<", "(", ")", "\n", "\r", "\\", "\"", "'")

    val PROTECTED_SYSTEM_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.providers.settings",
        "com.android.providers.media",
        "com.android.providers.contacts",
        "com.android.providers.downloads",
        "com.android.providers.telephony",
        "com.android.providers.calendar",
        "com.android.phone",
        "com.android.keychain",
        "com.android.launcher3",
        "com.android.webview",
        "com.android.vending",
        "com.android.bluetooth",
        "com.android.nfc",
        "com.android.shell",
        "com.android.networkstack",
        "com.android.telecom",
        "com.android.server.telecom",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.google.android.apps.nexuslauncher",
        "com.google.android.inputmethod.latin",
        "com.google.android.as",
        "com.google.android.webview",
        "com.google.android.networkstack",
        "com.google.android.dialer",
        "com.google.android.setupwizard",
        "com.google.android.captiveportallogin",
        "moe.shizuku.privileged.api",
        "de.cleandroid.pro",
        "de.cleandroid.pro.debug"
    )

    fun isProtectedPackage(packageName: String): Boolean {
        val trimmed = packageName.trim()
        return trimmed in PROTECTED_SYSTEM_PACKAGES ||
            trimmed.contains(".auto_generated_rro") ||
            trimmed.startsWith("com.android.internal.")
    }

    sealed class ValidationResult {
        data class Allowed(val argv: List<String>, val canonicalCommand: String) : ValidationResult()
        data class Denied(val reason: String) : ValidationResult()
    }

    fun validatePackageForCacheClear(
        packageName: String,
        excludedPackages: Set<String> = emptySet(),
        managedProfilePackages: Set<String> = emptySet()
    ): ValidationResult {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty() || !PACKAGE_NAME_REGEX.matches(trimmed)) {
            return ValidationResult.Denied("Ungültiger Paketname: '$packageName'")
        }
        if (FORBIDDEN_METACHARS.any { trimmed.contains(it) }) {
            return ValidationResult.Denied("Unzulässige Shell-Zeichen im Paketnamen erkannt.")
        }
        if (isProtectedPackage(trimmed)) {
            return ValidationResult.Denied("Geschütztes Systempaket '$trimmed' darf nicht bereinigt werden.")
        }
        if (trimmed in managedProfilePackages) {
            return ValidationResult.Denied("Arbeitsprofil- oder verwaltete Unternehmens-App '$trimmed' ist geschützt.")
        }
        if (trimmed in excludedPackages) {
            return ValidationResult.Denied("Paket '$trimmed' steht auf der Ausschlussliste.")
        }

        // Strict argv array — never invokes `sh -c`, always enforces `--cache-only` and `--user 0`
        val argv = listOf("pm", "clear", "--user", "0", "--cache-only", trimmed)
        return ValidationResult.Allowed(
            argv = argv,
            canonicalCommand = argv.joinToString(" ")
        )
    }

    fun validateTrimCaches(targetBytes: Long): ValidationResult {
        if (targetBytes <= 0L || targetBytes > MAX_TRIM_CACHES_BYTES) {
            return ValidationResult.Denied("Ungültige Zielgröße für pm trim-caches: $targetBytes")
        }
        val argv = listOf("pm", "trim-caches", targetBytes.toString())
        return ValidationResult.Allowed(argv, argv.joinToString(" "))
    }

    /**
     * Validates an arbitrary raw command string against the strict allowlist.
     * Used by diagnostics, audit checks, and defensive server-side verification.
     */
    fun validateRawCommand(
        rawCommand: String,
        excludedPackages: Set<String> = emptySet(),
        managedProfilePackages: Set<String> = emptySet()
    ): ValidationResult {
        val command = rawCommand.trim()
        if (command.isEmpty()) {
            return ValidationResult.Denied("Leerer Befehl ist nicht zulässig.")
        }
        if (FORBIDDEN_METACHARS.any { command.contains(it) }) {
            return ValidationResult.Denied("Shell-Steuerzeichen (;, |, &, $, `, >, <, usw.) sind strikt verboten.")
        }

        val tokens = command.split(Regex("\\s+"))
        val head = tokens.first()

        return when (head) {
            "pm" -> validatePmCommand(tokens, excludedPackages, managedProfilePackages)
            "getprop" -> {
                if (tokens.size == 2 && tokens[1] in setOf(
                        "ro.build.version.release",
                        "ro.build.version.sdk",
                        "ro.product.model"
                    )
                ) {
                    ValidationResult.Allowed(tokens, tokens.joinToString(" "))
                } else {
                    ValidationResult.Denied("Nur freigegebene schreibgeschützte getprop-Abfragen sind erlaubt.")
                }
            }
            else -> ValidationResult.Denied("Befehl '$head' steht nicht auf der Sicherheits-Allowlist.")
        }
    }

    private fun validatePmCommand(
        tokens: List<String>,
        excludedPackages: Set<String>,
        managedProfilePackages: Set<String>
    ): ValidationResult {
        if (tokens.size < 2) {
            return ValidationResult.Denied("Unvollständiger pm-Befehl.")
        }
        return when (tokens[1]) {
            "clear" -> {
                if (!tokens.contains("--cache-only")) {
                    return ValidationResult.Denied(
                        "SICHERHEITSVERSTOSS: 'pm clear' ohne '--cache-only' würde App-Benutzerdaten löschen und ist strikt verboten."
                    )
                }
                val userIdx = tokens.indexOf("--user")
                if (userIdx != -1) {
                    val userId = tokens.getOrNull(userIdx + 1)
                    if (userId != "0") {
                        return ValidationResult.Denied(
                            "Nur das private Hauptprofil (--user 0) ist erlaubt; Arbeitsprofile sind geschützt."
                        )
                    }
                }
                // Allowed forms:
                // pm clear --cache-only <pkg>
                // pm clear --user 0 --cache-only <pkg>
                val valid3 = tokens.size == 4 && tokens[2] == "--cache-only"
                val valid5 = tokens.size == 6 && tokens[2] == "--user" && tokens[3] == "0" && tokens[4] == "--cache-only"
                if (!valid3 && !valid5) {
                    return ValidationResult.Denied("Unerlaubte Argumentstruktur für 'pm clear --cache-only'.")
                }
                val pkg = tokens.last()
                validatePackageForCacheClear(pkg, excludedPackages, managedProfilePackages)
            }

            "trim-caches" -> {
                if (tokens.size != 3) {
                    return ValidationResult.Denied("Unerlaubte Argumente für 'pm trim-caches'.")
                }
                val bytes = tokens[2].toLongOrNull()
                    ?: return ValidationResult.Denied("Ungültiger Byte-Wert für 'pm trim-caches'.")
                validateTrimCaches(bytes)
            }

            else -> ValidationResult.Denied("Unterbefehl 'pm ${tokens[1]}' ist nicht auf der Allowlist.")
        }
    }
}
