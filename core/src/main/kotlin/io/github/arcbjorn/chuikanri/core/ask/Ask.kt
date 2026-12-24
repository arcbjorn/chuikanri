package io.github.arcbjorn.chuikanri.core.ask

import io.github.arcbjorn.chuikanri.core.capture.ScopeFilter
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.rank.Words
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.ln

enum class Intent { WAITING_ON_ME, CHANGES, REQUESTS, GENERAL }

data class Question(val intent: Intent, val terms: List<String>, val since: Instant?, val sinceText: String?)

/** Understands the common questions without a model. Anything else becomes a plain word search. */
object QuestionReader {
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val waiting = rx("\\b(?:waiting (?:on|for) me|blocked (?:on|by) me|need(?:s)? (?:me|my|something from me)|what do i (?:owe|need to)|my (?:open )?(?:requests|todos?)|need my reply)\\b")
    private val changes = rx("\\b(?:what(?:'s| has| is)? (?:changed|new|happened)|changes?|decisions?|decided|updates?)\\b")
    private val requests = rx("\\b(?:requests?|asks?|asked)\\b")
    private val stop = setOf(
        "who", "what", "which", "when", "where", "why", "how", "might", "may", "be", "is", "are", "was", "were", "the", "a", "an", "on", "in", "of", "to", "for",
        "me", "my", "i", "do", "does", "did", "has", "have", "had", "and", "or", "about", "mention", "mentions", "mentioned", "mentioning", "waiting", "changed", "change",
        "changes", "since", "request", "requests", "any", "anything", "there", "show", "find", "tell", "with", "from", "new", "happened", "today", "yesterday", "last",
        "hour", "hours", "minutes", "decision", "decisions", "decided", "update", "updates", "asked", "asks", "ask", "that", "this", "it", "people", "someone", "anyone", "blocked", "need", "needs",
    )

    fun read(text: String, now: Instant, zone: ZoneId): Question {
        val q = Words.normalize(text)
        val time = since(q, now, zone)
        val rest = time?.second?.let { q.replace(it, " ") } ?: q
        val terms = Words.tokens(rest).filter { it !in stop && it.length > 1 }.distinct()
        val intent = when {
            waiting.containsMatchIn(q) -> Intent.WAITING_ON_ME
            requests.containsMatchIn(q) -> Intent.REQUESTS
            changes.containsMatchIn(q) -> Intent.CHANGES
            else -> Intent.GENERAL
        }
        return Question(intent, terms, time?.first, time?.second?.trim())
    }

    private fun since(q: String, now: Instant, zone: ZoneId): Pair<Instant, String>? {
        val today = now.atZone(zone).toLocalDate()
        rx("\\b(?:since|after|from) (\\d{1,2})(?::(\\d{2}))? ?(am|pm)?\\b").find(q)?.let { m ->
            if (m.groupValues[2].isEmpty() && m.groupValues[3].isEmpty()) return@let
            var hour = m.groupValues[1].toInt()
            if (m.groupValues[3].equals("pm", true) && hour < 12) hour += 12
            if (m.groupValues[3].equals("am", true) && hour == 12) hour = 0
            val time = runCatching { LocalTime.of(hour, m.groupValues[2].ifEmpty { "0" }.toInt()) }.getOrNull() ?: return@let
            val at = today.atTime(time).atZone(zone).toInstant()
            // At 07:00, "since 22:00" means last night.
            return (if (at.isAfter(now)) today.minusDays(1).atTime(time).atZone(zone).toInstant() else at) to m.value
        }
        rx("\\b(?:in the |over the )?last (\\d{1,2})? ?(hours?|minutes?|h|min)\\b").find(q)?.let { m ->
            val n = m.groupValues[1].ifEmpty { "1" }.toLong()
            return now.minus(if (m.groupValues[2].startsWith("h", true)) Duration.ofHours(n) else Duration.ofMinutes(n)) to m.value
        }
        rx("\\b(?:since )?(yesterday|today|this morning)\\b").find(q)?.let { m ->
            val day = if (m.groupValues[1].equals("yesterday", true)) today.minusDays(1) else today
            return day.atStartOfDay(zone).toInstant() to m.value
        }
        return null
    }
}

data class SearchFilter(
    val partition: String? = null,
    val person: String? = null,
    val channel: String? = null,
    val from: Instant? = null,
    val to: Instant? = null,
) {
    /** Applied before anything is scored or shown to a model. */
    fun accepts(o: Observation, c: Conversation): Boolean =
        (partition == null || c.partition == partition) &&
            (person.isNullOrBlank() || o.sender?.contains(person.trim(), ignoreCase = true) == true) &&
            (channel.isNullOrBlank() || c.channel == ScopeFilter.normalizeChannel(channel)) &&
            (from == null || !o.eventAt.isBefore(from)) &&
            (to == null || o.eventAt.isBefore(to))
}

data class Hit(val observation: Observation, val conversation: Conversation, val score: Double)

/**
 * BM25 over the rows that already passed scope, retention and filters. The index lives only for the
 * duration of a call, so there is no search index to expire, wipe or leak.
 */
object LexicalSearch {
    private const val K1 = 1.2
    private const val B = 0.6

    fun search(rows: List<Pair<Observation, Conversation>>, terms: List<String>, limit: Int = 20): List<Hit> {
        if (terms.isEmpty()) {
            return rows.sortedByDescending { it.first.eventAt }.take(limit).map { Hit(it.first, it.second, 0.0) }
        }
        val query = terms.map { Words.stem(it.lowercase()) }.distinct()
        val docs = rows.map { (o, c) ->
            Words.tokens(o.text + " " + o.sender.orEmpty() + " " + c.channel.orEmpty()).flatMap { parts(it) }.map(Words::stem)
        }
        val average = docs.sumOf { it.size }.toDouble() / docs.size.coerceAtLeast(1)
        val frequency = query.associateWith { q -> docs.count { q in it } }
        return rows.indices.mapNotNull { i ->
            val doc = docs[i]
            var matched = 0
            val score = query.sumOf { q ->
                val tf = doc.count { it == q }
                if (tf == 0) return@sumOf 0.0
                matched++
                val df = frequency.getValue(q)
                val idf = ln(1 + (docs.size - df + 0.5) / (df + 0.5))
                idf * tf * (K1 + 1) / (tf + K1 * (1 - B + B * doc.size / average))
            }
            // Matching more of the question counts for more than repeating one word.
            if (matched == 0) null else Hit(rows[i].first, rows[i].second, score * matched / query.size)
        }.sortedWith(compareByDescending<Hit> { it.score }.thenByDescending { it.observation.eventAt }).take(limit)
    }

    private fun parts(token: String): List<String> {
        val split = token.split('-', '_', '.', '\'').filter { it.length > 1 }
        return if (split.size > 1) split + token else listOf(token)
    }
}

object Answers {
    const val INSUFFICIENT = "Insufficient captured evidence."

    /** Kinds that answer an intent straight from ranked items. Null means search the messages instead. */
    fun kinds(intent: Intent): Set<ItemKind>? = when (intent) {
        Intent.WAITING_ON_ME, Intent.REQUESTS -> setOf(ItemKind.REQUEST, ItemKind.BLOCKER)
        Intent.CHANGES -> setOf(ItemKind.DECISION, ItemKind.CHANGE, ItemKind.PROPOSAL, ItemKind.INCIDENT, ItemKind.RESOLUTION)
        Intent.GENERAL -> null
    }
}
