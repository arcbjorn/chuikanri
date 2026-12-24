package io.github.arcbjorn.chuikanri.model

import android.app.Service
import android.content.Intent
import android.os.Debug
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.EngineError
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.LocalInferenceEngine
import io.github.arcbjorn.chuikanri.litert.LiteRtLmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The model in a process of its own. A crash in native code, a call that never returns and Android's memory
 * limit end only this process. Capture runs in the other one and does not notice.
 */
open class ModelService : Service() {
    protected open val loader = EngineLoader(LiteRtLmEngine::load)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var engine: LocalInferenceEngine? = null
    @Volatile private var work: Job? = null

    private val binder = object : IModelProcess.Stub() {
        override fun pid() = Process.myPid()
        override fun memory() = Debug.getPss()

        override fun load(path: String, name: String, gpu: Boolean, cacheDir: String, reply: IModelReply) = work(reply) {
            engine = loader.load(path, name, if (gpu) ComputeBackend.GPU else ComputeBackend.CPU, cacheDir)
            reply.done("", 0, true)
        }

        override fun generate(system: String, user: String, schema: String?, maxTokens: Int, timeoutMillis: Long, reply: IModelReply) = work(reply) {
            val loaded = engine ?: throw EngineException(EngineError.NO_MODEL)
            val result = loaded.generate(GenerationRequest(system, user, schema, maxTokens, timeoutMillis))
            reply.done(result.text, result.millis, result.complete)
        }

        override fun cancel() {
            work?.cancel()
        }

        override fun exit() = end()
    }

    private fun work(reply: IModelReply, block: suspend () -> Unit) {
        work = scope.launch {
            try {
                try {
                    block()
                } catch (e: EngineException) {
                    reply.failed(e.error.name)
                } catch (e: CancellationException) {
                    reply.failed(EngineError.CANCELLED.name)
                    throw e
                }
            } catch (_: RemoteException) {
                // Nobody is left who waits for this. The end of the other process ends this one as well.
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    /** Nobody is connected any more, also because the other process may have died. */
    override fun onDestroy() {
        super.onDestroy()
        end()
    }

    /** Closing a model can crash or hang as well. Ending the process gives back everything at once, prompts included. */
    private fun end() = Process.killProcess(Process.myPid())
}
