package de.cleandroid.pro.domain.scanner

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
    }
}
