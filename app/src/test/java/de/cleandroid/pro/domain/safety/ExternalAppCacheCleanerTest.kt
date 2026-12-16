package de.cleandroid.pro.domain.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ExternalAppCacheCleanerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `deletes cache and code_cache contents while preserving root dirs and files directory`() {
        val dataRoot = tempFolder.newFolder("Android_data")
        val pkgDir = File(dataRoot, "com.example.browser").apply { mkdirs() }
        val cacheDir = File(pkgDir, "cache").apply { mkdirs() }
        val nestedCacheDir = File(cacheDir, "http_cache/v1").apply { mkdirs() }
        val codeCacheDir = File(pkgDir, "code_cache").apply { mkdirs() }
        val filesDir = File(pkgDir, "files").apply { mkdirs() }

        val cachedBlob = File(nestedCacheDir, "entry.bin").apply { writeBytes(ByteArray(4096)) }
        val shaderCache = File(codeCacheDir, "shader.bin").apply { writeBytes(ByteArray(2048)) }
        val userDb = File(filesDir, "database.db").apply { writeText("important user data") }

        val res = ExternalAppCacheCleaner.clearExternalAppCache(
            androidDataRoot = dataRoot,
            packageName = "com.example.browser"
        )

        assertTrue(res.success)
        assertEquals(2, res.deletedFiles)
        assertEquals(6144L, res.deletedBytes)
        assertEquals("EXT_CACHE:files=2;bytes=6144", res.detail)

        assertFalse(cachedBlob.exists())
        assertFalse(nestedCacheDir.exists())
        assertFalse(shaderCache.exists())
        assertTrue(cacheDir.exists() && cacheDir.isDirectory)
        assertTrue(codeCacheDir.exists() && codeCacheDir.isDirectory)
        assertTrue(userDb.exists())
        assertEquals("important user data", userDb.readText())
    }

    @Test
    fun `skips symlinks inside cache directory without touching symlink targets`() {
        val dataRoot = tempFolder.newFolder("Android_data_sym")
        val outsideTarget = File(tempFolder.root, "outside_secret.txt").apply {
            writeText("must survive")
        }
        val cacheDir = File(dataRoot, "com.example.app/cache").apply { mkdirs() }
        val normalCache = File(cacheDir, "temp.dat").apply { writeBytes(ByteArray(1024)) }
        val linkPath = File(cacheDir, "escape.txt").toPath()

        val symlinkCreated = runCatching {
            Files.createSymbolicLink(linkPath, outsideTarget.toPath())
            true
        }.getOrDefault(false)
        assumeTrue("Symlinks not supported in test environment", symlinkCreated)

        val res = ExternalAppCacheCleaner.clearExternalAppCache(
            androidDataRoot = dataRoot,
            packageName = "com.example.app"
        )

        assertTrue(res.success)
        assertEquals(1, res.deletedFiles)
        assertEquals(1024L, res.deletedBytes)
        assertFalse(normalCache.exists())
        assertTrue(outsideTarget.exists())
        assertEquals("must survive", outsideTarget.readText())
    }

    @Test
    fun `denies protected, excluded, and managed profile packages`() {
        val dataRoot = tempFolder.newFolder("Android_data_denied")
        File(dataRoot, "com.android.systemui/cache/keep.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(512))
        }

        val protectedRes = ExternalAppCacheCleaner.clearExternalAppCache(dataRoot, "com.android.systemui")
        assertFalse(protectedRes.success)
        assertTrue(protectedRes.detail.startsWith("DENIED:"))
        assertTrue(File(dataRoot, "com.android.systemui/cache/keep.bin").exists())

        val selfRes = ExternalAppCacheCleaner.clearExternalAppCache(dataRoot, "de.cleandroid.pro")
        assertFalse(selfRes.success)
        assertTrue(selfRes.detail.startsWith("DENIED:"))

        val excludedRes = ExternalAppCacheCleaner.clearExternalAppCache(
            androidDataRoot = dataRoot,
            packageName = "com.example.chat",
            excludedPackages = setOf("com.example.chat")
        )
        assertFalse(excludedRes.success)
        assertTrue(excludedRes.detail.startsWith("DENIED:"))

        val managedRes = ExternalAppCacheCleaner.clearExternalAppCache(
            androidDataRoot = dataRoot,
            packageName = "com.corp.mail",
            managedProfilePackages = setOf("com.corp.mail")
        )
        assertFalse(managedRes.success)
        assertTrue(managedRes.detail.startsWith("DENIED:"))
    }

    @Test
    fun `parses valid and malformed EXT_CACHE output strings safely`() {
        assertEquals(14 to 8_388_608L, ExternalAppCacheCleaner.parseOutput("EXT_CACHE:files=14;bytes=8388608"))
        assertEquals(0 to 0L, ExternalAppCacheCleaner.parseOutput("EXT_CACHE:files=0;bytes=0"))
        assertEquals(0 to 0L, ExternalAppCacheCleaner.parseOutput("unexpected payload"))
    }
}
