package io.github.arcbjorn.chuikanri.core.inference

/** Content-free failure kinds. Messages from the runtime are never stored or shown, they may quote input. */
enum class EngineError { NO_MODEL, LOAD_FAILED, OUT_OF_MEMORY, INPUT_TOO_LONG, TIMEOUT, CANCELLED, GENERATION_FAILED, /** The process of the model ended. */ CRASHED }

class EngineException(val error: EngineError) : Exception(error.name)

enum class ComputeBackend { GPU, CPU }

data class GenerationRequest(
    val system: String,
    val user: String,
    /** JSON schema for constrained decoding. The result is still validated as if it were unconstrained. */
    val jsonSchema: String?,
    val maxOutputTokens: Int,
    val timeoutMillis: Long,
)

data class Generation(
    val text: String,
    val promptTokens: Int?,
    val outputTokens: Int?,
    val millis: Long,
    /** False when the runtime cut the answer short. */
    val complete: Boolean,
)

/** One loaded model. Calls are serialized by the caller. Every call uses a fresh, isolated session. */
interface LocalInferenceEngine {
    val modelName: String
    val backend: ComputeBackend

    /** False when the model ended by itself. It has to be loaded again then. */
    val alive: Boolean get() = true

    /** @throws EngineException for every failure except coroutine cancellation. */
    suspend fun generate(request: GenerationRequest): Generation

    /** Memory in KB of the process that holds the model, when that is not the caller's own. */
    fun memory(): Long? = null

    fun close()
}
