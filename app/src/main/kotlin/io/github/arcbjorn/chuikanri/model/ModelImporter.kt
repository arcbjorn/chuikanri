package io.github.arcbjorn.chuikanri.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

enum class ImportProblem(val text: String) {
    TOO_SMALL("This file is too small to be a model."),
    TOO_LARGE("This file is larger than any supported model."),
    NO_SPACE("There is not enough free space for a copy of the model."),
    NOT_LITERTLM("This is not a .litertlm model file."),
    UNKNOWN_HASH("This file does not match a published model. Enter the SHA-256 from its publisher to import it anyway."),
    HASH_MISMATCH("The file does not match the SHA-256 you entered. It may be damaged or changed."),
    READ_FAILED("The file could not be read to the end."),
    TEST_FAILED("The model did not pass its test, so the previous state was kept."),
}

class ImportException(val problem: ImportProblem) : Exception(problem.name)

data class StagedModel(val file: File, val sha256: String, val known: KnownModel?)

/**
 * Copies a chosen file into private storage and only accepts it when its digest was published or given by
 * the user. A digest we compute ourselves proves that the copy is complete, not that the file is genuine.
 */
class ModelImporter(private val directory: File, private val freeBytes: () -> Long = { directory.usableSpace }) {
    private val partial get() = File(directory, "incoming.partial")

    /** Removes what an interrupted import left behind. */
    fun clean(active: String?) {
        directory.listFiles()?.filter { it.name != active }?.forEach { it.delete() }
    }

    suspend fun stage(size: Long?, expected: String?, open: () -> InputStream, progress: (Long) -> Unit): StagedModel = withContext(Dispatchers.IO) {
        if (size != null && size > ModelCatalog.MAX_BYTES) throw ImportException(ImportProblem.TOO_LARGE)
        directory.mkdirs()
        if (freeBytes() < (size ?: ModelCatalog.MIN_BYTES) + RESERVE) throw ImportException(ImportProblem.NO_SPACE)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            open().use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.readNBytes(buffer, 0, buffer.size)
                        if (n == 0) break
                        if (total == 0L && !buffer.startsWith(ModelCatalog.MAGIC)) throw ImportException(ImportProblem.NOT_LITERTLM)
                        total += n
                        if (total > ModelCatalog.MAX_BYTES) throw ImportException(ImportProblem.TOO_LARGE)
                        if (freeBytes() < RESERVE) throw ImportException(ImportProblem.NO_SPACE)
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        progress(total)
                    }
                    output.fd.sync()
                }
            }
            if (total < ModelCatalog.MIN_BYTES) throw ImportException(ImportProblem.TOO_SMALL)
            if (size != null && size != total) throw ImportException(ImportProblem.READ_FAILED)
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val known = ModelCatalog.byHash(hash)
            when {
                !expected.isNullOrBlank() && !expected.trim().equals(hash, ignoreCase = true) -> throw ImportException(ImportProblem.HASH_MISMATCH)
                expected.isNullOrBlank() && known == null -> throw ImportException(ImportProblem.UNKNOWN_HASH)
            }
            val target = File(directory, "${hash.take(16)}.litertlm")
            if (!partial.renameTo(target)) throw ImportException(ImportProblem.READ_FAILED)
            StagedModel(target, hash, known)
        } catch (e: IOException) {
            throw ImportException(if (freeBytes() < RESERVE) ImportProblem.NO_SPACE else ImportProblem.READ_FAILED)
        } catch (_: SecurityException) {
            throw ImportException(ImportProblem.READ_FAILED)
        } finally {
            partial.delete()
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray) = prefix.indices.all { this[it] == prefix[it] }

    companion object {
        /** Kept free for the database and for the phone itself. */
        const val RESERVE = 512L * 1024 * 1024
    }
}
