package de.cleandroid.pro.domain.scanner

import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.DuplicateGroup
import de.cleandroid.pro.domain.model.MessengerMediaGroup
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class StorageScannerLogicTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `classifies WhatsApp Telegram and Signal messenger media paths accurately`() {
        val waSent = ScannerAggregationHelper.classifyMessengerMedia(
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent/IMG-20261201.jpg"
        )
        assertNotNull(waSent)
        assertEquals("WhatsApp", waSent?.appLabel)
        assertEquals("Gesendete Medien", waSent?.bucketLabel)

        val waVoice = ScannerAggregationHelper.classifyMessengerMedia(
            "WhatsApp/Media/WhatsApp Voice Notes/202648/PTT-001.opus"
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("WhatsApp", "Sprachnachrichten"),
            waVoice
        )

        val waVideo = ScannerAggregationHelper.classifyMessengerMedia(
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/VID-1.mp4"
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("WhatsApp", "Videos"),
            waVideo
        )

        val waDoc = ScannerAggregationHelper.classifyMessengerMedia(
            "WhatsApp/Media/WhatsApp Documents/Vertrag.pdf"
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("WhatsApp", "Dokumente"),
            waDoc
        )

        val waImage = ScannerAggregationHelper.classifyMessengerMedia(
            "WhatsApp/Media/WhatsApp Images/IMG-1.jpg"
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("WhatsApp", "Bilder"),
            waImage
        )

        // WhatsApp databases and backups must NEVER be classified as messenger media
        assertNull(
            ScannerAggregationHelper.classifyMessengerMedia(
                "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt14"
            )
        )
        assertNull(
            ScannerAggregationHelper.classifyMessengerMedia("WhatsApp/Backups/backup.tar")
        )
        assertNull(
            ScannerAggregationHelper.classifyMessengerMedia(
                "WhatsApp/Media/WhatsApp Images/.nomedia"
            )
        )

        // Telegram
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("Telegram", "Videos"),
            ScannerAggregationHelper.classifyMessengerMedia(
                "Android/media/org.telegram.messenger/Telegram/Telegram Video/clip.mp4"
            )
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("Telegram", "Dokumente"),
            ScannerAggregationHelper.classifyMessengerMedia("Download/Telegram/report.pdf")
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("Telegram", "Sprachnachrichten"),
            ScannerAggregationHelper.classifyMessengerMedia("Telegram/Telegram Audio/voice.ogg")
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("Telegram", "Sonstige"),
            ScannerAggregationHelper.classifyMessengerMedia("Download/Telegram/payload.bin")
        )

        // Signal
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("Signal", "Bilder"),
            ScannerAggregationHelper.classifyMessengerMedia("Download/Signal/photo.png")
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("Signal", "Sprachnachrichten"),
            ScannerAggregationHelper.classifyMessengerMedia("Signal/Voice/memo.m4a")
        )
        assertEquals(
            ScannerAggregationHelper.MessengerClassification("Signal", "Sonstige"),
            ScannerAggregationHelper.classifyMessengerMedia("Signal/data.bin")
        )

        // Non-messenger folders
        assertNull(ScannerAggregationHelper.classifyMessengerMedia("DCIM/Camera/PXL_1.jpg"))
        assertNull(ScannerAggregationHelper.classifyMessengerMedia("Download/archive.zip"))
    }

    @Test
    fun `aggregates top folders at depth 1 and 2 plus Android media package and caps at 20`() {
        val root = tempFolder.newFolder("top_folders_root")
        val stats = linkedMapOf<String, ScannerAggregationHelper.FolderStatsAccumulator>()

        ScannerAggregationHelper.accumulateTopFolderStats("root_file.bin", 9_999L, stats)
        ScannerAggregationHelper.accumulateTopFolderStats("Download/Sub1/Sub2/deep.bin", 5_000L, stats)
        ScannerAggregationHelper.accumulateTopFolderStats("DCIM/Camera/img1.jpg", 3_000L, stats)
        ScannerAggregationHelper.accumulateTopFolderStats("DCIM/Camera/img2.jpg", 2_000L, stats)
        ScannerAggregationHelper.accumulateTopFolderStats(
            "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/vid.mp4",
            12_000L,
            stats
        )

        for (i in 1..25) {
            ScannerAggregationHelper.accumulateTopFolderStats("Folder_$i/file.dat", i * 100L, stats)
        }

        val allFinal = ScannerAggregationHelper.finalizeTopFolders(root, stats, limit = 100)
        val byName = allFinal.associateBy { it.displayName }

        // Depth 1 and 2 + Android/media/<pkg> exist
        assertEquals(12_000L, byName["Android"]?.sizeBytes)
        assertEquals(12_000L, byName["Android/media"]?.sizeBytes)
        assertEquals(12_000L, byName["Android/media/com.whatsapp"]?.sizeBytes)
        assertEquals(5_000L, byName["DCIM"]?.sizeBytes)
        assertEquals(2, byName["DCIM"]?.fileCount)
        assertEquals(5_000L, byName["DCIM/Camera"]?.sizeBytes)
        assertEquals(2, byName["DCIM/Camera"]?.fileCount)
        assertEquals(5_000L, byName["Download"]?.sizeBytes)
        assertEquals(5_000L, byName["Download/Sub1"]?.sizeBytes)

        // Depth 3 outside Android/media is NOT aggregated separately
        assertFalse(byName.containsKey("Download/Sub1/Sub2"))
        assertFalse(byName.containsKey("Android/media/com.whatsapp/WhatsApp"))

        // Top 20 cap & descending sort
        val top20 = ScannerAggregationHelper.finalizeTopFolders(root, stats)
        assertEquals(20, top20.size)
        assertEquals("Android", top20.first().displayName)
        assertTrue(top20.zipWithNext().all { (a, b) -> a.sizeBytes >= b.sizeBytes })
    }

    @Test
    fun `calculateReviewableBytes deduplicates large files duplicates and messenger media`() {
        val dupLargeA = ScannedFileItem(
            path = "/storage/emulated/0/Download/movie_a.iso",
            name = "movie_a.iso",
            sizeBytes = 200_000_000L,
            lastModifiedMillis = 1_000L,
            category = ScanCategory.LARGE_FILE,
            reason = "Large",
            isProtected = false
        )
        val dupLargeB = ScannedFileItem(
            path = "/storage/emulated/0/Download/movie_b.iso",
            name = "movie_b.iso",
            sizeBytes = 200_000_000L,
            lastModifiedMillis = 2_000L,
            category = ScanCategory.LARGE_FILE,
            reason = "Large",
            isProtected = false
        )
        val uniqueLarge = ScannedFileItem(
            path = "/storage/emulated/0/Download/backup.tar",
            name = "backup.tar",
            sizeBytes = 150_000_000L,
            lastModifiedMillis = 3_000L,
            category = ScanCategory.LARGE_FILE,
            reason = "Large",
            isProtected = false
        )
        val protectedPhoto = ScannedFileItem(
            path = "/storage/emulated/0/DCIM/Camera/raw.dng",
            name = "raw.dng",
            sizeBytes = 120_000_000L,
            lastModifiedMillis = 4_000L,
            category = ScanCategory.LARGE_FILE,
            reason = "Protected",
            isProtected = true
        )
        val safeTemp = ScannedFileItem(
            path = "/storage/emulated/0/Download/old.tmp",
            name = "old.tmp",
            sizeBytes = 50_000_000L,
            lastModifiedMillis = 5_000L,
            category = ScanCategory.SAFE_TEMP,
            reason = "Safe temp",
            isProtected = false
        )
        val excludedLarge = ScannedFileItem(
            path = "/storage/emulated/0/Work/big.bin",
            name = "big.bin",
            sizeBytes = 300_000_000L,
            lastModifiedMillis = 6_000L,
            category = ScanCategory.LARGE_FILE,
            reason = "Excluded",
            isProtected = false,
            isExcluded = true
        )

        // Large WhatsApp video appears in scannedFiles with isProtected = true (because .mp4),
        // and in messengerGroups with isProtected = false -> should be counted ONCE via messengerGroups.
        val waVideoPath = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/vid.mp4"
        val waVideoProtectedInScan = ScannedFileItem(
            path = waVideoPath,
            name = "vid.mp4",
            sizeBytes = 80_000_000L,
            lastModifiedMillis = 7_000L,
            category = ScanCategory.UNKNOWN_REVIEW,
            reason = "Protected media",
            isProtected = true
        )
        val waVideoMessenger = ScannedFileItem(
            path = waVideoPath,
            name = "vid.mp4",
            sizeBytes = 80_000_000L,
            lastModifiedMillis = 7_000L,
            category = ScanCategory.MESSENGER_MEDIA,
            reason = "WhatsApp · Videos",
            isProtected = false
        )
        // Messenger file that is ALSO already in uniqueLarge -> must NOT be double counted!
        val telegramDuplicateOfLarge = ScannedFileItem(
            path = uniqueLarge.path,
            name = uniqueLarge.name,
            sizeBytes = uniqueLarge.sizeBytes,
            lastModifiedMillis = uniqueLarge.lastModifiedMillis,
            category = ScanCategory.MESSENGER_MEDIA,
            reason = "Telegram · Dokumente",
            isProtected = false
        )
        // Excluded messenger file -> must NOT be counted
        val excludedMessenger = ScannedFileItem(
            path = "/storage/emulated/0/Download/Telegram/keep.mp4",
            name = "keep.mp4",
            sizeBytes = 90_000_000L,
            lastModifiedMillis = 8_000L,
            category = ScanCategory.MESSENGER_MEDIA,
            reason = "Telegram · Videos",
            isProtected = false,
            isExcluded = true
        )

        val duplicateGroup = DuplicateGroup(
            sha256 = "a".repeat(64),
            fileSizeBytes = 200_000_000L,
            files = listOf(dupLargeA, dupLargeB)
        )

        val messengerGroups = listOf(
            MessengerMediaGroup(
                appLabel = "WhatsApp",
                bucketLabel = "Videos",
                totalBytes = 80_000_000L,
                files = listOf(waVideoMessenger)
            ),
            MessengerMediaGroup(
                appLabel = "Telegram",
                bucketLabel = "Dokumente",
                totalBytes = 150_000_000L + 90_000_000L,
                files = listOf(telegramDuplicateOfLarge, excludedMessenger)
            )
        )

        val reviewable = ScannerAggregationHelper.calculateReviewableBytes(
            scannedFiles = listOf(
                dupLargeA,
                dupLargeB,
                uniqueLarge,
                protectedPhoto,
                safeTemp,
                excludedLarge,
                waVideoProtectedInScan
            ),
            duplicates = listOf(duplicateGroup),
            messengerGroups = messengerGroups
        )

        // Expected:
        // - dupLargeA + dupLargeB skipped from scannedFiles because in duplicatePaths; counted once via duplicateGroup (200 MB)
        // - uniqueLarge counted once (150 MB), NOT double-counted in Telegram group
        // - waVideoMessenger counted once (80 MB)
        // - protectedPhoto, safeTemp, excludedLarge, excludedMessenger ignored
        val expected = 200_000_000L + 150_000_000L + 80_000_000L
        assertEquals(expected, reviewable)
    }

    @Test
    fun `safeCacheBytes excludes protected system packages work profiles and excluded apps`() {
        val apps = listOf(
            AppStorageInfo(
                packageName = "com.example.browser",
                appName = "Browser",
                appBytes = 10_000L,
                dataBytes = 20_000L,
                cacheBytes = 5_000_000L,
                isSystemApp = false,
                isWorkProfileOrManaged = false,
                isExcluded = false,
                isProtectedSystemPackage = ShellCommandValidator.isProtectedPackage("com.example.browser")
            ),
            AppStorageInfo(
                packageName = "com.android.systemui",
                appName = "System UI",
                appBytes = 10_000L,
                dataBytes = 20_000L,
                cacheBytes = 9_000_000L,
                isSystemApp = true,
                isWorkProfileOrManaged = false,
                isExcluded = false,
                isProtectedSystemPackage = ShellCommandValidator.isProtectedPackage("com.android.systemui")
            ),
            AppStorageInfo(
                packageName = "de.cleandroid.pro.debug",
                appName = "CleanDroid Debug",
                appBytes = 10_000L,
                dataBytes = 20_000L,
                cacheBytes = 2_000_000L,
                isSystemApp = false,
                isWorkProfileOrManaged = false,
                isExcluded = false,
                isProtectedSystemPackage = ShellCommandValidator.isProtectedPackage("de.cleandroid.pro.debug")
            ),
            AppStorageInfo(
                packageName = "com.corp.mail",
                appName = "Corp Mail",
                appBytes = 10_000L,
                dataBytes = 20_000L,
                cacheBytes = 4_000_000L,
                isSystemApp = false,
                isWorkProfileOrManaged = true,
                isExcluded = false,
                isProtectedSystemPackage = ShellCommandValidator.isProtectedPackage("com.corp.mail")
            ),
            AppStorageInfo(
                packageName = "com.user.keep",
                appName = "Keep App",
                appBytes = 10_000L,
                dataBytes = 20_000L,
                cacheBytes = 7_000_000L,
                isSystemApp = false,
                isWorkProfileOrManaged = false,
                isExcluded = true,
                isProtectedSystemPackage = ShellCommandValidator.isProtectedPackage("com.user.keep")
            ),
            AppStorageInfo(
                packageName = "com.vendor.systemhelper",
                appName = "Vendor Helper",
                appBytes = 10_000L,
                dataBytes = 20_000L,
                cacheBytes = 6_000_000L,
                isSystemApp = true,
                isWorkProfileOrManaged = false,
                isExcluded = false,
                isProtectedSystemPackage = false
            ),
            AppStorageInfo(
                packageName = "com.example.tinycache",
                appName = "Tiny",
                appBytes = 10_000L,
                dataBytes = 20_000L,
                cacheBytes = 512_000L,
                isSystemApp = false,
                isWorkProfileOrManaged = false,
                isExcluded = false,
                isProtectedSystemPackage = false
            )
        )

        assertTrue(apps[0].cacheCleanable)
        assertFalse(apps[1].cacheCleanable)
        assertFalse(apps[2].cacheCleanable)
        assertFalse(apps[3].cacheCleanable)
        assertFalse(apps[4].cacheCleanable)

        assertEquals(5_000_000L, ScannerAggregationHelper.calculateSafeCacheBytes(apps))
    }

    @Test
    fun `work profile check uses owner and profile flags without package name string heuristic`() {
        // Package name containing "work" must NOT be flagged if not owner/managed
        assertFalse(
            ScannerAggregationHelper.isWorkProfileOrManagedApp(
                excludeWorkProfile = true,
                isProfileOwner = false,
                isDeviceOwner = false,
                hasManagedProfile = true,
                isDifferentUserHandle = false
            )
        )

        assertTrue(
            ScannerAggregationHelper.isWorkProfileOrManagedApp(
                excludeWorkProfile = true,
                isProfileOwner = true,
                isDeviceOwner = false,
                hasManagedProfile = false,
                isDifferentUserHandle = false
            )
        )

        assertTrue(
            ScannerAggregationHelper.isWorkProfileOrManagedApp(
                excludeWorkProfile = true,
                isProfileOwner = false,
                isDeviceOwner = true,
                hasManagedProfile = false,
                isDifferentUserHandle = false
            )
        )

        assertTrue(
            ScannerAggregationHelper.isWorkProfileOrManagedApp(
                excludeWorkProfile = true,
                isProfileOwner = false,
                isDeviceOwner = false,
                hasManagedProfile = true,
                isDifferentUserHandle = true
            )
        )

        // When excludeWorkProfile is disabled, never marks as managed-excluded
        assertFalse(
            ScannerAggregationHelper.isWorkProfileOrManagedApp(
                excludeWorkProfile = false,
                isProfileOwner = true,
                isDeviceOwner = true,
                hasManagedProfile = true,
                isDifferentUserHandle = true
            )
        )
    }

    @Test
    fun `calculateDirectorySize skips symlink cycles and enforces maxDepth`() = runTest {
        val root = tempFolder.newFolder("dir_size_root")
        val sub = File(root, "sub").apply { mkdirs() }
        val deep1 = File(sub, "d1").apply { mkdirs() }
        val deep2 = File(deep1, "d2").apply { mkdirs() }
        val deep3 = File(deep2, "d3").apply { mkdirs() }

        File(root, "a.bin").writeBytes(ByteArray(1_000))
        File(sub, "b.bin").writeBytes(ByteArray(2_000))
        File(deep1, "c.bin").writeBytes(ByteArray(3_000))
        File(deep2, "d.bin").writeBytes(ByteArray(4_000))
        File(deep3, "e.bin").writeBytes(ByteArray(5_000))

        // Create symlink cycle back to root and a symlinked file
        Files.createSymbolicLink(File(sub, "cycle_to_root").toPath(), root.toPath())
        Files.createSymbolicLink(File(root, "file_link.bin").toPath(), File(sub, "b.bin").toPath())

        // Default maxDepth = 16 counts all regular files, ignoring symlinks and avoiding cycle
        assertEquals(15_000L, ScannerAggregationHelper.calculateDirectorySize(root))

        // maxDepth = 2 stops descending after depth 2 (root=0, sub=1, deep1=2 -> deep2 not entered)
        assertEquals(6_000L, ScannerAggregationHelper.calculateDirectorySize(root, maxDepth = 2))

        // Symlink as dir itself returns 0
        val rootSymlink = File(tempFolder.root, "root_alias").toPath()
        Files.createSymbolicLink(rootSymlink, root.toPath())
        assertEquals(0L, ScannerAggregationHelper.calculateDirectorySize(rootSymlink.toFile()))
    }

    @Test
    fun `calculateDirectorySize respects coroutine cancellation`() = runTest {
        val root = tempFolder.newFolder("cancel_root")
        File(root, "file.bin").writeBytes(ByteArray(64))
        val cancelledJob = Job().apply { cancel() }

        var caughtCancellation = false
        try {
            kotlinx.coroutines.withContext(cancelledJob) {
                ScannerAggregationHelper.calculateDirectorySize(root)
            }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
    }

    @Test
    fun `isReportableEmptyDir rejects hidden dirs android private dirs and standard roots`() {
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir(""))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir(".trash"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Download/.hidden"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("DCIM"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Pictures"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Movies"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Documents"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Music"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Download"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Android"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Android/media"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Android/data"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Android/data/com.pkg/cache"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Android/obb"))
        assertFalse(ScannerAggregationHelper.isReportableEmptyDir("Android/obb/com.game"))

        assertTrue(ScannerAggregationHelper.isReportableEmptyDir("Download/old_empty"))
        assertTrue(ScannerAggregationHelper.isReportableEmptyDir("OldApp/empty_cache"))
    }

    @Test
    fun `single-pass walkStorageDirectory collects files empty dirs top folders messenger groups and handles symlinks and exclusions`() = runTest {
        val realRoot = tempFolder.newFolder("storage_walk")
        val mountSymlink = File(tempFolder.root, "sdcard_alias").toPath()
        Files.createSymbolicLink(mountSymlink, realRoot.toPath())
        val walkRoot = mountSymlink.toFile()

        val now = 1_700_000_000_000L
        val hourMs = 3_600_000L

        // 1. Temp file aged 30h -> cleanable at 24h threshold, protected at 48h threshold
        val downloadDir = File(realRoot, "Download").apply { mkdirs() }
        val agedTmp = File(downloadDir, "buffer.tmp").apply {
            writeBytes(ByteArray(32_768) { 0x11 })
            setLastModified(now - 30L * hourMs)
        }
        val freshTmp = File(downloadDir, "fresh.tmp").apply {
            writeBytes(ByteArray(4_096) { 0x12 })
            setLastModified(now - 2L * hourMs)
        }

        // 2. Duplicate large files (2 MB each, threshold 1 MB)
        val payload = ByteArray(2 * 1024 * 1024) { 0x2A }
        val largeA = File(downloadDir, "archive_a.bin").apply {
            writeBytes(payload)
            setLastModified(now - 10L * hourMs)
        }
        val largeB = File(downloadDir, "archive_b.bin").apply {
            writeBytes(payload)
            setLastModified(now - 5L * hourMs)
        }

        // 3. Empty directories: reportable vs protected/hidden/excluded
        File(downloadDir, "empty_sub").mkdirs()
        File(realRoot, "Pictures").mkdirs() // standard root itself -> NOT reported
        File(realRoot, ".hidden_empty").mkdirs() // hidden -> NOT reported
        File(realRoot, "Android/data/com.secret/cache").mkdirs() // Android/data -> never descended
        File(realRoot, "Android/obb/com.game").mkdirs() // Android/obb -> never descended

        // 4. Exclusion segment boundary: exclude Work, keep WorkBackup
        val workDir = File(realRoot, "Work").apply { mkdirs() }
        val workEmptySub = File(workDir, "empty_in_work").apply { mkdirs() }
        File(workDir, "excluded.tmp").apply {
            writeBytes(ByteArray(1_100_000) { 0x33 })
            setLastModified(now - 100L * hourMs)
        }
        val workBackupDir = File(realRoot, "WorkBackup").apply { mkdirs() }
        File(workBackupDir, "sibling.tmp").apply {
            writeBytes(ByteArray(20_000) { 0x44 })
            setLastModified(now - 100L * hourMs)
        }

        // 5. WhatsApp media + protected DB + orphaned app dir
        val waSentDir = File(realRoot, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent").apply {
            mkdirs()
        }
        File(waSentDir, "IMG_1.jpg").apply {
            writeBytes(ByteArray(60_000) { 0x55 })
            setLastModified(now - 20L * hourMs)
        }
        File(waSentDir, ".nomedia").writeText("")
        val waDbDir = File(realRoot, "Android/media/com.whatsapp/WhatsApp/Databases").apply { mkdirs() }
        File(waDbDir, "msgstore.db.crypt14").writeBytes(ByteArray(40_000) { 0x66 })

        val orphanedDir = File(realRoot, "Android/media/com.uninstalled.app").apply { mkdirs() }
        File(orphanedDir, "leftover.dat").writeBytes(ByteArray(12_000) { 0x77 })

        // 6. Symlink cycle inside Download must be skipped safely
        Files.createSymbolicLink(File(downloadDir, "loop_root").toPath(), realRoot.toPath())

        val excludedPaths = setOf(File(walkRoot, "Work").absolutePath)
        val installedPackages = setOf("com.whatsapp")

        // Run with 24h temp age threshold and duplicates enabled
        val outFiles24h = mutableListOf<ScannedFileItem>()
        val dupCandidates24h = mutableListOf<File>()
        val walk24h = ScannerAggregationHelper.walkStorageDirectory(
            root = walkRoot,
            nowMillis = now,
            excludedPaths = excludedPaths,
            installedPackages = installedPackages,
            largeFileThresholdBytes = 1024L * 1024L,
            oldApkAgeMillis = 14L * 24L * hourMs,
            tempFileMinAgeMillis = 24L * hourMs,
            includeDuplicates = true,
            outFiles = outFiles24h,
            duplicateCandidates = dupCandidates24h
        )

        val agedItem24h = outFiles24h.first { it.name == agedTmp.name }
        assertTrue(agedItem24h.eligibleForSafeAutoClean)
        val freshItem = outFiles24h.first { it.name == freshTmp.name }
        assertFalse(freshItem.eligibleForSafeAutoClean)

        // Segment-boundary exclusion check
        val workTmp = outFiles24h.first { it.name == "excluded.tmp" }
        assertTrue(workTmp.isExcluded)
        assertFalse(workTmp.eligibleForSafeAutoClean)
        val workBackupTmp = outFiles24h.first { it.name == "sibling.tmp" }
        assertFalse(workBackupTmp.isExcluded)
        assertTrue(workBackupTmp.eligibleForSafeAutoClean)
        assertFalse(dupCandidates24h.any { it.name == "excluded.tmp" })
        assertTrue(dupCandidates24h.any { it.name == "sibling.tmp" })

        // Empty directories
        val emptyDirs = outFiles24h.filter { it.category == ScanCategory.EMPTY_DIR }
        assertEquals(listOf("empty_sub"), emptyDirs.map { it.name })
        assertFalse(emptyDirs.any { it.path == workEmptySub.absolutePath })

        // Orphaned directory
        val orphaned = outFiles24h.filter { it.category == ScanCategory.ORPHANED_DIR }
        assertEquals(1, orphaned.size)
        assertEquals("com.uninstalled.app", orphaned.first().name)
        assertEquals(12_000L, orphaned.first().sizeBytes)

        // Messenger groups
        assertEquals(1, walk24h.messengerGroups.size)
        val waGroup = walk24h.messengerGroups.first()
        assertEquals("WhatsApp", waGroup.appLabel)
        assertEquals("Gesendete Medien", waGroup.bucketLabel)
        assertEquals(60_000L, waGroup.totalBytes)
        assertEquals(1, waGroup.files.size)
        assertEquals(ScanCategory.MESSENGER_MEDIA, waGroup.files.first().category)
        assertFalse(waGroup.files.first().isProtected)
        assertFalse(waGroup.files.first().eligibleForSafeAutoClean)

        // Top folders include Download, Android, Android/media, Android/media/com.whatsapp
        val topNames = walk24h.topFolders.map { it.displayName }.toSet()
        assertTrue("Download" in topNames)
        assertTrue("Android" in topNames)
        assertTrue("Android/media" in topNames)
        assertTrue("Android/media/com.whatsapp" in topNames)
        assertEquals("Download", walk24h.topFolders.first().displayName)

        // Duplicates + reviewableBytes deduplication
        val duplicates = DuplicateDetector.findDuplicates(dupCandidates24h)
        assertEquals(1, duplicates.size)
        assertEquals(setOf(largeA.name, largeB.name), duplicates.first().files.map { it.name }.toSet())

        val reviewBytes = ScannerAggregationHelper.calculateReviewableBytes(
            scannedFiles = outFiles24h,
            duplicates = duplicates,
            messengerGroups = walk24h.messengerGroups
        )
        // Expected: duplicate savings (2 MB) + orphaned dir (12_000) + WA photo (60_000)
        // NOT double-counting largeA/largeB!
        assertEquals(2L * 1024L * 1024L + 12_000L + 60_000L, reviewBytes)

        // Re-run with 48h temp threshold & includeDuplicates = false
        val outFiles48h = mutableListOf<ScannedFileItem>()
        val dupCandidatesSkipped = mutableListOf<File>()
        ScannerAggregationHelper.walkStorageDirectory(
            root = walkRoot,
            nowMillis = now,
            excludedPaths = excludedPaths,
            installedPackages = installedPackages,
            largeFileThresholdBytes = 1024L * 1024L,
            oldApkAgeMillis = 14L * 24L * hourMs,
            tempFileMinAgeMillis = 48L * hourMs,
            includeDuplicates = false,
            outFiles = outFiles48h,
            duplicateCandidates = dupCandidatesSkipped
        )
        val agedItem48h = outFiles48h.first { it.name == agedTmp.name }
        assertFalse(agedItem48h.eligibleForSafeAutoClean)
        assertTrue(agedItem48h.isProtected)
        assertTrue(dupCandidatesSkipped.isEmpty())
    }
}
