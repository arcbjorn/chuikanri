package io.github.arcbjorn.chuikanri.work

import android.content.Context
import io.github.arcbjorn.chuikanri.capture.CaptureController
import io.github.arcbjorn.chuikanri.core.capture.TrueClock
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.schedule.AlertPolicy
import io.github.arcbjorn.chuikanri.core.schedule.AlertVerdict
import io.github.arcbjorn.chuikanri.core.schedule.BriefKind
import io.github.arcbjorn.chuikanri.core.schedule.BriefPlanner
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleMode
import io.github.arcbjorn.chuikanri.model.Analyst
import io.github.arcbjorn.chuikanri.model.StateNames
import io.github.arcbjorn.chuikanri.store.AlertRow
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.Store
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.widget.BriefWidget
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.time.ZoneId
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    /** What the jobs should do next, and when everything was last looked after. */
    @Volatile private var nextBrief: Instant? = null
    @Volatile private var lastRound = Instant.EPOCH
    private val planning = Mutex()
    private val running = AtomicInteger()
    /** The first round after a start has looked for pages that the process before could not announce. */
    @Volatile private var lookedBack = false
    /** Alerts of this process. On a full phone this is the only note. */
    private val sent = ConcurrentHashMap.newKeySet<String>()

    /** Returns false when work is left that a later run should pick up. */
    suspend fun run(manual: Boolean): Boolean {
        running.incrementAndGet()
        try {
            val settings = prepare() ?: return true
            if (!settings.capture.running) return true
            val done = analyst.run(manual, if (manual) MANUAL_BUDGET else SCHEDULED_BUDGET)
            BriefWidget.refresh(context)
            return done
        } finally {
            // Last, because planning the next brief replaces the job that may be running this.
            withContext(NonCancellable) {
                running.decrementAndGet()
                reschedule()
            }
        }
    }

    suspend fun opened() {
        val settings = maintain() ?: return
        if (!settings.capture.running) return
        val last = store.openRecords()?.let { r -> r.unlessClosed(null) { r.dao.state(StateNames.LAST_ANALYSIS) } } ?: 0
        val due = clock.millis() - last >= Duration.ofMinutes(settings.schedule.analysisMinutes.toLong()).toMillis()
        if (due) analyst.run(manual = false, SCHEDULED_BUDGET)
    }

    /**
     * Android may hold the jobs back for hours while the phone sleeps, or after a long analysis has used up the
     * time it grants. So this also runs when the screen turns on and when a message arrives. Usually nothing is late.
     */
    suspend fun catchUp() {
        val now = clock.instant()
        if (lastRound == Instant.EPOCH) return
        val late = nextBrief?.let { !now.isBefore(it) } == true
        if (late || now.isBefore(lastRound) || Duration.between(lastRound, now) > LATE) maintain()
    }

    /**
     * Runs while the app is on the screen. What cites an expired message is hidden until it is ranked again, and an
     * open request must not be missing until the next job does that.
     */
    suspend fun keepFresh() {
        while (true) {
            val cutoff = Retention.cutoff(clock.instant(), store.settingsNow().retentionHours)
            val oldest = store.openRecords()?.let { r -> r.unlessClosed(null) { r.dao.oldestAnchor() } }
            val expired = oldest?.isBefore(cutoff) == true
            if (expired) maintain()
            // At most half a minute, because newer settings or messages can change what comes next.
            val left = if (oldest == null) ROUND else Duration.between(cutoff, oldest).plusMillis(1)
            delay((if (expired) PAUSE else minOf(left, ROUND)).toMillis())
        }
    }

    /** The clock or the time zone was set. The periodic job counts from when it last ran, which may be a time in the future. */
    suspend fun clockChanged() {
        prepare()
        reschedule(startOver = true)
    }

    /** After a change in the settings. No brief yet, because a time that was mistyped would use up the one of today. */
    suspend fun settingsChanged() {
        prepare(briefs = false)
        reschedule()
    }

    /** Everything that is quick: expiry, a brief that is due, and the plan for the next jobs. */
    suspend fun maintain(): AppSettings? = prepare().also { reschedule() }

    /**
     * Expiry first: nothing past retention may reach the model, a brief or the widget. The brief comes before
     * any analysis, which can take minutes. It only lists items, so what the model adds later still shows up.
     */
    private suspend fun prepare(briefs: Boolean = true): AppSettings? {
        store.openRecords() ?: return null
        val settings = store.settingsNow()
        capture.recheckAccess()
        lastRound = clock.instant()
        val generation = store.currentGeneration
        // Ranking a page and announcing it belong together, even when the job that does it is replaced meanwhile.
        val changed = withContext(NonCancellable) {
            var late = emptyList<Pair<String, DerivedItem>>()
            val purged = store.write(generation) { r ->
                val now = clock.instant()
                if (TrueClock.isCertain(clock)) r.correctTimes(now)
                capture.alive(r, now)
                if (!lookedBack) r.rankPagesAgain(now.minus(AlertPolicy.FRESH))
                // Before the cleanup, which ranks as well but tells nobody what it found.
                late = r.settle(now, zone())
                r.purge(settings, now, zone())
            }
            if (purged != null) lookedBack = true
            alert(late, settings, generation)
            purged == true || late.isNotEmpty()
        }
        if (briefs && settings.capture.running) brief()
        if (changed) BriefWidget.refresh(context)
        return settings
    }

    /**
     * Plans the jobs from the settings as they are now. They are read under the lock, because a slow caller with
     * older ones could otherwise plan jobs after capture was turned off, or cancel them after it was turned on.
     */
    suspend fun reschedule(startOver: Boolean = false) = planning.withLock {
        store.openRecords()
        // A store that cannot be read at the moment says nothing about what the user wants.
        if (store.state.value is StoreState.Unavailable) return@withLock
        val settings = store.settingsNow()
        val now = clock.instant()
        nextBrief = if (settings.capture.enabled) BriefPlanner.nextWake(now, zone(), settings.schedule) else null
        when {
            // Replacing a job also cancels it when it is at work. The run plans the next brief itself at its end.
            settings.capture.enabled -> jobs.schedule(settings.schedule, nextBrief, now, keepBrief = running.get() > 0, startOver)
            // Nothing new comes in, but what is stored still has to be deleted on time.
            store.openRecords()?.dao?.oldestAnchor() != null -> jobs.schedule(settings.schedule.copy(mode = ScheduleMode.ON_DEMAND), nextBrief = null, now, startOver = startOver)
            else -> jobs.cancelAll()
        }
    }

    /** Making a brief and announcing it belong together, even when the job that does it is replaced meanwhile. */
    private suspend fun brief() = withContext(NonCancellable) {
        val settings = store.settingsNow()
        val now = clock.instant()
        val created = store.write(store.currentGeneration) { r ->
            // The user may have paused a moment ago.
            if (r.settingsNow().capture.running) listOfNotNull(r.createDueBrief(settings, now, zone())) else emptyList()
        }?.firstOrNull() ?: return@withContext
        // The fixed briefs remind of everything open. A digest in between only interrupts for something new.
        val material = if (created.due.kind == BriefKind.DIGEST) created.fresh else created.relevant
        if (!inFront && AlertPolicy.brief(settings.alerts, settings.schedule.quiet, material > 0, now, zone())) {
            alerts.brief(created.relevant.takeIf { settings.alerts.showCounts }, Duration.ofHours(settings.retentionHours.toLong()))
        }
        BriefWidget.refresh(context)
    }

    /** Runs after every captured batch. Rules only, the model is never started from here. */
    suspend fun afterCapture(items: List<Pair<String, DerivedItem>>, settings: AppSettings, generation: Long) {
        alert(items, settings, generation)
        if (settings.alerts.showCounts && items.isNotEmpty()) BriefWidget.refresh(context)
        catchUp()
    }

    private suspend fun alert(items: List<Pair<String, DerivedItem>>, settings: AppSettings, generation: Long) {
        val now = clock.instant()
        for ((id, item) in items) {
            fun verdict(sent: Boolean) = AlertPolicy.incident(item, settings.alerts, settings.schedule.quiet, settings.capture.running, sent, now, zone())
            if (verdict(sent = false) != AlertVerdict.SEND) continue
            val key = AlertPolicy.key(id, item)
            // The insert decides who sends, so two batches can never alert for the same incident.
            val noted = store.write(generation) { it.settingsNow().capture.running && it.dao.insertAlert(AlertRow(key, now)) != -1L }
            // Without space for the note, a page is still a page. After erasing it is none.
            val first = (noted ?: (generation == store.currentGeneration)) && sent.add("$generation $key")
            if (verdict(sent = !first) == AlertVerdict.SEND) alerts.incident(Duration.ofHours(settings.retentionHours.toLong()))
        }
    }

    suspend fun clearSurfaces() {
        alerts.cancelAll()
        BriefWidget.refresh(context)
    }

    companion object {
        /** WorkManager stops a worker after ten minutes. This leaves room to finish cleanly. */
        val SCHEDULED_BUDGET: Duration = Duration.ofMinutes(6)
        val MANUAL_BUDGET: Duration = Duration.ofMinutes(5)
        private val ROUND: Duration = Duration.ofSeconds(30)
        /** Ranking thousands of messages takes a moment, and in a busy hour one expires every few seconds. */
        private val PAUSE: Duration = Duration.ofSeconds(10)
        /** The slowest of the jobs runs every two hours. */
        private val LATE: Duration = Duration.ofMinutes(125)
    }
}
