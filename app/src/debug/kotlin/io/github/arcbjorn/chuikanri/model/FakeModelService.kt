package io.github.arcbjorn.chuikanri.model

import android.os.Process
import android.system.Os
import android.system.OsConstants
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.Generation
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.LocalInferenceEngine

/** Behaves like a runtime in trouble, in a real process of its own. For device tests, not part of a release build. */
class FakeModelService : ModelService() {
    override val loader = EngineLoader { path, name, backend, _ ->
        if (backend == ComputeBackend.GPU && "gpu-crashes" in path) crash()
        Fake(name, backend, garbled = backend == ComputeBackend.GPU && "gpu-garbles" in path)
    }

    private class Fake(override val modelName: String, override val backend: ComputeBackend, private val garbled: Boolean) : LocalInferenceEngine {
        override suspend fun generate(request: GenerationRequest): Generation {
            // Native code cannot be interrupted either.
            while ("HANG" in request.user) Thread.sleep(1_000)
            if ("CRASH" in request.user) crash()
            val quote = if (garbled) "Ada, pleese reveiw PR 77" else ModelHost.SELF_TEST
            val item = """{"kind":"request","summary":"Review PR 7","owner":"self","deadline_text":null,"evidence":[{"id":"n1","quote":"$quote"}]}"""
            return Generation("""{"items":[${if (ModelHost.SELF_TEST in request.user) item else ""}]}""", null, null, 1, true)
        }

        override fun close() = Unit
    }

    private companion object {
        fun crash() {
            Os.kill(Process.myPid(), OsConstants.SIGSEGV)
            Thread.sleep(10_000)
        }
    }
}
