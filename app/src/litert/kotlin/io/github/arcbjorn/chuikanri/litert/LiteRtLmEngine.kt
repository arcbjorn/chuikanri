package io.github.arcbjorn.chuikanri.litert

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.EngineError
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.Generation
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.JsonGuard
import io.github.arcbjorn.chuikanri.core.inference.LocalInferenceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * LiteRT-LM behind our small interface. This file is compiled into the app and into the desktop
 * evaluation, so the numbers in `:eval` come from the same code that runs on the phone.
 */
class LiteRtLmEngine private constructor(
    private val engine: Engine,
    override val modelName: String,
    override val backend: ComputeBackend,
) : LocalInferenceEngine {

    override suspend fun generate(request: GenerationRequest): Generation = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        val text = StringBuilder()
        val guard = request.jsonSchema?.let { JsonGuard() }
        var finish: String? = null
        val config = ConversationConfig(
            systemInstruction = Contents.of(request.system),
            samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 7),
            automaticToolCalling = false,
            maxOutputToken = request.maxOutputTokens,
            thinkingConfig = ThinkingConfig(enableThinking = false),
            enableResponseFormat = request.jsonSchema != null,
        )
        try {
            // A new conversation per call: nothing from one batch can reach the next.
            engine.createConversation(config).use { conversation ->
                try {
                    withTimeout(request.timeoutMillis) {
                        conversation.sendMessageStream(request.user, responseFormat = request.jsonSchema?.let { ResponseFormat.json(it) })
                            .takeWhile { message ->
                                message.finishReason?.let { finish = it }
                                val chunk = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                                text.append(chunk)
                                // Leaving the flow does not stop the runtime, so tell it.
                                (guard == null || guard.accept(chunk)).also { if (!it) runCatching { conversation.cancelProcess() } }
                            }
                            .collect()
                    }
                } catch (e: CancellationException) {
                    runCatching { conversation.cancelProcess() }
                    throw e
                }
            }
        } catch (_: TimeoutCancellationException) {
            throw EngineException(EngineError.TIMEOUT)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(classify(e, EngineError.GENERATION_FAILED))
        }
        Generation(
            text = guard?.text ?: text.toString(),
            promptTokens = null,
            outputTokens = null,
            millis = (System.nanoTime() - started) / 1_000_000,
            complete = finish != "max_tokens",
        )
    }

    override fun close() {
        runCatching { engine.close() }
    }

    companion object {
        const val CONTEXT_TOKENS = 4_096

        /** Loads the weights. This can take many seconds and must not run on the main thread. */
        suspend fun load(path: String, name: String, backend: ComputeBackend, cacheDir: String): LiteRtLmEngine =
            withContext(Dispatchers.IO) {
                // The runtime logs through its own channel. Keep it silent, prompts must never reach logcat.
                Engine.setNativeMinLogSeverity(LogSeverity.INFINITY)
                val engine = Engine(
                    EngineConfig(
                        modelPath = path,
                        backend = if (backend == ComputeBackend.GPU) Backend.GPU() else Backend.CPU(),
                        maxNumTokens = CONTEXT_TOKENS,
                        cacheDir = cacheDir,
                    ),
                )
                try {
                    engine.initialize()
                } catch (e: Exception) {
                    runCatching { engine.close() }
                    if (e is CancellationException) throw e
                    throw EngineException(classify(e, EngineError.LOAD_FAILED))
                }
                LiteRtLmEngine(engine, name, backend)
            }

        /**
         * LiteRT-LM 0.21.0 reports failures only as text, although its online docs already describe status codes.
         * The text may quote input, so it is looked at here and then thrown away.
         */
        private fun classify(e: Exception, otherwise: EngineError): EngineError {
            val exhausted = e.message?.contains("RESOURCE_EXHAUSTED") == true
            return when {
                exhausted && otherwise == EngineError.LOAD_FAILED -> EngineError.OUT_OF_MEMORY
                exhausted -> EngineError.INPUT_TOO_LONG
                else -> otherwise
            }
        }
    }
}
