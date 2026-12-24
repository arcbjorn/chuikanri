package io.github.arcbjorn.chuikanri.core.schedule

import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@Serializable
enum class ScheduleMode { AUTOMATIC, ON_DEMAND }

/** Local wall-clock times as minutes of the day. They keep their meaning when the time zone changes. */
@Serializable
data class ScheduleConfig(
    val mode: ScheduleMode = ScheduleMode.AUTOMATIC,
    val analysisMinutes: Int = 30,
    val digestHours: Int = 2,
    val morning: Int = 8 * 60 + 30,
    val closeout: Int = 17 * 60 + 30,
    val quiet: QuietHours = QuietHours(),
)

@Serializable
data class QuietHours(val enabled: Boolean = true, val from: Int = 22 * 60, val to: Int = 7 * 60) {
    fun contains(at: Instant, zone: ZoneId): Boolean {
        if (!enabled || from == to) return false
        val t = at.atZone(zone).toLocalTime()
        val minute = t.hour * 60 + t.minute
        return if (from < to) minute in from until to else minute >= from || minute < to
    }
}

object LocalSchedule {
    /** In a spring gap the time moves forward, in an autumn overlap the first occurrence counts. Once per date either way. */
    fun on(date: LocalDate, minuteOfDay: Int, zone: ZoneId): Instant =
        ZonedDateTime.of(date, LocalTime.of(minuteOfDay / 60, minuteOfDay % 60), zone).toInstant()

    fun next(after: Instant, minuteOfDay: Int, zone: ZoneId): Instant {
        val today = after.atZone(zone).toLocalDate()
        return generateSequence(today) { it.plusDays(1) }.map { on(it, minuteOfDay, zone) }.first { it.isAfter(after) }
    }
}

@Serializable
enum class BriefKind { MORNING, CLOSEOUT, DIGEST, CATCH_UP, CUSTOM }

data class DueBrief(
    val kind: BriefKind,
    /** Unique per brief. Storing it twice is impossible, whatever woke us up. */
    val slot: String,
    val from: Instant,
    val to: Instant,
    /** Earlier slots this brief covers because the phone was off or the job was late. */
    val replaces: List<String> = emptyList(),
)

data class BriefState(
    val lastBriefEnd: Instant?,
    val doneSlots: Set<String>,
    val newestMaterial: Instant?,
    val activeSince: Instant,
)

object BriefPlanner {
    private val NEAR_SLOT: Duration = Duration.ofMinutes(45)
    /** How long a missed brief is still made up for. */
    val LOOKBACK: Duration = Duration.ofHours(24)

    fun due(now: Instant, zone: ZoneId, config: ScheduleConfig, state: BriefState): DueBrief? {
        if (config.mode == ScheduleMode.ON_DEMAND) return null
        val today = now.atZone(zone).toLocalDate()
        val slots = listOf(today.minusDays(1), today).flatMap { date ->
            listOf(
                Slot(BriefKind.MORNING, date, LocalSchedule.on(date, config.morning, zone)),
                Slot(BriefKind.CLOSEOUT, date, LocalSchedule.on(date, config.closeout, zone)),
            )
        }.sortedBy { it.at }
        val missed = slots.filter {
            !it.at.isAfter(now) && it.at.isAfter(state.activeSince) && Duration.between(it.at, now) < LOOKBACK && it.key !in state.doneSlots
        }
        val latest = missed.lastOrNull()
        // A slot counts as covered once any later scheduled brief exists.
        if (latest != null && slots.none { it.at.isAfter(latest.at) && it.key in state.doneSlots }) {
            val from = if (latest.kind == BriefKind.MORNING) {
                LocalSchedule.on(latest.date.minusDays(1), config.closeout, zone)
            } else {
                latest.date.atStartOfDay(zone).toInstant()
            }
            val earliest = missed.first()
            val start = if (missed.size > 1 && earliest.at.isBefore(from)) earliest.at else from
            return DueBrief(latest.kind, latest.key, start, now, (missed - latest).map { it.key })
        }
        return digest(now, zone, config, state)
    }

    private fun digest(now: Instant, zone: ZoneId, config: ScheduleConfig, state: BriefState): DueBrief? {
        if (config.digestHours <= 0 || config.quiet.contains(now, zone)) return null
        val from = listOfNotNull(state.lastBriefEnd, state.activeSince).max()
        if (Duration.between(from, now) < Duration.ofHours(config.digestHours.toLong())) return null
        if (state.newestMaterial == null || !state.newestMaterial.isAfter(from)) return null
        val nextSlot = minOf(LocalSchedule.next(now, config.morning, zone), LocalSchedule.next(now, config.closeout, zone))
        if (Duration.between(now, nextSlot) < NEAR_SLOT) return null
        return DueBrief(BriefKind.DIGEST, "DIGEST:${from.epochSecond}", from, now)
    }

    fun nextWake(now: Instant, zone: ZoneId, config: ScheduleConfig): Instant? =
        if (config.mode == ScheduleMode.ON_DEMAND) null
        else minOf(LocalSchedule.next(now, config.morning, zone), LocalSchedule.next(now, config.closeout, zone))

    private data class Slot(val kind: BriefKind, val date: LocalDate, val at: Instant) {
        val key get() = "${kind.name}:$date"
    }
}
