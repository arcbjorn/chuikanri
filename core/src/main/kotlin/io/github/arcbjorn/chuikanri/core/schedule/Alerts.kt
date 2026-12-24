package io.github.arcbjorn.chuikanri.core.schedule

import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Origin
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.rank.ReasonCode
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

@Serializable
data class AlertSettings(
    /** Both alert kinds are off until the user turns them on. */
    val incidents: Boolean = false,
    val incidentsInQuietHours: Boolean = false,
    val briefs: Boolean = false,
    /** Counts on the widget and in alerts. Off means the neutral "Brief ready". */
    val showCounts: Boolean = false,
)

enum class AlertVerdict { SEND, NOT_A_PAGE, OFF, PAUSED, ALREADY_SENT, TOO_OLD, QUIET_HOURS }

object AlertPolicy {
    /** An older page is no news any more. */
    val FRESH: Duration = Duration.ofMinutes(30)

    /** Repeated updates share one alert. A page after a resolution is a new one, and so is its alert. */
    fun key(id: String, item: DerivedItem): String =
        if (item.reasons.any { it.code == ReasonCode.INCIDENT_AGAIN }) "$id:${item.askedAt.epochSecond}" else id

    fun incident(
        item: DerivedItem, settings: AlertSettings, quiet: QuietHours,
        capturing: Boolean, alreadySent: Boolean, now: Instant, zone: ZoneId,
    ): AlertVerdict = when {
        item.kind != ItemKind.INCIDENT || item.priority != Priority.P0 || item.incidentKey == null || item.origin != Origin.RULES -> AlertVerdict.NOT_A_PAGE
        !settings.incidents -> AlertVerdict.OFF
        !capturing -> AlertVerdict.PAUSED
        alreadySent -> AlertVerdict.ALREADY_SENT
        Duration.between(item.askedAt, now) > FRESH -> AlertVerdict.TOO_OLD
        quiet.contains(now, zone) && !settings.incidentsInQuietHours -> AlertVerdict.QUIET_HOURS
        else -> AlertVerdict.SEND
    }

    fun brief(settings: AlertSettings, quiet: QuietHours, hasMaterial: Boolean, now: Instant, zone: ZoneId): Boolean =
        settings.briefs && hasMaterial && !quiet.contains(now, zone)
}
