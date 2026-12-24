package io.github.arcbjorn.chuikanri.ui

import io.github.arcbjorn.chuikanri.core.model.Deadline
import io.github.arcbjorn.chuikanri.core.model.Priority
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Format {
    private val time = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val day = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)
    private val dayOnly = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    fun moment(at: Instant, now: Instant, zone: ZoneId): String {
        val local = at.atZone(zone)
        val today = now.atZone(zone).toLocalDate()
        return when (local.toLocalDate()) {
            today -> time.format(local)
            today.minusDays(1) -> "yesterday ${time.format(local)}"
            today.plusDays(1) -> "tomorrow ${time.format(local)}"
            else -> day.format(local)
        }
    }

    fun age(at: Instant, now: Instant): String {
        val d = Duration.between(at, now)
        return when {
            d.toMinutes() < 1 -> "just now"
            d.toMinutes() < 60 -> "${d.toMinutes()} min ago"
            d.toHours() < 48 -> "${d.toHours()} h ago"
            else -> "${d.toDays()} days ago"
        }
    }

    /** The words from the message first, then what they resolve to, or why they do not. */
    fun deadline(d: Deadline, now: Instant, zone: ZoneId): String {
        val at = d.at
        val date = d.date
        val resolved = when {
            at != null -> moment(at, now, zone) + if (at.isBefore(now)) ", passed" else ""
            date != null -> dayOnly.format(date)
            else -> null
        }
        val problem = when (d.unresolved) {
            Deadline.Unresolved.NO_TIME_ZONE -> "time zone not stated"
            Deadline.Unresolved.AMBIGUOUS_ZONE -> "time zone unclear"
            Deadline.Unresolved.AMBIGUOUS_DATE -> "date unclear"
            Deadline.Unresolved.UNTRUSTED_SOURCE_TIME -> "message time unknown"
            null -> null
        }
        val detail = listOfNotNull(resolved, problem).joinToString(", ")
        return if (detail.isEmpty()) "“${d.literal}”" else "“${d.literal}” ($detail)"
    }

    fun minutes(minuteOfDay: Int): String = "%02d:%02d".format(Locale.ENGLISH, minuteOfDay / 60, minuteOfDay % 60)

    fun priority(p: Priority): String = when (p) {
        Priority.P0 -> "Incident"
        Priority.P1 -> "Needs you"
        Priority.P2 -> "Relevant"
        Priority.P3 -> "FYI"
    }

    /** Direction overrides can make text read differently from what it is. Show them instead of obeying them. */
    fun safe(text: String): String = text.replace(Regex("[\\u202A-\\u202E\\u2066-\\u2069]"), "\uFFFD")
}
