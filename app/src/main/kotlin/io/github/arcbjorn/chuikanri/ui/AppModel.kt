package io.github.arcbjorn.chuikanri.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.arcbjorn.chuikanri.capture.LiveLinks
import io.github.arcbjorn.chuikanri.capture.Sources
import io.github.arcbjorn.chuikanri.core.ask.Answers
import io.github.arcbjorn.chuikanri.core.ask.Hit
import io.github.arcbjorn.chuikanri.core.ask.Intent
import io.github.arcbjorn.chuikanri.core.ask.LexicalSearch
import io.github.arcbjorn.chuikanri.core.ask.QuestionReader
import io.github.arcbjorn.chuikanri.core.ask.SearchFilter
import io.github.arcbjorn.chuikanri.core.capture.ScopeFilter
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.demo.Demo
import io.github.arcbjorn.chuikanri.graph
import io.github.arcbjorn.chuikanri.model.Benchmark
import io.github.arcbjorn.chuikanri.model.BenchmarkReport
import io.github.arcbjorn.chuikanri.model.ImportException
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.BriefRow
import io.github.arcbjorn.chuikanri.store.ModelSettings
import io.github.arcbjorn.chuikanri.store.Records
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.widget.BriefWidget
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Today : Screen
    data object Briefings : Screen
    data object Ask : Screen
    data object Settings : Screen
    data class Item(val id: String) : Screen
    data class Brief(val id: Long) : Screen
    data class Range(val title: String, val from: Instant, val to: Instant, val by: By = By.SENT) : Screen {
        /** Slack delivers late, so "since you last looked" has to mean what arrived since then. */
        enum class By { SENT, ARRIVAL, OPEN }
    }
    data class ConversationView(val id: String) : Screen
    data class Sources(val ids: List<String>) : Screen
    data class Setting(val page: SettingPage) : Screen
}

enum class SettingPage(val title: String) {
    HEALTH("Capture and coverage"), SCOPE("What is captured"), YOU("You and your people"), INCIDENTS("Incident rules"),
    SCHEDULE("Schedule and quiet hours"), ALERTS("Alerts and widget"), RETENTION("How long data is kept"), LOCK("App lock"),
    MODEL("Local model"), ABOUT("Limits and privacy"), ERASE("Erase everything"),
}

/** Where a screen reads and writes: the encrypted live store or the in-memory demo. */
class Session(val reader: Reader, val records: Records, val settings: Flow<AppSettings>, val demo: Boolean, val generation: Long, scope: CoroutineScope) {
    /**
     * Null while loading. [keepReady] holds them while the unlocked app is on screen, so moving between
     * screens never shows an empty page. A few seconds after that they are forgotten.
     */
    val today: StateFlow<Today?> = reader.today.ready(scope)
    val items: StateFlow<List<ItemView>?> = reader.items.ready(scope)
    val briefs: StateFlow<List<BriefRow>?> = reader.briefs.ready(scope)
    val conversations: StateFlow<List<Conversation>?> = reader.conversations.ready(scope)

    suspend fun keepReady() = merge(today, items, briefs, conversations).collect { }

    private fun <T : Any> Flow<T>.ready(scope: CoroutineScope): StateFlow<T?> =
        stateIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = KEEP_MILLIS, replayExpirationMillis = 0), null)

    companion object {
        const val KEEP_MILLIS = 5_000L
    }
}

data class AskResult(
    val question: String,
    val claims: List<Line>,
    val matches: List<MessageView>,
    /** How many messages matched. Only the best of them are listed. */
    val matching: Int,
    /** Who wrote the answer lines. */
    val by: String,
    val from: Instant,
    val to: Instant,
    val note: String?,
) {
    data class Line(val text: String, val sources: List<String>, val detail: String? = null)
}

data class AskFilters(val hours: Int? = null, val partition: String? = null, val person: String = "", val channel: String = "")

sealed interface ImportState {
    data object Idle : ImportState
    data class Running(val progress: Float?) : ImportState
    data class Failed(val text: String) : ImportState
    data object Done : ImportState
}

/** Screen state lives here and in memory only. Nothing goes into saved instance state. */
class AppModel(application: Application) : AndroidViewModel(application) {
    val graph = application.graph
    private val stack = MutableStateFlow<List<Screen>>(listOf(Screen.Today))
    val screens: StateFlow<List<Screen>> = stack
    private val running = MutableStateFlow<Demo.Running?>(null)
    val unlocked = MutableStateFlow(false)

    /** Kept here because the first saved answer creates the store, which rebuilds the screen around it. */
    val setupStep = MutableStateFlow(0)
    val settings: StateFlow<AppSettings?> = graph.store.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val storeState: StateFlow<StoreState> = graph.store.state

    /** Ends with its session, so that nothing keeps an old database in memory. */
    private var sessionScope: CoroutineScope? = null

    val session: StateFlow<Session?> = combine(graph.store.state, running) { state, demo ->
        sessionScope?.cancel()
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext.job))
        sessionScope = scope
        when {
            demo != null -> {
                val fixed = flowOf(demo.settings)
                Session(Reader(demo.records, fixed, graph.clock, graph.zone), demo.records, fixed, true, 0, scope)
            }
            state is StoreState.Open -> Session(Reader(state.records, graph.store.settings, graph.clock, graph.zone), state.records, graph.store.settings, false, state.generation, scope)
            else -> null
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var forgetting: Job? = null
    private var leftAt: Long? = null

    /** The app left the screen. Texts go a few seconds later, so a short look elsewhere loses nothing. */
    fun lock() {
        unlocked.value = false
        leftAt = SystemClock.elapsedRealtime()
        forgetting?.cancel()
        forgetting = viewModelScope.launch {
            delay(Session.KEEP_MILLIS)
            forgetAnswer()
        }
    }

    fun returned() {
        forgetting?.cancel()
        // The delay stands still while the phone sleeps, this clock does not. Turning the phone is not leaving.
        val left = leftAt ?: return
        leftAt = null
        if (SystemClock.elapsedRealtime() - left >= Session.KEEP_MILLIS) forgetAnswer()
    }

    private fun forgetAnswer() {
        askJob?.cancel()
        ask.value = null
    }

    fun unlock() {
        unlocked.value = true
    }

    fun seen(from: Instant, to: Instant) = change { r, now -> r.markSeen(from, to, session.value?.settings?.first() ?: return@change, now) }

    // Navigation

    fun open(screen: Screen) {
        stack.value += screen
    }

    fun tab(screen: Screen) {
        stack.value = if (screen == Screen.Today) listOf(Screen.Today) else listOf(Screen.Today, screen)
    }

    fun back() {
        if (stack.value.size > 1) stack.value = stack.value.dropLast(1)
    }

    /** Where a tap on the widget or on an incident alert leads, whatever was open before. */
    fun showToday() {
        stopDemo()
        tab(Screen.Today)
    }

    fun showLatestBrief() {
        showToday()
        viewModelScope.launch {
            val records = graph.store.openRecords() ?: return@launch
            val cutoff = Retention.cutoff(graph.clock.instant(), graph.store.settingsNow().retentionHours)
            val latest = records.unlessClosed(null) { records.dao.briefs(cutoff).first().firstOrNull() } ?: return@launch
            stack.value = listOf(Screen.Today, Screen.Briefings, Screen.Brief(latest.id))
        }
    }

    // Demo

    fun startDemo() {
        // An answer that is still on its way belongs to the other messages.
        askJob?.cancel()
        viewModelScope.launch {
            running.value?.close()
            running.value = graph.demo.open()
            tab(Screen.Today)
            ask.value = null
        }
    }

    fun stopDemo() {
        val old = running.value ?: return
        askJob?.cancel()
        tab(Screen.Today)
        ask.value = null
        running.value = null
        old.close()
    }

    // Decisions

    private fun change(block: suspend (Records, Instant) -> Unit) {
        val s = session.value ?: return
        viewModelScope.launch {
            val now = graph.clock.instant()
            if (s.demo) s.records.unlessClosed(Unit) { block(s.records, now) } else {
                graph.store.write(s.generation) { block(it, now) }
                BriefWidget.refresh(getApplication())
            }
        }
    }

    fun done(id: String) = change { r, now -> r.decide(id, Status.DONE, now) }
    fun dismiss(id: String) = change { r, now -> r.decide(id, Status.DISMISSED, now) }
    fun reopen(id: String) = change { r, now -> r.decide(id, Status.OPEN, now) }
    fun snooze(id: String, until: Instant) = change { r, now -> r.decide(id, Status.SNOOZED, now, until) }
    fun setPriority(id: String, priority: Priority?) = change { r, now -> r.correctPriority(id, priority, now) }

    fun briefOpened(id: Long) = change { r, now -> r.dao.viewed(id, now) }

    suspend fun lastSeen(): Instant? = session.value?.records?.let { r -> r.unlessClosed(null) { r.lastSeen() } }

    fun openInSlack(message: MessageView): Boolean {
        val context = getApplication<Application>()
        return graph.capture.links.open(context, message.containerId, message.conversationId) || LiveLinks.launch(context, Sources.SLACK_PACKAGE)
    }

    fun hasExactLink(message: MessageView) = graph.capture.links.has(message.containerId, message.conversationId)

    // Settings

    /** The change also reaches what is already stored. Like everything the user decides, it does not stop halfway when the app is closed. */
    fun update(change: (AppSettings) -> AppSettings) {
        graph.scope.launch {
            graph.store.update(change = change) ?: return@launch
            graph.refresher.settingsChanged()
            BriefWidget.refresh(getApplication())
        }
    }

    /** Messages may already be kept under the old spelling. Then the old rule stays too, or they would be deleted. */
    fun respell(changed: Scope) {
        viewModelScope.launch {
            val old = graph.store.settingsNow().scope.rules.singleOrNull() ?: return@launch
            val records = graph.store.openRecords() ?: return@launch
            val kept = records.unlessClosed(true) { records.dao.allConversations().any { it.workspace.equals(old.workspace, ignoreCase = true) } }
            update { if (it.scope.rules != listOf(old)) it else it.copy(scope = if (kept) changed.copy(rules = changed.rules + old) else changed) }
        }
    }

    fun startCapture() {
        graph.scope.launch {
            graph.capture.enable()
            graph.refresher.maintain()
        }
    }

    fun pauseCapture() {
        graph.scope.launch {
            graph.capture.pause()
            // First, because stopping a model can take a moment.
            graph.refresher.clearSurfaces()
            graph.stopAnalysis()
        }
    }

    fun turnCaptureOff() {
        graph.scope.launch {
            graph.capture.turnOff()
            graph.refresher.clearSurfaces()
            graph.stopAnalysis()
            graph.refresher.maintain()
        }
    }

    fun stopRefresh() = viewModelScope.launch { graph.stopAnalysis() }

    fun eraseAll() {
        askJob?.cancel()
        importing?.cancel()
        benchmarking?.cancel()
        graph.scope.launch {
            graph.eraseAll()
            stack.value = listOf(Screen.Today)
            ask.value = null
            filters.value = AskFilters()
            setupStep.value = 0
            import.value = ImportState.Idle
            report.value = null
        }
    }

    fun retryStore() = viewModelScope.launch { graph.store.retry() }

    // Ask

    val ask = MutableStateFlow<AskResult?>(null)
    val asking = MutableStateFlow(false)
    val filters = MutableStateFlow(AskFilters())
    private var askJob: Job? = null

    fun ask(text: String) {
        val s = session.value ?: return
        if (text.isBlank()) return
        askJob?.cancel()
        askJob = viewModelScope.launch {
            asking.value = true
            try {
                ask.value = withContext(Dispatchers.Default) { s.records.unlessClosed(null) { answer(s, text.trim()) } }
            } finally {
                asking.value = false
            }
        }
    }

    private suspend fun answer(s: Session, text: String): AskResult {
        val now = graph.clock.instant()
        val settings = s.settings.first()
        val cutoff = Retention.cutoff(now, settings.retentionHours)
        val q = QuestionReader.read(text, now, graph.zone())
        val f = filters.value
        val from = listOfNotNull(q.since, f.hours?.let { now.minus(Duration.ofHours(it.toLong())) }, cutoff).max()
        val fromItems = Answers.fromItems(q.intent)
        val filter = SearchFilter(f.partition, f.person, f.channel, from, q.until)
        val conversations = s.records.dao.allConversations().associateBy { it.id }
        val search = s.records.search(filter, q.terms, cutoff)
        val hits = search.hits
        // Without words to look for, every message would "match".
        val found = if (q.terms.isEmpty() && fromItems) emptyList() else matches(s, hits, settings)
        val to = minOf(q.until ?: now, now)

        val all = if (!fromItems) emptyList() else s.reader.items.first().filter { item ->
            val c = conversations[item.conversationId]
            val words = LexicalSearch.words(item.captured, *item.evidence.filter { it.role != EvidenceRole.LATER }.map { it.quote }.toTypedArray(), item.sender, c?.channel, c?.label)
            Answers.accepts(q, item.kind, item.owner, item.status == Status.OPEN, item.deadline != null, item.lastAt, words) &&
                !item.lastAt.isBefore(from) &&
                (f.partition == null || c?.partition == f.partition) &&
                (f.person.isBlank() || item.sender?.contains(f.person.trim(), true) == true) &&
                (f.channel.isBlank() || c?.channel == ScopeFilter.normalizeChannel(f.channel))
        }
        val lines = all.take(MAX_LINES).map { item ->
            // "Never mind, sorted" has to be visible here as well, or the answer would be misleading.
            val detail = listOfNotNull(item.apart?.let { "$it." }, item.deadline?.let { "Due ${Format.deadline(it, now, graph.zone())}." }, if (item.over) "${item.reasons.first()}." else item.notes.firstOrNull(), *item.later.toTypedArray()).joinToString(" ")
            AskResult.Line((item.sender?.let { "$it: " } ?: "") + item.title, item.evidence.map { it.observationId }, detail.ifEmpty { null })
        }

        val note = listOfNotNull(
            "These people may be waiting. Your replies in Slack are usually not captured.".takeIf { q.intent == Intent.WAITING_ON_ME },
            "Every open request that names a deadline. Look at the source for the exact words.".takeIf { q.intent == Intent.DUE },
            "Showing the first $MAX_LINES of ${all.size}. Use a filter to narrow it down.".takeIf { all.size > MAX_LINES },
        ).joinToString(" ").ifEmpty { null }
        if (lines.isNotEmpty()) return AskResult(text, lines, found, search.total, "From captured requests and changes, without a model", from, to, note)

        // A model context never spans workspaces, so the best match decides which one is used.
        val group = hits.firstOrNull()?.let { best -> hits.filter { it.conversation.partition == best.conversation.partition } }.orEmpty()
        val grounded = if (s.demo || q.terms.isEmpty()) null else graph.analyst.answer(text, group, settings)
        val claims = grounded?.claims.orEmpty().map { AskResult.Line(it.text, it.evidence.map { e -> e.observationId }) }
        val only = if (claims.isEmpty() || group.size == hits.size) null else {
            "Answered from ${Reader.workspaceName(group.first().conversation)} only. A question is never put to messages from two workspaces at once."
        }
        return AskResult(
            question = text, claims = claims, matches = found, matching = search.total,
            by = if (claims.isNotEmpty()) "Written by ${settings.model.name} from ${grounded?.read} of ${search.total} matching messages, each line checked against its source" else "Word search, without a model",
            from = from, to = to, note = if (claims.isEmpty()) Answers.INSUFFICIENT.takeIf { found.isEmpty() || grounded != null || fromItems } else only,
        )
    }

    /** An answer can stay open for hours. What expired or left the scope since then leaves the answer as well. */
    suspend fun current(s: Session, answer: AskResult): AskResult {
        val ids = (answer.claims.flatMap { it.sources } + answer.matches.map { it.id }).distinct()
        val left = s.reader.messages(ids, s.settings.first()).mapTo(HashSet()) { it.id }
        if (left.containsAll(ids)) return answer
        val rest = answer.copy(
            claims = answer.claims.filter { left.containsAll(it.sources) }, matches = answer.matches.filter { it.id in left },
            note = "Some results are gone, because their messages expired or left your scope.",
        )
        ask.compareAndSet(answer, rest)
        return rest
    }

    private suspend fun matches(s: Session, hits: List<Hit>, settings: AppSettings): List<MessageView> {
        val order = hits.map { it.observation.id }
        return s.reader.messages(order, settings).sortedBy { order.indexOf(it.id) }
    }

    // Model

    val import = MutableStateFlow<ImportState>(ImportState.Idle)
    val report = MutableStateFlow<BenchmarkReport?>(null)
    val benchmarkProgress = MutableStateFlow<String?>(null)
    private var importing: Job? = null
    private var benchmarking: Job? = null

    fun importModel(uri: Uri, expected: String?) {
        if (importing?.isActive == true) return
        val generation = graph.store.currentGeneration
        importing = viewModelScope.launch {
            import.value = ImportState.Running(0f)
            try {
                val current = graph.store.settingsNow().model
                val model = graph.host.import(uri, expected, current) { import.value = ImportState.Running(it) }
                // An erase during the copy wins. The generation moved on, so this is refused.
                val saved = graph.store.update(generation) { it.copy(model = model) }
                if (saved != null) import.value = ImportState.Done
                graph.host.clean(graph.store.settingsNow().model.file)
            } catch (e: ImportException) {
                import.value = ImportState.Failed(e.problem.text)
            } finally {
                if (import.value is ImportState.Running) import.value = ImportState.Idle
            }
        }
    }

    fun cancelImport() = importing?.cancel()

    fun removeModel() {
        benchmarking?.cancel()
        graph.scope.launch {
            graph.stopAnalysis()
            graph.store.update { it.copy(model = ModelSettings()) } ?: return@launch
            graph.host.close()
            // This also makes room, should the phone be full.
            graph.host.clean(null)
            graph.store.write(graph.store.currentGeneration) { it.settle(graph.clock.instant(), graph.zone()) }
        }
    }

    fun benchmark() {
        if (benchmarking?.isActive == true) return
        benchmarking = viewModelScope.launch {
            report.value = null
            try {
                report.value = Benchmark(getApplication(), graph.host).run(graph.store.settingsNow().model) { benchmarkProgress.value = it }
            } finally {
                benchmarkProgress.value = null
            }
        }
    }

    fun cancelBenchmark() = benchmarking?.cancel()

    private companion object {
        const val MAX_LINES = 12
    }

    override fun onCleared() {
        running.value?.close()
    }

}
