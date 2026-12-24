package io.github.arcbjorn.chuikanri.capture

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.os.Build
import android.os.PatternMatcher
import android.os.Process
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.arcbjorn.chuikanri.core.capture.Look
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.capture.Timekeeper
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.schedule.GapReason
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.CoverageRow
import io.github.arcbjorn.chuikanri.store.Records
import io.github.arcbjorn.chuikanri.store.Store
import io.github.arcbjorn.chuikanri.store.StoreState
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Decides what may be captured and moves it into the store in order. The gate is a plain in-memory
 * snapshot, so a callback on the main thread never waits for the database.
 */
class CaptureController(
    private val context: Context,
    private val store: Store,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val time: Timekeeper = Timekeeper(clock) { null },
    /** Called with fresh items after each batch, outside the store lock. */
    private val onDerived: suspend (List<Pair<String, DerivedItem>>, AppSettings, Long) -> Unit,
) {
    private class Gate(val generation: Long, val sources: Map<String, Source>)

    private sealed interface Event {
        val generation: Long
        /** [again] means that it was found on the screen, so it may have been counted before. */
        class Post(override val generation: Long, val source: Source, val snapshot: NotificationSnapshot, val link: LiveLinks.Link?, val again: Boolean) : Event
        class Malformed(override val generation: Long) : Event
        class Withdrawn(override val generation: Long, val containerId: String) : Event
    }

    @Volatile private var gate: Gate? = null
    private val deciding = Mutex()
    @Volatile private var listener: CaptureListener? = null
    @Volatile private var lostAt = SystemClock.elapsedRealtime()
    /** The listener connected, and what was on the screen at that moment has not been looked at yet. */
    private val behind = AtomicBoolean(false)
    /** The periods left open by an earlier process are closed. Only used inside [Store.write]. */
    private var adopted = false
    private val events = Channel<Event>(QUEUE)
    private val overflow = AtomicInteger()
    private val connected = MutableStateFlow(false)
    private val access = MutableStateFlow(hasAccess())
    private val checks = MutableStateFlow<Map<String, SourceCheck>>(emptyMap())
    val links = LiveLinks()

    val sourceChecks: Flow<Map<String, SourceCheck>> = checks
    val accessGranted: StateFlow<Boolean> = access

    private val storage = combine(store.state, store.outOfSpace, store.unsaved) { s, full, unsaved ->
        when {
            s is StoreState.Unavailable -> CaptureState.STORAGE_UNAVAILABLE
            unsaved -> CaptureState.NOT_SAVED
            else -> CaptureState.STORAGE_FULL.takeIf { full }
        }
    }

    val state: Flow<CaptureState> = combine(storage, store.settings, connected, access, checks) { problem, settings, on, granted, verified ->
        when {
            problem == CaptureState.STORAGE_UNAVAILABLE || problem == CaptureState.NOT_SAVED -> problem
            !settings.capture.enabled -> CaptureState.OFF
            settings.capture.paused -> if (settings.capture.lost) CaptureState.CHANGE_LOST else CaptureState.PAUSED
            problem != null -> problem
            !granted -> CaptureState.NO_ACCESS
            verified.isNotEmpty() && SourceCheck.VERIFIED !in verified.values ->
                if (SourceCheck.WRONG_SIGNER in verified.values) CaptureState.SOURCE_UNVERIFIED else CaptureState.SOURCE_MISSING
            !settings.scope.allowsAnything -> CaptureState.NOTHING_IN_SCOPE
            !on -> CaptureState.DISCONNECTED
            else -> CaptureState.LISTENING
        }
    }.distinctUntilChanged()

    val component = ComponentName(context, CaptureListener::class.java)

    /** Slack can be installed, replaced or switched off while this process runs. */
    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scope.launch { refresh() }
        }
    }

    fun start() {
        scope.launch { for (first in events) drain(first) }
        scope.launch { store.settings.collect { refresh() } }
        val changes = IntentFilter().apply {
            for (action in listOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REMOVED, Intent.ACTION_PACKAGE_CHANGED)) addAction(action)
            addDataScheme("package")
            for (source in Sources.all) addDataSchemeSpecificPart(source.packageName, PatternMatcher.PATTERN_LITERAL)
        }
        context.registerReceiver(packages, changes, Context.RECEIVER_NOT_EXPORTED)
    }

    fun hasAccess(): Boolean =
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(context, CaptureListener::class.java))

    /** Reads the system grant again, for example after returning from system settings. */
    fun recheckAccess() {
        val before = access.value
        access.value = hasAccess()
        // Also when something is still to be read again, for example because the phone was full.
        if (before != access.value || behind.get()) scope.launch { refresh() }
        if (access.value && gate != null && listener == null) rebind(startOver = SystemClock.elapsedRealtime() - lostAt > PATIENCE_MILLIS)
    }

    /**
     * Android binds the listener again by itself after most failures. Where it gave up, it still counts the
     * listener as wanted and ignores the plain request. Taking the wish back first makes it start over.
     * The user's permission stays as it is.
     */
    internal fun rebind(startOver: Boolean) {
        runCatching {
            if (startOver && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                lostAt = SystemClock.elapsedRealtime()
                NotificationListenerService.requestUnbind(component)
            }
            NotificationListenerService.requestRebind(component)
        }
    }

    // Called by the listener on the main thread

    fun onConnected(service: CaptureListener) {
        listener = service
        connected.value = true
        access.value = true
        behind.set(true)
        scope.launch { refresh() }
    }

    fun onDisconnected(service: CaptureListener) {
        if (listener !== service) return
        listener = null
        lostAt = SystemClock.elapsedRealtime()
        connected.value = false
        access.value = hasAccess()
        links.clear()
        scope.launch { refresh() }
    }

    fun onPosted(sbn: StatusBarNotification) {
        val open = gate ?: return
        val source = open.sources[sbn.packageName] ?: return
        if (sbn.user != Process.myUserHandle()) return
        submit(open, source, sbn)
    }

    /**
     * Swiping a notification away says nothing about the message. When Slack itself removes it, the message was
     * often read somewhere. That becomes a hint, never a decision.
     */
    fun onRemoved(sbn: StatusBarNotification, byItsApp: Boolean) {
        val open = gate ?: return
        val source = open.sources[sbn.packageName] ?: return
        if (sbn.user != Process.myUserHandle()) return
        links.forget(sbn.key)
        // Losing this one under load loses a hint, not a message, so it is not counted.
        if (byItsApp) events.trySend(Event.Withdrawn(open.generation, Records.containerId(source.adapter.sourceId, sbn.key)))
    }

    private fun submit(open: Gate, source: Source, sbn: StatusBarNotification, again: Boolean = false) {
        val snapshot = SnapshotReader.read(sbn, source.adapter.sourceId, clock.instant())
        val link = links.remember(sbn, Records.containerId(source.adapter.sourceId, sbn.key))
        val event = if (snapshot == null) Event.Malformed(open.generation) else Event.Post(open.generation, source, snapshot, link, again)
        if (events.trySend(event).isFailure) overflow.incrementAndGet()
    }

    // Gate

    /**
     * Sets the gate from the settings as they are now. They are read under the lock, because a slow caller
     * with older ones could otherwise open the gate again right after a pause.
     */
    private suspend fun refresh() {
        deciding.withLock {
            // No store means no opt-in, and then there is nothing to do and nothing to create.
            val settings = store.settingsNow()
            val sources = Sources.all.filter { it.enabled(settings) }
            val results = sources.associate { it.packageName to Sources.verify(context, it) }
            checks.value = results
            val next = if (!settings.capture.running) null else {
                Gate(store.currentGeneration, sources.filter { results[it.packageName] == SourceCheck.VERIFIED }.associateBy { it.packageName })
            }
            if (next == null) shut()
            cover(obstacle(settings, next))
            gate = next
        }
        // A store that could not be opened yet leaves this for the moment when it can.
        if (store.state.value.let { it is StoreState.Open || it is StoreState.FirstRun } && behind.getAndSet(false)) catchUp()
    }

    /** What keeps new messages from being captured, or null when nothing does. */
    private fun obstacle(settings: AppSettings, gate: Gate?): GapReason? = when {
        settings.capture.lost -> GapReason.NOT_CAPTURING
        settings.capture.enabled && settings.capture.paused -> GapReason.PAUSED
        gate == null -> GapReason.NOT_CAPTURING
        listener == null || !access.value -> GapReason.DISCONNECTED
        gate.sources.isEmpty() -> GapReason.NO_SOURCE
        !settings.scope.allowsAnything -> GapReason.NOTHING_IN_SCOPE
        else -> null
    }

    /** Records from when to when messages could be captured. The time in between is shown as a gap. */
    private suspend fun cover(obstacle: GapReason?) {
        store.write(store.currentGeneration) { r ->
            val now = clock.instant()
            adopt(r)
            when {
                obstacle != null -> r.dao.closeCoverage(now, obstacle.name)
                !r.dao.hasOpenCoverage() -> r.dao.insertCoverage(CoverageRow(start = now, aliveAt = now, end = null, endReason = null))
            }
        }
    }

    /**
     * A period that is still open when the app starts belongs to a process that ended without notice. It ends
     * when that process was last known to work. Everything after that was not captured.
     */
    private suspend fun adopt(r: Records) {
        if (!adopted) r.dao.closeAbandonedCoverage()
        adopted = true
    }

    /** Notes inside a write that capture still works at [now]. */
    suspend fun alive(r: Records, now: Instant) {
        adopt(r)
        r.dao.touchCoverage(now)
    }

    /** Closes the gate at once. Used before pausing and erasing, so nothing slips in while settings are saved. */
    fun shut() {
        gate = null
        links.clear()
    }

    /** Looks at what is still on screen. The reconciler drops anything outside the consent periods. */
    private fun catchUp() {
        val open = gate ?: return
        listener?.active(open.sources.keys)?.sortedBy { it.postTime }?.forEach { sbn ->
            if (sbn.user == Process.myUserHandle()) submit(open, open.sources.getValue(sbn.packageName), sbn, again = true)
        }
    }

    /**
     * Reads what Slack shows at this moment, only because the user asked for it. Nothing is stored or counted.
     */
    suspend fun look(): Looked {
        val service = listener ?: return Looked.NotConnected
        val settings = store.settingsNow()
        val sources = Sources.all.filter { it.enabled(settings) && Sources.verify(context, it) == SourceCheck.VERIFIED }.associateBy { it.packageName }
        if (sources.isEmpty()) return Looked.NoSource
        val looks = service.active(sources.keys, summaries = true).filter { it.user == Process.myUserHandle() }.sortedByDescending { it.postTime }.mapNotNull { sbn ->
            val source = sources.getValue(sbn.packageName)
            SnapshotReader.read(sbn, source.adapter.sourceId, clock.instant())?.let { Look.at(it, source.adapter, settings.scope) }
        }
        return Looked.Found(looks)
    }

    sealed interface Looked {
        data object NotConnected : Looked

        /** Slack is missing or not verified. The capture state says which. */
        data object NoSource : Looked
        class Found(val looks: List<Look>) : Looked
    }

    // User actions

    suspend fun enable() {
        val now = time.latest()
        store.update { it.copy(capture = it.capture.start(now)) } ?: return
        refresh()
        if (listener == null) recheckAccess()
    }

    suspend fun pause() = deciding.withLock {
        shut()
        val now = clock.instant()
        val end = time.earliest()
        store.update { it.copy(capture = it.capture.pause(end)) }
        store.write(store.currentGeneration) { it.dao.closeCoverage(now, GapReason.PAUSED.name) }
        Unit
    }

    suspend fun turnOff() = deciding.withLock {
        shut()
        val now = clock.instant()
        store.write(store.currentGeneration) { it.dao.closeCoverage(now, GapReason.NOT_CAPTURING.name) }
        store.update { it.copy(capture = it.capture.off()) }
        Unit
    }

    // Pipeline

    private suspend fun drain(first: Event) {
        val batch = ArrayList<Event>(BATCH)
        batch += first
        while (batch.size < BATCH) batch += events.tryReceive().getOrNull() ?: break
        process(batch)
    }

    private suspend fun process(batch: List<Event>) {
        val generation = batch.last().generation
        if (gate == null) return
        var lost = overflow.getAndSet(0)
        var done = 0
        val (settings, derived) = store.write(generation) { records ->
            // As they are at this moment. The user may have narrowed the scope while the message was on its way.
            val settings = records.settingsNow()
            if (!settings.capture.running) return@write settings to emptyList()
            val now = clock.instant()
            records.count(SkipReason.QUEUE_FULL.name, lost, now)
            // This is saved even when a message after it does not fit.
            lost = 0
            for (event in batch) {
                if (event.generation == generation) ingestTwice(records, event, settings)
                done++
            }
            settings to records.settle(time.earliest(), zone())
        } ?: run {
            if (store.outOfSpace.value) {
                // Counted with the next batch that can be written. What stays on the screen until then is read again.
                overflow.addAndGet(lost + batch.drop(done).count { it is Event.Post && !it.again })
                behind.set(true)
            }
            return
        }
        if (batch.any { it is Event.Post }) {
            store.foundSpace()
            if (behind.getAndSet(false)) catchUp()
        }
        onDerived(derived, settings, generation)
    }

    /** A failed write leaves its transaction untouched and message IDs are stable, so trying once more is safe. */
    private suspend fun ingestTwice(records: Records, event: Event, settings: AppSettings) {
        repeat(2) {
            try {
                return ingest(records, event, settings)
            } catch (e: SQLiteFullException) {
                throw e
            } catch (_: SQLiteException) {
                // Counted below when the second attempt fails as well.
            }
        }
        if (event !is Event.Withdrawn) records.count(SkipReason.MALFORMED.name, 1, clock.instant())
    }

    private suspend fun ingest(records: Records, event: Event, settings: AppSettings) = when (event) {
        is Event.Malformed -> records.count(SkipReason.MALFORMED.name, 1, clock.instant())
        is Event.Withdrawn -> records.withdraw(event.containerId, clock.instant())
        is Event.Post -> {
            val result = records.ingest(event.snapshot, event.source.adapter, settings, clock.instant())
            event.link?.conversation = result.conversationId
        }
    }

    private companion object {
        const val QUEUE = 256
        const val BATCH = 32
        const val PATIENCE_MILLIS = 30_000L
    }
}
