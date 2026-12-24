package io.github.arcbjorn.chuikanri.core.ask

import io.github.arcbjorn.chuikanri.core.capture.ScopeFilter
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.rank.Words
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.ln

enum class Intent { WAITING_ON_ME, DUE, OVERVIEW, CHANGES, REQUESTS, GENERAL }

/** [from] is inclusive, [to] exclusive. Null means open. [text] is the wording it was read from. */
data class Span(val from: Instant?, val to: Instant?, val text: String)

data class Question(val intent: Intent, val terms: List<String>, val span: Span?) {
    val since: Instant? get() = span?.from
    val until: Instant? get() = span?.to
    val stems: Set<String> get() = terms.map(Words::stem).toSet()
}

/** Understands the common questions without a model. Anything else becomes a plain word search. */
object QuestionReader {
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val waiting = rx("\\b(?:waiting (?:on|for) (?:me|my)|blocked (?:on|by) me|needs? (?:me|my|something from me)|needs? from me|wants? from me|what do i (?:owe|need to)|my (?:open )?(?:requests|todos?)|need my reply)\\b")
    private val due = rx("\\b(?:over)?due\\b(?! to\\b)|\\bdeadlines?\\b")
    private val overview = rx("\\b(?:did i miss|have i missed|i missed|catch me up|overview|summary|summari[sz]e)\\b")
    private val changes = rx("\\b(?:what(?:'s| has| is)? (?:changed|new|happened)|changes?|decisions?|decided?|updates?)\\b")
    private val requests = rx("\\b(?:requests?|asks?|asked)\\b")
    private val stop = (
        "who what which when where why how might may be is are was were the a an on in of to for me my i do does did has have had and or about at by if into " +
            "mention mentions mentioned mentioning waiting changed change changes since request requests any anything everything there show find tell give list with from new happened " +
            "today yesterday last past hour hours minute minutes day days week decision decisions decide decided update updates asked asks ask that this it people someone anyone blocked need needs want wants " +
            "say says said talk talking please can could you your we our us all open still now message messages miss missed catch up overview summary summarize summarise due overdue deadline deadlines " +
            "owe reply im i'm i've what's who's"
        ).split(' ').toSet()

    fun read(text: String, now: Instant, zone: ZoneId): Question {
        val q = Words.normalize(text)
        val intent = when {
            waiting.containsMatchIn(q) -> Intent.WAITING_ON_ME
            due.containsMatchIn(q) -> Intent.DUE
            overview.containsMatchIn(q) -> Intent.OVERVIEW
            requests.containsMatchIn(q) -> Intent.REQUESTS
            changes.containsMatchIn(q) -> Intent.CHANGES
            else -> Intent.GENERAL
        }
        // "Due today" is about the deadline, not about when somebody wrote.
        val span = if (intent == Intent.DUE) null else span(q, now, zone)
        val rest = when {
            span != null -> q.replace(span.text, " ")
            intent == Intent.DUE -> dueTime.replace(q, " ")
            else -> q
        }
        return Question(intent, Words.tokens(rest).filter { it !in stop && it.length > 1 }.distinct(), span)
    }

    private const val CLOCK = "(\\d{1,2})(?::(\\d{2}))? ?(am|pm)?\\b"
    private const val WEEKDAY = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    private val dueTime = rx("\\b(?:today|tonight|tomorrow|this (?:week|morning|afternoon|evening)|next week|(?:on |by )?(?:$WEEKDAY)|soon)\\b")
    private val between = rx("\\b(?:between|from) $CLOCK (?:and|to|until) $CLOCK")
    private val sinceClock = rx("\\b(?:since|after|from) (?:(yesterday|today|$WEEKDAY)(?: at)? )?$CLOCK(?: (yesterday|today))?")
    private val beforeClock = rx("\\b(?:before|until) $CLOCK")
    private val counts = mapOf(
        "a" to 1L, "an" to 1L, "one" to 1L, "two" to 2L, "couple of" to 2L, "three" to 3L, "few" to 3L, "four" to 4L, "five" to 5L, "six" to 6L, "eight" to 8L, "ten" to 10L, "twelve" to 12L,
    )
    private val ago = rx("\\b(?:in |over |during |within |since )?(?:the )?(?:last|past) (?:(half)(?: an)? |(\\d{1,3}|${counts.keys.joinToString("|")}) ?)?(hours?|minutes?|days?|mins?|hrs?|h)\\b")
    private val partOfDay = rx("\\b(since )?(?:(last night)|(this|yesterday) (morning|afternoon|evening)|(tonight))\\b")
    private val wholeDay = rx("\\b(since )?(yesterday|today)\\b")
    private val sinceWeekday = rx("\\bsince (?:last )?($WEEKDAY)\\b")

    private fun span(q: String, now: Instant, zone: ZoneId): Span? {
        val today = now.atZone(zone).toLocalDate()
        fun at(date: LocalDate, time: LocalTime): Instant = date.atTime(time).atZone(zone).toInstant()
        fun at(date: LocalDate, hour: Int): Instant = if (hour == 24) date.plusDays(1).atStartOfDay(zone).toInstant() else at(date, LocalTime.of(hour, 0))
        fun weekday(name: String): LocalDate = generateSequence(today) { it.minusDays(1) }.first { it.dayOfWeek.name.equals(name, ignoreCase = true) }

        between.find(q)?.let { m ->
            val g = m.groupValues
            // "Between 2 and 4pm" means the afternoon for both. Two bare numbers can be anything.
            if (g[5].isEmpty() && g[6].isEmpty() && g[2].isEmpty() && g[3].isEmpty()) return@let
            val from = clock(g[1], g[2], g[3].ifEmpty { g[6] }) ?: return@let
            val to = clock(g[4], g[5], g[6]) ?: return@let
            val day = if (at(today, from).isAfter(now)) today.minusDays(1) else today
            return Span(at(day, from), at(if (to.isAfter(from)) day else day.plusDays(1), to), m.value)
        }
        sinceClock.find(q)?.let { m ->
            val (named, hour, minute, half, after) = m.destructured
            if (minute.isEmpty() && half.isEmpty()) return@let
            val time = clock(hour, minute, half) ?: return@let
            val day = when (val name = named.ifEmpty { after }.lowercase()) {
                // At 07:00, "since 22:00" means last night.
                "" -> if (at(today, time).isAfter(now)) today.minusDays(1) else today
                "today" -> today
                "yesterday" -> today.minusDays(1)
                else -> weekday(name)
            }
            return Span(at(day, time), null, m.value)
        }
        beforeClock.find(q)?.let { m ->
            if (m.groupValues[2].isEmpty() && m.groupValues[3].isEmpty()) return@let
            val time = clock(m.groupValues[1], m.groupValues[2], m.groupValues[3]) ?: return@let
            return Span(null, at(today, time), m.value)
        }
        ago.find(q)?.let { m ->
            val (half, count, unit) = m.destructured
            val n = if (count.isEmpty()) 1L else count.toLongOrNull() ?: counts.getValue(count.lowercase())
            val one = when (unit.first().lowercaseChar()) {
                'h' -> if (half.isEmpty()) Duration.ofHours(1) else Duration.ofMinutes(30)
                'd' -> if (half.isEmpty()) Duration.ofDays(1) else Duration.ofHours(12)
                else -> Duration.ofMinutes(1)
            }
            return Span(now.minus(one.multipliedBy(n)), null, m.value)
        }
        partOfDay.find(q)?.let { m ->
            val (since, night, day, part, tonight) = m.destructured
            val open = since.isNotEmpty()
            if (night.isNotEmpty()) return Span(at(today.minusDays(1), 18), at(today, 6).takeUnless { open }, m.value)
            val date = if (day.equals("yesterday", true)) today.minusDays(1) else today
            val (from, to) = when {
                tonight.isNotEmpty() || part.equals("evening", true) -> 18 to 24
                part.equals("afternoon", true) -> 12 to 18
                else -> 0 to 12
            }
            return Span(at(date, from), at(date, to).takeUnless { open }, m.value)
        }
        sinceWeekday.find(q)?.let { return Span(at(weekday(it.groupValues[1]), 0), null, it.value) }
        wholeDay.find(q)?.let { m ->
            val yesterday = m.groupValues[2].equals("yesterday", true)
            val start = if (yesterday) today.minusDays(1) else today
            return Span(at(start, 0), at(today, 0).takeIf { yesterday && m.groupValues[1].isEmpty() }, m.value)
        }
        return null
    }

    private fun clock(hour: String, minute: String, half: String): LocalTime? {
        var h = hour.toInt()
        if (half.equals("pm", true) && h < 12) h += 12
        if (half.equals("am", true) && h == 12) h = 0
        return runCatching { LocalTime.of(h, minute.ifEmpty { "0" }.toInt()) }.getOrNull()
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
/** The best [hits], and how many messages matched in all. */
data class Found(val hits: List<Hit>, val total: Int)

object LexicalSearch {
    private const val K1 = 1.2
    private const val B = 0.6

    fun search(rows: List<Pair<Observation, Conversation>>, terms: List<String>, limit: Int = 20): Found {
        if (terms.isEmpty()) {
            return Found(rows.sortedByDescending { it.first.eventAt }.take(limit).map { Hit(it.first, it.second, 0.0) }, rows.size)
        }
        val query = terms.map { Words.stem(it.lowercase()) }.distinct()
        val docs = rows.map { (o, c) -> words(o.text, o.sender, c.channel) }
        val average = docs.sumOf { it.size }.toDouble() / docs.size.coerceAtLeast(1)
        val frequency = query.associateWith { q -> docs.count { q in it } }
        val matching = rows.indices.mapNotNull { i ->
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
        }
        return Found(matching.sortedWith(compareByDescending<Hit> { it.score }.thenByDescending { it.observation.eventAt }).take(limit), matching.size)
    }

    /** What a text can be found by. "payments-api" is also found as "payments". */
    fun words(vararg texts: String?): List<String> = Words.tokens(texts.filterNotNull().joinToString(" ")).flatMap(::parts).map(Words::stem)

    private fun parts(token: String): List<String> {
        val split = token.split('-', '_', '.', '\'').filter { it.length > 1 }
        return if (split.size > 1) split + token else listOf(token)
    }
}

object Answers {
    const val INSUFFICIENT = "Insufficient captured evidence."

    /** Kinds that answer an intent straight from ranked items. Null means search the messages instead. */
    private fun kinds(intent: Intent): Set<ItemKind>? = when (intent) {
        Intent.WAITING_ON_ME, Intent.DUE, Intent.REQUESTS -> setOf(ItemKind.REQUEST, ItemKind.BLOCKER)
        Intent.CHANGES -> setOf(ItemKind.DECISION, ItemKind.CHANGE, ItemKind.PROPOSAL, ItemKind.INCIDENT, ItemKind.RESOLUTION)
        Intent.OVERVIEW -> ItemKind.entries.toSet() - ItemKind.FYI
        Intent.GENERAL -> null
    }

    fun fromItems(intent: Intent): Boolean = kinds(intent) != null

    /** [words] come from [LexicalSearch.words] over the message, its sender and its channel. */
    fun accepts(q: Question, kind: ItemKind, owner: Owner, open: Boolean, hasDeadline: Boolean, at: Instant, words: Collection<String>): Boolean =
        kind in kinds(q.intent).orEmpty() &&
            (q.since == null || !at.isBefore(q.since)) && (q.until == null || at.isBefore(q.until)) &&
            (q.intent != Intent.WAITING_ON_ME || (owner == Owner.SELF && open)) &&
            (q.intent != Intent.DUE || (hasDeadline && open && owner != Owner.OTHER)) &&
            words.containsAll(q.stems)
}
