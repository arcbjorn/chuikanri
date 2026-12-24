package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arcbjorn.chuikanri.model.ImportException
import io.github.arcbjorn.chuikanri.model.ImportProblem
import io.github.arcbjorn.chuikanri.model.ModelImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class ImporterTest {
    private val box = Sandbox()
    private val dir = File(box.noBackupFilesDir, "models")
    private val bytes = "LITERTLM".toByteArray() + ByteArray(2_000_000) { it.toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @After fun clean() = box.close()

    private fun problem(data: ByteArray = bytes, expected: String? = hash, size: Long? = data.size.toLong(), free: Long = Long.MAX_VALUE, open: () -> InputStream = { data.inputStream() }) =
        runBlocking { runCatching { ModelImporter(dir) { free }.stage(size, expected, open) { } }.exceptionOrNull() as? ImportException }?.problem

    @Test fun acceptsAFileThatMatchesTheHashFromItsPublisher() = runBlocking {
        val staged = ModelImporter(dir).stage(bytes.size.toLong(), hash.uppercase(), { bytes.inputStream() }) { }
        assertEquals(hash, staged.sha256)
        assertEquals(listOf(staged.file.name), dir.list()!!.toList())
    }

    @Test fun rejectsEverythingElseAndLeavesNoPartialFile() {
        assertEquals(ImportProblem.UNKNOWN_HASH, problem(expected = null))
        assertEquals(ImportProblem.HASH_MISMATCH, problem(expected = "0".repeat(64)))
        assertEquals(ImportProblem.NOT_LITERTLM, problem(data = ByteArray(2_000_000)))
        assertEquals(ImportProblem.TOO_SMALL, problem(data = "LITERTLM".toByteArray()))
        assertEquals(ImportProblem.TOO_LARGE, problem(size = 9L * 1024 * 1024 * 1024))
        assertEquals(ImportProblem.NO_SPACE, problem(free = 1_000))
        assertEquals(ImportProblem.READ_FAILED, problem(size = bytes.size + 5L))
        assertEquals(ImportProblem.READ_FAILED, problem(open = { throw IOException("gone") }))
        assertTrue(dir.list().orEmpty().isEmpty())
    }

    @Test fun cancellingRemovesThePartialFile() = runBlocking {
        val endless = object : InputStream() {
            private var first = true
            override fun read(): Int = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (first) "LITERTLM".toByteArray().copyInto(b, off) else Thread.sleep(5)
                first = false
                return len
            }
        }
        val job = async(Dispatchers.Default) { ModelImporter(dir).stage(null, hash, { endless }) { } }
        while (!File(dir, "incoming.partial").exists()) kotlinx.coroutines.delay(5)
        job.cancelAndJoin()
        assertTrue(dir.list().orEmpty().isEmpty())
    }
}
