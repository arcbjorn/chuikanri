package io.github.arcbjorn.chuikanri.core.inference

import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Evidence
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Ids
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.rank.Addressing
import io.github.arcbjorn.chuikanri.core.rank.Claim
import io.github.arcbjorn.chuikanri.core.rank.Deadlines
import io.github.arcbjorn.chuikanri.core.rank.ItemDeriver
import io.github.arcbjorn.chuikanri.core.rank.SignalReader
import io.github.arcbjorn.chuikanri.core.rank.Words

enum class Rejection { MALFORMED, TOO_MANY_ITEMS, NO_EVIDENCE, UNKNOWN_ID, QUOTE_NOT_FOUND, TOO_LONG, EMPTY_SUMMARY, DEADLINE_NOT_IN_QUOTE }

enum class Correction { OWNER_REMOVED, WORDING_REPLACED }

data class ValidatedExtraction(
    val claims: List<Claim>,
    val rejections: List<Rejection>,
    val corrections: List<Correction>,
) {
    val usable: Boolean get() = Rejection.MALFORMED !in rejections && Rejection.TOO_MANY_ITEMS !in rejections
}

data class GroundedClaim(val text: String, val evidence: List<Evidence>, val extractive: Boolean)

data class ValidatedAnswer(val claims: List<GroundedClaim>, val rejections: List<Rejection>)

/**
 * Checks model output against the exact batch it was given. A claim with one bad citation is dropped whole.
 * A real quote does not prove a summary, so names, numbers, negation and wording are checked separately and
 * replaced by the captured text when they do not hold.
 */
class ClaimValidator(aliases: List<String>) {
    private val aliases = aliases.filter { it.isNotBlank() }
    private val signals = SignalReader(aliases)

    fun extraction(raw: String, batch: Batch, model: String): ValidatedExtraction {
        val output = StrictJson.extraction(raw) ?: return ValidatedExtraction(emptyList(), listOf(Rejection.MALFORMED), emptyList())
        if (output.items.size > OutputLimits.ITEMS) return ValidatedExtraction(emptyList(), listOf(Rejection.TOO_MANY_ITEMS), emptyList())
        val rejections = ArrayList<Rejection>()
        val corrections = ArrayList<Correction>()
        val claims = output.items.mapNotNull { item ->
            val problem = check(item.evidence, batch.records)
                ?: Rejection.EMPTY_SUMMARY.takeIf { item.summary.isBlank() }
                ?: Rejection.TOO_LONG.takeIf { item.summary.length > OutputLimits.SUMMARY || (item.deadlineText?.length ?: 0) > OutputLimits.DEADLINE }
                ?: Rejection.DEADLINE_NOT_IN_QUOTE.takeIf { !item.deadlineText.isNullOrBlank() && item.evidence.none { e -> batch.records.getValue(e.id).text.contains(item.deadlineText) } }
            if (problem != null) {
                rejections += problem
                return@mapNotNull null
            }
            val sources = item.evidence.map { batch.records.getValue(it.id) }.distinctBy { it.id }
            val owner = when (item.owner) {
                ExtractedOwner.SELF -> if (sources.any { mayBeMine(it, batch, item.kind) }) Owner.SELF else Owner.UNCERTAIN.also { corrections += Correction.OWNER_REMOVED }
                ExtractedOwner.OTHER -> Owner.OTHER
                null -> Owner.UNCERTAIN
            }
            val summary = if (grounded(item.summary, sources)) item.summary.trim() else {
                corrections += Correction.WORDING_REPLACED
                ItemDeriver.excerpt(item.evidence.first().quote, OutputLimits.SUMMARY)
            }
            val evidence = evidence(item.evidence, batch.records)
            Claim(
                id = Ids.hash("claim", batch.conversation.id, item.kind.name, *evidence.map { it.observationId }.sorted().toTypedArray()),
                conversationId = batch.conversation.id,
                kind = item.kind.item,
                summary = summary,
                owner = owner,
                evidence = evidence,
                model = model,
                deadline = item.deadlineText?.trim()?.takeIf(Deadlines::names),
            )
        }
        return ValidatedExtraction(claims.distinctBy { it.id }, rejections, corrections)
    }

    /** Null means the output was not usable at all. */
    fun answer(raw: String, records: Map<String, Observation>): ValidatedAnswer? {
        val output = StrictJson.answer(raw) ?: return null
        val rejections = ArrayList<Rejection>()
        val claims = output.claims.take(6).mapNotNull { claim ->
            val problem = check(claim.evidence, records) ?: Rejection.EMPTY_SUMMARY.takeIf { claim.text.isBlank() } ?: Rejection.TOO_LONG.takeIf { claim.text.length > 240 }
            if (problem != null) {
                rejections += problem
                return@mapNotNull null
            }
            val sources = claim.evidence.map { records.getValue(it.id) }
            val ok = grounded(claim.text, sources) && !claimsSilence(claim.text)
            GroundedClaim(
                text = if (ok) claim.text.trim() else ItemDeriver.excerpt(claim.evidence.first().quote, 240),
                evidence = evidence(claim.evidence, records),
                extractive = !ok,
            )
        }
        return ValidatedAnswer(claims, rejections)
    }

    private fun evidence(citations: List<Citation>, records: Map<String, Observation>) = citations
        .map { records.getValue(it.id) to it.quote }.distinctBy { it.first.id }
        .mapIndexed { i, (o, quote) -> Evidence(o.id, if (i == 0) EvidenceRole.PRIMARY else EvidenceRole.SUPPORTING, quote) }

    private fun check(citations: List<Citation>, records: Map<String, Observation>): Rejection? {
        if (citations.isEmpty() || citations.size > OutputLimits.CITATIONS) return Rejection.NO_EVIDENCE
        for (c in citations) {
            val record = records[c.id] ?: return Rejection.UNKNOWN_ID
            if (c.quote.length > OutputLimits.QUOTE) return Rejection.TOO_LONG
            if (c.quote.count { it.isLetterOrDigit() } < 2 || !record.text.contains(c.quote)) return Rejection.QUOTE_NOT_FOUND
        }
        return null
    }

    private fun mayBeMine(o: Observation, batch: Batch, kind: ExtractedKind): Boolean {
        if (o.fromSelf) return false
        val read = signals.read(o.text, batch.conversation.kind)
        // Being stuck on something else says nothing about who a request is for.
        val addressing = read.request?.addressing ?: read.blocker?.addressing?.takeIf { kind == ExtractedKind.BLOCKER }
        if (addressing == Addressing.OTHER || addressing == Addressing.EVERYONE) return false
        return batch.conversation.kind == ConversationKind.DM || signals.namesSelf(o.text)
    }

    /** Every identifier, number and name must appear in the sources, negation must agree, and most words must be shared. */
    internal fun grounded(summary: String, sources: List<Observation>): Boolean {
        val text = Words.normalize(sources.joinToString("\n") { it.text })
        val people = sources.mapNotNull { it.sender } + aliases + listOf("user", "you", "slack", "english")
        val known = Words.tokens(text + "\n" + people.joinToString(" ")).toSet()
        val normalized = Words.normalize(summary)

        val exact = Regex("[\\p{L}\\p{N}]*\\d[\\p{L}\\p{N}]*(?:[.:/-][\\p{L}\\p{N}]+)*+").findAll(normalized).map { it.value.lowercase() }
        val sourceNumbers = Regex("[\\p{L}\\p{N}]*\\d[\\p{L}\\p{N}]*(?:[.:/-][\\p{L}\\p{N}]+)*+").findAll(text).map { it.value.lowercase() }.toSet()
        if (exact.any { it !in sourceNumbers }) return false

        val names = Regex("(?<=[^.!?\\s]\\s)\\p{Lu}[\\p{L}]+").findAll(normalized).map { it.value.lowercase().removeSuffix("'s") }
        if (names.any { it !in known }) return false

        if (NEGATION.containsMatchIn(text) != NEGATION.containsMatchIn(normalized)) {
            // A summary may skip an unrelated negation only when the words it keeps are not the negated ones.
            if (NEGATION.containsMatchIn(normalized)) return false
            val negated = Words.sentences(text).filter { NEGATION.containsMatchIn(it) }.flatMap { Words.tokens(it) }.map(Words::stem).toSet()
            val said = Words.tokens(normalized).filter { it !in COMMON }.map(Words::stem)
            if (said.isNotEmpty() && said.count { it in negated } * 2 > said.size) return false
        }

        val stems = known.map(Words::stem).toSet()
        val words = Words.tokens(normalized).filter { it !in COMMON }
        if (words.isEmpty()) return false
        return words.count { Words.stem(it) in stems } * 10 >= words.size * 6
    }

    private fun claimsSilence(text: String) = SILENCE.containsMatchIn(Words.normalize(text))

    private companion object {
        val NEGATION = Regex("\\b(?:not|no|never|none|without|cannot|n't|isn't|aren't|wasn't|won't|don't|doesn't|didn't|can't|couldn't|shouldn't|hasn't|haven't)\\b|n't\\b", RegexOption.IGNORE_CASE)
        val SILENCE = Regex("\\b(?:(?:has|have|had) ?(?:not|n't) (?:yet )?(?:replied|responded|answered)|did ?(?:not|n't) (?:reply|respond|answer)|no (?:reply|response|answer)|unanswered|ignored)\\b", RegexOption.IGNORE_CASE)
        val COMMON = setOf(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "to", "of", "in", "on", "for", "and", "or", "by", "with", "at", "from", "that", "this",
            "it", "its", "has", "have", "had", "as", "will", "would", "can", "could", "should", "do", "does", "did", "they", "their", "he", "she", "his", "her",
            "you", "your", "user", "user's", "i", "we", "our", "us", "about", "asks", "asked", "asking", "wants", "wanted", "needs", "need", "requests", "requested", "request", "says", "said", "reports", "reported", "team",
        )
    }
}
