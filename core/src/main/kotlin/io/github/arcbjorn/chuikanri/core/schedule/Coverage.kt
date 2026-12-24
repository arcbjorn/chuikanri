package io.github.arcbjorn.chuikanri.core.schedule

import java.time.Duration
import java.time.Instant

enum class GapReason(val text: String) {
    NOT_CAPTURING("Capture was not running"),
    PAUSED("You paused capture"),
    DISCONNECTED("Android disconnected the listener"),
    PROCESS_ENDED("The app was not running"),
    NO_SOURCE("Slack was missing or could not be verified"),
    NOTHING_IN_SCOPE("Nothing was in scope"),
}

data class CoverageInterval(val start: Instant, val end: Instant?, val endReason: GapReason?)

data class Gap(val from: Instant, val to: Instant, val reason: GapReason)

object Coverage {
    private val NOISE: Duration = Duration.ofMinutes(1)

    /** Everything inside [from, to] that no interval covers. Short reconnects are left out. */
    fun gaps(intervals: List<CoverageInterval>, from: Instant, to: Instant): List<Gap> {
        val gaps = ArrayList<Gap>()
        var cursor = from
        var reason = GapReason.NOT_CAPTURING
        for (i in intervals.sortedBy { it.start }) {
            val end = i.end ?: to
            if (!end.isAfter(cursor)) {
                reason = i.endReason ?: reason
                continue
            }
            if (!i.start.isBefore(to)) break
            if (i.start.isAfter(cursor)) gaps += Gap(cursor, i.start, reason)
            cursor = maxOf(cursor, end)
            reason = i.endReason ?: GapReason.NOT_CAPTURING
        }
        if (cursor.isBefore(to)) gaps += Gap(cursor, to, reason)
        return gaps.filter { Duration.between(it.from, it.to) >= NOISE }
    }
}

enum class CaptureState { OFF, NO_ACCESS, PAUSED, DISCONNECTED, STORAGE_UNAVAILABLE, STORAGE_FULL, NOT_SAVED, CHANGE_LOST, SOURCE_MISSING, SOURCE_UNVERIFIED, NOTHING_IN_SCOPE, LISTENING }

enum class InferenceState { NOT_SET_UP, READY, RUNNING, DEFERRED_BATTERY, DEFERRED_HEAT, DEFERRED_MEMORY, OVERRUN, STOPPED, FAILED }

data class TodayFacts(
    val capture: CaptureState,
    val observations: Int,
    val openActions: Int,
    val hiddenPreviews: Int,
    val excluded: Int,
    val inference: InferenceState,
    val pendingAnalysis: Int,
)

/** One plain sentence for why the screen looks the way it does. Quiet never means "all clear". */
object StatusText {
    fun headline(f: TodayFacts): String? = when (f.capture) {
        CaptureState.OFF -> "Capture is off. Nothing new is being recorded."
        CaptureState.NO_ACCESS -> "Notification access is not granted, so nothing can be captured."
        CaptureState.PAUSED -> "Capture is paused. Messages that arrive now are not recorded later."
        CaptureState.DISCONNECTED -> "Android has disconnected the listener. New messages may be missing."
        CaptureState.STORAGE_UNAVAILABLE -> "The encrypted store cannot be opened, so nothing is being recorded."
        CaptureState.STORAGE_FULL -> "This phone ran out of space, so the latest messages could not be stored. Free some space if you have not yet."
        CaptureState.NOT_SAVED -> "This phone ran out of space, so your last change in the settings is not saved. It applies until Android closes this app. Free some space."
        CaptureState.CHANGE_LOST -> "This phone ran out of space, and your last change to what may be captured was lost. Nothing is captured until you have checked it and resume."
        CaptureState.SOURCE_MISSING -> "Slack is not installed on this profile, so there is nothing to capture."
        CaptureState.SOURCE_UNVERIFIED -> "The installed Slack app could not be verified, so its notifications are ignored."
        CaptureState.NOTHING_IN_SCOPE -> "Nothing is in scope yet, so every notification is dropped. Choose what may be captured."
        CaptureState.LISTENING -> null
    }

    fun empty(f: TodayFacts): String = when {
        f.observations == 0 && f.hiddenPreviews > 0 ->
            "Slack sent ${plural(f.hiddenPreviews, "notification")} without a preview, so there was no text to read."
        f.observations == 0 && f.excluded > 0 ->
            "Nothing in scope. ${plural(f.excluded, "notification")} fell outside your scope and ${if (f.excluded == 1) "was" else "were"} not stored."
        f.observations == 0 -> "No Slack notifications were captured in this period. That does not mean nothing was sent."
        f.openActions == 0 -> "No open requests in ${plural(f.observations, "captured message")}. Messages that sent no notification are not included."
        else -> ""
    }

    fun inference(f: TodayFacts): String? = when (f.inference) {
        InferenceState.DEFERRED_BATTERY -> "Model analysis is waiting for battery. Showing rules only for ${plural(f.pendingAnalysis, "message")}."
        InferenceState.DEFERRED_HEAT -> "Model analysis is waiting for the phone to cool down. Showing rules only for ${plural(f.pendingAnalysis, "message")}."
        InferenceState.DEFERRED_MEMORY -> "Not enough free memory for the model. Showing rules only for ${plural(f.pendingAnalysis, "message")}."
        InferenceState.OVERRUN -> "Analysis ran out of time. ${plural(f.pendingAnalysis, "message")} left, showing rules only for those."
        InferenceState.STOPPED -> "The analysis was stopped. ${plural(f.pendingAnalysis, "message")} left, showing rules only for those."
        InferenceState.FAILED -> "The model failed on the last run. Showing rules only."
        InferenceState.RUNNING -> "The local model is reading ${plural(f.pendingAnalysis, "message")}."
        InferenceState.NOT_SET_UP, InferenceState.READY -> null
    }

    fun plural(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"
}

object Retention {
    val CHOICES = listOf(6, 12, 24, 48, 72)
    const val DEFAULT = 24

    fun cutoff(now: Instant, hours: Int): Instant = now.minus(Duration.ofHours((if (hours in CHOICES) hours else DEFAULT).toLong()))
}
