package de.cleandroid.pro.domain.safety

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import de.cleandroid.pro.data.local.QuarantineDao
import de.cleandroid.pro.data.local.QuarantineItemEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

interface QuarantineStore {
    suspend fun insert(item: QuarantineItemEntity): Long
    suspend fun deleteById(id: Long)
    suspend fun getExpired(nowMillis: Long): List<QuarantineItemEntity>
    suspend fun getAllSnapshot(): List<QuarantineItemEntity>
}

class DaoQuarantineStore(private val dao: QuarantineDao) : QuarantineStore {
    override suspend fun insert(item: QuarantineItemEntity): Long = dao.insert(item)
    override suspend fun deleteById(id: Long) = dao.deleteById(id)
    override suspend fun getExpired(nowMillis: Long): List<QuarantineItemEntity> = dao.getExpired(nowMillis)
    override suspend fun getAllSnapshot(): List<QuarantineItemEntity> = dao.getAllSnapshot()
}

/**
 * Manages temporary local trash/quarantine storage so files can be restored safely
 * before permanent expiration purge.
 */
class QuarantineManager(
    private val quarantineRoot: File,
    private val store: QuarantineStore
) {

    sealed class RestoreResult {
        data class Restored(val restoredPath: String) : RestoreResult()
        data class Failed(val reason: String) : RestoreResult()
    }

    suspend fun quarantineFile(
        file: File,
        category: String,
        retentionDays: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): QuarantineItemEntity? = withContext(Dispatchers.IO) {
        val sourcePath = file.toPath()
        if (!file.exists() || Files.isSymbolicLink(sourcePath) || !Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS)) {
            return@withContext null
        }

        if (!ensureRootReady()) return@withContext null

        val canonicalRoot = runCatching { quarantineRoot.canonicalFile }.getOrNull() ?: return@withContext null
        val canonicalSource = runCatching { file.canonicalFile }.getOrNull() ?: return@withContext null
        if (canonicalSource.toPath().startsWith(canonicalRoot.toPath())) {
            return@withContext null
        }

        val sizeBytes = file.length()
        val originalPath = file.absolutePath
        val displayName = file.name
        val destFile = allocateQuarantineDestination(canonicalRoot, displayName) ?: return@withContext null

        if (!moveSafely(file, destFile)) {
            return@withContext null
        }

        val effectiveRetentionDays = retentionDays.coerceAtLeast(0L)
        val expiresAtMillis = nowMillis + effectiveRetentionDays * MILLIS_PER_DAY
        val entity = QuarantineItemEntity(
            originalPath = originalPath,
            quarantinePath = destFile.absolutePath,
            displayName = displayName,
            sizeBytes = sizeBytes,
            category = category,
            quarantinedAtMillis = nowMillis,
            expiresAtMillis = expiresAtMillis
        )

        try {
            val id = store.insert(entity)
            entity.copy(id = id)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            // Best-effort rollback so file is not orphaned without a DB record
            moveSafely(destFile, file)
            null
        }
    }

    suspend fun restoreItem(item: QuarantineItemEntity): RestoreResult = withContext(Dispatchers.IO) {
        val quarantinedFile = File(item.quarantinePath)
        val canonicalRoot = runCatching { quarantineRoot.canonicalFile }.getOrNull()
            ?: return@withContext RestoreResult.Failed("Quarantäne-Wurzelverzeichnis nicht verfügbar.")

        if (!isValidQuarantineFile(quarantinedFile, canonicalRoot)) {
            return@withContext RestoreResult.Failed("Quarantäne-Datei existiert nicht oder ist ungültig: ${item.quarantinePath}")
        }

        val rawOriginal = item.originalPath.trim()
        if (rawOriginal.isEmpty() || rawOriginal.contains('\u0000') || rawOriginal.contains("..")) {
            return@withContext RestoreResult.Failed("Ungültiger Zielpfad für Wiederherstellung.")
        }

        val originalTarget = File(rawOriginal)
        val parentDir = originalTarget.parentFile
            ?: return@withContext RestoreResult.Failed("Zielverzeichnis konnte nicht ermittelt werden.")

        if (!parentDir.exists() && !parentDir.mkdirs()) {
            return@withContext RestoreResult.Failed("Zielverzeichnis konnte nicht erstellt werden: ${parentDir.absolutePath}")
        }
        if (!parentDir.isDirectory || Files.isSymbolicLink(parentDir.toPath())) {
            return@withContext RestoreResult.Failed("Zielverzeichnis ist ungültig oder ein Symlink: ${parentDir.absolutePath}")
        }

        val resolvedTarget = resolveNonCollidingRestoreTarget(originalTarget, parentDir)
        if (!moveSafely(quarantinedFile, resolvedTarget)) {
            return@withContext RestoreResult.Failed("Datei konnte nicht wiederhergestellt werden: ${resolvedTarget.absolutePath}")
        }

        store.deleteById(item.id)
        RestoreResult.Restored(resolvedTarget.absolutePath)
    }

    suspend fun purgeItem(item: QuarantineItemEntity): Boolean = withContext(Dispatchers.IO) {
        val file = File(item.quarantinePath)
        val canonicalRoot = runCatching { quarantineRoot.canonicalFile }.getOrNull() ?: return@withContext false
        val insideRoot = runCatching {
            val canonicalTarget = file.canonicalFile.toPath()
            canonicalTarget.startsWith(canonicalRoot.toPath()) && canonicalTarget != canonicalRoot.toPath()
        }.getOrDefault(false)
        if (!insideRoot) {
            return@withContext false
        }

        if (file.exists() || Files.isSymbolicLink(file.toPath())) {
            if (!isValidQuarantineFile(file, canonicalRoot)) {
                return@withContext false
            }
            if (!file.delete() && file.exists()) {
                return@withContext false
            }
        }

        store.deleteById(item.id)
        true
    }

    suspend fun purgeExpired(nowMillis: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val expired = store.getExpired(nowMillis)
        var purged = 0
        for (item in expired) {
            if (purgeItem(item)) {
                purged++
            }
        }
        purged
    }

    fun resolveMediaStoreUris(context: Context, files: List<File>): Pair<List<Uri>, List<File>> {
        if (files.isEmpty()) return emptyList<Uri>() to emptyList()

        val collectionUri = MediaStore.Files.getContentUri("external")
        val pathToUri = mutableMapOf<String, Uri>()
        val lookupPaths = files
            .flatMap { file ->
                listOfNotNull(
                    file.absolutePath,
                    runCatching { file.canonicalPath }.getOrNull()
                )
            }
            .distinct()

        lookupPaths.chunked(SQL_IN_BATCH_SIZE).forEach { batch ->
            val placeholders = batch.joinToString(",") { "?" }
            val selection = "${MediaStore.MediaColumns.DATA} IN ($placeholders)"
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATA,
                MediaStore.Files.FileColumns.MEDIA_TYPE
            )

            runCatching {
                context.contentResolver.query(
                    collectionUri,
                    projection,
                    selection,
                    batch.toTypedArray(),
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    val mediaTypeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
                    if (idIdx < 0 || dataIdx < 0) return@use

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val dataPath = cursor.getString(dataIdx) ?: continue
                        val mediaType = if (mediaTypeIdx >= 0) {
                            cursor.getInt(mediaTypeIdx)
                        } else {
                            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                        }
                        val baseUri = when (mediaType) {
                            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                            MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                            MediaStore.Files.FileColumns.MEDIA_TYPE_NONE -> null
                            else -> collectionUri
                        } ?: continue

                        val uri = ContentUris.withAppendedId(baseUri, id)
                        pathToUri.putIfAbsent(dataPath, uri)
                    }
                }
            }
        }

        val mediaUris = mutableListOf<Uri>()
        val nonMediaFiles = mutableListOf<File>()
        for (file in files) {
            val matchedUri = pathToUri[file.absolutePath]
                ?: runCatching { pathToUri[file.canonicalPath] }.getOrNull()
            if (matchedUri != null) {
                mediaUris.add(matchedUri)
            } else {
                nonMediaFiles.add(file)
            }
        }
        return mediaUris to nonMediaFiles
    }

    private fun ensureRootReady(): Boolean {
        return runCatching {
            if (!quarantineRoot.exists()) {
                Files.createDirectories(quarantineRoot.toPath())
            }
            quarantineRoot.isDirectory && !Files.isSymbolicLink(quarantineRoot.toPath())
        }.getOrDefault(false)
    }

    private fun allocateQuarantineDestination(canonicalRoot: File, originalName: String): File? {
        val safeName = originalName
            .replace('/', '_')
            .replace('\\', '_')
            .replace("..", "_")
            .ifBlank { "quarantined_file" }
        repeat(5) {
            val candidate = File(canonicalRoot, "${UUID.randomUUID()}_$safeName")
            val candidateCanonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return@repeat
            if (!candidate.exists() && candidateCanonical.toPath().startsWith(canonicalRoot.toPath())) {
                return candidate
            }
        }
        return null
    }

    private fun isValidQuarantineFile(file: File, canonicalRoot: File): Boolean {
        return runCatching {
            val path = file.toPath()
            if (!file.exists() || Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return false
            }
            val canonicalFile = file.canonicalFile.toPath()
            canonicalFile.startsWith(canonicalRoot.toPath()) && canonicalFile != canonicalRoot.toPath()
        }.getOrDefault(false)
    }

    private fun resolveNonCollidingRestoreTarget(originalTarget: File, parentDir: File): File {
        if (!originalTarget.exists() && !Files.isSymbolicLink(originalTarget.toPath())) {
            return originalTarget
        }
        val fileName = originalTarget.name
        val dotIndex = fileName.lastIndexOf('.')
        val hasExtension = dotIndex > 0 && dotIndex < fileName.length - 1
        val base = if (hasExtension) fileName.substring(0, dotIndex) else fileName
        val ext = if (hasExtension) fileName.substring(dotIndex + 1) else ""

        var index = 1
        while (true) {
            val candidateName = if (hasExtension) {
                "${base}_restored_${index}.${ext}"
            } else {
                "${base}_restored_${index}"
            }
            val candidate = File(parentDir, candidateName)
            if (!candidate.exists() && !Files.isSymbolicLink(candidate.toPath())) {
                return candidate
            }
            index++
        }
    }

    private fun moveSafely(source: File, destination: File): Boolean {
        if (destination.exists() || Files.isSymbolicLink(destination.toPath())) {
            return false
        }
        val movedDirect = runCatching {
            Files.move(source.toPath(), destination.toPath())
            true
        }.getOrDefault(false)
        if (movedDirect) return true

        // Cross-filesystem fallback: copy, verify byte count, then delete original; cleanup copy on failure
        return try {
            val expectedSize = source.length()
            Files.copy(source.toPath(), destination.toPath())
            if (!destination.exists() || destination.length() != expectedSize) {
                destination.delete()
                return false
            }
            if (!source.delete() && source.exists()) {
                destination.delete()
                return false
            }
            true
        } catch (_: Exception) {
            destination.delete()
            false
        }
    }

    companion object {
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        private const val SQL_IN_BATCH_SIZE = 100

        fun create(context: Context, dao: QuarantineDao): QuarantineManager {
            val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
            return QuarantineManager(
                quarantineRoot = File(baseDir, "quarantine"),
                store = DaoQuarantineStore(dao)
            )
        }
    }
}
