package de.cleandroid.pro.domain.cleaner

import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.CleaningMethod
import de.cleandroid.pro.domain.model.DryRunAction
import de.cleandroid.pro.domain.model.DryRunPlan
import de.cleandroid.pro.domain.model.DuplicateGroup
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.safety.FileSafetyGuard
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CleaningOrchestratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test(expected = IllegalArgumentException::class)
    fun `refuses execution if dry-run plan was not reviewed`() = runTest {
        val orchestrator = createOrchestrator(availableSequence = listOf(1000L, 2000L))
        val unreviewedPlan = orchestrator.buildSafeDryRunPlan(
            apps = emptyList(),
            files = emptyList(),
            excludedPackages = emptySet(),
            excludedPaths = emptySet()
        )
        orchestrator.executeReviewedPlan(
            plan = unreviewedPlan,
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet()
        )
    }

    @Test
    fun `deletes only safe temp files, skips protected media, and measures real freed bytes`() = runTest {
        val safeTemp = File(tempFolder.root, "buffer.tmp").apply {
            writeBytes(ByteArray(8192))
            setLastModified(System.currentTimeMillis() - (25L * 60L * 60L * 1000L))
        }
        val photo = File(tempFolder.root, "holiday.jpg").apply { writeBytes(ByteArray(8192)) }

        val items = listOf(
            ScannedFileItem(
                path = safeTemp.absolutePath,
                name = safeTemp.name,
                sizeBytes = safeTemp.length(),
                lastModifiedMillis = safeTemp.lastModified(),
                category = ScanCategory.SAFE_TEMP,
                reason = "Temp",
                isProtected = false
            ),
            ScannedFileItem(
                path = photo.absolutePath,
                name = photo.name,
                sizeBytes = photo.length(),
                lastModifiedMillis = System.currentTimeMillis() - 100_000L,
                category = ScanCategory.UNKNOWN_REVIEW,
                reason = "Foto geschützt",
                isProtected = true
            )
        )

        val apps = listOf(
            AppStorageInfo(
                packageName = "com.example.reader",
                appName = "Reader",
                appBytes = 40_000_000L,
                dataBytes = 10_000_000L,
                cacheBytes = 120_000_000L,
                isSystemApp = false,
                isWorkProfileOrManaged = false,
                isExcluded = false
            ),
            AppStorageInfo(
                packageName = "com.corp.managed",
                appName = "Corp Mail",
                appBytes = 50_000_000L,
                dataBytes = 20_000_000L,
                cacheBytes = 90_000_000L,
                isSystemApp = false,
                isWorkProfileOrManaged = true,
                isExcluded = false
            )
        )

        val orchestrator = createOrchestrator(
            availableSequence = listOf(50_000_000_000L, 50_120_008_192L)
        )

        val plan = orchestrator.buildSafeDryRunPlan(
            apps = apps,
            files = items,
            excludedPackages = emptySet(),
            excludedPaths = emptySet()
        )

        assertEquals(2, plan.actions.size)
        assertEquals(2, plan.skippedItems.size)

        val report = orchestrator.executeReviewedPlan(
            plan = plan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = setOf("com.corp.managed")
        )

        assertFalse(safeTemp.exists())
        assertTrue(photo.exists())
        assertEquals(2, report.succeededCount)
        assertEquals(120_008_192L, report.measuredFreedBytes)
        assertEquals(8192L, report.deletedFilesBytes)
    }

    @Test
    fun `safe temp, protected photos, and configurable old vs young apk thresholds stay consistent`() = runTest {
        val now = System.currentTimeMillis()
        val tenDaysOldApk = File(tempFolder.root, "installer_old.apk").apply {
            writeBytes(ByteArray(4096))
            setLastModified(now - (10L * DAY_MILLIS))
        }
        val twoDaysOldApk = File(tempFolder.root, "installer_recent.apk").apply {
            writeBytes(ByteArray(2048))
            setLastModified(now - (2L * DAY_MILLIS))
        }
        val twoHoursOldTmp = File(tempFolder.root, "partial_cache.tmp").apply {
            writeBytes(ByteArray(1024))
            setLastModified(now - (2L * HOUR_MILLIS))
        }
        val protectedPhoto = File(tempFolder.root, "camera_shot.jpg").apply {
            writeBytes(ByteArray(4096))
            setLastModified(now - (30L * DAY_MILLIS))
        }

        val sevenDaysMillis = 7L * DAY_MILLIS
        val oneHourMillis = 1L * HOUR_MILLIS

        val items = listOf(tenDaysOldApk, twoDaysOldApk, twoHoursOldTmp, protectedPhoto).map { file ->
            val verdict = FileSafetyGuard.evaluatePath(
                rawPath = file.absolutePath,
                fileSizeBytes = file.length(),
                ageMillis = (now - file.lastModified()).coerceAtLeast(0L),
                oldApkAgeMillis = sevenDaysMillis,
                tempFileMinAgeMillis = oneHourMillis
            )
            ScannedFileItem(
                path = file.absolutePath,
                name = file.name,
                sizeBytes = file.length(),
                lastModifiedMillis = file.lastModified(),
                category = verdict.category,
                reason = verdict.reason,
                isProtected = verdict.isProtected
            )
        }

        val orchestrator = createOrchestrator(availableSequence = listOf(1_000_000L, 1_005_120L))
        val plan = orchestrator.buildSafeDryRunPlan(
            apps = emptyList(),
            files = items,
            excludedPackages = emptySet(),
            excludedPaths = emptySet()
        )

        assertEquals(2, plan.actions.size)
        assertEquals(2, plan.skippedItems.size)
        assertEquals(
            setOf(tenDaysOldApk.absolutePath, twoHoursOldTmp.absolutePath),
            plan.actions.map { it.targetPathOrPackage }.toSet()
        )

        // Stricter execution thresholds block items that no longer satisfy min age
        val strictReport = orchestrator.executeReviewedPlan(
            plan = plan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet(),
            oldApkAgeMillis = 30L * DAY_MILLIS,
            tempFileMinAgeMillis = 24L * HOUR_MILLIS
        )
        assertEquals(0, strictReport.succeededCount)
        assertEquals(2, strictReport.failedCount)
        assertTrue(tenDaysOldApk.exists())
        assertTrue(twoHoursOldTmp.exists())

        // Matching execution thresholds delete exactly the 10-day APK and 2-hour temp file
        val consistentReport = orchestrator.executeReviewedPlan(
            plan = plan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet(),
            oldApkAgeMillis = sevenDaysMillis,
            tempFileMinAgeMillis = oneHourMillis
        )
        assertEquals(2, consistentReport.succeededCount)
        assertEquals(0, consistentReport.failedCount)
        assertEquals(5120L, consistentReport.deletedFilesBytes)
        assertFalse(tenDaysOldApk.exists())
        assertFalse(twoHoursOldTmp.exists())
        assertTrue(twoDaysOldApk.exists())
        assertTrue(protectedPhoto.exists())
    }

    @Test
    fun `buildSafeDryRunPlan respects category flags and assigns unique actionIds`() {
        val tempItem = ScannedFileItem(
            path = File(tempFolder.root, "a.tmp").absolutePath,
            name = "a.tmp",
            sizeBytes = 100L,
            lastModifiedMillis = 0L,
            category = ScanCategory.SAFE_TEMP,
            reason = "Temp"
        )
        val apkItem = ScannedFileItem(
            path = File(tempFolder.root, "old.apk").absolutePath,
            name = "old.apk",
            sizeBytes = 200L,
            lastModifiedMillis = 0L,
            category = ScanCategory.OLD_APK,
            reason = "Old APK"
        )
        val downloadItem = ScannedFileItem(
            path = File(tempFolder.root, "Download/broken.crdownload").absolutePath,
            name = "broken.crdownload",
            sizeBytes = 300L,
            lastModifiedMillis = 0L,
            category = ScanCategory.INCOMPLETE_DOWNLOAD,
            reason = "Incomplete"
        )

        val orchestrator = createOrchestrator(listOf(1000L, 1000L))
        val plan = orchestrator.buildSafeDryRunPlan(
            apps = emptyList(),
            files = listOf(tempItem, apkItem, downloadItem),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            includeAppCaches = false,
            includeTempFiles = false,
            includeOldApks = true,
            includeIncompleteDownloads = false
        )

        assertEquals(1, plan.actions.size)
        assertEquals(apkItem.path, plan.actions.single().targetPathOrPackage)
        assertEquals(2, plan.skippedItems.size)
        val allIds = (plan.actions + plan.skippedItems).map { it.actionId }
        assertTrue(allIds.all { it.isNotBlank() })
        assertEquals(allIds.size, allIds.distinct().size)
    }

    @Test
    fun `isPathExcluded enforces segment boundaries in safe and manual plans`() = runTest {
        val keepDir = File(tempFolder.root, "Download/Keep").apply { mkdirs() }
        val keep2Dir = File(tempFolder.root, "Download/Keep2").apply { mkdirs() }
        val excludedTemp = File(keepDir, "inside.tmp").apply {
            writeBytes(ByteArray(512))
            setLastModified(System.currentTimeMillis() - (48L * HOUR_MILLIS))
        }
        val allowedTemp = File(keep2Dir, "sibling.tmp").apply {
            writeBytes(ByteArray(512))
            setLastModified(System.currentTimeMillis() - (48L * HOUR_MILLIS))
        }

        val items = listOf(
            ScannedFileItem(
                path = excludedTemp.absolutePath,
                name = excludedTemp.name,
                sizeBytes = excludedTemp.length(),
                lastModifiedMillis = excludedTemp.lastModified(),
                category = ScanCategory.SAFE_TEMP,
                reason = "Temp"
            ),
            ScannedFileItem(
                path = allowedTemp.absolutePath,
                name = allowedTemp.name,
                sizeBytes = allowedTemp.length(),
                lastModifiedMillis = allowedTemp.lastModified(),
                category = ScanCategory.SAFE_TEMP,
                reason = "Temp"
            )
        )

        val excludedPaths = setOf(keepDir.absolutePath)
        val orchestrator = createOrchestrator(listOf(1000L, 1512L))

        val safePlan = orchestrator.buildSafeDryRunPlan(
            apps = emptyList(),
            files = items,
            excludedPackages = emptySet(),
            excludedPaths = excludedPaths
        )
        assertEquals(listOf(allowedTemp.absolutePath), safePlan.actions.map { it.targetPathOrPackage })
        assertEquals(listOf(excludedTemp.absolutePath), safePlan.skippedItems.map { it.targetPathOrPackage })

        val manualPlan = orchestrator.buildManualFilesDryRunPlan(
            selectedFiles = items,
            duplicateGroups = emptyList(),
            excludedPaths = excludedPaths
        )
        assertEquals(listOf(allowedTemp.absolutePath), manualPlan.actions.map { it.targetPathOrPackage })
        assertEquals(listOf(excludedTemp.absolutePath), manualPlan.skippedItems.map { it.targetPathOrPackage })
    }

    @Test
    fun `skips deselected actions when selected is false without counting as failed`() = runTest {
        val keepFile = File(tempFolder.root, "keep_unchecked.tmp").apply {
            writeBytes(ByteArray(1024))
            setLastModified(System.currentTimeMillis() - (48L * HOUR_MILLIS))
        }
        val deleteFile = File(tempFolder.root, "delete_checked.tmp").apply {
            writeBytes(ByteArray(2048))
            setLastModified(System.currentTimeMillis() - (48L * HOUR_MILLIS))
        }

        val items = listOf(keepFile, deleteFile).map {
            ScannedFileItem(
                path = it.absolutePath,
                name = it.name,
                sizeBytes = it.length(),
                lastModifiedMillis = it.lastModified(),
                category = ScanCategory.SAFE_TEMP,
                reason = "Temp"
            )
        }

        val orchestrator = createOrchestrator(listOf(10_000L, 12_048L))
        val plan = orchestrator.buildSafeDryRunPlan(
            apps = emptyList(),
            files = items,
            excludedPackages = emptySet(),
            excludedPaths = emptySet()
        )
        val updatedActions = plan.actions.map { action ->
            if (action.targetPathOrPackage == keepFile.absolutePath) action.copy(selected = false) else action
        }

        val report = orchestrator.executeReviewedPlan(
            plan = plan.copy(actions = updatedActions, dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet()
        )

        assertTrue(keepFile.exists())
        assertFalse(deleteFile.exists())
        assertEquals(1, report.succeededCount)
        assertEquals(0, report.failedCount)
        assertEquals(2048L, report.deletedFilesBytes)
        assertEquals(2048L, report.estimatedFreedBytes)
        assertTrue(report.logs.any { it.startsWith("ÜBERSPRUNGEN [abgewählt]") && it.contains(keepFile.absolutePath) })
    }

    @Test
    fun `buildManualFilesDryRunPlan protects oldest original when all duplicate files are selected`() {
        val oldest = ScannedFileItem(
            path = File(tempFolder.root, "DCIM/dup_1.jpg").absolutePath,
            name = "dup_1.jpg",
            sizeBytes = 500_000L,
            lastModifiedMillis = 1_000L,
            category = ScanCategory.DUPLICATE_FILE,
            reason = "Duplikat",
            sha256 = "abc123"
        )
        val middle = ScannedFileItem(
            path = File(tempFolder.root, "Download/dup_2.jpg").absolutePath,
            name = "dup_2.jpg",
            sizeBytes = 500_000L,
            lastModifiedMillis = 2_000L,
            category = ScanCategory.DUPLICATE_FILE,
            reason = "Duplikat",
            sha256 = "abc123"
        )
        val newest = ScannedFileItem(
            path = File(tempFolder.root, "Pictures/dup_3.jpg").absolutePath,
            name = "dup_3.jpg",
            sizeBytes = 500_000L,
            lastModifiedMillis = 3_000L,
            category = ScanCategory.DUPLICATE_FILE,
            reason = "Duplikat",
            sha256 = "abc123"
        )
        val group = DuplicateGroup(
            sha256 = "abc123",
            fileSizeBytes = 500_000L,
            files = listOf(middle, oldest, newest)
        )

        val orchestrator = createOrchestrator(listOf(0L))

        val fullSelectionPlan = orchestrator.buildManualFilesDryRunPlan(
            selectedFiles = listOf(middle, oldest, newest),
            duplicateGroups = listOf(group),
            excludedPaths = emptySet()
        )
        assertEquals(2, fullSelectionPlan.actions.size)
        assertTrue(fullSelectionPlan.actions.all { it.method == CleaningMethod.MANUAL_SAFE_DELETE })
        assertEquals(setOf(middle.path, newest.path), fullSelectionPlan.actions.map { it.targetPathOrPackage }.toSet())
        assertEquals(1, fullSelectionPlan.skippedItems.size)
        assertEquals(oldest.path, fullSelectionPlan.skippedItems.single().targetPathOrPackage)
        assertEquals(CleaningMethod.SKIPPED_PROTECTED, fullSelectionPlan.skippedItems.single().method)
        assertEquals(
            "Mindestens ein Original pro Duplikatgruppe bleibt geschützt.",
            fullSelectionPlan.skippedItems.single().skipReason
        )

        // When one original remains unselected, all selected duplicates are eligible
        val partialSelectionPlan = orchestrator.buildManualFilesDryRunPlan(
            selectedFiles = listOf(middle, newest),
            duplicateGroups = listOf(group),
            excludedPaths = emptySet()
        )
        assertEquals(2, partialSelectionPlan.actions.size)
        assertTrue(partialSelectionPlan.skippedItems.isEmpty())
    }

    @Test
    fun `buildBulkTrimCachesDryRunPlan creates SHIZUKU_TRIM_CACHES when ready and executes`() = runTest {
        var trimmedBytesArg: Long? = null
        val orchestratorReady = createOrchestrator(
            availableSequence = listOf(10_000_000L, 510_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            onTrimCaches = { target ->
                trimmedBytesArg = target
                true to "Trimmed"
            }
        )

        val plan = orchestratorReady.buildBulkTrimCachesDryRunPlan(targetBytes = 500_000_000L)
        assertTrue(plan.usesShizuku)
        assertEquals(1, plan.actions.size)
        val action = plan.actions.single()
        assertEquals(CleaningMethod.SHIZUKU_TRIM_CACHES, action.method)
        assertEquals("pm trim-caches 500000000", action.exactCommand)

        val report = orchestratorReady.executeReviewedPlan(
            plan = plan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet()
        )
        assertEquals(500_000_000L, trimmedBytesArg)
        assertEquals(1, report.succeededCount)
        assertEquals(0, report.failedCount)

        val orchestratorOffline = createOrchestrator(
            availableSequence = listOf(10_000_000L),
            shizukuState = ShizukuConnectionState.PERMISSION_REQUIRED
        )
        val offlinePlan = orchestratorOffline.buildBulkTrimCachesDryRunPlan(targetBytes = 500_000_000L)
        assertFalse(offlinePlan.usesShizuku)
        assertTrue(offlinePlan.actions.isEmpty())
        assertEquals(1, offlinePlan.skippedItems.size)
        assertEquals(CleaningMethod.SKIPPED_PROTECTED, offlinePlan.skippedItems.single().method)

        val invalidPlan = orchestratorReady.buildBulkTrimCachesDryRunPlan(targetBytes = -5L)
        assertTrue(invalidPlan.actions.isEmpty())
        assertEquals(1, invalidPlan.skippedItems.size)
        assertEquals(CleaningMethod.SKIPPED_PROTECTED, invalidPlan.skippedItems.single().method)
    }

    @Test
    fun `buildSelectiveAppDryRunPlan filters protected, excluded, managed, and zero-cache apps`() {
        val apps = listOf(
            AppStorageInfo("com.example.chat", "Chat", 20L, 10L, 45_000_000L, false, false, false),
            AppStorageInfo("com.android.settings", "Settings", 20L, 10L, 12_000_000L, true, false, false, isProtectedSystemPackage = true),
            AppStorageInfo("com.example.excluded", "Excluded", 20L, 10L, 30_000_000L, false, false, true),
            AppStorageInfo("com.example.work", "Work", 20L, 10L, 25_000_000L, false, true, false),
            AppStorageInfo("com.example.empty", "Empty", 20L, 10L, 0L, false, false, false)
        )

        val orchestrator = createOrchestrator(
            availableSequence = listOf(100L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY
        )
        val plan = orchestrator.buildSelectiveAppDryRunPlan(
            apps = apps,
            excludedPackages = emptySet()
        )
        assertEquals(1, plan.actions.size)
        assertEquals("com.example.chat", plan.actions.single().targetPathOrPackage)
        assertEquals(CleaningMethod.SHIZUKU_CACHE_ONLY, plan.actions.single().method)
        assertEquals(4, plan.skippedItems.size)
        assertTrue(plan.skippedItems.all { it.method == CleaningMethod.SKIPPED_PROTECTED })
    }

    @Test
    fun `manual safe delete moves personal media to quarantine when handler is configured`() = runTest {
        val dcimDir = File(tempFolder.root, "DCIM/Camera").apply { mkdirs() }
        val quarantineDir = File(tempFolder.root, "quarantine_store").apply { mkdirs() }
        val dupPhoto = File(dcimDir, "holiday_dup.jpg").apply { writeBytes(ByteArray(3072)) }
        val largeVideo = File(tempFolder.root, "Movies/clip.mp4").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(4096))
        }

        val items = listOf(
            ScannedFileItem(
                path = dupPhoto.absolutePath,
                name = dupPhoto.name,
                sizeBytes = dupPhoto.length(),
                lastModifiedMillis = 2000L,
                category = ScanCategory.DUPLICATE_FILE,
                reason = "Duplikat",
                isProtected = true
            ),
            ScannedFileItem(
                path = largeVideo.absolutePath,
                name = largeVideo.name,
                sizeBytes = largeVideo.length(),
                lastModifiedMillis = 3000L,
                category = ScanCategory.LARGE_FILE,
                reason = "Großes Video",
                isProtected = true
            )
        )

        val quarantinedEntries = mutableListOf<Pair<String, String>>()
        val orchestrator = createOrchestrator(
            availableSequence = listOf(1_000_000L, 1_000_000L, 1_000_000L, 1_004_096L),
            quarantineHandler = { file, category ->
                quarantinedEntries.add(file.name to category)
                val dest = File(quarantineDir, file.name)
                file.renameTo(dest)
            }
        )

        val plan = orchestrator.buildManualFilesDryRunPlan(
            selectedFiles = items,
            duplicateGroups = emptyList(),
            excludedPaths = emptySet()
        )
        assertEquals(2, plan.actions.size)

        val quarantineReport = orchestrator.executeReviewedPlan(
            plan = plan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet(),
            useQuarantineForManual = true
        )

        assertEquals(2, quarantineReport.succeededCount)
        assertEquals(2, quarantineReport.quarantinedCount)
        assertEquals(0L, quarantineReport.deletedFilesBytes)
        assertFalse(dupPhoto.exists())
        assertFalse(largeVideo.exists())
        assertTrue(File(quarantineDir, "holiday_dup.jpg").exists())
        assertTrue(File(quarantineDir, "clip.mp4").exists())
        assertEquals(
            listOf("holiday_dup.jpg" to "DUPLICATE_FILE", "clip.mp4" to "LARGE_FILE"),
            quarantinedEntries
        )

        // Direct manual deletion without quarantine tracks deletedFilesBytes
        val directFile = File(dcimDir, "manual_direct.jpg").apply { writeBytes(ByteArray(4096)) }
        val directPlan = orchestrator.buildManualFilesDryRunPlan(
            selectedFiles = listOf(
                ScannedFileItem(
                    path = directFile.absolutePath,
                    name = directFile.name,
                    sizeBytes = directFile.length(),
                    lastModifiedMillis = 4000L,
                    category = ScanCategory.MESSENGER_MEDIA,
                    reason = "Messenger"
                )
            ),
            duplicateGroups = emptyList(),
            excludedPaths = emptySet()
        )
        val directReport = orchestrator.executeReviewedPlan(
            plan = directPlan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet(),
            useQuarantineForManual = false
        )
        assertFalse(directFile.exists())
        assertEquals(1, directReport.succeededCount)
        assertEquals(0, directReport.quarantinedCount)
        assertEquals(4096L, directReport.deletedFilesBytes)

        // Failed quarantine move must NOT fall back to permanent deletion
        val failQuarantineFile = File(dcimDir, "must_survive.jpg").apply { writeBytes(ByteArray(1024)) }
        val failingOrchestrator = createOrchestrator(
            availableSequence = listOf(1_000_000L, 1_000_000L),
            quarantineHandler = { _, _ -> false }
        )
        val failPlan = failingOrchestrator.buildManualFilesDryRunPlan(
            selectedFiles = listOf(
                ScannedFileItem(
                    path = failQuarantineFile.absolutePath,
                    name = failQuarantineFile.name,
                    sizeBytes = failQuarantineFile.length(),
                    lastModifiedMillis = 5000L,
                    category = ScanCategory.DUPLICATE_FILE,
                    reason = "Duplikat"
                )
            ),
            duplicateGroups = emptyList(),
            excludedPaths = emptySet()
        )
        val failReport = failingOrchestrator.executeReviewedPlan(
            plan = failPlan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet(),
            useQuarantineForManual = true
        )
        assertTrue(failQuarantineFile.exists())
        assertEquals(0, failReport.succeededCount)
        assertEquals(1, failReport.failedCount)
        assertEquals(0, failReport.quarantinedCount)
        assertEquals(0L, failReport.deletedFilesBytes)
    }

    @Test
    fun `manual safe delete removes empty and orphaned dirs safely while blocking Android data and symlinks`() = runTest {
        val emptyDir = File(tempFolder.root, "UnusedEmptyDir").apply { mkdirs() }
        val orphanedDir = File(tempFolder.root, "Android/media/com.uninstalled.app").apply { mkdirs() }
        val orphanedPayload = File(orphanedDir, "nested/cache_blob.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(6144))
        }

        val androidDataDir = File(tempFolder.root, "Android/data/com.active.app").apply { mkdirs() }
        val androidDataFile = File(androidDataDir, "files/secret.db").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(1024))
        }
        val androidObbFile = File(tempFolder.root, "Android/obb/com.active.game/main.obb").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2048))
        }

        val orchestrator = createOrchestrator(availableSequence = listOf(5_000_000L, 5_006_144L))

        // Planner must skip Android/data & Android/obb while accepting EMPTY_DIR & ORPHANED_DIR
        val planned = orchestrator.buildManualFilesDryRunPlan(
            selectedFiles = listOf(
                ScannedFileItem(emptyDir.absolutePath, emptyDir.name, 0L, 100L, ScanCategory.EMPTY_DIR, "Leer", isDirectory = true),
                ScannedFileItem(orphanedDir.absolutePath, orphanedDir.name, orphanedPayload.length(), 100L, ScanCategory.ORPHANED_DIR, "Verwaist", isDirectory = true),
                ScannedFileItem(androidDataDir.absolutePath, androidDataDir.name, 1024L, 100L, ScanCategory.ORPHANED_DIR, "Data", isDirectory = true),
                ScannedFileItem(androidDataFile.absolutePath, androidDataFile.name, 1024L, 100L, ScanCategory.UNKNOWN_REVIEW, "Data-File"),
                ScannedFileItem(androidObbFile.absolutePath, androidObbFile.name, 2048L, 100L, ScanCategory.LARGE_FILE, "OBB-File")
            ),
            duplicateGroups = emptyList(),
            excludedPaths = emptySet()
        )

        assertEquals(2, planned.actions.size)
        assertEquals(3, planned.skippedItems.size)

        // Even if someone crafts a DryRunPlan bypassing the planner, execution blocks Android/data & Android/obb
        val forgedPlan = DryRunPlan(
            planId = "forged-test",
            createdAtMillis = System.currentTimeMillis(),
            actions = planned.actions + listOf(
                DryRunAction("DataDir", androidDataDir.absolutePath, ScanCategory.ORPHANED_DIR, 1024L, CleaningMethod.MANUAL_SAFE_DELETE),
                DryRunAction("DataFile", androidDataFile.absolutePath, ScanCategory.UNKNOWN_REVIEW, 1024L, CleaningMethod.MANUAL_SAFE_DELETE),
                DryRunAction("ObbFile", androidObbFile.absolutePath, ScanCategory.LARGE_FILE, 2048L, CleaningMethod.MANUAL_SAFE_DELETE)
            ),
            skippedItems = emptyList(),
            totalEstimatedBytes = 6144L,
            usesShizuku = false,
            dryRunReviewed = true
        )

        val report = orchestrator.executeReviewedPlan(
            plan = forgedPlan,
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet()
        )

        assertFalse(emptyDir.exists())
        assertFalse(orphanedDir.exists())
        assertTrue(androidDataDir.exists())
        assertTrue(androidDataFile.exists())
        assertTrue(androidObbFile.exists())
        assertEquals(2, report.succeededCount)
        assertEquals(3, report.failedCount)
        assertEquals(6144L, report.deletedFilesBytes)
    }

    @Test
    fun `manual directory delete aborts safely when symlink exists inside orphaned dir`() = runTest {
        val outsideTarget = File(tempFolder.root, "outside_keep.txt").apply { writeText("must survive") }
        val orphanedWithLink = File(tempFolder.root, "Android/media/com.symlink.test").apply { mkdirs() }
        val symlinkPath = File(orphanedWithLink, "escape_link.txt").toPath()

        val symlinkCreated = runCatching {
            Files.createSymbolicLink(symlinkPath, outsideTarget.toPath())
            true
        }.getOrDefault(false)
        assumeTrue("Symlinks not supported in test environment", symlinkCreated)

        val orchestrator = createOrchestrator(availableSequence = listOf(1000L, 1000L))
        val plan = DryRunPlan(
            planId = "symlink-test",
            createdAtMillis = System.currentTimeMillis(),
            actions = listOf(
                DryRunAction(
                    targetLabel = orphanedWithLink.name,
                    targetPathOrPackage = orphanedWithLink.absolutePath,
                    category = ScanCategory.ORPHANED_DIR,
                    estimatedBytes = 100L,
                    method = CleaningMethod.MANUAL_SAFE_DELETE
                )
            ),
            skippedItems = emptyList(),
            totalEstimatedBytes = 100L,
            usesShizuku = false,
            dryRunReviewed = true
        )

        val report = orchestrator.executeReviewedPlan(
            plan = plan,
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet()
        )

        assertEquals(0, report.succeededCount)
        assertEquals(1, report.failedCount)
        assertTrue(outsideTarget.exists())
        assertTrue(orphanedWithLink.exists())
    }

    @Test
    fun `measures app cache delta before and after SHIZUKU_CACHE_ONLY and SHIZUKU_TRIM_CACHES`() = runTest {
        var cacheCalls = 0
        val orchestrator = createOrchestrator(
            availableSequence = listOf(100_000_000L, 205_000_000L, 205_000_000L, 355_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            onTrimCaches = { true to "Trimmed" },
            onMeasureCaches = { _ ->
                cacheCalls++
                when (cacheCalls) {
                    1 -> mapOf("com.example.a" to 80_000_000L, "com.example.b" to 40_000_000L)
                    2 -> mapOf("com.example.a" to 15_000_000L, "com.example.b" to 0L)
                    3 -> mapOf("com.example.a" to 200_000_000L)
                    else -> mapOf("com.example.a" to 50_000_000L)
                }
            }
        )

        val apps = listOf(
            AppStorageInfo("com.example.a", "A", 10L, 10L, 80_000_000L, false, false, false),
            AppStorageInfo("com.example.b", "B", 10L, 10L, 40_000_000L, false, false, false)
        )
        val appPlan = orchestrator.buildSelectiveAppDryRunPlan(apps, emptySet()).copy(dryRunReviewed = true)
        val appReport = orchestrator.executeReviewedPlan(appPlan, emptySet(), emptySet(), emptySet())
        assertEquals(105_000_000L, appReport.measuredCacheDeltaBytes)

        val trimPlan = orchestrator.buildBulkTrimCachesDryRunPlan(250_000_000L).copy(dryRunReviewed = true)
        val trimReport = orchestrator.executeReviewedPlan(trimPlan, emptySet(), emptySet(), emptySet())
        assertEquals(150_000_000L, trimReport.measuredCacheDeltaBytes)
    }

    @Test
    fun `buildSafeDryRunPlan filters system and small-cache apps from fallback and sorts direct actions first`() {
        val tempFile = File(tempFolder.root, "stale.tmp").apply {
            writeBytes(ByteArray(4096))
            setLastModified(System.currentTimeMillis() - (48L * HOUR_MILLIS))
        }
        val items = listOf(
            ScannedFileItem(
                path = tempFile.absolutePath,
                name = tempFile.name,
                sizeBytes = tempFile.length(),
                lastModifiedMillis = tempFile.lastModified(),
                category = ScanCategory.SAFE_TEMP,
                reason = "Temp"
            )
        )
        val apps = listOf(
            AppStorageInfo("com.android.systemcache", "System App", 10L, 10L, 5_000_000L, isSystemApp = true, isWorkProfileOrManaged = false, isExcluded = false),
            AppStorageInfo("com.example.tiny", "Tiny Cache", 10L, 10L, 512_000L, isSystemApp = false, isWorkProfileOrManaged = false, isExcluded = false),
            AppStorageInfo("com.example.large", "Large Cache", 10L, 10L, 2_097_152L, isSystemApp = false, isWorkProfileOrManaged = false, isExcluded = false),
            AppStorageInfo("com.example.boundary", "Exact 1MB", 10L, 10L, 1_048_576L, isSystemApp = false, isWorkProfileOrManaged = false, isExcluded = false)
        )

        val offlineOrchestrator = createOrchestrator(
            availableSequence = listOf(100_000_000L),
            shizukuState = ShizukuConnectionState.BINDER_NOT_RUNNING
        )
        val safePlan = offlineOrchestrator.buildSafeDryRunPlan(
            apps = apps,
            files = items,
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            includeAppCaches = true
        )

        assertEquals(3, safePlan.actions.size)
        assertEquals(CleaningMethod.DIRECT_SAFE_DELETE, safePlan.actions[0].method)
        assertEquals(tempFile.absolutePath, safePlan.actions[0].targetPathOrPackage)
        assertEquals(CleaningMethod.NATIVE_ANDROID_FALLBACK, safePlan.actions[1].method)
        assertEquals("com.example.large", safePlan.actions[1].targetPathOrPackage)
        assertEquals(CleaningMethod.NATIVE_ANDROID_FALLBACK, safePlan.actions[2].method)
        assertEquals("com.example.boundary", safePlan.actions[2].targetPathOrPackage)
        assertEquals(4096L, safePlan.totalEstimatedBytes)

        // Selective app cleaning remains available for system & <1MB apps on AppsScreen
        val selectivePlan = offlineOrchestrator.buildSelectiveAppDryRunPlan(
            apps = apps,
            excludedPackages = emptySet()
        )
        assertEquals(4, selectivePlan.actions.size)
        assertTrue(selectivePlan.actions.all { it.method == CleaningMethod.NATIVE_ANDROID_FALLBACK })

        // With Shizuku ready, One-Click STILL skips system and <1MB apps, prioritizing DIRECT_SAFE_DELETE before SHIZUKU_CACHE_ONLY
        val shizukuOrchestrator = createOrchestrator(
            availableSequence = listOf(100_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY
        )
        val shizukuPlan = shizukuOrchestrator.buildSafeDryRunPlan(
            apps = apps,
            files = items,
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            includeAppCaches = true
        )
        assertEquals(3, shizukuPlan.actions.size)
        assertEquals(CleaningMethod.DIRECT_SAFE_DELETE, shizukuPlan.actions[0].method)
        assertEquals(CleaningMethod.SHIZUKU_CACHE_ONLY, shizukuPlan.actions[1].method)
        assertEquals("com.example.large", shizukuPlan.actions[1].targetPathOrPackage)
        assertEquals(CleaningMethod.SHIZUKU_CACHE_ONLY, shizukuPlan.actions[2].method)
        assertEquals("com.example.boundary", shizukuPlan.actions[2].targetPathOrPackage)
        assertEquals(2, shizukuPlan.skippedItems.size)
    }

    @Test
    fun `buildSafeDryRunPlan falls back to NATIVE_ANDROID_FALLBACK when cache-only is known blocked`() {
        val apps = listOf(
            AppStorageInfo("com.example.video", "Video", 10L, 10L, 12_000_000L, isSystemApp = false, isWorkProfileOrManaged = false, isExcluded = false)
        )
        val blockedOrchestrator = createOrchestrator(
            availableSequence = listOf(100_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            cacheOnlyKnownBlocked = true
        )
        val plan = blockedOrchestrator.buildSafeDryRunPlan(
            apps = apps,
            files = emptyList(),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            includeAppCaches = true
        )
        assertFalse(plan.usesShizuku)
        assertEquals(1, plan.actions.size)
        assertEquals(CleaningMethod.NATIVE_ANDROID_FALLBACK, plan.actions.single().method)
    }

    @Test
    fun `buildSafeDryRunPlan uses SHIZUKU_TRIM_CACHES when cache-only blocked and trim-caches supported`() {
        val apps = listOf(
            AppStorageInfo("com.android.chrome", "Chrome", 10L, 10L, 666_500_000L, false, false, false)
        )
        val orchestrator = createOrchestrator(
            availableSequence = listOf(10_000_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            cacheOnlyKnownBlocked = true,
            trimCachesSupported = true
        )

        val plan = orchestrator.buildSafeDryRunPlan(
            apps = apps,
            files = emptyList(),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            includeAppCaches = true,
            trimCachesTargetBytes = 12_666_500_000L,
            trimCachesEstimatedBytes = 666_500_000L
        )

        assertTrue(plan.usesShizuku)
        assertEquals(1, plan.actions.size)
        val action = plan.actions.single()
        assertEquals(CleaningMethod.SHIZUKU_TRIM_CACHES, action.method)
        assertEquals("pm trim-caches 12666500000", action.exactCommand)
        assertEquals(666_500_000L, action.estimatedBytes)
        assertEquals(666_500_000L, plan.totalEstimatedBytes)
    }

    @Test
    fun `buildSelectiveAppDryRunPlan cleans external cache via Shizuku and schedules native fallback if internal cache remains`() = runTest {
        val apps = listOf(
            AppStorageInfo("com.android.chrome", "Chrome", 10L, 10L, 666_500_000L, false, false, false)
        )
        var clearedPkg: String? = null
        val orchestrator = createOrchestrator(
            availableSequence = listOf(50_000_000_000L, 50_006_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            cacheOnlyKnownBlocked = true,
            externalCacheSupported = true,
            onClearExternalAppCache = { pkg ->
                clearedPkg = pkg
                true to "EXT_CACHE:files=3;bytes=6000000"
            },
            onMeasureCaches = { _ -> mapOf("com.android.chrome" to 660_000_000L) }
        )

        val plan = orchestrator.buildSelectiveAppDryRunPlan(apps, emptySet())
        assertTrue(plan.usesShizuku)
        assertEquals(1, plan.actions.size)
        assertEquals(CleaningMethod.SHIZUKU_EXTERNAL_CACHE, plan.actions.single().method)

        val report = orchestrator.executeReviewedPlan(
            plan = plan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet()
        )
        assertEquals("com.android.chrome", clearedPkg)
        assertEquals(1, report.succeededCount)
        assertEquals(0, report.failedCount)
        assertEquals(6_000_000L, report.deletedFilesBytes)
        assertEquals(listOf("com.android.chrome"), report.fallbackRequiredPackages)
    }

    @Test
    fun `executeReviewedPlan passes allCachedPackagesForTrimMeasurement during SHIZUKU_TRIM_CACHES`() = runTest {
        val measuredBatches = mutableListOf<Collection<String>>()
        val orchestrator = createOrchestrator(
            availableSequence = listOf(10_000_000_000L, 10_660_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            onTrimCaches = { true to "Success" },
            onMeasureCaches = { pkgs ->
                measuredBatches.add(pkgs.toList())
                if (measuredBatches.size == 1) {
                    mapOf("com.android.chrome" to 666_500_000L, "com.example.music" to 120_000_000L)
                } else {
                    mapOf("com.android.chrome" to 6_500_000L, "com.example.music" to 120_000_000L)
                }
            }
        )

        val trimPlan = orchestrator.buildBulkTrimCachesDryRunPlan(
            targetBytes = 12_000_000_000L,
            estimatedReclaimableBytes = 786_500_000L
        ).copy(dryRunReviewed = true)

        assertEquals(786_500_000L, trimPlan.totalEstimatedBytes)
        val report = orchestrator.executeReviewedPlan(
            plan = trimPlan,
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet(),
            allCachedPackagesForTrimMeasurement = listOf("com.android.chrome", "com.example.music")
        )

        assertEquals(1, report.succeededCount)
        assertEquals(660_000_000L, report.measuredCacheDeltaBytes)
        assertTrue(measuredBatches.all { it.toSet() == setOf("com.android.chrome", "com.example.music") })
    }

    @Test
    fun `buildSafeDryRunPlan combines SHIZUKU_TRIM_CACHES and SHIZUKU_EXTERNAL_CACHE with zero fallbackRequiredPackages`() = runTest {
        val apps = listOf(
            AppStorageInfo("com.android.chrome", "Chrome", 10L, 10L, 600_000_000L, false, false, false),
            AppStorageInfo("com.example.tiny", "Tiny", 10L, 10L, 2_000_000L, false, false, false),
            AppStorageInfo("com.android.camera", "SystemCam", 10L, 10L, 90_000_000L, isSystemApp = true, isWorkProfileOrManaged = false, isExcluded = false)
        )
        val extCleared = mutableListOf<String>()
        val orchestrator = createOrchestrator(
            availableSequence = listOf(50_000_000_000L, 50_020_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            cacheOnlyKnownBlocked = true,
            trimCachesSupported = true,
            externalCacheSupported = true,
            onClearExternalAppCache = { pkg ->
                extCleared.add(pkg)
                true to "EXT_CACHE:files=2;bytes=5000000"
            },
            onTrimCaches = { true to "Success" }
        )

        val plan = orchestrator.buildSafeDryRunPlan(
            apps = apps,
            files = emptyList(),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            includeAppCaches = true,
            trimCachesTargetBytes = 256_000_000_000L,
            trimCachesEstimatedBytes = 692_000_000L
        )

        assertTrue(plan.usesShizuku)
        assertEquals(2, plan.actions.size)
        assertEquals(CleaningMethod.SHIZUKU_EXTERNAL_CACHE, plan.actions[0].method)
        assertEquals("com.android.chrome", plan.actions[0].targetPathOrPackage)
        assertEquals(0L, plan.actions[0].estimatedBytes)
        assertEquals(CleaningMethod.SHIZUKU_TRIM_CACHES, plan.actions[1].method)
        assertEquals(692_000_000L, plan.totalEstimatedBytes)

        val report = orchestrator.executeReviewedPlan(
            plan = plan.copy(dryRunReviewed = true),
            excludedPackages = emptySet(),
            excludedPaths = emptySet(),
            managedProfilePackages = emptySet()
        )
        assertEquals(listOf("com.android.chrome"), extCleared)
        assertEquals(2, report.succeededCount)
        assertEquals(0, report.failedCount)
        assertEquals(5_000_000L, report.deletedFilesBytes)
        assertTrue(report.fallbackRequiredPackages.isEmpty())
    }

    @Test
    fun `executeReviewedPlan circuit breaker stops IPC after two failures or single timeout`() = runTest {
        val apps = listOf(
            AppStorageInfo("com.example.one", "One", 10L, 10L, 5_000_000L, false, false, false),
            AppStorageInfo("com.example.two", "Two", 10L, 10L, 4_000_000L, false, false, false),
            AppStorageInfo("com.example.three", "Three", 10L, 10L, 3_000_000L, false, false, false),
            AppStorageInfo("com.example.four", "Four", 10L, 10L, 2_000_000L, false, false, false)
        )

        var ipcCallsConsecutive = 0
        val twoFailOrchestrator = createOrchestrator(
            availableSequence = listOf(100_000_000L, 100_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            onClearAppCache = { _ ->
                ipcCallsConsecutive++
                false to "Exit 1"
            }
        )
        val planA = twoFailOrchestrator.buildSafeDryRunPlan(apps, emptyList(), emptySet(), emptySet())
            .copy(dryRunReviewed = true)
        val reportA = twoFailOrchestrator.executeReviewedPlan(planA, emptySet(), emptySet(), emptySet())
        assertEquals(2, ipcCallsConsecutive)
        assertEquals(0, reportA.succeededCount)
        assertEquals(4, reportA.failedCount)
        assertEquals(4, reportA.fallbackRequiredPackages.size)
        assertTrue(reportA.logs.any { it.contains("SCHUTZABBRUCH [Shizuku]") })

        var ipcCallsTimeout = 0
        val timeoutOrchestrator = createOrchestrator(
            availableSequence = listOf(100_000_000L, 100_000_000L),
            shizukuState = ShizukuConnectionState.CONNECTED_READY,
            onClearAppCache = { _ ->
                ipcCallsTimeout++
                false to "TIMEOUT:Prozess nach 3s abgebrochen"
            }
        )
        val planB = timeoutOrchestrator.buildSafeDryRunPlan(apps.take(3), emptyList(), emptySet(), emptySet())
            .copy(dryRunReviewed = true)
        val reportB = timeoutOrchestrator.executeReviewedPlan(planB, emptySet(), emptySet(), emptySet())
        assertEquals(1, ipcCallsTimeout)
        assertEquals(3, reportB.failedCount)
        assertEquals(3, reportB.fallbackRequiredPackages.size)
    }

    private fun createOrchestrator(
        availableSequence: List<Long>,
        shizukuState: ShizukuConnectionState = ShizukuConnectionState.CONNECTED_READY,
        cacheOnlyKnownBlocked: Boolean = false,
        trimCachesSupported: Boolean = false,
        externalCacheSupported: Boolean = false,
        onClearAppCache: suspend (String) -> Pair<Boolean, String> = { true to "Success" },
        onClearExternalAppCache: suspend (String) -> Pair<Boolean, String> = { true to "EXT_CACHE:files=0;bytes=0" },
        onTrimCaches: suspend (Long) -> Pair<Boolean, String> = { false to "Nicht unterstützt" },
        onMeasureCaches: (Collection<String>) -> Map<String, Long> = { emptyMap() },
        quarantineHandler: (suspend (File, String) -> Boolean)? = null
    ): CleaningOrchestrator {
        var idx = 0
        val meter = object : StorageMeter {
            override fun availableBytes(): Long {
                val value = availableSequence[idx.coerceAtMost(availableSequence.lastIndex)]
                idx++
                return value
            }
        }
        val gateway = object : CacheCleanerGateway {
            override fun currentShizukuState() = shizukuState
            override fun isCacheOnlyKnownBlocked(): Boolean = cacheOnlyKnownBlocked
            override fun isTrimCachesSupported(): Boolean = trimCachesSupported
            override fun isExternalCacheSupported(): Boolean = externalCacheSupported
            override suspend fun clearAppCacheOnly(
                packageName: String,
                excludedPackages: Set<String>,
                managedProfilePackages: Set<String>
            ): Pair<Boolean, String> = onClearAppCache(packageName)

            override suspend fun clearExternalAppCache(
                packageName: String,
                excludedPackages: Set<String>,
                managedProfilePackages: Set<String>
            ): Pair<Boolean, String> = onClearExternalAppCache(packageName)

            override suspend fun trimSystemCaches(targetBytes: Long): Pair<Boolean, String> =
                onTrimCaches(targetBytes)

            override fun measureAppCaches(packages: Collection<String>): Map<String, Long> =
                onMeasureCaches(packages)
        }
        return CleaningOrchestrator(gateway, meter, tempFolder.root, quarantineHandler)
    }

    private companion object {
        const val HOUR_MILLIS = 60L * 60L * 1000L
        const val DAY_MILLIS = 24L * HOUR_MILLIS
    }
}
