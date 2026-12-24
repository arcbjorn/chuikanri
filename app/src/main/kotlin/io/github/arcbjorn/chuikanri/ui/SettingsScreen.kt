package io.github.arcbjorn.chuikanri.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.arcbjorn.chuikanri.BuildConfig
import io.github.arcbjorn.chuikanri.capture.SourceCheck
import io.github.arcbjorn.chuikanri.capture.Sources
import io.github.arcbjorn.chuikanri.core.capture.ScopeFilter
import io.github.arcbjorn.chuikanri.core.capture.Shape
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.model.IncidentRule
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.model.WorkspaceRule
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.schedule.InferenceState
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleMode
import io.github.arcbjorn.chuikanri.core.schedule.StatusText
import io.github.arcbjorn.chuikanri.model.ModelCatalog
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.Counters
import java.util.UUID

fun openListenerSettings(context: Context, component: android.content.ComponentName) {
    val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
    runCatching { context.startActivity(detail) }.onFailure { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
}

@Composable
fun SettingsScreen(model: AppModel, session: Session) {
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val capture by model.graph.capture.state.collectAsStateWithLifecycle(CaptureState.OFF)
    Page("Settings") {
        if (session.demo) {
            item { Notice("Settings are not part of the demo. Close it to change them.") }
            item { LinkRow("Limits and privacy", null) { model.open(Screen.Setting(SettingPage.ABOUT)) } }
            return@Page
        }
        SettingPage.entries.forEach { page ->
            item(key = page.name) { LinkRow(page.title, summary(page, settings, capture)) { model.open(Screen.Setting(page)) } }
        }
        item(key = "demo") { LinkRow("Open the demo", "Invented messages, kept apart from your data") { model.startDemo() } }
    }
}

private fun summary(page: SettingPage, s: AppSettings, capture: CaptureState): String? = when (page) {
    SettingPage.HEALTH -> when (capture) {
        CaptureState.LISTENING -> "Listening"
        CaptureState.OFF -> "Off"
        CaptureState.PAUSED -> "Paused"
        else -> "Needs attention"
    }
    SettingPage.SCOPE -> scopeText(s.scope)
    SettingPage.YOU -> s.profile.aliases.joinToString(", ").ifEmpty { "No names set, so requests to you cannot be recognized in channels" }
    SettingPage.INCIDENTS -> if (s.profile.incidentRules.isEmpty()) "None, so nothing is ever ranked as an incident" else StatusText.plural(s.profile.incidentRules.size, "rule")
    SettingPage.SCHEDULE -> if (s.schedule.mode == ScheduleMode.ON_DEMAND) "Only when you ask" else "Around ${Format.minutes(s.schedule.morning)} and ${Format.minutes(s.schedule.closeout)}"
    SettingPage.ALERTS -> if (s.alerts.incidents || s.alerts.briefs) "On, without message text" else "Off"
    SettingPage.RETENTION -> "${s.retentionHours} hours"
    SettingPage.LOCK -> if (s.lock.enabled) "On" else "Off"
    SettingPage.MODEL -> s.model.name ?: "None, using rules only"
    SettingPage.ABOUT, SettingPage.ERASE -> null
}

fun scopeText(scope: Scope): String = when (scope.mode) {
    ScopeMode.NOTHING -> "Nothing"
    ScopeMode.ALL_ON_PROFILE -> "All Slack notifications on this profile"
    ScopeMode.SELECTED -> scope.rules.joinToString(", ") { it.workspace }.ifEmpty { "Nothing selected yet" }
}

@Composable
fun SettingScreen(model: AppModel, session: Session, page: SettingPage) {
    val loaded by session.settings.collectAsStateWithLifecycle(null)
    val s = loaded
    when {
        page == SettingPage.ABOUT -> AboutPage(model)
        s == null || session.demo -> Page(page.title, model::back) { }
        else -> when (page) {
            SettingPage.HEALTH -> HealthPage(model, session, s)
            SettingPage.SCOPE -> Page(page.title, model::back) { item { ScopeForm(s.scope) { scope -> model.update(narrowing = true) { it.copy(scope = scope) }; model.back() } } }
            SettingPage.YOU -> YouPage(model, s)
            SettingPage.INCIDENTS -> IncidentsPage(model, s)
            SettingPage.SCHEDULE -> SchedulePage(model, s)
            SettingPage.ALERTS -> AlertsPage(model, s)
            SettingPage.RETENTION -> RetentionPage(model, s)
            SettingPage.LOCK -> LockPage(model, s)
            SettingPage.MODEL -> ModelPage(model, s)
            SettingPage.ERASE -> ErasePage(model)
            SettingPage.ABOUT -> Unit
        }
    }
}

// Capture and coverage

@Composable
private fun HealthPage(model: AppModel, session: Session, s: AppSettings) {
    val context = LocalContext.current
    val capture by model.graph.capture.state.collectAsStateWithLifecycle(CaptureState.OFF)
    val now by rememberNow(model.graph.clock)
    val zone = model.graph.zone()
    val today by session.today.collectAsStateWithLifecycle()
    Page("Capture and coverage", model::back) {
        item {
            Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (capture == CaptureState.LISTENING) "Listening for Slack notifications" else "Not capturing", style = MaterialTheme.typography.titleMedium)
                StatusText.headline(facts(capture))?.let { Body(it) }
                if (!s.scope.allowsAnything) {
                    // While capture is off the headline speaks about that.
                    if (capture != CaptureState.NOTHING_IN_SCOPE) Body("Nothing is in scope yet.")
                    OutlinedButton(onClick = { model.open(Screen.Setting(SettingPage.SCOPE)) }) { Text("Choose what is captured") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        s.capture.running -> OutlinedButton(onClick = model::pauseCapture) { Text("Pause") }
                        s.capture.paused -> Button(onClick = model::startCapture) { Text("Resume") }
                        else -> Button(onClick = model::startCapture, enabled = s.policyAcknowledgedAt != null) { Text("Start capture") }
                    }
                    if (s.capture.enabled) TextButton(onClick = model::turnCaptureOff) { Text("Turn off") }
                }
                if (s.policyAcknowledgedAt == null) {
                    PolicyText()
                    Button(onClick = { model.update { it.copy(policyAcknowledgedAt = model.graph.clock.millis()) } }) { Text("I have confirmed this is allowed") }
                }
            }
        }
        // Pausing means that nothing is read, not even on request.
        if (s.policyAcknowledgedAt != null && !s.capture.paused && capture != CaptureState.NO_ACCESS) item(key = "look") { LookPanel(model, s) }
        item { HealthCounts(model, session, s) }
        item { NotificationShape(model, session, s) }
        item {
            Heading("Gaps in this period")
            Column(Modifier.padding(horizontal = Edge)) {
                val gaps = today?.gaps.orEmpty()
                if (gaps.isEmpty()) Body("None known.")
                gaps.forEach { Body("From ${Format.moment(it.from, now, zone)} to ${Format.moment(it.to, now, zone)}. ${it.reason.text}.") }
                Small("A phone that was off, or a listener that Android stopped, also leaves gaps. They are never filled in later.", Modifier.padding(top = 8.dp))
            }
        }
        item {
            Heading("Android access")
            Column(Modifier.padding(horizontal = Edge)) {
                Body("Android gives notification access for every app at once. This app drops everything that is not Slack before reading it, but only Android can take the access away.")
                OutlinedButton(onClick = { openListenerSettings(context, model.graph.capture.component) }, Modifier.padding(vertical = 8.dp)) { Text("Change or revoke access") }
            }
        }
        if (Sources.hasTestSource) item {
            Heading("Debug build")
            DebugBuildNotice()
            Toggle("Also read the synthetic publisher", "Only this repository's test app, signed with the same key. Release builds do not have this.", s.acceptSyntheticPublisher) { v ->
                model.update { it.copy(acceptSyntheticPublisher = v) }
            }
        }
    }
}

fun facts(capture: CaptureState) = io.github.arcbjorn.chuikanri.core.schedule.TodayFacts(capture, 0, 0, 0, 0, InferenceState.NOT_SET_UP, 0)

/** Counts only. Handy for checking that capture works without showing anything that was captured. */
@Composable
fun HealthCounts(model: AppModel, session: Session, s: AppSettings) {
    val now by rememberNow(model.graph.clock)
    val cutoff = remember(now, s.retentionHours) { Retention.cutoff(now, s.retentionHours) }
    val counts by remember(cutoff) { session.reader.counts(cutoff) }.collectAsStateWithLifecycle(emptyMap())
    val checks by model.graph.capture.sourceChecks.collectAsStateWithLifecycle(emptyMap())
    fun n(vararg names: String) = names.sumOf { counts[it] ?: 0 }
    Heading("Health check, last ${s.retentionHours} hours")
    Column(Modifier.padding(horizontal = Edge)) {
        Count(
            "Slack app",
            when (checks[Sources.SLACK_PACKAGE]) {
                SourceCheck.VERIFIED -> "installed and verified"
                SourceCheck.NOT_INSTALLED -> "not installed"
                SourceCheck.WRONG_SIGNER -> "unknown signature, ignored"
                null -> "not checked yet"
            },
        )
        if (checks[Sources.SLACK_PACKAGE] == SourceCheck.NOT_INSTALLED) {
            Small("Slack in a work profile or a private space is kept apart by Android and is not read here, on purpose.", Modifier.padding(bottom = 6.dp))
        }
        Count("Messages stored", "${n(Counters.STORED)}")
        Count("Without a preview", "${n(Counters.HIDDEN, Counters.HIDDEN_ENTRY)}")
        Count("Workspace not stated", "${n(SkipReason.WORKSPACE_UNKNOWN.name)}")
        Count("Out of scope", "${n(SkipReason.OUT_OF_SCOPE.name, SkipReason.NOTHING_IN_SCOPE.name)}")
        Count("Older than allowed", "${n(SkipReason.EXPIRED.name, SkipReason.BEFORE_CAPTURE.name)}")
        Count("Summaries and other notices without a message", "${n(SkipReason.GROUP_SUMMARY.name, SkipReason.COUNT_ONLY.name, SkipReason.EMPTY.name, SkipReason.ONGOING.name)}")
        Count("Lost or stored late, because of load, missing space or unreadable data", "${n(SkipReason.QUEUE_FULL.name, SkipReason.MALFORMED.name, Counters.DROPPED_ENTRY)}")
        if (n(SkipReason.WORKSPACE_UNKNOWN.name) > 0 && s.scope.mode == ScopeMode.SELECTED) {
            Small("Slack may name the workspace only when several are signed in. If you use just one, say so under “What is captured”.", Modifier.padding(top = 6.dp))
        }
    }
}

/** Shows how Slack fills its notifications on this phone. Counts of fields, never what was in them. */
@Composable
private fun NotificationShape(model: AppModel, session: Session, s: AppSettings) {
    val now by rememberNow(model.graph.clock)
    val cutoff = remember(now, s.retentionHours) { Retention.cutoff(now, s.retentionHours) }
    val counts by remember(cutoff) { session.reader.counts(cutoff) }.collectAsStateWithLifecycle(emptyMap())
    val total = counts[Shape.NOTIFICATION.counter] ?: 0
    if (total == 0) return
    Heading("What Slack puts in its notifications")
    Column(Modifier.padding(horizontal = Edge)) {
        @Composable fun share(label: String, shape: Shape) = Count(label, "${counts[shape.counter] ?: 0} of $total")
        share("Workspace named", Shape.WORKSPACE_NAMED)
        share("Channel or chat recognized", Shape.PLACE_CLEAR)
        share("Every sender named", Shape.SENDERS_NAMED)
        share("Messages listed one by one", Shape.MESSAGES_LISTED)
        share("A time for each message", Shape.MESSAGES_TIMED)
        Small("Notifications inside your scope or without a workspace name. These are counts only, so you can mention them when you report a problem.", Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Count(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Body(label, Modifier.weight(1f))
        Body(value, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
fun PolicyText() = Body(
    "Slack messages may belong to your employer. Confirm that you may store work notifications on this phone and analyze them locally before you start.",
)

// Scope

private class DraftRule(val workspace: String = "", val channels: String = "", val all: Boolean = false, val dms: Boolean = true)

@Composable
fun ScopeForm(scope: Scope, label: String = "Save", onSave: (Scope) -> Unit) {
    var mode by remember(scope) { mutableStateOf(scope.mode) }
    var single by remember(scope) { mutableStateOf(scope.onlyWorkspace != null) }
    var drafts by remember(scope) {
        mutableStateOf(scope.rules.map { DraftRule(it.workspace, it.channels.joinToString(", "), it.allConversations, it.directMessages) }.ifEmpty { listOf(DraftRule()) })
    }
    fun edit(i: Int, change: (DraftRule) -> DraftRule) { drafts = drafts.mapIndexed { n, d -> if (n == i) change(d) else d } }
    Column {
        Choice("Selected workspaces and channels", "Anything that Slack does not clearly label is dropped", mode == ScopeMode.SELECTED) { mode = ScopeMode.SELECTED }
        Choice("All Slack notifications on this profile", "Includes every workspace and private conversation this Slack app is signed in to", mode == ScopeMode.ALL_ON_PROFILE) { mode = ScopeMode.ALL_ON_PROFILE }
        Choice("Nothing", "Every notification is dropped", mode == ScopeMode.NOTHING) { mode = ScopeMode.NOTHING }
        if (mode == ScopeMode.ALL_ON_PROFILE) Notice("This can include workspaces your employer does not know about, and people who did not expect their messages to be stored.", urgent = true)
        if (mode == ScopeMode.SELECTED) {
            drafts.forEachIndexed { i, d ->
                Heading(if (drafts.size == 1) "Workspace" else "Workspace ${i + 1}")
                Field("Workspace name, exactly as Slack shows it", d.workspace) { v -> edit(i) { DraftRule(v, it.channels, it.all, it.dms) } }
                Toggle("Every conversation in it", null, d.all) { v -> edit(i) { DraftRule(it.workspace, it.channels, v, it.dms) } }
                if (!d.all) {
                    Toggle("Direct and group messages", null, d.dms) { v -> edit(i) { DraftRule(it.workspace, it.channels, it.all, v) } }
                    Field("Channels", d.channels, "Separate them with commas. Mentions and followed threads count towards their channel.") { v -> edit(i) { DraftRule(it.workspace, v, it.all, it.dms) } }
                }
                if (drafts.size > 1) TextButton(onClick = { drafts = drafts.filterIndexed { n, _ -> n != i }; single = false }, Modifier.padding(horizontal = 8.dp)) { Text("Remove this workspace") }
            }
            if (drafts.size == 1) {
                Toggle("Slack is signed in to this workspace only", "Turn this on only if it is true. It lets the app keep notifications that do not name a workspace.", single) { single = it }
            }
            TextButton(onClick = { drafts = drafts + DraftRule(); single = false }, Modifier.padding(horizontal = 8.dp)) { Text("Add a workspace") }
        }
        val rules = drafts.filter { it.workspace.isNotBlank() }.map { d ->
            WorkspaceRule(d.workspace.trim(), d.all, split(d.channels).map(ScopeFilter::normalizeChannel).distinct(), d.dms)
        }
        val valid = mode != ScopeMode.SELECTED || rules.isNotEmpty()
        if (!valid) Small("Enter at least one workspace name.", Modifier.padding(horizontal = Edge))
        if (scope.mode != ScopeMode.NOTHING) Small("Stored messages that fall outside the new choice are deleted.", Modifier.padding(horizontal = Edge, vertical = 4.dp))
        Button(
            onClick = { onSave(if (mode == ScopeMode.SELECTED) Scope(mode, rules, rules.singleOrNull()?.workspace.takeIf { single }) else Scope(mode)) },
            enabled = valid, modifier = Modifier.padding(horizontal = Edge, vertical = 12.dp),
        ) { Text(label) }
    }
}

// People

@Composable
private fun YouPage(model: AppModel, s: AppSettings) {
    var aliases by remember { mutableStateOf(s.profile.aliases.joinToString(", ")) }
    var vips by remember { mutableStateOf(s.profile.vips.joinToString(", ")) }
    var channels by remember { mutableStateOf(s.profile.criticalChannels.joinToString(", ")) }
    Page("You and your people", model::back) {
        item {
            Field("Your names", aliases, "How people address you, for example Ada, @ada. Whole words only, separated by commas.") { aliases = it }
            Field("People who matter most", vips, "Their messages are always listed on Today. They never cause an incident alert.") { vips = it }
            Field("Critical channels", channels, "Everything said here is always listed on Today.") { channels = it }
            Button(
                onClick = {
                    model.update(rederive = true) {
                        it.copy(profile = it.profile.copy(aliases = split(aliases), vips = split(vips), criticalChannels = split(channels).map(ScopeFilter::normalizeChannel)))
                    }
                    model.back()
                },
                modifier = Modifier.padding(Edge),
            ) { Text("Save") }
        }
    }
}

// Incidents

@Composable
private fun IncidentsPage(model: AppModel, s: AppSettings) {
    var editing by remember { mutableStateOf<IncidentRule?>(null) }
    val rule = editing
    if (rule != null) {
        RuleForm(rule, back = { editing = null }) { saved ->
            model.update(rederive = true) { it.copy(profile = it.profile.copy(incidentRules = it.profile.incidentRules.filter { r -> r.id != saved.id } + saved)) }
            editing = null
        }
        return
    }
    Page("Incident rules", model::back) {
        item {
            Body(
                "Only these rules can rank something as an incident. The sender, your rotation, an active word and an incident number all have to match. " +
                    "This does not replace your paging tool, and delivery is not guaranteed.",
                Modifier.padding(horizontal = Edge, vertical = 8.dp),
            )
        }
        s.profile.incidentRules.forEach { r ->
            item(key = r.id) {
                Toggle(r.name, "From ${r.trustedSenders.joinToString(", ")} for ${r.rotationTerms.joinToString(", ")}", r.enabled) { on ->
                    model.update(rederive = true) { it.copy(profile = it.profile.copy(incidentRules = it.profile.incidentRules.map { x -> if (x.id == r.id) x.copy(enabled = on) else x })) }
                }
                Row(Modifier.padding(horizontal = 8.dp)) {
                    TextButton(onClick = { editing = r }) { Text("Edit") }
                    TextButton(onClick = { model.update(rederive = true) { it.copy(profile = it.profile.copy(incidentRules = it.profile.incidentRules.filter { x -> x.id != r.id })) } }) { Text("Delete") }
                }
            }
        }
        item {
            Button(onClick = { editing = IncidentRule(UUID.randomUUID().toString(), "", emptyList(), rotationTerms = emptyList()) }, Modifier.padding(Edge)) { Text("Add a rule") }
        }
    }
}

@Composable
private fun RuleForm(rule: IncidentRule, back: () -> Unit, save: (IncidentRule) -> Unit) {
    var name by remember { mutableStateOf(rule.name) }
    var senders by remember { mutableStateOf(rule.trustedSenders.joinToString(", ")) }
    var channel by remember { mutableStateOf(rule.channel.orEmpty()) }
    var workspace by remember { mutableStateOf(rule.workspace.orEmpty()) }
    var rotation by remember { mutableStateOf(rule.rotationTerms.joinToString(", ")) }
    var active by remember { mutableStateOf(rule.activeTerms.joinToString(", ")) }
    var pattern by remember { mutableStateOf(rule.idPattern) }
    var tried by remember { mutableStateOf(false) }
    val draft = rule.copy(
        name = name.trim(), trustedSenders = split(senders), channel = ScopeFilter.normalizeChannel(channel).ifEmpty { null }, workspace = workspace.trim().ifEmpty { null },
        rotationTerms = split(rotation), activeTerms = split(active), idPattern = pattern.trim(),
    )
    androidx.activity.compose.BackHandler(onBack = back)
    Page(if (rule.name.isEmpty()) "New incident rule" else "Edit rule", back) {
        item {
            Field("Rule name", name) { name = it }
            Field("Paging tool, exactly as it appears as sender", senders) { senders = it }
            Field("Words for your rotation", rotation, "For example checkout-oncall") { rotation = it }
            Field("Channel, optional", channel) { channel = it }
            Field("Workspace, optional", workspace) { workspace = it }
            Field("Words that mark an active page", active) { active = it }
            Field("Pattern of incident numbers", pattern, "A regular expression. The default matches INC-17.") { pattern = it }
            val problem = draft.problem()
            if (tried && problem != null) Body(problem, Modifier.padding(horizontal = Edge), MaterialTheme.colorScheme.error)
            Button(onClick = { if (problem == null) save(draft) else tried = true }, Modifier.padding(Edge)) { Text("Save rule") }
        }
    }
}

// Schedule, alerts, retention, lock

@Composable
private fun SchedulePage(model: AppModel, s: AppSettings) {
    val c = s.schedule
    fun change(f: (io.github.arcbjorn.chuikanri.core.schedule.ScheduleConfig) -> io.github.arcbjorn.chuikanri.core.schedule.ScheduleConfig) = model.update { it.copy(schedule = f(it.schedule)) }
    Page("Schedule and quiet hours", model::back) {
        item {
            Choice("Prepare briefs during the day", "Android decides the exact minute, so they can be late", c.mode == ScheduleMode.AUTOMATIC) { change { it.copy(mode = ScheduleMode.AUTOMATIC) } }
            Choice("Only when I ask", "Rules still sort new messages. The model runs when you refresh.", c.mode == ScheduleMode.ON_DEMAND) { change { it.copy(mode = ScheduleMode.ON_DEMAND) } }
        }
        if (c.mode == ScheduleMode.AUTOMATIC) item {
            TimeRow("Morning brief", c.morning) { v -> change { it.copy(morning = v) } }
            TimeRow("Evening brief", c.closeout) { v -> change { it.copy(closeout = v) } }
            Heading("Digest in between, if there is something new")
            Chips(listOf(1, 2, 3, 4), c.digestHours, { "Every $it h" }) { v -> change { it.copy(digestHours = v) } }
            Heading("Model reads new messages about every")
            Chips(listOf(15, 30, 60, 120), c.analysisMinutes, { "$it min" }) { v -> change { it.copy(analysisMinutes = v) } }
        }
        item {
            Heading("Quiet hours")
            Toggle("No alerts at night", null, c.quiet.enabled) { v -> change { it.copy(quiet = it.quiet.copy(enabled = v)) } }
            if (c.quiet.enabled) {
                TimeRow("From", c.quiet.from) { v -> change { it.copy(quiet = it.quiet.copy(from = v)) } }
                TimeRow("To", c.quiet.to) { v -> change { it.copy(quiet = it.quiet.copy(to = v)) } }
            }
        }
    }
}

@Composable
private fun AlertsPage(model: AppModel, s: AppSettings) {
    var allowed by remember { mutableStateOf(model.graph.alerts.allowed()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    fun change(f: (io.github.arcbjorn.chuikanri.core.schedule.AlertSettings) -> io.github.arcbjorn.chuikanri.core.schedule.AlertSettings) {
        if (!allowed) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        model.update { it.copy(alerts = f(it.alerts)) }
    }
    Page("Alerts and widget", model::back) {
        item {
            Body("Alerts never contain names, channels or message text.", Modifier.padding(horizontal = Edge, vertical = 8.dp))
            if (!allowed && (s.alerts.incidents || s.alerts.briefs)) Notice("Android does not let this app post notifications yet, so no alert will appear.", action = "Allow") { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
            Toggle("When a brief is ready", null, s.alerts.briefs) { v -> change { it.copy(briefs = v) } }
            Toggle("When an incident rule matches", "Once per incident. Not a replacement for paging.", s.alerts.incidents) { v -> change { it.copy(incidents = v) } }
            Toggle("Incidents also in quiet hours", null, s.alerts.incidentsInQuietHours, enabled = s.alerts.incidents) { v -> change { it.copy(incidentsInQuietHours = v) } }
            Toggle("Show counts on the widget and in alerts", "Off shows “Brief ready”. Counts can be seen without unlocking the app.", s.alerts.showCounts) { v -> model.update { it.copy(alerts = it.alerts.copy(showCounts = v)) } }
        }
    }
}

@Composable
private fun RetentionPage(model: AppModel, s: AppSettings) {
    Page("How long data is kept", model::back) {
        item {
            Body("Messages, items, briefs and model results all disappear after this time, counted from when a message was sent.", Modifier.padding(horizontal = Edge, vertical = 8.dp))
            Retention.CHOICES.forEach { h -> Choice("$h hours", if (h == Retention.DEFAULT) "Default" else null, s.retentionHours == h) { model.update(rederive = true) { it.copy(retentionHours = h) } } }
            Small("A shorter time deletes older data right away. Flash storage may keep encrypted remains for a while.", Modifier.padding(horizontal = Edge, vertical = 8.dp))
        }
    }
}

@Composable
private fun LockPage(model: AppModel, s: AppSettings) {
    Page("App lock", model::back) {
        item {
            Toggle("Ask for fingerprint, face or screen lock", "Each time you open the app", s.lock.enabled) { v -> model.update { it.copy(lock = it.lock.copy(enabled = v)) } }
            Body(
                "The lock hides what this app shows. The database is encrypted either way. Its key works while the phone is locked, because messages could not be stored otherwise.",
                Modifier.padding(horizontal = Edge, vertical = 8.dp),
            )
        }
    }
}

// Model

@Composable
private fun ModelPage(model: AppModel, s: AppSettings) {
    val status by model.graph.host.status.collectAsStateWithLifecycle()
    val import by model.import.collectAsStateWithLifecycle()
    val report by model.report.collectAsStateWithLifecycle()
    val progress by model.benchmarkProgress.collectAsStateWithLifecycle()
    var hash by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(OpenInDownloads) { uri -> if (uri != null) model.importModel(uri, hash.trim().ifEmpty { null }) }
    val busy = import is ImportState.Running
    Page("Local model", model::back) {
        item {
            Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(s.model.name ?: "No model imported", style = MaterialTheme.typography.titleMedium)
                if (s.model.file == null) {
                    Body("Rules sort your messages without a model. A model adds shorter wording, finds requests the rules miss and answers questions. It runs on this phone only.")
                } else {
                    Body(if (status.loaded) "Loaded on ${status.backend}" else "Not in memory. It loads when there is something to read.")
                    if (status.gpuFailed) Body("The GPU did not work with this model, so the CPU is used.")
                    s.model.sha256?.let { Small("SHA-256 ${it.chunked(8).joinToString(" ")}") }
                }
                status.lastError?.let { Body("Last error: ${it.name.lowercase().replace('_', ' ')}", color = MaterialTheme.colorScheme.error) }
                (import as? ImportState.Failed)?.let { Body(it.text, color = MaterialTheme.colorScheme.error) }
                if (import is ImportState.Done) Body("The model is ready.", color = MaterialTheme.colorScheme.primary)
                (import as? ImportState.Running)?.let { running ->
                    val p = running.progress
                    Body(if (p == null) "Testing the model with an invented message" else "Copying and checking")
                    if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ p }, Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { model.cancelImport() }) { Text("Cancel") }
                }
            }
        }
        if (!busy) item {
            Heading(if (s.model.file == null) "Import a model" else "Replace the model")
            Column(Modifier.padding(horizontal = Edge)) {
                Body("Download one of these on a computer, copy it to the phone and choose the file. This app has no internet access.")
                ModelCatalog.known.forEach { k ->
                    Text("${k.name}, ${"%.1f".format(java.util.Locale.ENGLISH, k.bytes / 1e9)} GB, ${k.license}", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyLarge)
                    Small("${k.page}, file ${k.fileName}")
                }
            }
            val wrong = hash.isNotBlank() && !ModelCatalog.isHash(hash)
            Field("SHA-256, only for other models", hash, "Take it from the publisher, not from the file itself.", if (wrong) "This is not a SHA-256." else null) { hash = it }
            Button(onClick = { pick.launch(arrayOf("application/octet-stream", "*/*")) }, enabled = !wrong, modifier = Modifier.padding(horizontal = Edge)) { Text("Choose a file") }
        }
        if (s.model.file != null && !busy) item {
            Heading("Speed and quality on this phone")
            Column(Modifier.padding(horizontal = Edge), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Body("Runs invented cases through the model. It takes a few minutes and uses battery. The result is not stored.")
                val running = progress
                if (running == null) {
                    OutlinedButton(onClick = model::benchmark) { Text("Run the benchmark") }
                } else {
                    Body(running, color = MaterialTheme.colorScheme.onSurface)
                    OutlinedButton(onClick = { model.cancelBenchmark() }) { Text("Stop") }
                }
                report?.lines?.forEach { (name, value) -> Small(name, Modifier.padding(top = 6.dp)); Body(value, color = MaterialTheme.colorScheme.onSurface) }
            }
            Toggle("Use the CPU only", "Slower. Try this if results look broken.", s.model.preferCpu) { v -> model.update { it.copy(model = it.model.copy(preferCpu = v)) } }
            if (status.gpuFailed) TextButton(onClick = model.graph.host::retryGpu, Modifier.padding(horizontal = 8.dp)) { Text("Try the GPU again") }
            Column(Modifier.padding(horizontal = Edge, vertical = 8.dp)) {
                ConfirmButton("Remove the model", "Remove the model?", "Its wording disappears from your items. The rules keep working.", "Remove", model::removeModel)
            }
        }
    }
}

// Limits and erase

@Composable
private fun AboutPage(model: AppModel) {
    Page("Limits and privacy", model::back) {
        paragraphs(
            "What it can see" to "Only what Slack puts into a notification on this phone. Slack leaves out muted channels, may hold back notifications while you use a computer, and may hide previews. Silence here never means that nothing happened.",
            "What it does not know" to "Whether you replied, whether a message was deleted, or whether an incident is really over. It says so instead of guessing.",
            "Where data goes" to "Nowhere. The app has no internet permission. Messages are stored encrypted, left out of backups and deleted after the time you chose.",
            "What it cannot protect against" to "Android can keep its own notification history. Keyboards, accessibility services and a compromised phone can see what you see. Slack itself keeps its own data.",
            "How ranking works" to "Fixed rules decide the order, and each item says why it is there. A local model can improve the wording and find more requests. It can never raise an incident alert or mark anything as done.",
        )
        item { Small("Version ${BuildConfig.VERSION_NAME}, ${BuildConfig.BUILD_TYPE} build", Modifier.padding(Edge)) }
    }
}

private fun LazyListScope.paragraphs(vararg list: Pair<String, String>) = list.forEach { (title, text) ->
    item(key = title) {
        Heading(title)
        Body(text, Modifier.padding(horizontal = Edge))
    }
}

@Composable
private fun ErasePage(model: AppModel) {
    val context = LocalContext.current
    Page("Erase everything", model::back) {
        item {
            Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Body("Stops capture and deletes messages, items, briefs, settings, the encryption key and any imported model. You start again from the first screen.")
                Body("Android keeps the notification access you gave. Revoke it separately if you no longer want it.")
                OutlinedButton(onClick = { openListenerSettings(context, model.graph.capture.component) }) { Text("Revoke notification access") }
                ConfirmButton("Erase everything", "Erase everything?", "This cannot be undone.", "Erase", model::eraseAll)
            }
        }
    }
}

/** Starts in Downloads. The default, "Recent", does not list a file that was copied by cable. */
private object OpenInDownloads : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent = super.createIntent(context, input)
        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"))
}
