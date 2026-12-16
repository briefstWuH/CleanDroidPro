package de.cleandroid.pro.domain.safety

import de.cleandroid.pro.domain.model.ScanCategory
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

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
        "tmp", "temp", "dmp"
    )

    private val AGED_LOG_CACHE_EXTENSIONS = setOf(
        "log", "cache"
    )

    private const val DAY_MILLIS = 24L * 60L * 60L * 1000L
    private const val HOUR_MILLIS = 60L * 60L * 1000L
    private const val AGED_LOG_CACHE_MIN_AGE_MILLIS = 7L * DAY_MILLIS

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
        incompleteDownloadMinAgeMillis: Long = 24L * 60L * 60L * 1000L,
        tempFileMinAgeMillis: Long = 24L * 60L * 60L * 1000L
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

        val normalized = trimmed.replace(Regex("/+"), "/")
        val lower = normalized.lowercase()

        // 1. Check protected system prefixes
        if (isProtectedSystemPath(lower)) {
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = true,
                category = ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Geschütztes Systemverzeichnis – Löschung ausgeschlossen."
            )
        }

        // 2. Check user-configured exclusion paths
        if (isPathExcluded(normalized, excludedPaths)) {
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = true,
                category = ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Pfad befindet sich auf der konfigurierten Ausschlussliste."
            )
        }

        // 3. Protect personal directories and Android/data + Android/obb inside user storage
        val relativeUserPath = extractUserStorageRelativePath(lower)
        if (relativeUserPath != null && isProtectedPersonalSubdir(relativeUserPath)) {
            val isLarge = fileSizeBytes >= largeFileThresholdBytes
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = true,
                category = if (isLarge) ScanCategory.LARGE_FILE else ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Persönliches oder App-Daten-Verzeichnis – niemals automatisch löschbar."
            )
        }

        val fileName = normalized.substringAfterLast('/')
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()

        // 4. Never auto-delete personal media, documents, keys, or databases regardless of folder
        if (isPersonalMediaExtension(fileName)) {
            val isLarge = fileSizeBytes >= largeFileThresholdBytes
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = true,
                category = if (isLarge) ScanCategory.LARGE_FILE else ScanCategory.UNKNOWN_REVIEW,
                autoCleanAllowed = false,
                reason = "Persönliche Medien-, Dokument- oder Datenbankdatei (.$extension) – nur manuelle Prüfung."
            )
        }

        // 5. Incomplete downloads in Download/ older than threshold
        val inDownloadDir = lower.contains("/download/") || lower.contains("/downloads/")
        if (inDownloadDir && extension in INCOMPLETE_DOWNLOAD_EXTENSIONS) {
            val safeToClean = ageMillis >= incompleteDownloadMinAgeMillis
            val minHours = (incompleteDownloadMinAgeMillis / HOUR_MILLIS).coerceAtLeast(1L)
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = !safeToClean,
                category = ScanCategory.INCOMPLETE_DOWNLOAD,
                autoCleanAllowed = safeToClean,
                reason = if (safeToClean) {
                    "Abgebrochener Download (> $minHours Std. alt)."
                } else {
                    "Aktiver oder kürzlicher Download (< $minHours Std.) – vorerst geschützt."
                }
            )
        }

        // 6. Old APK installers
        if (extension in APK_EXTENSIONS) {
            val isOld = ageMillis >= oldApkAgeMillis
            val apkDays = (oldApkAgeMillis / DAY_MILLIS).coerceAtLeast(1L)
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = !isOld,
                category = ScanCategory.OLD_APK,
                autoCleanAllowed = isOld,
                reason = if (isOld) {
                    "Alte APK-Installationsdatei (älter als $apkDays Tage)."
                } else {
                    "Aktuelle APK-Datei (< $apkDays Tage) – nur zur manuellen Prüfung."
                }
            )
        }

        // 7. Temporary files (age-gated by tempFileMinAgeMillis; .bak/.old are strictly manual review)
        if (extension in SAFE_TEMP_EXTENSIONS || fileName.equals("thumbs.db", ignoreCase = true)) {
            val safeToClean = ageMillis >= tempFileMinAgeMillis
            val tempHours = (tempFileMinAgeMillis / HOUR_MILLIS).coerceAtLeast(1L)
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = !safeToClean,
                category = ScanCategory.SAFE_TEMP,
                autoCleanAllowed = safeToClean,
                reason = if (safeToClean) {
                    "Sichere temporäre Datei (.$extension, >= $tempHours Std. alt)."
                } else {
                    "Aktuelle temporäre Datei (.$extension, < $tempHours Std.) – vorerst geschützt."
                }
            )
        }

        // 8. Aged log / cache files (auto-clean only after 7 days)
        if (extension in AGED_LOG_CACHE_EXTENSIONS) {
            val safeToClean = ageMillis >= AGED_LOG_CACHE_MIN_AGE_MILLIS
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = !safeToClean,
                category = ScanCategory.SAFE_TEMP,
                autoCleanAllowed = safeToClean,
                reason = if (safeToClean) {
                    "Gealterte Log-/Cache-Datei (.$extension, >= 7 Tage)."
                } else {
                    "Aktuelle Log-/Cache-Datei (.$extension, < 7 Tage) – vorerst geschützt."
                }
            )
        }

        // 9. Large files (always manual review)
        if (fileSizeBytes >= largeFileThresholdBytes) {
            return PathVerdict(
                normalizedPath = normalized,
                isProtected = false,
                category = ScanCategory.LARGE_FILE,
                autoCleanAllowed = false,
                reason = "Große Datei ab ${largeFileThresholdBytes / (1024 * 1024)} MB – ausschließlich manuelle Prüfung."
            )
        }

        // 10. Unknown files (including .bak/.old) are NEVER auto-deleted
        return PathVerdict(
            normalizedPath = normalized,
            isProtected = false,
            category = ScanCategory.UNKNOWN_REVIEW,
            autoCleanAllowed = false,
            reason = "Unbekannter Dateityp – grundsätzlich nur zur manuellen Prüfung angezeigt."
        )
    }

    /**
     * Exact segment-boundary check against user-configured exclusion paths.
     */
    fun isPathExcluded(rawPath: String, excludedPaths: Set<String>): Boolean {
        if (excludedPaths.isEmpty()) return false
        val normLower = normalizeForComparison(rawPath)
        if (normLower.isEmpty()) return false
        return excludedPaths.any { ex ->
            val normEx = normalizeForComparison(ex)
            normEx.isNotEmpty() && (normLower == normEx || normLower.startsWith("$normEx/"))
        }
    }

    /**
     * Checks whether the file name carries a protected personal media, document, key, or database extension.
     */
    fun isPersonalMediaExtension(fileName: String): Boolean {
        val cleanName = fileName.trim().substringAfterLast('/')
        val extension = cleanName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return extension.isNotEmpty() && extension in PERSONAL_MEDIA_EXTENSIONS
    }

    /**
     * Prevents symlink escape and ensures canonical path stays inside allowed storage root.
     * Supports allowedRoot addressed through a mount symlink such as /sdcard.
     */
    fun isSafeToDeleteFile(file: File, allowedRoot: File): Boolean {
        return try {
            if (!hasValidRootContainmentAndNoAncestorSymlinks(file, allowedRoot)) return false
            file.exists() && file.isFile
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Ensures a directory can be safely deleted without crossing symlinks, exclusions,
     * protected system prefixes, or protected personal/app-data folders.
     */
    fun isSafeToDeleteDirectory(
        dir: File,
        allowedRoot: File,
        excludedPaths: Set<String> = emptySet()
    ): Boolean {
        return try {
            if (!dir.exists() || !dir.isDirectory) return false
            if (!hasValidRootContainmentAndNoAncestorSymlinks(dir, allowedRoot)) return false

            val canonicalRootPath = allowedRoot.canonicalFile.toPath()
            if (isBlockedSubtreeEntry(dir.toPath(), canonicalRootPath, excludedPaths)) {
                return false
            }

            var safeTree = true
            Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(subDir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (Files.isSymbolicLink(subDir) || attrs.isSymbolicLink) {
                        safeTree = false
                        return FileVisitResult.TERMINATE
                    }
                    if (subDir != dir.toPath() &&
                        isBlockedSubtreeEntry(subDir, canonicalRootPath, excludedPaths)
                    ) {
                        safeTree = false
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (Files.isSymbolicLink(file) || attrs.isSymbolicLink) {
                        safeTree = false
                        return FileVisitResult.TERMINATE
                    }
                    if (isBlockedSubtreeEntry(file, canonicalRootPath, excludedPaths)) {
                        safeTree = false
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException?): FileVisitResult {
                    safeTree = false
                    return FileVisitResult.TERMINATE
                }
            })
            safeTree
        } catch (_: Exception) {
            false
        }
    }

    private fun hasValidRootContainmentAndNoAncestorSymlinks(target: File, allowedRoot: File): Boolean {
        if (!allowedRoot.exists() || !allowedRoot.isDirectory) return false

        val canonicalRoot = allowedRoot.canonicalFile
        val canonicalTarget = target.canonicalFile
        val canonicalRootPath = canonicalRoot.toPath()
        val canonicalTargetPath = canonicalTarget.toPath()

        if (!canonicalTargetPath.startsWith(canonicalRootPath) || canonicalTargetPath == canonicalRootPath) {
            return false
        }
        if (Files.isSymbolicLink(target.toPath())) {
            return false
        }

        val rawRootAbs = allowedRoot.toPath().toAbsolutePath()
        val rawTargetAbs = target.toPath().toAbsolutePath()
        val normRootAbs = rawRootAbs.normalize()
        val normTargetAbs = rawTargetAbs.normalize()

        val hasTraversal = when {
            rawTargetAbs.startsWith(rawRootAbs) ->
                (rawRootAbs.nameCount until rawTargetAbs.nameCount).any {
                    rawTargetAbs.getName(it).toString() == ".."
                }
            rawTargetAbs.startsWith(canonicalRootPath) ->
                (canonicalRootPath.nameCount until rawTargetAbs.nameCount).any {
                    rawTargetAbs.getName(it).toString() == ".."
                }
            else -> target.path.split('/', '\\').any { it == ".." }
        }
        if (hasTraversal) return false

        val relative = when {
            normTargetAbs.startsWith(normRootAbs) -> normRootAbs.relativize(normTargetAbs)
            normTargetAbs.startsWith(canonicalRootPath) -> canonicalRootPath.relativize(normTargetAbs)
            else -> return false
        }

        var cursor = canonicalRootPath
        for (segment in relative) {
            cursor = cursor.resolve(segment)
            if (Files.isSymbolicLink(cursor)) return false
        }
        return true
    }

    private fun isBlockedSubtreeEntry(
        entry: Path,
        canonicalRootPath: Path,
        excludedPaths: Set<String>
    ): Boolean {
        val absPath = entry.toAbsolutePath().toString()
        val canonicalEntry = entry.toFile().canonicalFile
        val canonicalEntryPath = canonicalEntry.toPath()
        if (!canonicalEntryPath.startsWith(canonicalRootPath)) return true
        if (isProtectedSystemPath(normalizeForComparison(absPath)) ||
            isProtectedSystemPath(normalizeForComparison(canonicalEntry.absolutePath))
        ) {
            return true
        }
        if (isPathExcluded(absPath, excludedPaths) ||
            isPathExcluded(canonicalEntry.absolutePath, excludedPaths)
        ) {
            return true
        }
        return isProtectedPersonalDirectory(absPath, canonicalEntryPath, canonicalRootPath)
    }

    private fun isProtectedPersonalDirectory(
        rawAbsPath: String,
        canonicalEntryPath: Path,
        canonicalRootPath: Path
    ): Boolean {
        val lowerAbs = normalizeForComparison(rawAbsPath)
        val userRel = extractUserStorageRelativePath(lowerAbs)
        if (userRel != null && isProtectedPersonalSubdir(userRel)) {
            return true
        }
        val lowerCanonical = normalizeForComparison(canonicalEntryPath.toString())
        val canonicalUserRel = extractUserStorageRelativePath(lowerCanonical)
        if (canonicalUserRel != null && isProtectedPersonalSubdir(canonicalUserRel)) {
            return true
        }
        if (canonicalEntryPath.startsWith(canonicalRootPath) && canonicalEntryPath != canonicalRootPath) {
            val rootRel = "/" + canonicalRootPath.relativize(canonicalEntryPath)
                .toString()
                .replace('\\', '/')
                .lowercase()
                .trim('/')
            if (isProtectedPersonalSubdir(rootRel)) {
                return true
            }
        }
        return false
    }

    private fun isProtectedSystemPath(lowerPath: String): Boolean {
        return PROTECTED_SYSTEM_PREFIXES.any { lowerPath == it || lowerPath.startsWith("$it/") }
    }

    private fun isProtectedPersonalSubdir(relativeUserPath: String): Boolean {
        return PROTECTED_PERSONAL_SUBDIRS.any { sub ->
            relativeUserPath == sub || relativeUserPath.startsWith("$sub/")
        }
    }

    private fun normalizeForComparison(path: String): String {
        return path.trim().replace(Regex("/+"), "/").trimEnd('/').lowercase()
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
