package io.github.arcbjorn.chuikanri.model

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.EngineError
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.Generation
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.LocalInferenceEngine
import io.github.arcbjorn.chuikanri.core.inference.Prompts
import io.github.arcbjorn.chuikanri.core.inference.Schemas
import io.github.arcbjorn.chuikanri.core.inference.StrictJson
import io.github.arcbjorn.chuikanri.store.ErasableFiles
import io.github.arcbjorn.chuikanri.store.ModelSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

data class ModelStatus(val loaded: Boolean = false, val backend: ComputeBackend? = null, val lastError: EngineError? = null, val gpuFailed: Boolean = false)

fun interface EngineLoader {
    suspend fun load(path: String, name: String, backend: ComputeBackend, cacheDir: String): LocalInferenceEngine

    /** Returns when nothing of a closed model is left. */
    suspend fun settled() {}
}

/** Holds at most one loaded model and lets one caller use it at a time. Releases it when idle. */
class ModelHost(private val context: Context, private val scope: CoroutineScope, private val minFree: Long = MIN_FREE_BYTES, private val loader: EngineLoader) {
    private val mutex = Mutex()
    private var engine: LocalInferenceEngine? = null
    private var loadedPath: String? = null
    private var release: Job? = null
    /** Files that passed the whole test on the GPU since the app started. */
    private val proven = HashSet<String>()
    private val mutable = MutableStateFlow(ModelStatus())
    val status: StateFlow<ModelStatus> = mutable
    val busy: Boolean get() = mutex.isLocked
    val importer = ModelImporter(ErasableFiles.models(context))

    /** Deletes every model except [active], with what the runtime has prepared for it, and whatever an interrupted import left. */
    fun clean(active: String?) {
        importer.clean(active)
        ErasableFiles.modelCache(context).listFiles()?.filter { it.name != active }?.forEach { it.deleteRecursively() }
    }

    fun file(settings: ModelSettings): File? = settings.file?.let { File(ErasableFiles.models(context), it) }?.takeIf { it.isFile }

    /** @throws EngineException when no usable backend is left. */
    suspend fun <T> use(settings: ModelSettings, block: suspend (LocalInferenceEngine) -> T): T = mutex.withLock {
        release?.cancel()
        val file = file(settings) ?: throw fail(EngineException(EngineError.NO_MODEL))
        try {
            block(ensure(file, settings.name ?: "Imported model", settings.preferCpu))
        } catch (e: EngineException) {
            // It needs less memory on the CPU and no driver, so that is worth a try before giving up.
            if (engine?.let { !it.alive && it.backend == ComputeBackend.GPU } == true) mutable.value = mutable.value.copy(gpuFailed = true)
            throw fail(e)
        } finally {
            if (engine?.alive == false) unload()
            release = scope.launch {
                delay(IDLE_MILLIS)
                close()
            }
        }
    }

    private suspend fun ensure(file: File, name: String, preferCpu: Boolean): LocalInferenceEngine {
        engine?.let { if (it.alive && loadedPath == file.path && !(preferCpu && it.backend == ComputeBackend.GPU)) return it }
        unload()
        if (!hasMemory()) throw EngineException(EngineError.OUT_OF_MEMORY)
        // One for each file, so that it can go together with its model.
        val cache = File(ErasableFiles.modelCache(context), file.name).apply { mkdirs() }.path
        val gpuBroken = mutable.value.gpuFailed
        val order = if (preferCpu || gpuBroken) listOf(ComputeBackend.CPU) else listOf(ComputeBackend.GPU, ComputeBackend.CPU)
        var last = EngineException(EngineError.LOAD_FAILED)
        for (backend in order) {
            try {
                val loaded = loader.load(file.path, name, backend, cache)
                // Some drivers load and then cannot generate. Find out now, with text that is not the user's.
                if (backend == ComputeBackend.GPU) probe(loaded, file.path)
                engine = loaded
                loadedPath = file.path
                mutable.value = ModelStatus(loaded = true, backend = backend, gpuFailed = gpuBroken || backend == ComputeBackend.CPU && order.size > 1)
                return loaded
            } catch (e: EngineException) {
                last = e
            }
        }
        throw last
    }

    /** Some drivers do not fail but give wrong letters and digits, so the first time the answer has to be right. */
    private suspend fun probe(engine: LocalInferenceEngine, path: String) {
        try {
            if (path in proven) engine.generate(GenerationRequest("Answer with one word.", "Say ready.", null, 8, 30_000))
            else if (selfTest(engine)) proven += path
            else throw EngineException(EngineError.GENERATION_FAILED)
        } catch (e: Exception) {
            engine.close()
            throw e
        }
    }

    suspend fun close() = mutex.withLock {
        unload()
        loader.settled()
    }

    private fun unload() {
        engine?.close()
        engine = null
        loadedPath = null
        mutable.value = mutable.value.copy(loaded = false)
    }

    /** Forgets a failed GPU, for example after a model or system update. */
    fun retryGpu() {
        proven.clear()
        mutable.value = mutable.value.copy(gpuFailed = false, lastError = null)
    }

    /** For errors that did not end the whole run, so that they are not hidden either. */
    fun note(error: EngineError) {
        mutable.value = mutable.value.copy(lastError = error)
    }

    private fun fail(e: EngineException): EngineException = e.also { note(it.error) }

    private fun hasMemory(): Boolean {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return !info.lowMemory && info.availMem > minFree
    }

    /**
     * Copies, checks and tests a model before it replaces the current one. Any failure leaves the current
     * model in place. The files of the one before stay until the caller has saved the new choice.
     */
    suspend fun import(uri: Uri, expected: String?, current: ModelSettings, progress: (Float?) -> Unit): ModelSettings {
        val resolver = context.contentResolver
        val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
        val staged = importer.stage(size, expected, { resolver.openInputStream(uri) ?: throw FileNotFoundException() }) { done ->
            progress(size?.let { done.toFloat() / it })
        }
        progress(null)
        val candidate = ModelSettings(staged.file.name, staged.known?.name ?: "Custom model", staged.sha256, current.preferCpu)
        var passed = false
        try {
            retryGpu()
            // On the GPU it already passed, or the CPU would be in use.
            passed = use(candidate) { it.backend == ComputeBackend.GPU || selfTest(it) }
        } catch (_: EngineException) {
            // Says the same as a wrong answer: this file is of no use here.
        } finally {
            // Also when the user cancels. Gigabytes that nobody can see or remove must not stay behind.
            if (!passed && candidate.file != current.file) withContext(NonCancellable) {
                close()
                staged.file.delete()
                File(ErasableFiles.modelCache(context), staged.file.name).deleteRecursively()
            }
        }
        if (!passed) throw ImportException(ImportProblem.TEST_FAILED)
        return candidate
    }

    /** One synthetic extraction. A model that cannot produce the schema or copy a sentence is of no use here. */
    private suspend fun selfTest(engine: LocalInferenceEngine): Boolean {
        val input = """{"user_aliases":["Ada"],"conversation_type":"direct message to the user","records":[{"id":"n1","from":"Test","text":"$SELF_TEST"}]}"""
        val result: Generation = engine.generate(GenerationRequest(Prompts.EXTRACTION_SYSTEM, input, Schemas.EXTRACTION, 300, 120_000))
        return StrictJson.extraction(result.text)?.items.orEmpty().any { item -> item.evidence.any { it.quote.isNotBlank() && it.quote in SELF_TEST } }
    }

    companion object {
        const val SELF_TEST = "Ada, please review PR 7 today"
        private const val IDLE_MILLIS = 60_000L
        private const val MIN_FREE_BYTES = 1_500L * 1024 * 1024
    }
}
