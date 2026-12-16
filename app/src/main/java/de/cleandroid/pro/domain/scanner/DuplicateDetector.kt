package de.cleandroid.pro.domain.scanner

import de.cleandroid.pro.domain.model.DuplicateGroup
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Three-stage exact duplicate detector:
 * 1. Groups files by exact byte length (>= minSizeBytes).
 * 2. Computes fast partial hash (first 8 KB + last 8 KB via RandomAccessFile for > 16 KB, full hash for <= 16 KB).
 * 3. Computes full streaming SHA-256 digest (64 KB buffer) only for partial-hash collision candidates.
 * All detected duplicate groups are strictly marked for manual user review.
 */
object DuplicateDetector {

    private const val BUFFER_SIZE = 64 * 1024
    private const val PARTIAL_CHUNK_BYTES = 8 * 1024
    private const val PARTIAL_THRESHOLD_BYTES = 16L * 1024L
    private const val MAX_FULL_HASH_FILE_BYTES = 256L * 1024L * 1024L

    suspend fun findDuplicates(
        files: List<File>,
        minSizeBytes: Long = 1024L,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null
    ): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val candidatesBySize = files
            .asSequence()
            .filter {
                it.isFile &&
                    it.canRead() &&
                    it.length() in minSizeBytes..MAX_FULL_HASH_FILE_BYTES
            }
            .groupBy { it.length() }
            .filterValues { it.size > 1 }

        if (candidatesBySize.isEmpty()) return@withContext emptyList()

        val total = candidatesBySize.values.sumOf { it.size }
        var processed = 0
        val groupsByFullHash = LinkedHashMap<String, MutableList<ScannedFileItem>>()

        for ((fileSize, sizeGroup) in candidatesBySize) {
            val partialGroups = LinkedHashMap<String, MutableList<File>>()
            for (file in sizeGroup) {
                coroutineContext.ensureActive()
                val partialHash = runCatching { computePartialHash(file) }.getOrNull()
                if (partialHash != null) {
                    partialGroups.getOrPut(partialHash) { mutableListOf() }.add(file)
                } else {
                    processed++
                    onProgress?.invoke(processed, total)
                    if (processed % 20 == 0) yield()
                }
            }

            for ((partialHash, partialCollisions) in partialGroups) {
                if (partialCollisions.size <= 1) {
                    processed += partialCollisions.size
                    onProgress?.invoke(processed, total)
                    if (processed % 20 == 0) yield()
                    continue
                }

                for (file in partialCollisions) {
                    coroutineContext.ensureActive()
                    val fullHash = if (fileSize <= PARTIAL_THRESHOLD_BYTES) {
                        partialHash
                    } else {
                        runCatching { computeSha256(file) }.getOrNull()
                    }
                    processed++
                    onProgress?.invoke(processed, total)
                    if (processed % 20 == 0) yield()

                    if (fullHash != null) {
                        val item = ScannedFileItem(
                            path = file.absolutePath,
                            name = file.name,
                            sizeBytes = file.length(),
                            lastModifiedMillis = file.lastModified(),
                            category = ScanCategory.DUPLICATE_FILE,
                            reason = "Identischer SHA-256 Hash – manuelle Auswahl vor Löschung erforderlich.",
                            sha256 = fullHash,
                            isProtected = false,
                            isExcluded = false
                        )
                        groupsByFullHash.getOrPut(fullHash) { mutableListOf() }.add(item)
                    }
                }
            }
        }

        groupsByFullHash.entries
            .filter { it.value.size > 1 }
            .map { (hash, items) ->
                val sorted = items.sortedBy { it.lastModifiedMillis }
                DuplicateGroup(
                    sha256 = hash,
                    fileSizeBytes = sorted.first().sizeBytes,
                    files = sorted
                )
            }
            .sortedByDescending { it.potentialSavingsBytes }
    }

    fun computePartialHash(file: File): String {
        val length = file.length()
        if (length <= PARTIAL_THRESHOLD_BYTES) {
            return computeSha256(file)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val head = ByteArray(PARTIAL_CHUNK_BYTES)
        val tail = ByteArray(PARTIAL_CHUNK_BYTES)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(0L)
            raf.readFully(head)
            raf.seek(length - PARTIAL_CHUNK_BYTES)
            raf.readFully(tail)
        }
        digest.update(head)
        digest.update(tail)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
