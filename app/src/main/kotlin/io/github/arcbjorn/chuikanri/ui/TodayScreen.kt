package io.github.arcbjorn.chuikanri.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.schedule.Gap
import io.github.arcbjorn.chuikanri.core.schedule.InferenceState
import io.github.arcbjorn.chuikanri.core.schedule.StatusText
import io.github.arcbjorn.chuikanri.core.schedule.TodayFacts
import io.github.arcbjorn.chuikanri.store.AppSettings
import java.time.Instant
import java.time.ZoneId

@Composable
fun TodayScreen(model: AppModel, session: Session) {
    val graph = model.graph
    val now by rememberNow(graph.clock)
    val zone = graph.zone()
    val today by session.today.collectAsStateWithLifecycle()
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val capture by graph.capture.state.collectAsStateWithLifecycle(CaptureState.OFF)
    val analysis by graph.analyst.status.collectAsStateWithLifecycle()
    // Worth seeing without a tap, and easy to put away on a busy day.
    var showChosen by remember { mutableStateOf(true) }
    var showFyi by remember { mutableStateOf(false) }
    var showClosed by remember { mutableStateOf(false) }
    val t = today
    Page("Today", trailing = {
        if (!session.demo) {
            if (analysis.state == InferenceState.RUNNING) {
                androidx.compose.material3.TextButton(onClick = { model.stopRefresh() }) { Text("Stop") }
            } else {
                IconButton(onClick = graph::refresh) { Icon(painterResource(R.drawable.ic_refresh), "Refresh") }
            }
        }
    }) {
        if (t == null) return@Page
        val facts = TodayFacts(
            capture = if (session.demo) CaptureState.LISTENING else capture, observations = t.observations, openActions = t.openActions, hiddenPreviews = t.hidden,
            excluded = t.excluded, inference = if (session.demo) InferenceState.NOT_SET_UP else analysis.state, pendingAnalysis = analysis.pending,
        )
        StatusText.headline(facts)?.let { text ->
            item(key = "headline") {
                Notice(text, urgent = capture != CaptureState.PAUSED && capture != CaptureState.OFF, action = "Capture settings") { model.open(Screen.Setting(SettingPage.HEALTH)) }
            }
        }
        StatusText.inference(facts)?.let { text -> item(key = "inference") { Notice(text) } }
        if (t.openActions == 0) item(key = "empty") { Body(StatusText.empty(facts), Modifier.padding(horizontal = Edge, vertical = 16.dp)) }

        section("Needs you first", t.top, now, zone, model, settings)
        section("May need my reply", t.reply, now, zone, model, settings)
        section("Decisions and changes", t.changes, now, zone, model, settings)
        fold("Important to you", t.chosen, showChosen, { showChosen = !showChosen }, now, zone, model, settings)
        fold("FYI", t.fyi, showFyi, { showFyi = !showFyi }, now, zone, model, settings)
        fold("Done, snoozed and dismissed", t.closed, showClosed, { showClosed = !showClosed }, now, zone, model, settings)
        item(key = "basis") { Basis(t, now, zone) }
    }
}

fun LazyListScope.section(title: String, list: List<ItemView>, now: Instant, zone: ZoneId, model: AppModel, settings: AppSettings) {
    if (list.isEmpty()) return
    item(key = "h-$title") { Heading(title) }
    items(list, key = { "$title-${it.id}" }) { ItemRow(it, now, zone, model, settings.schedule.morning, settings.schedule.closeout) }
}

fun LazyListScope.fold(
    title: String, list: List<ItemView>, open: Boolean, toggle: () -> Unit, now: Instant, zone: ZoneId, model: AppModel, settings: AppSettings,
) {
    if (list.isEmpty()) return
    item(key = "f-$title") {
        Column(
            Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Collapse" else "Expand", onClick = toggle)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }.heightIn(min = 56.dp).padding(horizontal = Edge, vertical = 14.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Text("$title (${list.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            if (!open) Small("Tap to show")
        }
    }
    if (open) items(list, key = { "$title-${it.id}" }) { ItemRow(it, now, zone, model, settings.schedule.morning, settings.schedule.closeout) }
}

/** The same for a part of the kept time. A brief that hides a gap would look complete. */
@Composable
fun Basis(t: Today?, from: Instant, to: Instant, now: Instant, zone: ZoneId) {
    if (t == null) return
    Small("Last message: ${t.lastEvent?.let { Format.moment(it, now, zone) } ?: "none"}. Last model analysis: ${t.lastAnalysis?.let { Format.moment(it, now, zone) } ?: "none"}.")
    if (from.isBefore(t.from.minusSeconds(60))) Small("Nothing from before ${Format.moment(t.from, now, zone)} is available.")
    val gaps = t.gaps.filter { it.from.isBefore(to) && it.to.isAfter(from) }
    gaps.takeLast(3).forEach { GapLine(it, now, zone) }
    if (gaps.size > 3) Small("${gaps.size - 3} earlier gaps are listed under capture settings")
}

@Composable
private fun GapLine(gap: Gap, now: Instant, zone: ZoneId) =
    Small("Not covered ${Format.moment(gap.from, now, zone)} to ${Format.moment(gap.to, now, zone)}. ${gap.reason.text}.")

/** What this screen is based on, and what it cannot know. */
@Composable
fun Basis(t: Today, now: Instant, zone: ZoneId) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 20.dp)) {
        Text("Based on captured notifications", style = MaterialTheme.typography.labelLarge)
        Small("From ${Format.moment(t.from, now, zone)} until now, ${StatusText.plural(t.observations, "message")}")
        Small("Last message: ${t.lastEvent?.let { Format.moment(it, now, zone) } ?: "none"}")
        Small("Last model analysis: ${t.lastAnalysis?.let { Format.moment(it, now, zone) } ?: "none"}")
        if (t.unread > 0) Small("Read by the rules only, because the model gave no usable answer: ${t.unread}")
        if (t.hidden > 0) Small("Without a preview: ${t.hidden}")
        if (t.excluded > 0) Small("Outside your scope and not stored: ${t.excluded}")
        t.gaps.takeLast(3).forEach { GapLine(it, now, zone) }
        if (t.gaps.size > 3) Small("${t.gaps.size - 3} earlier gaps are listed under capture settings")
        Small("Slack does not notify about everything. Replies you sent and messages you read elsewhere may be missing.", Modifier.padding(top = 6.dp))
    }
}
