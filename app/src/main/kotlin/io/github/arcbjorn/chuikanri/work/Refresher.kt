package io.github.arcbjorn.chuikanri.work

import android.content.Context
import io.github.arcbjorn.chuikanri.capture.CaptureController
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.schedule.AlertPolicy
import io.github.arcbjorn.chuikanri.core.schedule.AlertVerdict
import io.github.arcbjorn.chuikanri.core.schedule.BriefKind
import io.github.arcbjorn.chuikanri.core.schedule.BriefPlanner
import io.github.arcbjorn.chuikanri.model.Analyst
import io.github.arcbjorn.chuikanri.model.StateNames
import io.github.arcbjorn.chuikanri.store.AlertRow
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.Store
import io.github.arcbjorn.chuikanri.widget.BriefWidget
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    /** The app is on the screen. A brief that is made now needs no notification. */
    @Volatile var inFront = false
    private val planning = Mutex()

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
        val last = store.openRecords()?.let { r -> r.unlessClosed(null) { r.dao.state(StateNames.LAST_ANALYSIS) } } ?: 0
        val due = clock.millis() - last >= Duration.ofMinutes(settings.schedule.analysisMinutes.toLong()).toMillis()
        if (due) analyst.run(manual = false, SCHEDULED_BUDGET)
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
        reschedule()
        if (purged == true) BriefWidget.refresh(context)
        return settings
    }

    /**
     * Plans the jobs from the settings as they are now. They are read under the lock, because a slow caller with
     * older ones could otherwise plan jobs after capture was turned off, or cancel them after it was turned on.
     */
    suspend fun reschedule() = planning.withLock {
        val settings = store.settingsNow()
        val now = clock.instant()
        if (settings.capture.enabled) jobs.schedule(settings.schedule, BriefPlanner.nextWake(now, zone(), settings.schedule), now) else jobs.cancelAll()
    }

    private suspend fun brief() {
        val settings = store.settingsNow()
        val now = clock.instant()
        val created = store.write(store.currentGeneration) { r -> listOfNotNull(r.createDueBrief(settings, now, zone())) }?.firstOrNull() ?: return
        if (inFront) return
        // The fixed briefs remind of everything open. A digest in between only interrupts for something new.
        val material = if (created.due.kind == BriefKind.DIGEST) created.fresh else created.relevant
        if (AlertPolicy.brief(settings.alerts, settings.schedule.quiet, material > 0, now, zone())) {
            alerts.brief(created.relevant.takeIf { settings.alerts.showCounts }, Duration.ofHours(settings.retentionHours.toLong()))
        }
    }

    /** Runs after every captured batch. Rules only, the model is never started from here. */
    suspend fun afterCapture(items: List<Pair<String, DerivedItem>>, settings: AppSettings, generation: Long) {
        val now = clock.instant()
        for ((id, item) in items) {
            fun verdict(sent: Boolean) = AlertPolicy.incident(item, settings.alerts, settings.schedule.quiet, settings.capture.running, sent, now, zone())
            if (verdict(sent = false) != AlertVerdict.SEND) continue
            // The insert decides who sends, so two batches can never alert for the same incident.
            val first = store.write(generation) { it.dao.insertAlert(AlertRow(AlertPolicy.key(id, item), now)) != -1L } ?: return
            if (verdict(sent = !first) == AlertVerdict.SEND) alerts.incident(Duration.ofHours(settings.retentionHours.toLong()))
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
