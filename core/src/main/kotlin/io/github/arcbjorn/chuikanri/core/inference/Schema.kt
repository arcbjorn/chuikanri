package io.github.arcbjorn.chuikanri.core.inference

import io.github.arcbjorn.chuikanri.core.model.ItemKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What the model may say, and nothing more. Priority, source, time and navigation are not in here. */
@Serializable
data class ExtractionOutput(val items: List<ExtractedItem>)

@Serializable
enum class ExtractedKind(val item: ItemKind) {
    @SerialName("request") REQUEST(ItemKind.REQUEST),
    @SerialName("blocker") BLOCKER(ItemKind.BLOCKER),
    @SerialName("proposal") PROPOSAL(ItemKind.PROPOSAL),
    @SerialName("decision") DECISION(ItemKind.DECISION),
    @SerialName("change") CHANGE(ItemKind.CHANGE),
    @SerialName("incident") INCIDENT(ItemKind.INCIDENT),
    @SerialName("resolution") RESOLUTION(ItemKind.RESOLUTION),
    @SerialName("fyi") FYI(ItemKind.FYI),
}

@Serializable
enum class ExtractedOwner { @SerialName("self") SELF, @SerialName("other") OTHER }

@Serializable
data class ExtractedItem(
    val kind: ExtractedKind,
    val summary: String,
    val owner: ExtractedOwner? = null,
    @SerialName("deadline_text") val deadlineText: String? = null,
    val evidence: List<Citation>,
)

@Serializable
data class Citation(val id: String, val quote: String)

@Serializable
data class AnswerOutput(val claims: List<AnswerClaim>)

@Serializable
data class AnswerClaim(val text: String, val evidence: List<Citation>)

object OutputLimits {
    const val ITEMS = 12
    const val SUMMARY = 160
    const val DEADLINE = 60
    const val QUOTE = 400
    const val CITATIONS = 4
    const val RAW = 16_000
}

object Schemas {
    private const val CITATIONS = """{"type":"array","minItems":1,"maxItems":4,"items":{"type":"object","properties":{"id":{"type":"string","maxLength":6},"quote":{"type":"string","maxLength":400}},"required":["id","quote"],"additionalProperties":false}}"""

    const val EXTRACTION = """{"type":"object","properties":{"items":{"type":"array","maxItems":12,"items":{"type":"object","properties":{"kind":{"enum":["request","blocker","proposal","decision","change","incident","resolution","fyi"]},"summary":{"type":"string","maxLength":160},"owner":{"enum":["self","other",null]},"deadline_text":{"type":["string","null"],"maxLength":60},"evidence":$CITATIONS},"required":["kind","summary","owner","deadline_text","evidence"],"additionalProperties":false}}},"required":["items"],"additionalProperties":false}"""

    const val ANSWER = """{"type":"object","properties":{"claims":{"type":"array","maxItems":6,"items":{"type":"object","properties":{"text":{"type":"string","maxLength":240},"evidence":$CITATIONS},"required":["text","evidence"],"additionalProperties":false}}},"required":["claims"],"additionalProperties":false}"""
}

object StrictJson {
    private val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        allowTrailingComma = false
        coerceInputValues = false
    }
    private val fence = Regex("^```(?:json)?\\s*\\n([\\s\\S]*?)\\n?```$")

    fun extraction(raw: String): ExtractionOutput? = decode(raw) { json.decodeFromString<ExtractionOutput>(it) }

    fun answer(raw: String): AnswerOutput? = decode(raw) { json.decodeFromString<AnswerOutput>(it) }

    /** The only tolerated deviation is one Markdown fence around the whole object. */
    private fun <T> decode(raw: String, read: (String) -> T): T? {
        if (raw.length > OutputLimits.RAW) return null
        val trimmed = raw.trim()
        val body = fence.matchEntire(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed
        if (!body.startsWith("{") || !body.endsWith("}")) return null
        return try {
            read(body)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
