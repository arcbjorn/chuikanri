package io.github.arcbjorn.chuikanri.core.rank

import io.github.arcbjorn.chuikanri.core.model.Deadline
import io.github.arcbjorn.chuikanri.core.model.Deadline.Unresolved
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Finds a deadline and keeps its literal wording. It only resolves to a date or an instant when the
 * message time is trustworthy and the wording leaves one reading.
 */
object Deadlines {
    private const val TIME = "(?:[01]?\\d|2[0-3])(?::[0-5]\\d)?\\s?(?:am|pm)\\b|(?:[01]?\\d|2[0-3]):[0-5]\\d\\b|noon\\b|midnight\\b"
    private const val ZONE = "(?:\\s?(?:UTC|GMT|CEST|CET|EEST|EET|WEST|WET|EST|EDT|CST|CDT|MST|MDT|PST|PDT|BST|IST|JST|AEST|AEDT)\\b)?"
    private const val WEEKDAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)day\\b"
    private const val DAY = "(?:today|tonight|tomorrow(?: morning| afternoon| evening| night)?)\\b|this (?:morning|afternoon|evening|week)\\b|next week\\b|(?:next |this )?$WEEKDAY|\\d{4}-\\d{2}-\\d{2}\\b"
    private const val END = "(?:EOD|COB|EOW)\\b|(?:the )?end of (?:the )?(?:day|week)\\b"
    private const val LEAD = "(?:by|before|until|till|due(?: on| by)?|no later than|not later than)\\s+"

    private val patterns = listOf(
        "$LEAD(?:(?:$DAY)(?:\\s+(?:at\\s+)?(?:$TIME)$ZONE)?|(?:$TIME)$ZONE(?:\\s+(?:$DAY))?|$END)",
        "\\b(?:with)?in (?:the next )?(?:\\d{1,3}|an?|half an) ?(?:minutes?|mins?|hours?|hrs?|h|m)\\b",
        "\\b(?:$DAY)(?:\\s+(?:at\\s+)?(?:$TIME)$ZONE)?",
        "\\b(?:$END)",
        "\\bat (?:$TIME)$ZONE",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    fun find(text: String): String? {
        val normalized = Words.normalize(text)
        for (pattern in patterns) pattern.find(normalized)?.let { return it.value.trim() }
        return null
    }

    /** Whether the words name a time at all. "Before the launch" and "#42" do not. */
    fun names(words: String): Boolean = find(words) != null || time(words.lowercase()) != null

    fun resolve(literal: String, sourceTime: Instant, trusted: Boolean, zone: ZoneId): Deadline {
        val words = literal.lowercase()
        val soon = Regex("today|tonight|tomorrow|this (morning|afternoon|evening)|eod|cob|end of (the )?day|minute|min\\b|mins\\b|hour|hrs?\\b|\\d ?[hm]\\b|\\d:\\d\\d|\\d ?(am|pm)|noon|midnight")
            .containsMatchIn(words)
        if (!trusted) return Deadline(literal, unresolved = Unresolved.UNTRUSTED_SOURCE_TIME, nearTerm = soon)

        duration(words)?.let { return Deadline(literal, at = sourceTime.plus(it), nearTerm = it <= NEAR) }

        val local = sourceTime.atZone(zone).toLocalDate()
        val date = date(words, local)
        val near = when (date) {
            is Day.On -> !date.date.isAfter(local.plusDays(2))
            else -> soon
        }
        val time = time(words)
        if (time == null) {
            return when (date) {
                is Day.On -> Deadline(literal, date = date.date, nearTerm = near)
                else -> Deadline(literal, unresolved = Unresolved.AMBIGUOUS_DATE, nearTerm = near)
            }
        }
        val onDate = (date as? Day.On)?.date
        // Without a zone we cannot know whose 15:00 is meant. The date alone may still be clear.
        val name = zoneName.find(literal)?.value?.uppercase()
            ?: return Deadline(literal, date = onDate, unresolved = Unresolved.NO_TIME_ZONE, nearTerm = near)
        val known = zones[name] ?: return Deadline(literal, date = onDate, unresolved = Unresolved.AMBIGUOUS_ZONE, nearTerm = near)
        if (date === Day.Unclear) return Deadline(literal, unresolved = Unresolved.AMBIGUOUS_DATE, nearTerm = near)

        val day = onDate ?: sourceTime.atOffset(known.offset).toLocalDate()
        val at = day.atTime(time).toInstant(known.offset)
        return when {
            // People write "CET" in July and usually mean local time there. That is two possible instants.
            known.region != null && known.region.rules.getOffset(at) != known.offset ->
                Deadline(literal, date = onDate, unresolved = Unresolved.AMBIGUOUS_ZONE, nearTerm = near)
            onDate == null && !at.isAfter(sourceTime) ->
                Deadline(literal, unresolved = Unresolved.AMBIGUOUS_DATE, nearTerm = near)
            else -> Deadline(literal, at = at, nearTerm = Duration.between(sourceTime, at) <= NEAR)
        }
    }

    private val NEAR: Duration = Duration.ofHours(48)

    private fun duration(words: String): Duration? {
        val m = Regex("in (?:the next )?(\\d{1,3}|an?|half an) ?(minutes?|mins?|m|hours?|hrs?|h)\\b").find(words) ?: return null
        val unit = m.groupValues[2]
        val minutes = unit.startsWith("m")
        return when (val n = m.groupValues[1]) {
            "a", "an" -> if (minutes) Duration.ofMinutes(1) else Duration.ofHours(1)
            "half an" -> if (minutes) null else Duration.ofMinutes(30)
            else -> if (minutes) Duration.ofMinutes(n.toLong()) else Duration.ofHours(n.toLong())
        }
    }

    private sealed interface Day {
        data class On(val date: LocalDate) : Day
        data object Unclear : Day
        data object Absent : Day
    }

    private fun date(words: String, today: LocalDate): Day {
        Regex("\\d{4}-\\d{2}-\\d{2}").find(words)?.let { m ->
            return runCatching { Day.On(LocalDate.parse(m.value)) }.getOrDefault(Day.Unclear)
        }
        if ("tomorrow" in words) return Day.On(today.plusDays(1))
        if (Regex("today|tonight|this (morning|afternoon|evening)|eod|cob|end of (the )?day").containsMatchIn(words)) return Day.On(today)
        val named = DayOfWeek.entries.firstOrNull { it.name.lowercase() in words }
        if (named != null) {
            // "Next Friday" means different days to different people, and so does "Friday" on a Friday.
            if ("next " in words || named == today.dayOfWeek) return Day.Unclear
            val ahead = (named.value - today.dayOfWeek.value + 7) % 7
            return Day.On(today.plusDays(ahead.toLong()))
        }
        if (Regex("week|eow").containsMatchIn(words)) return Day.Unclear
        return Day.Absent
    }

    private fun time(words: String): LocalTime? {
        if ("noon" in words) return LocalTime.NOON
        if ("midnight" in words) return null
        val m = Regex("(?<![\\d-])(\\d{1,2})(?::(\\d{2}))?\\s?(am|pm)?\\b(?!-)").findAll(words)
            .firstOrNull { it.groupValues[2].isNotEmpty() || it.groupValues[3].isNotEmpty() } ?: return null
        var hour = m.groupValues[1].toInt()
        when (m.groupValues[3]) {
            "am" -> if (hour == 12) hour = 0
            "pm" -> if (hour < 12) hour += 12
        }
        return runCatching { LocalTime.of(hour, m.groupValues[2].ifEmpty { "0" }.toInt()) }.getOrNull()
    }

    private class Known(val offset: ZoneOffset, val region: ZoneId?)

    private val zoneName = Regex("\\b(UTC|GMT|CEST|CET|EEST|EET|WEST|WET|EST|EDT|CST|CDT|MST|MDT|PST|PDT|BST|IST|JST|AEST|AEDT)\\b", RegexOption.IGNORE_CASE)

    /** CST, IST, BST and MST each name more than one zone, so they stay unresolved. */
    private val zones = mapOf(
        "UTC" to Known(ZoneOffset.UTC, null),
        "GMT" to Known(ZoneOffset.UTC, null),
        "CET" to Known(ZoneOffset.ofHours(1), ZoneId.of("Europe/Paris")),
        "CEST" to Known(ZoneOffset.ofHours(2), ZoneId.of("Europe/Paris")),
        "EET" to Known(ZoneOffset.ofHours(2), ZoneId.of("Europe/Athens")),
        "EEST" to Known(ZoneOffset.ofHours(3), ZoneId.of("Europe/Athens")),
        "EST" to Known(ZoneOffset.ofHours(-5), ZoneId.of("America/New_York")),
        "EDT" to Known(ZoneOffset.ofHours(-4), ZoneId.of("America/New_York")),
        "PST" to Known(ZoneOffset.ofHours(-8), ZoneId.of("America/Los_Angeles")),
        "PDT" to Known(ZoneOffset.ofHours(-7), ZoneId.of("America/Los_Angeles")),
        "JST" to Known(ZoneOffset.ofHours(9), null),
    )
}
