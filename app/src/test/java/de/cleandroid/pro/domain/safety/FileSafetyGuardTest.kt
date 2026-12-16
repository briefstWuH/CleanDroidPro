package de.cleandroid.pro.domain.safety

import de.cleandroid.pro.domain.model.ScanCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class FileSafetyGuardTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val thirtyDaysMs = 30L * 24L * 60L * 60L * 1000L
    private val sevenDaysMs = 7L * 24L * 60L * 60L * 1000L
    private val sixDaysMs = 6L * 24L * 60L * 60L * 1000L
    private val twoDaysMs = 2L * 24L * 60L * 60L * 1000L
    private val oneDayMs = 24L * 60L * 60L * 1000L
    private val twoHoursMs = 2L * 60L * 60L * 1000L

    @Test
    fun `blocks protected system directories and path traversal`() {
        val sysVerdict = FileSafetyGuard.evaluatePath("/system/priv-app/test.tmp", 1024L, thirtyDaysMs)
        assertTrue(sysVerdict.isProtected)
        assertFalse(sysVerdict.autoCleanAllowed)

        val traversalVerdict = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/../../data/user/0/secret.tmp",
            1024L,
            thirtyDaysMs
        )
        assertTrue(traversalVerdict.isProtected)
        assertFalse(traversalVerdict.autoCleanAllowed)
    }

    @Test
    fun `never auto-deletes personal photos videos or documents`() {
        val photo = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/DCIM/Camera/PXL_20261201_140000.jpg",
            5_200_000L,
            thirtyDaysMs
        )
        assertTrue(photo.isProtected)
        assertFalse(photo.autoCleanAllowed)

        val docInDownload = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/Steuerbescheid_2026.pdf",
            850_000L,
            thirtyDaysMs
        )
        assertTrue(docInDownload.isProtected)
        assertFalse(docInDownload.autoCleanAllowed)
    }

    @Test
    fun `allows safe temp files and aged incomplete downloads`() {
        val tmp = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/export_buffer.tmp",
            2_048_000L,
            thirtyDaysMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, tmp.category)
        assertTrue(tmp.autoCleanAllowed)

        val oldCrDownload = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/archive.zip.crdownload",
            45_000_000L,
            thirtyDaysMs
        )
        assertEquals(ScanCategory.INCOMPLETE_DOWNLOAD, oldCrDownload.category)
        assertTrue(oldCrDownload.autoCleanAllowed)

        val freshCrDownload = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/active.zip.crdownload",
            45_000_000L,
            twoHoursMs
        )
        assertFalse(freshCrDownload.autoCleanAllowed)
    }

    @Test
    fun `marks unknown file extensions strictly as manual review only`() {
        val unknown = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/custom_backup.xyzbin",
            5_000_000L,
            thirtyDaysMs
        )
        assertEquals(ScanCategory.UNKNOWN_REVIEW, unknown.category)
        assertFalse(unknown.autoCleanAllowed)
    }

    @Test
    fun `never auto-deletes bak or old files regardless of age`() {
        val bakVerdict = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/wallet_seed.bak",
            64_000L,
            thirtyDaysMs
        )
        assertEquals(ScanCategory.UNKNOWN_REVIEW, bakVerdict.category)
        assertTrue(bakVerdict.category.manualReviewOnly)
        assertFalse(bakVerdict.autoCleanAllowed)

        val oldVerdict = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/AppCache/config.old",
            128_000L,
            thirtyDaysMs
        )
        assertEquals(ScanCategory.UNKNOWN_REVIEW, oldVerdict.category)
        assertTrue(oldVerdict.category.manualReviewOnly)
        assertFalse(oldVerdict.autoCleanAllowed)

        val largeBakVerdict = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/archive.bak",
            150L * 1024L * 1024L,
            thirtyDaysMs
        )
        assertEquals(ScanCategory.LARGE_FILE, largeBakVerdict.category)
        assertTrue(largeBakVerdict.category.manualReviewOnly)
        assertFalse(largeBakVerdict.autoCleanAllowed)
    }

    @Test
    fun `gates safe temp extensions by tempFileMinAgeMillis`() {
        val freshTmp = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/recent.tmp",
            1024L,
            twoHoursMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, freshTmp.category)
        assertTrue(freshTmp.isProtected)
        assertFalse(freshTmp.autoCleanAllowed)

        val agedTemp = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/aged.temp",
            1024L,
            oneDayMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, agedTemp.category)
        assertFalse(agedTemp.isProtected)
        assertTrue(agedTemp.autoCleanAllowed)

        val dmpCustomThreshold = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/crash.dmp",
            2048L,
            oneDayMs,
            tempFileMinAgeMillis = twoDaysMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, dmpCustomThreshold.category)
        assertTrue(dmpCustomThreshold.isProtected)
        assertFalse(dmpCustomThreshold.autoCleanAllowed)
    }

    @Test
    fun `gates aged log and cache extensions at seven days`() {
        val freshLog = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/debug.log",
            10_000L,
            sixDaysMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, freshLog.category)
        assertTrue(freshLog.isProtected)
        assertFalse(freshLog.autoCleanAllowed)

        val freshCache = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/tiles.cache",
            10_000L,
            twoDaysMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, freshCache.category)
        assertTrue(freshCache.isProtected)
        assertFalse(freshCache.autoCleanAllowed)

        val oldLog = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/debug.log",
            10_000L,
            sevenDaysMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, oldLog.category)
        assertFalse(oldLog.isProtected)
        assertTrue(oldLog.autoCleanAllowed)

        val oldCache = FileSafetyGuard.evaluatePath(
            "/storage/emulated/0/Download/tiles.cache",
            10_000L,
            thirtyDaysMs
        )
        assertEquals(ScanCategory.SAFE_TEMP, oldCache.category)
        assertFalse(oldCache.isProtected)
        assertTrue(oldCache.autoCleanAllowed)
    }

    @Test
    fun `uses dynamic days from oldApkAgeMillis in APK verdict reasons`() {
        val sevenDayThreshold = 7L * 24L * 60L * 60L * 1000L
        val oldApk = FileSafetyGuard.evaluatePath(
            rawPath = "/storage/emulated/0/Download/installer.apk",
            fileSizeBytes = 25_000_000L,
            ageMillis = 10L * 24L * 60L * 60L * 1000L,
            oldApkAgeMillis = sevenDayThreshold
        )
        assertEquals(ScanCategory.OLD_APK, oldApk.category)
        assertTrue(oldApk.autoCleanAllowed)
        assertTrue(oldApk.reason.contains("7 Tage"))
        assertFalse(oldApk.reason.contains("14 Tage"))

        val recentApk = FileSafetyGuard.evaluatePath(
            rawPath = "/storage/emulated/0/Download/installer.apk",
            fileSizeBytes = 25_000_000L,
            ageMillis = 3L * 24L * 60L * 60L * 1000L,
            oldApkAgeMillis = sevenDayThreshold
        )
        assertEquals(ScanCategory.OLD_APK, recentApk.category)
        assertFalse(recentApk.autoCleanAllowed)
        assertTrue(recentApk.isProtected)
        assertTrue(recentApk.reason.contains("7 Tage"))
    }

    @Test
    fun `isPathExcluded enforces exact path segments and ignores blank entries`() {
        val exclusions = setOf(
            "",
            "   ",
            "/",
            "/storage/emulated/0/Work///"
        )

        assertTrue(FileSafetyGuard.isPathExcluded("/storage/emulated/0/Work", exclusions))
        assertTrue(FileSafetyGuard.isPathExcluded("/Storage/Emulated/0/work/sub/temp.tmp", exclusions))
        assertFalse(FileSafetyGuard.isPathExcluded("/storage/emulated/0/WorkBackup/temp.tmp", exclusions))
        assertFalse(FileSafetyGuard.isPathExcluded("/storage/emulated/0/Download/temp.tmp", exclusions))

        val siblingVerdict = FileSafetyGuard.evaluatePath(
            rawPath = "/storage/emulated/0/WorkBackup/temp.tmp",
            fileSizeBytes = 4096L,
            ageMillis = thirtyDaysMs,
            excludedPaths = exclusions
        )
        assertEquals(ScanCategory.SAFE_TEMP, siblingVerdict.category)
        assertTrue(siblingVerdict.autoCleanAllowed)

        val excludedVerdict = FileSafetyGuard.evaluatePath(
            rawPath = "/storage/emulated/0/Work/temp.tmp",
            fileSizeBytes = 4096L,
            ageMillis = thirtyDaysMs,
            excludedPaths = exclusions
        )
        assertTrue(excludedVerdict.isProtected)
        assertFalse(excludedVerdict.autoCleanAllowed)
    }

    @Test
    fun `isPersonalMediaExtension identifies protected personal media and ignores temp types`() {
        assertTrue(FileSafetyGuard.isPersonalMediaExtension("PXL_20261201.JPG"))
        assertTrue(FileSafetyGuard.isPersonalMediaExtension("contract.pdf"))
        assertTrue(FileSafetyGuard.isPersonalMediaExtension("backup.sqlite3"))
        assertTrue(FileSafetyGuard.isPersonalMediaExtension("/storage/emulated/0/Download/keys.kdbx"))
        assertTrue(FileSafetyGuard.isPersonalMediaExtension("clip.mp4"))

        assertFalse(FileSafetyGuard.isPersonalMediaExtension("buffer.tmp"))
        assertFalse(FileSafetyGuard.isPersonalMediaExtension("installer.apk"))
        assertFalse(FileSafetyGuard.isPersonalMediaExtension("state.bak"))
        assertFalse(FileSafetyGuard.isPersonalMediaExtension("jpg"))
        assertFalse(FileSafetyGuard.isPersonalMediaExtension(""))
    }

    @Test
    fun `isSafeToDeleteFile supports mount symlink roots while blocking internal symlinks and escapes`() {
        val realRoot = tempFolder.newFolder("real_storage")
        val subDir = File(realRoot, "Download/sub").apply { mkdirs() }
        val safeFile = File(subDir, "buffer.tmp").apply { writeText("ok") }

        val mountSymlink = File(tempFolder.root, "sdcard_mount").toPath()
        Files.createSymbolicLink(mountSymlink, realRoot.toPath())
        val symlinkRoot = mountSymlink.toFile()

        assertTrue(FileSafetyGuard.isSafeToDeleteFile(safeFile, realRoot))
        assertTrue(FileSafetyGuard.isSafeToDeleteFile(File(symlinkRoot, "Download/sub/buffer.tmp"), symlinkRoot))
        assertTrue(FileSafetyGuard.isSafeToDeleteFile(safeFile, symlinkRoot))

        // Symlink file pointing inside root must be blocked
        val insideSymlinkFile = File(realRoot, "Download/link_inside.tmp").toPath()
        Files.createSymbolicLink(insideSymlinkFile, safeFile.toPath())
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(insideSymlinkFile.toFile(), realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(insideSymlinkFile.toFile(), symlinkRoot))

        // File inside symlinked subdirectory must be blocked
        val symlinkSubdir = File(realRoot, "Download/link_dir").toPath()
        Files.createSymbolicLink(symlinkSubdir, subDir.toPath())
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(File(symlinkSubdir.toFile(), "buffer.tmp"), realRoot))

        // Outside file / symlink escape / directory / root / missing file must be blocked
        val outsideFile = tempFolder.newFile("outside.tmp").apply { writeText("secret") }
        val outsideSymlink = File(realRoot, "escape.tmp").toPath()
        Files.createSymbolicLink(outsideSymlink, outsideFile.toPath())
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(outsideFile, realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(outsideSymlink.toFile(), realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(subDir, realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(realRoot, realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(File(realRoot, "Download/../Download/sub/buffer.tmp"), realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteFile(File(realRoot, "missing.tmp"), realRoot))
    }

    @Test
    fun `isSafeToDeleteDirectory blocks protected subdirs exclusions and subtree symlinks`() {
        val realRoot = tempFolder.newFolder("dir_storage")
        val mountSymlink = File(tempFolder.root, "sdcard_dir_mount").toPath()
        Files.createSymbolicLink(mountSymlink, realRoot.toPath())
        val symlinkRoot = mountSymlink.toFile()

        val orphanDir = File(realRoot, "OrphanApp/cache").apply { mkdirs() }
        File(orphanDir, "old.tmp").writeText("data")
        assertTrue(FileSafetyGuard.isSafeToDeleteDirectory(orphanDir, realRoot))
        assertTrue(FileSafetyGuard.isSafeToDeleteDirectory(File(symlinkRoot, "OrphanApp/cache"), symlinkRoot))

        // Root itself is protected
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(realRoot, realRoot))

        // Protected personal & app-private dirs
        val dcimDir = File(realRoot, "DCIM").apply { mkdirs() }
        val androidDataDir = File(realRoot, "Android/data").apply { mkdirs() }
        val androidObbAppDir = File(realRoot, "Android/obb/com.game").apply { mkdirs() }
        val androidParentDir = File(realRoot, "Android")
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(dcimDir, realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(androidDataDir, realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(androidObbAppDir, realRoot))
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(androidParentDir, realRoot))

        // Excluded paths (segment-safe)
        val workDir = File(realRoot, "Work").apply { mkdirs() }
        val workBackupDir = File(realRoot, "WorkBackup").apply { mkdirs() }
        val exclusions = setOf(workDir.absolutePath)
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(workDir, realRoot, exclusions))
        assertTrue(FileSafetyGuard.isSafeToDeleteDirectory(workBackupDir, realRoot, exclusions))

        // Symlink directory and directory containing subtree symlink must be blocked
        val dirWithSymlink = File(realRoot, "TreeWithLink").apply { mkdirs() }
        val outsideFile = tempFolder.newFile("outside_tree.txt").apply { writeText("x") }
        Files.createSymbolicLink(File(dirWithSymlink, "link.txt").toPath(), outsideFile.toPath())
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(dirWithSymlink, realRoot))

        val symlinkedDir = File(realRoot, "SymlinkDir").toPath()
        Files.createSymbolicLink(symlinkedDir, orphanDir.toPath())
        assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(symlinkedDir.toFile(), realRoot))

        if (File("/proc").isDirectory) {
            assertFalse(FileSafetyGuard.isSafeToDeleteDirectory(File("/proc"), File("/")))
        }
    }
}
