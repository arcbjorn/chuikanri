package io.github.arcbjorn.chuikanri.store

import io.github.arcbjorn.chuikanri.core.capture.CaptureWindows
import io.github.arcbjorn.chuikanri.core.model.Profile
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.schedule.AlertSettings
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant

/** All user settings in one encrypted row. They contain names, so they never go to preferences files. */
@Serializable
data class AppSettings(
    val onboarded: Boolean = false,
    val policyAcknowledgedAt: Long? = null,
    val profile: Profile = Profile(),
    val scope: Scope = Scope(),
    val capture: CaptureSettings = CaptureSettings(),
    val schedule: ScheduleConfig = ScheduleConfig(),
    val alerts: AlertSettings = AlertSettings(),
    val retentionHours: Int = Retention.DEFAULT,
    val lock: LockSettings = LockSettings(),
    val model: ModelSettings = ModelSettings(),
    /** Only read by debug builds. Release builds have no synthetic source to accept. */
    val acceptSyntheticPublisher: Boolean = false,
)

/** Consent as a list of periods. A pause closes the current one, and closed gaps are never filled in. */
@Serializable
data class CaptureSettings(
    val periods: List<Period> = emptyList(),
    val paused: Boolean = false,
    /** Paused by the app, because a change was lost, see [Records.distrust]. */
    val lost: Boolean = false,
) {
    val enabled: Boolean get() = periods.isNotEmpty()
    val running: Boolean get() = periods.lastOrNull()?.let { it.to == null } == true
    val since: Instant? get() = periods.firstOrNull()?.let { Instant.ofEpochMilli(it.from) }

    fun windows() = CaptureWindows(periods.map { Instant.ofEpochMilli(it.from) to it.to?.let(Instant::ofEpochMilli) })

    fun start(now: Instant) = if (running) this else CaptureSettings((periods + Period(now.toEpochMilli())).takeLast(KEEP), false)

    fun pause(now: Instant) = if (!running) copy(paused = enabled) else CaptureSettings(closed(now), true)

    fun off() = CaptureSettings()

    val latest: Instant? get() = periods.maxOfOrNull { maxOf(it.from, it.to ?: it.from) }?.let(Instant::ofEpochMilli)

    /**
     * For what a clock noted that ran ahead, see [Records.correctTimes]. Nobody knows when a period really began or
     * ended, so it is not moved: one that is open begins now, and one whose end is unknown allows nothing any more.
     */
    fun shrunk(limit: Instant, now: Instant) = copy(
        periods = periods.map { p ->
            val from = if (p.from > limit.toEpochMilli()) now.toEpochMilli() else p.from
            Period(from, p.to?.let { if (it > limit.toEpochMilli() || it < from) from else it })
        },
    )

    /** For consent that may have ended without anybody having saved it. */
    fun withdrawn() = CaptureSettings(if (running) periods.dropLast(1) + periods.last().let { it.copy(to = it.from) } else periods, paused = true, lost = true)

    private fun closed(now: Instant) = periods.dropLast(1) + periods.last().copy(to = now.toEpochMilli())

    private companion object {
        const val KEEP = 200
    }
}

@Serializable
data class Period(val from: Long, val to: Long? = null)

@Serializable
data class LockSettings(val enabled: Boolean = true)

@Serializable
data class ModelSettings(val file: String? = null, val name: String? = null, val sha256: String? = null, val preferCpu: Boolean = false)

object SettingsCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    fun encode(s: AppSettings): String = json.encodeToString(s)
    fun decode(text: String?): AppSettings = if (text == null) AppSettings() else json.decodeFromString(text)
}
