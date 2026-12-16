package de.cleandroid.pro.domain.scanner

import de.cleandroid.pro.domain.model.ScanCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DuplicateDetectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `detects exact SHA-256 duplicates and ignores distinct files of equal size`() = runTest {
        val payloadA = ByteArray(4096) { 0x41 }
        val payloadB = ByteArray(4096) { 0x42 }

        val file1 = tempFolder.newFile("copy_1.bin").apply { writeBytes(payloadA) }
        val file2 = tempFolder.newFile("copy_2.bin").apply { writeBytes(payloadA) }
        val distinctSameSize = tempFolder.newFile("different.bin").apply { writeBytes(payloadB) }
        val uniqueSmall = tempFolder.newFile("unique.bin").apply { writeBytes(ByteArray(2048) { 0x10 }) }

        val groups = DuplicateDetector.findDuplicates(
            files = listOf(file1, file2, distinctSameSize, uniqueSmall),
            minSizeBytes = 1024L
        )

        assertEquals(1, groups.size)
        assertEquals(2, groups.first().files.size)
        assertEquals(4096L, groups.first().potentialSavingsBytes)
        assertTrue(groups.first().sha256.length == 64)
        assertTrue(groups.first().files.all {
            it.category == ScanCategory.DUPLICATE_FILE && !it.eligibleForSafeAutoClean
        })
    }

    @Test
    fun `distinguishes large files with identical head and tail but differing middle bytes`() = runTest {
        val size = 64 * 1024
        val basePayload = ByteArray(size) { 0x33 }
        val middleModifiedPayload = basePayload.copyOf().apply {
            this[32 * 1024] = 0x77
        }

        val fileA = tempFolder.newFile("large_a.bin").apply { writeBytes(basePayload) }
        val fileB = tempFolder.newFile("large_b.bin").apply { writeBytes(middleModifiedPayload) }

        // Stage 2 partial hash (first 8 KB + last 8 KB) collides intentionally
        assertEquals(
            DuplicateDetector.computePartialHash(fileA),
            DuplicateDetector.computePartialHash(fileB)
        )
        // Stage 3 full SHA-256 distinguishes them
        assertNotEquals(
            DuplicateDetector.computeSha256(fileA),
            DuplicateDetector.computeSha256(fileB)
        )

        val groups = DuplicateDetector.findDuplicates(listOf(fileA, fileB), minSizeBytes = 1024L)
        assertTrue(groups.isEmpty())
    }

    @Test
    fun `rejects large files differing in first or last 8 KB during partial hash stage`() = runTest {
        val size = 32 * 1024
        val basePayload = ByteArray(size) { 0x11 }
        val headModified = basePayload.copyOf().apply { this[100] = 0x22 }
        val tailModified = basePayload.copyOf().apply { this[size - 100] = 0x44 }

        val fileBase = tempFolder.newFile("base.bin").apply { writeBytes(basePayload) }
        val fileHead = tempFolder.newFile("head.bin").apply { writeBytes(headModified) }
        val fileTail = tempFolder.newFile("tail.bin").apply { writeBytes(tailModified) }

        val basePartial = DuplicateDetector.computePartialHash(fileBase)
        assertNotEquals(basePartial, DuplicateDetector.computePartialHash(fileHead))
        assertNotEquals(basePartial, DuplicateDetector.computePartialHash(fileTail))

        val groups = DuplicateDetector.findDuplicates(listOf(fileBase, fileHead, fileTail), minSizeBytes = 1024L)
        assertTrue(groups.isEmpty())
    }

    @Test
    fun `computes full hash directly at 16 KB boundary and detects large duplicates sorted by mtime and savings`() = runTest {
        val exact16Kb = ByteArray(16 * 1024) { 0x55 }
        val exact16KbDiffMid = exact16Kb.copyOf().apply { this[9000] = 0x66 }
        val smallA = tempFolder.newFile("16k_a.bin").apply {
            writeBytes(exact16Kb)
            setLastModified(2_000_000L)
        }
        val smallB = tempFolder.newFile("16k_b.bin").apply {
            writeBytes(exact16Kb)
            setLastModified(1_000_000L)
        }
        val smallDiff = tempFolder.newFile("16k_diff.bin").apply { writeBytes(exact16KbDiffMid) }

        assertEquals(DuplicateDetector.computeSha256(smallA), DuplicateDetector.computePartialHash(smallA))
        assertNotEquals(DuplicateDetector.computePartialHash(smallA), DuplicateDetector.computePartialHash(smallDiff))

        val largePayload = ByteArray(48 * 1024) { (it % 251).toByte() }
        val largeA = tempFolder.newFile("48k_a.bin").apply {
            writeBytes(largePayload)
            setLastModified(5_000_000L)
        }
        val largeB = tempFolder.newFile("48k_b.bin").apply {
            writeBytes(largePayload)
            setLastModified(3_000_000L)
        }
        val belowMin = tempFolder.newFile("tiny_a.bin").apply { writeBytes(ByteArray(512) { 0x01 }) }
        val belowMinCopy = tempFolder.newFile("tiny_b.bin").apply { writeBytes(ByteArray(512) { 0x01 }) }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val groups = DuplicateDetector.findDuplicates(
            files = listOf(smallA, smallB, smallDiff, largeA, largeB, belowMin, belowMinCopy),
            minSizeBytes = 1024L
        ) { processed, total ->
            progressEvents.add(processed to total)
        }

        assertEquals(2, groups.size)
        // Sorted descending by potentialSavingsBytes: 48 KB group first, then 16 KB group
        assertEquals(48L * 1024L, groups[0].potentialSavingsBytes)
        assertEquals(16L * 1024L, groups[1].potentialSavingsBytes)
        assertEquals(DuplicateDetector.computeSha256(largeA), groups[0].sha256)
        assertEquals("48k_b.bin", groups[0].files[0].name)
        assertEquals("16k_b.bin", groups[1].files[0].name)
        assertFalse(groups[0].files[0].eligibleForSafeAutoClean)

        assertTrue(progressEvents.isNotEmpty())
        assertEquals(5 to 5, progressEvents.last())
        assertTrue(progressEvents.all { (processed, total) -> processed in 1..total })
    }
}
