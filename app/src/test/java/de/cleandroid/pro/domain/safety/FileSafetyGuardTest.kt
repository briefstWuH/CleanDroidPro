package de.cleandroid.pro.domain.safety

import de.cleandroid.pro.domain.model.ScanCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSafetyGuardTest {

    private val thirtyDaysMs = 30L * 24L * 60L * 60L * 1000L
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
}
