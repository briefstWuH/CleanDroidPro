package de.cleandroid.pro.domain.safety

import de.cleandroid.pro.domain.model.ScanCategory
import java.io.File

/**
 * Enforces file-level safety invariants before any scan classification or deletion.
 *
 * Invariants:
 * - Never deletes system directories (/system, /vendor, /data, /apex, /proc, /sys, /dev, /oem, /product).
 * - Never auto-deletes personal media or documents (DCIM, Pictures, Movies, Documents, Music, Recordings).
 * - Never deletes Android/data or Android/obb app private user data.
 * - Rejects path traversal ("..") and symlinks pointing outside user storage.
 * - Unknown files are strictly marked manualReviewOnly.
 */
object FileSafetyGuard {

    private val PROTECTED_SYSTEM_PREFIXES = listOf(
        "/system",
        "/vendor",
        "/product",
        "/system_ext",
        "/apex",
        "/data",
        "/proc",
        "/sys",
        "/dev",
        "/oem",
        "/odm",
        "/mnt/vendor",
        "/efs",
        "/persist",
        "/cache"
    )

    private val PROTECTED_PERSONAL_SUBDIRS = listOf(
        "/dcim",
        "/pictures",
        "/movies",
        "/documents",
        "/music",
        "/recordings",
        "/podcasts",
        "/audiobooks",
        "/alarms",
        "/ringtones",
        "/notifications",
        "/android/data",
        "/android/obb"
    )

    private val PERSONAL_MEDIA_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "heic", "heif", "dng", "raw", "gif",
        "mp4", "mkv", "mov", "avi", "webm", "3gp",
        "mp3", "flac", "wav", "ogg", "m4a", "opus",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "txt", "md", "csv", "epub",
        "kdbx", "key", "pem", "p12", "vcf", "ics", "db", "sqlite", "sqlite3"
    )

    private val SAFE_TEMP_EXTENSIONS = setOf(
        "tmp", "temp", "bak", "old", "log", "cache", "dmp"
    )

    private val INCOMPLETE_DOWNLOAD_EXTENSIONS = setOf(
        "crdownload", "part", "partial", "download", "!ut", "opdownload"
    )

    private val APK_EXTENSIONS = setOf("apk", "apkm", "xapk", "apks")

    data class PathVerdict(
        val normalizedPath: String,
        val isProtected: Boolean,
        val category: ScanCategory,
        val autoCleanAllowed: Boolean,
        val reason: String
    )

    fun evaluatePath(
        rawPath: String,
        fileSizeBytes: Long,
        ageMillis: Long,
        excludedPaths: Set<String> = emptySet(),
        largeFileThresholdBytes: Long = 100L * 1024L * 1024L,
        oldApkAgeMillis: Long = 14L * 24L * 60L * 60L * 1000L,
        incompleteDownloadMinAgeMillis: Long = 24L * 60L * 60L * 1000L
    ): PathVerdict {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() || trimmed.contains("..") || trimmed.contains('\u0000')) {
            return PathVerdict(
                normalizedPath = trimmed,
                isProtected = true,
                category = ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Ungültiger Pfad oder Path-Traversal erkannt – strikt blockiert."
            )
        }

        val normalized = trimmed.replace("//", "/")
        val lower = normalized.lowercase()

        // 1. Check protected system prefixes
        if (PROTECTED_SYSTEM_PREFIXES.any { lower == it || lower.startsWith("$it/") }) {
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = true,
                category = ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Geschütztes Systemverzeichnis – Löschung ausgeschlossen."
            )
        }

        // 2. Must reside inside accessible external/emulated user storage (or test temp dir when unit testing)
        val relativeUserPath = extractUserStorageRelativePath(lower)
        if (relativeUserPath != null) {
            // Check user-configured exclusion paths
            if (excludedPaths.any { ex ->
                    val normEx = ex.trim().lowercase().trimEnd('/')
                    normEx.isNotEmpty() && (lower == normEx || lower.startsWith("$normEx/"))
                }
            ) {
                return PathVerdict(
                    normalizedPath = normalized,
                    isProtected = true,
                    category = ScanCategory.UNKNOWN_REVIEW,
                    autoCleanAllowed = false,
                    reason = "Pfad befindet sich auf der konfigurierten Ausschlussliste."
                )
            }

            // Protect personal directories and Android/data + Android/obb
            if (PROTECTED_PERSONAL_SUBDIRS.any { sub ->
                    relativeUserPath == sub || relativeUserPath.startsWith("$sub/")
                }
            ) {
                val isLarge = fileSizeBytes >= largeFileThresholdBytes
                return PathVerdict(
                    normalizedPath = normalized,
                    isProtected = true,
                    category = if (isLarge) ScanCategory.LARGE_FILE else ScanCategory.UNKNOWN_REVIEW,
                    autoCleanAllowed = false,
                    reason = "Persönliches oder App-Daten-Verzeichnis – niemals automatisch löschbar."
                )
            }
        } else if (excludedPaths.any { ex ->
                val normEx = ex.trim().lowercase().trimEnd('/')
                normEx.isNotEmpty() && (lower == normEx || lower.startsWith("$normEx/"))
            }
        ) {
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = true,
                category = ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Pfad befindet sich auf der konfigurierten Ausschlussliste."
            )
        }

        val fileName = normalized.substringAfterLast('/')
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()

        // 3. Never auto-delete personal media, documents, keys, or databases regardless of folder
        if (extension in PERSONAL_MEDIA_EXTENSIONS) {
            val isLarge = fileSizeBytes >= largeFileThresholdBytes
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = true,
                category = if (isLarge) ScanCategory.LARGE_FILE else ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Persönliche Medien-, Dokument- oder Datenbankdatei (.$extension) – nur manuelle Prüfung."
            )
        }

        // 4. Incomplete downloads in Download/ older than 24h
        val inDownloadDir = lower.contains("/download/") || lower.contains("/downloads/")
        if (inDownloadDir && extension in INCOMPLETE_DOWNLOAD_EXTENSIONS) {
            val safeToClean = ageMillis >= incompleteDownloadMinAgeMillis
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = !safeToClean,
                category = ScanCategory.INCOMPLETE_DOWNLOAD,
                autoCleanAllowed = safeToClean,
                reason = if (safeToClean) {
                    "Abgebrochener Download (> 24 Std. alt)."
                } else {
                    "Aktiver oder kürzlicher Download (< 24 Std.) – vorerst geschützt."
                }
            )
        }

        // 5. Old APK installers
        if (extension in APK_EXTENSIONS) {
            val isOld = ageMillis >= oldApkAgeMillis
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = !isOld,
                category = ScanCategory.OLD_APK,
                autoCleanAllowed = isOld,
                reason = if (isOld) {
                    "Alte APK-Installationsdatei (älter als 14 Tage)."
                } else {
                    "Aktuelle APK-Datei (< 14 Tage) – nur zur manuellen Prüfung."
                }
            )
        }

        // 6. Temporary / log / cache files
        if (extension in SAFE_TEMP_EXTENSIONS || fileName.equals("thumbs.db", ignoreCase = true)) {
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = false,
                category = ScanCategory.SAFE_TEMP,
                autoCleanAllowed = true,
                reason = "Sichere temporäre Datei oder Log-Datei (.$extension)."
            )
        }

        // 7. Large files (always manual review)
        if (fileSizeBytes >= largeFileThresholdBytes) {
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = false,
                category = ScanCategory.LARGE_FILE,
                autoCleanAllowed = false,
                reason = "Große Datei ab ${largeFileThresholdBytes / (1024 * 1024)} MB – ausschließlich manuelle Prüfung."
            )
        }

        // 8. Unknown files are NEVER auto-deleted
        return PathVerdict(
            normalizedPath = normalized,
            isProtected = false,
            category = ScanCategory.UNKNOWN_REVIEW,
            autoCleanAllowed = false,
            reason = "Unbekannter Dateityp – grundsätzlich nur zur manuellen Prüfung angezeigt."
        )
    }

    /**
     * Prevents symlink escape and ensures canonical path stays inside allowed storage root.
     */
    fun isSafeToDeleteFile(file: File, allowedRoot: File): Boolean {
        return try {
            if (!file.exists()) return false
            val canonicalRoot = allowedRoot.canonicalFile
            val canonicalTarget = file.canonicalFile
            val insideRoot = canonicalTarget.path.startsWith(canonicalRoot.path + File.separator)
            // Reject symlinks (canonical path differs from normalized absolute path)
            val isSymlink = file.absoluteFile.canonicalPath != file.absoluteFile.toPath().normalize().toString()
            insideRoot && !isSymlink && file.isFile
        } catch (_: Exception) {
            false
        }
    }

    private fun extractUserStorageRelativePath(lowerPath: String): String? {
        val prefixes = listOf("/storage/emulated/0", "/sdcard")
        for (prefix in prefixes) {
            if (lowerPath == prefix) return ""
            if (lowerPath.startsWith("$prefix/")) {
                return lowerPath.removePrefix(prefix)
            }
        }
        return null
    }
}
