package de.cleandroid.pro.domain.safety

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Safely deletes files inside an app's external cache directories (`cache` and `code_cache`)
 * without ever touching `/files`, user data, protected packages, or symbolic links.
 */
object ExternalAppCacheCleaner {

    private val ALLOWED_CACHE_SUBDIRS = listOf("cache", "code_cache")
    private val EXT_CACHE_REGEX = Regex("EXT_CACHE:files=(\\d+);bytes=(\\d+)")

    data class Result(
        val success: Boolean,
        val deletedFiles: Int,
        val deletedBytes: Long,
        val detail: String
    )

    fun clearExternalAppCache(
        androidDataRoot: File,
        packageName: String,
        excludedPackages: Set<String> = emptySet(),
        managedProfilePackages: Set<String> = emptySet()
    ): Result {
        val trimmedPkg = packageName.trim()
        val validation = ShellCommandValidator.validatePackageForCacheClear(
            packageName = trimmedPkg,
            excludedPackages = excludedPackages,
            managedProfilePackages = managedProfilePackages
        )
        if (validation is ShellCommandValidator.ValidationResult.Denied) {
            return Result(
                success = false,
                deletedFiles = 0,
                deletedBytes = 0L,
                detail = "DENIED:${validation.reason}"
            )
        }

        val rootCanonical = runCatching { androidDataRoot.canonicalPath }.getOrNull()
            ?: return Result(false, 0, 0L, "EXT_CACHE_ERROR:Ungültiges Wurzelverzeichnis")

        val pkgDir = File(androidDataRoot, trimmedPkg)
        if (!pkgDir.exists() || !pkgDir.isDirectory || Files.isSymbolicLink(pkgDir.toPath())) {
            return Result(true, 0, 0L, "EXT_CACHE:files=0;bytes=0")
        }

        val pkgCanonical = runCatching { pkgDir.canonicalPath }.getOrNull()
        val expectedPkgSuffix = "${File.separator}$trimmedPkg"
        if (pkgCanonical == null ||
            !pkgCanonical.startsWith("$rootCanonical${File.separator}") ||
            !pkgCanonical.endsWith(expectedPkgSuffix)
        ) {
            return Result(false, 0, 0L, "DENIED:Unsicherer Paketpfad für '$trimmedPkg'")
        }

        var deletedFiles = 0
        var deletedBytes = 0L

        for (subName in ALLOWED_CACHE_SUBDIRS) {
            val cacheRoot = File(pkgDir, subName)
            val cacheRootPath = cacheRoot.toPath()
            if (!cacheRoot.exists() || !cacheRoot.isDirectory || Files.isSymbolicLink(cacheRootPath)) {
                continue
            }

            val cacheCanonical = runCatching { cacheRoot.canonicalPath }.getOrNull() ?: continue
            val expectedSuffix = "${File.separator}$trimmedPkg${File.separator}$subName"
            if (!cacheCanonical.startsWith("$rootCanonical${File.separator}") ||
                !cacheCanonical.endsWith(expectedSuffix)
            ) {
                continue
            }

            runCatching {
                Files.walkFileTree(cacheRootPath, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(
                        dir: Path,
                        attrs: BasicFileAttributes
                    ): FileVisitResult {
                        if (dir != cacheRootPath && (Files.isSymbolicLink(dir) || attrs.isSymbolicLink)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(
                        file: Path,
                        attrs: BasicFileAttributes
                    ): FileVisitResult {
                        if (Files.isSymbolicLink(file) || attrs.isSymbolicLink) {
                            return FileVisitResult.CONTINUE
                        }
                        val size = runCatching { Files.size(file) }.getOrDefault(0L)
                        if (runCatching { Files.deleteIfExists(file) }.getOrDefault(false)) {
                            deletedFiles++
                            deletedBytes += size
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(
                        dir: Path,
                        exc: IOException?
                    ): FileVisitResult {
                        if (exc == null && dir != cacheRootPath && !Files.isSymbolicLink(dir)) {
                            runCatching { Files.deleteIfExists(dir) }
                        }
                        return FileVisitResult.CONTINUE
                    }
                })
            }
        }

        return Result(
            success = true,
            deletedFiles = deletedFiles,
            deletedBytes = deletedBytes,
            detail = "EXT_CACHE:files=$deletedFiles;bytes=$deletedBytes"
        )
    }

    fun parseOutput(output: String): Pair<Int, Long> {
        val match = EXT_CACHE_REGEX.find(output) ?: return 0 to 0L
        val files = match.groupValues.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val bytes = match.groupValues.getOrNull(2)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return files to bytes
    }
}
