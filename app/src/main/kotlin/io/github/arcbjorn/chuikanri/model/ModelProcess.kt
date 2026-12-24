package io.github.arcbjorn.chuikanri.model

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import android.system.OsConstants
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.EngineError
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.Generation
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.LocalInferenceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Starts the process of the model, talks to it and finds out why it ended. */
class ModelProcess(private val context: Context, private val service: Class<out Service> = ModelService::class.java) : EngineLoader {
    @Volatile private var last: Link? = null

    override suspend fun load(path: String, name: String, backend: ComputeBackend, cacheDir: String): LocalInferenceEngine {
        // Android would hand out the process that is about to end, so that one has to be gone first.
        settled()
        val link = Link(context).also { last = it }
        try {
            link.open(Intent(context, service))
            link.call(LOAD_MILLIS) { process, reply -> process.load(path, name, backend == ComputeBackend.GPU, cacheDir, reply) }
        } catch (e: Exception) {
            link.close()
            throw e
        }
        return Remote(link, name, backend)
    }

    /** Waits until the process of a closed model is gone, and with it everything that it kept in memory. */
    override suspend fun settled() {
        last?.takeIf { it.closed }?.let { withTimeoutOrNull(EXIT_MILLIS) { it.gone.await() } }
    }

    private class Remote(private val link: Link, override val modelName: String, override val backend: ComputeBackend) : LocalInferenceEngine {
        override val alive get() = !link.closed && !link.gone.isCompleted

        override suspend fun generate(request: GenerationRequest): Generation {
            val answer = link.call(request.timeoutMillis + GRACE_MILLIS) { process, reply ->
                process.generate(request.system, request.user, request.jsonSchema, request.maxOutputTokens, request.timeoutMillis, reply)
            }
            return Generation(answer.text, null, null, answer.millis, answer.complete)
        }

        override fun memory(): Long? = link.memory()

        override fun close() = link.close()
    }

    private class Answer(val text: String, val millis: Long, val complete: Boolean)

    /** The connection to one process, from its start to its end. */
    private class Link(private val context: Context) : ServiceConnection {
        private val ready = CompletableDeferred<IBinder>()
        val gone = CompletableDeferred<Unit>()
        @Volatile var closed = false
            private set
        @Volatile private var process: IModelProcess? = null
        @Volatile private var pid = 0

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            try {
                service.linkToDeath({ ended() }, 0)
                ready.complete(service)
            } catch (_: RemoteException) {
                ended()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = ended()

        /** Android would start an empty process again for as long as somebody is connected. */
        private fun ended() {
            gone.complete(Unit)
            disconnect()
        }

        /** Fails when it is not connected any more, and that is fine. */
        private fun disconnect() {
            runCatching { context.unbindService(this) }
        }

        suspend fun open(intent: Intent) = withContext(Dispatchers.IO) {
            val flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
            if (!context.bindService(intent, this@Link, flags)) throw EngineException(EngineError.LOAD_FAILED)
            val binder = withTimeoutOrNull(START_MILLIS) {
                select<IBinder?> {
                    ready.onAwait { it }
                    gone.onAwait { null }
                }
            } ?: throw EngineException(EngineError.LOAD_FAILED)
            process = IModelProcess.Stub.asInterface(binder).also {
                pid = try {
                    it.pid()
                } catch (_: RemoteException) {
                    throw EngineException(EngineError.CRASHED)
                }
            }
        }

        suspend fun call(limitMillis: Long, send: (IModelProcess, IModelReply) -> Unit): Answer {
            val process = process ?: throw EngineException(EngineError.LOAD_FAILED)
            val answer = CompletableDeferred<Answer>()
            val reply = object : IModelReply.Stub() {
                override fun done(text: String, millis: Long, complete: Boolean) {
                    answer.complete(Answer(text, millis, complete))
                }

                override fun failed(error: String) {
                    answer.completeExceptionally(EngineException(EngineError.entries.firstOrNull { it.name == error } ?: EngineError.GENERATION_FAILED))
                }
            }
            try {
                if (closed || gone.isCompleted) throw reason()
                try {
                    send(process, reply)
                } catch (_: RemoteException) {
                    throw reason()
                }
                return withTimeoutOrNull(limitMillis) {
                    select {
                        answer.onAwait { it }
                        gone.onAwait { throw reason() }
                    }
                } ?: run {
                    // It should have given up by itself long ago. Native code that hangs can only be ended from outside.
                    close()
                    throw EngineException(EngineError.TIMEOUT)
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    runCatching { process.cancel() }
                    val stopped = withTimeoutOrNull(CANCEL_MILLIS) {
                        select {
                            answer.onJoin { }
                            gone.onJoin { }
                        }
                    }
                    if (stopped == null) close()
                }
                throw e
            }
        }

        fun memory(): Long? = runCatching { process?.memory() }.getOrNull()

        fun close() {
            if (closed) return
            closed = true
            // First, so that Android does not take the end of the process for a crash and start it again.
            disconnect()
            if (process == null || runCatching { process?.exit() }.isFailure) gone.complete(Unit)
        }

        /** Android tells why a process ended, a moment after it did. */
        private suspend fun reason(): EngineException = withContext(Dispatchers.IO) {
            val manager = context.getSystemService(ActivityManager::class.java)
            repeat(20) {
                val exit = manager.getHistoricalProcessExitReasons(context.packageName, pid, 1).firstOrNull { it.pid == pid }
                if (exit != null) return@withContext EngineException(if (exit.forMemory()) EngineError.OUT_OF_MEMORY else EngineError.CRASHED)
                delay(50)
            }
            EngineException(EngineError.CRASHED)
        }

        private fun ApplicationExitInfo.forMemory() = when (reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_MEMORY_LIMITER -> true
            // Phones that do not report it. There it looks like any other kill.
            ApplicationExitInfo.REASON_SIGNALED -> status == OsConstants.SIGKILL && !ActivityManager.isLowMemoryKillReportSupported()
            // Before Android 17 QPR2 the memory limit had no reason of its own.
            else -> description?.contains("MemoryLimiter") == true
        }
    }

    private companion object {
        const val START_MILLIS = 20_000L
        const val LOAD_MILLIS = 240_000L
        const val GRACE_MILLIS = 10_000L
        const val CANCEL_MILLIS = 3_000L
        const val EXIT_MILLIS = 5_000L
    }
}
