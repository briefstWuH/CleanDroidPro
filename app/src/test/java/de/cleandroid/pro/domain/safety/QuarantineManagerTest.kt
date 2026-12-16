package de.cleandroid.pro.domain.safety

import de.cleandroid.pro.data.local.QuarantineItemEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class QuarantineManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeQuarantineStore : QuarantineStore {
        private var nextId = 1L
        private val items = linkedMapOf<Long, QuarantineItemEntity>()

        override suspend fun insert(item: QuarantineItemEntity): Long {
            val id = if (item.id > 0L) item.id else nextId++
            items[id] = item.copy(id = id)
            return id
        }

        override suspend fun deleteById(id: Long) {
            items.remove(id)
        }

        override suspend fun getExpired(nowMillis: Long): List<QuarantineItemEntity> {
            return items.values.filter { it.expiresAtMillis <= nowMillis }.sortedBy { it.expiresAtMillis }
        }

        override suspend fun getAllSnapshot(): List<QuarantineItemEntity> {
            return items.values.sortedByDescending { it.quarantinedAtMillis }
        }
    }

    @Test
    fun `quarantineFile moves regular file to quarantine root and stores metadata`() = runTest {
        val quarantineRoot = File(tempFolder.root, "quarantine")
        val sourceDir = tempFolder.newFolder("downloads")
        val sourceFile = File(sourceDir, "cache_dump.tmp").apply { writeText("temp-payload-123") }
        val store = FakeQuarantineStore()
        val manager = QuarantineManager(quarantineRoot, store)

        val now = 1_700_000_000_000L
        val entity = manager.quarantineFile(
            file = sourceFile,
            category = "SAFE_TEMP",
            retentionDays = 7L,
            nowMillis = now
        )

        assertNotNull(entity)
        val saved = entity!!
        assertTrue(saved.id > 0L)
        assertFalse(sourceFile.exists())
        val quarantinedFile = File(saved.quarantinePath)
        assertTrue(quarantinedFile.exists())
        assertEquals("temp-payload-123", quarantinedFile.readText())
        assertEquals(sourceFile.absolutePath, saved.originalPath)
        assertEquals("cache_dump.tmp", saved.displayName)
        assertEquals(16L, saved.sizeBytes)
        assertEquals("SAFE_TEMP", saved.category)
        assertEquals(now, saved.quarantinedAtMillis)
        assertEquals(now + 7L * 24L * 60L * 60L * 1000L, saved.expiresAtMillis)
        assertEquals(1, store.getAllSnapshot().size)
    }

    @Test
    fun `quarantineFile rejects directories missing files symlinks and files already in quarantine`() = runTest {
        val quarantineRoot = File(tempFolder.root, "quarantine").apply { mkdirs() }
        val store = FakeQuarantineStore()
        val manager = QuarantineManager(quarantineRoot, store)

        val dir = tempFolder.newFolder("some_dir")
        assertNull(manager.quarantineFile(dir, "SAFE_TEMP", 7L))

        val missing = File(tempFolder.root, "does_not_exist.tmp")
        assertNull(manager.quarantineFile(missing, "SAFE_TEMP", 7L))

        val alreadyInQuarantine = File(quarantineRoot, "inside.tmp").apply { writeText("inside") }
        assertNull(manager.quarantineFile(alreadyInQuarantine, "SAFE_TEMP", 7L))
        assertTrue(alreadyInQuarantine.exists())

        val target = File(tempFolder.root, "real_target.txt").apply { writeText("secret") }
        val symlinkFile = File(tempFolder.root, "link_to_target.txt")
        val symlinkCreated = runCatching {
            Files.createSymbolicLink(symlinkFile.toPath(), target.toPath())
            true
        }.getOrDefault(false)
        assumeTrue("Filesystem must support symlinks for symlink rejection test", symlinkCreated)

        assertNull(manager.quarantineFile(symlinkFile, "SAFE_TEMP", 7L))
        assertTrue(target.exists())
        assertTrue(Files.isSymbolicLink(symlinkFile.toPath()))
        assertTrue(store.getAllSnapshot().isEmpty())
    }

    @Test
    fun `restoreItem restores file to original path and removes store record`() = runTest {
        val quarantineRoot = File(tempFolder.root, "quarantine")
        val sourceDir = tempFolder.newFolder("restore_dir")
        val sourceFile = File(sourceDir, "notes.txt").apply { writeText("important-data") }
        val store = FakeQuarantineStore()
        val manager = QuarantineManager(quarantineRoot, store)

        val item = manager.quarantineFile(sourceFile, "UNKNOWN_REVIEW", 7L)!!
        assertFalse(sourceFile.exists())

        val result = manager.restoreItem(item)
        assertTrue(result is QuarantineManager.RestoreResult.Restored)
        assertEquals(sourceFile.absolutePath, (result as QuarantineManager.RestoreResult.Restored).restoredPath)
        assertTrue(sourceFile.exists())
        assertEquals("important-data", sourceFile.readText())
        assertFalse(File(item.quarantinePath).exists())
        assertTrue(store.getAllSnapshot().isEmpty())
    }

    @Test
    fun `restoreItem uses non-colliding suffix when target already exists`() = runTest {
        val quarantineRoot = File(tempFolder.root, "quarantine")
        val sourceDir = tempFolder.newFolder("collision_dir")
        val store = FakeQuarantineStore()
        val manager = QuarantineManager(quarantineRoot, store)

        val firstFile = File(sourceDir, "report.pdf").apply { writeText("quarantined-v1") }
        val item1 = manager.quarantineFile(firstFile, "UNKNOWN_REVIEW", 7L)!!

        // User created a new file at original path while old one was in quarantine
        firstFile.writeText("live-current-data")

        // Also test second collision
        val existingRestored1 = File(sourceDir, "report_restored_1.pdf").apply { writeText("already-restored-1") }
        assertTrue(existingRestored1.exists())

        val result1 = manager.restoreItem(item1)
        assertTrue(result1 is QuarantineManager.RestoreResult.Restored)
        val expectedPath1 = File(sourceDir, "report_restored_2.pdf")
        assertEquals(expectedPath1.absolutePath, (result1 as QuarantineManager.RestoreResult.Restored).restoredPath)
        assertEquals("live-current-data", firstFile.readText())
        assertEquals("already-restored-1", existingRestored1.readText())
        assertEquals("quarantined-v1", expectedPath1.readText())

        // File without extension should restore as <base>_restored_<n> without trailing dot
        val noExtFile = File(sourceDir, "README").apply { writeText("quarantined-readme") }
        val itemNoExt = manager.quarantineFile(noExtFile, "UNKNOWN_REVIEW", 7L)!!
        noExtFile.writeText("new-readme")

        val resultNoExt = manager.restoreItem(itemNoExt)
        assertTrue(resultNoExt is QuarantineManager.RestoreResult.Restored)
        val expectedNoExt = File(sourceDir, "README_restored_1")
        assertEquals(expectedNoExt.absolutePath, (resultNoExt as QuarantineManager.RestoreResult.Restored).restoredPath)
        assertEquals("new-readme", noExtFile.readText())
        assertEquals("quarantined-readme", expectedNoExt.readText())
    }

    @Test
    fun `restoreItem returns Failed when quarantined file is missing`() = runTest {
        val quarantineRoot = File(tempFolder.root, "quarantine").apply { mkdirs() }
        val store = FakeQuarantineStore()
        val manager = QuarantineManager(quarantineRoot, store)

        val missingItem = QuarantineItemEntity(
            id = 42L,
            originalPath = File(tempFolder.root, "missing_orig.txt").absolutePath,
            quarantinePath = File(quarantineRoot, "not_there.txt").absolutePath,
            displayName = "missing_orig.txt",
            sizeBytes = 10L,
            category = "SAFE_TEMP",
            quarantinedAtMillis = 1000L,
            expiresAtMillis = 2000L
        )
        store.insert(missingItem)

        val result = manager.restoreItem(missingItem)
        assertTrue(result is QuarantineManager.RestoreResult.Failed)
    }

    @Test
    fun `purgeItem deletes quarantined file and blocks paths outside quarantineRoot`() = runTest {
        val quarantineRoot = File(tempFolder.root, "quarantine")
        val sourceDir = tempFolder.newFolder("purge_dir")
        val targetFile = File(sourceDir, "old.tmp").apply { writeText("old-temp") }
        val store = FakeQuarantineStore()
        val manager = QuarantineManager(quarantineRoot, store)

        val item = manager.quarantineFile(targetFile, "SAFE_TEMP", 7L)!!
        assertTrue(manager.purgeItem(item))
        assertFalse(File(item.quarantinePath).exists())
        assertTrue(store.getAllSnapshot().isEmpty())

        val outsideFile = File(sourceDir, "do_not_delete.txt").apply { writeText("keep-me") }
        val forgedItem = QuarantineItemEntity(
            id = 99L,
            originalPath = outsideFile.absolutePath,
            quarantinePath = outsideFile.absolutePath,
            displayName = outsideFile.name,
            sizeBytes = outsideFile.length(),
            category = "SAFE_TEMP",
            quarantinedAtMillis = 1000L,
            expiresAtMillis = 2000L
        )
        store.insert(forgedItem)
        assertFalse(manager.purgeItem(forgedItem))
        assertTrue(outsideFile.exists())
        assertEquals(1, store.getAllSnapshot().size)
    }

    @Test
    fun `purgeExpired removes only expired items and keeps active ones`() = runTest {
        val quarantineRoot = File(tempFolder.root, "quarantine")
        val sourceDir = tempFolder.newFolder("expiry_dir")
        val store = FakeQuarantineStore()
        val manager = QuarantineManager(quarantineRoot, store)

        val t0 = 1_700_000_000_000L
        val dayMs = 24L * 60L * 60L * 1000L

        val expiredFile1 = File(sourceDir, "old1.tmp").apply { writeText("1") }
        val expiredFile2 = File(sourceDir, "old2.tmp").apply { writeText("2") }
        val activeFile = File(sourceDir, "fresh.tmp").apply { writeText("3") }

        val q1 = manager.quarantineFile(expiredFile1, "SAFE_TEMP", retentionDays = 3L, nowMillis = t0)!!
        val q2 = manager.quarantineFile(expiredFile2, "SAFE_TEMP", retentionDays = 5L, nowMillis = t0)!!
        val q3 = manager.quarantineFile(activeFile, "SAFE_TEMP", retentionDays = 10L, nowMillis = t0)!!

        val purgedCount = manager.purgeExpired(nowMillis = t0 + 6L * dayMs)
        assertEquals(2, purgedCount)
        assertFalse(File(q1.quarantinePath).exists())
        assertFalse(File(q2.quarantinePath).exists())
        assertTrue(File(q3.quarantinePath).exists())

        val remaining = store.getAllSnapshot()
        assertEquals(1, remaining.size)
        assertEquals(q3.id, remaining.first().id)
    }
}
