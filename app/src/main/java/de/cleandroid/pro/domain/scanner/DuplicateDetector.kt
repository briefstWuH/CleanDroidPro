package de.cleandroid.pro.domain.scanner

import de.cleandroid.pro.domain.model.DuplicateGroup
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Two-stage exact duplicate detector:
 * 1. Groups files by exact byte length (ignoring empty files).
 * 2. Computes full streaming SHA-256 digest (64 KB buffer) only for size-collision candidates.
 * All detected duplicate groups are strictly marked for manual user review.
 */
object DuplicateDetector {

    private const val BUFFER_SIZE = 64 * 1024

    suspend fun findDuplicates(
        files: List<File>,
        minSizeBytes: Long = 1024L,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null
    ): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val candidatesBySize = files
            .asSequence()
            .filter { it.isFile && it.canRead() && it.length() >= minSizeBytes }
            .groupBy { it.length() }
            .filterValues { it.size > 1 }

        val candidateFiles = candidatesBySize.values.flatten()
        if (candidateFiles.isEmpty()) return@withContext emptyList()

        val groupsByHash = LinkedHashMap<String, MutableList<ScannedFileItem>>()
        var processed = 0
        val total = candidateFiles.size

        for (file in candidateFiles) {
            coroutineContext.ensureActive()
            val hash = runCatching { computeSha256(file) }.getOrNull()
            processed++
            onProgress?.invoke(processed, total)

            if (hash != null) {
                val item = ScannedFileItem(
                    path = file.absolutePath,
                    name = file.name,
                    sizeBytes = file.length(),
                    lastModifiedMillis = file.lastModified(),
                    category = ScanCategory.DUPLICATE_FILE,
                    reason = "Identischer SHA-256 Hash – manuelle Auswahl vor Löschung erforderlich.",
                    sha256 = hash,
                    isProtected = false,
                    isExcluded = false
                )
                groupsByHash.getOrPut(hash) { mutableListOf() }.add(item)
            }
        }

        groupsByHash.entries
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
