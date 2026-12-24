package io.github.arcbjorn.chuikanri

import io.github.arcbjorn.chuikanri.store.ErasableFiles
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import io.github.arcbjorn.chuikanri.store.ModelSettings
import io.github.arcbjorn.chuikanri.model.ModelHost
import android.net.Uri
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

    /** Imports the file while another model is in use. [answer] is what the new one says in its test. */
    private suspend fun import(started: () -> Unit = {}, answer: suspend () -> String) {
        val chosen = File(box.cacheDir, "chosen").apply { writeBytes(bytes) }
        File(dir.apply { mkdirs() }, "old.litertlm").writeText("in use")
        val host = ModelHost(box, CoroutineScope(Dispatchers.Default), minFree = 0) { _, _, _, _ -> ScriptedEngine(passes = false) { request -> if (request.jsonSchema == null) "ready" else { started(); answer() } } }
        host.import(Uri.fromFile(chosen), hash, ModelSettings("old.litertlm", "Old", "00")) { }
    }

    @Test fun aModelIsOnlyKeptWhenItPassesItsTest() = runBlocking {
        val failure = runCatching { import { "no idea" } }.exceptionOrNull() as ImportException
        assertEquals(ImportProblem.TEST_FAILED, failure.problem)
        assertEquals(listOf("old.litertlm"), dir.list()!!.toList())
        import { """{"items":[{"kind":"request","summary":"Review PR 7","owner":"self","deadline_text":"today","evidence":[{"id":"n1","quote":"please review PR 7 today"}]}]}""" }
        assertEquals("the old one stays until the choice is saved", 2, dir.list()!!.size)
    }

    /** What the runtime prepares for a model can be large, and nothing else in the app shows it. */
    @Test fun whatWasPreparedForAModelGoesWithIt() {
        val cache = ErasableFiles.modelCache(box)
        val host = ModelHost(box, CoroutineScope(Dispatchers.Default), minFree = 0) { _, _, _, path -> File(path, "prepared").writeText("x"); ScriptedEngine { "ready" } }
        runBlocking {
            for (name in listOf("one.litertlm", "two.litertlm")) {
                File(dir.apply { mkdirs() }, name).writeText("model")
                host.use(ModelSettings(name, "One", "00")) { }
            }
            host.close()
        }
        assertEquals(2, cache.list()!!.size)
        host.clean("two.litertlm")
        assertEquals(listOf("two.litertlm") to listOf("two.litertlm"), dir.list()!!.toList() to cache.list()!!.toList())
        host.clean(null)
        assertEquals(0 to 0, dir.list()!!.size to cache.list()!!.size)
    }

    @Test fun cancellingTheTestRemovesTheModel() = runBlocking {
        val testing = CompletableDeferred<Unit>()
        val job = async(Dispatchers.Default) { import({ testing.complete(Unit) }) { awaitCancellation() } }
        testing.await()
        assertEquals(2, dir.list()!!.size)
        job.cancelAndJoin()
        assertEquals(listOf("old.litertlm"), dir.list()!!.toList())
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
