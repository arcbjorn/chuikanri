package io.github.arcbjorn.chuikanri.work

import android.content.Context
import io.github.arcbjorn.chuikanri.capture.CaptureController
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.schedule.AlertPolicy
import io.github.arcbjorn.chuikanri.core.schedule.AlertVerdict
import io.github.arcbjorn.chuikanri.core.schedule.BriefPlanner
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleMode
import io.github.arcbjorn.chuikanri.model.Analyst
import io.github.arcbjorn.chuikanri.model.StateNames
import io.github.arcbjorn.chuikanri.store.AlertRow
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.Store
import io.github.arcbjorn.chuikanri.widget.BriefWidget
import java.time.Clock
import java.time.Duration
import java.time.ZoneId

/** The one path for scheduled, manual and start-up work, so all of them keep the same rules. */
class Refresher(
    private val context: Context,
    private val store: Store,
    private val capture: CaptureController,
    private val analyst: Analyst,
    private val alerts: Alerts,
    private val jobs: Jobs,
    private val clock: Clock,
    private val zone: () -> ZoneId,
) {
    /** Returns false when work is left that a later run should pick up. */
    suspend fun run(manual: Boolean): Boolean {
        val settings = maintain() ?: return true
        if (!settings.capture.running) return true
        val done = analyst.run(manual, if (manual) MANUAL_BUDGET else SCHEDULED_BUDGET)
        brief()
        BriefWidget.refresh(context)
        return done
    }

    suspend fun opened() {
        val settings = maintain() ?: return
        if (!settings.capture.running) return
        brief()
        val last = store.openRecords()?.dao?.state(StateNames.LAST_ANALYSIS) ?: 0
        val due = clock.millis() - last >= Duration.ofMinutes(settings.schedule.analysisMinutes.toLong()).toMillis()
        if (due && settings.schedule.mode == ScheduleMode.AUTOMATIC) analyst.run(manual = false, SCHEDULED_BUDGET)
    }

    /** Expiry first: nothing past retention may reach the model, a brief or the widget. */
    suspend fun maintain(): AppSettings? {
        store.openRecords() ?: return null
        val settings = store.settingsNow()
        val now = clock.instant()
        capture.recheckAccess()
        val purged = store.write(store.currentGeneration) { r ->
            if (settings.capture.running && capture.hasAccess()) r.dao.touchCoverage(now)
            r.purge(settings, now, zone())
        }
        reschedule(settings)
        if (purged == true) BriefWidget.refresh(context)
        return settings
    }

    fun reschedule(settings: AppSettings) {
        if (settings.capture.enabled) jobs.schedule(settings.schedule, BriefPlanner.nextWake(clock.instant(), zone(), settings.schedule), clock.instant()) else jobs.cancelAll()
    }

    private suspend fun brief() {
        val settings = store.settingsNow()
        val now = clock.instant()
        val created = store.write(store.currentGeneration) { r -> listOfNotNull(r.createDueBrief(settings, now, zone())) }?.firstOrNull() ?: return
        if (AlertPolicy.brief(settings.alerts, settings.schedule.quiet, created.second > 0, now, zone())) {
            alerts.brief(created.second.takeIf { settings.alerts.showCounts })
        }
    }

    /** Runs after every captured batch. Rules only, the model is never started from here. */
    suspend fun afterCapture(items: List<Pair<String, DerivedItem>>, settings: AppSettings, generation: Long) {
        val now = clock.instant()
        for ((key, item) in items) {
            fun verdict(sent: Boolean) = AlertPolicy.incident(item, settings.alerts, settings.schedule.quiet, settings.capture.running, sent, now, zone())
            if (verdict(sent = false) != AlertVerdict.SEND) continue
            // The insert decides who sends, so two batches can never alert for the same incident.
            val first = store.write(generation) { it.dao.insertAlert(AlertRow(key, now)) != -1L } ?: return
            if (verdict(sent = !first) == AlertVerdict.SEND) alerts.incident()
        }
        if (settings.alerts.showCounts && items.isNotEmpty()) BriefWidget.refresh(context)
    }

    suspend fun clearSurfaces() {
        alerts.cancelAll()
        BriefWidget.refresh(context)
    }

    companion object {
        /** WorkManager stops a worker after ten minutes. This leaves room to finish cleanly. */
        val SCHEDULED_BUDGET: Duration = Duration.ofMinutes(6)
        val MANUAL_BUDGET: Duration = Duration.ofMinutes(5)
    }
}
