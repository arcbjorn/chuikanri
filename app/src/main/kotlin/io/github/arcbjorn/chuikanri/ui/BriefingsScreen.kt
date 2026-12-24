package io.github.arcbjorn.chuikanri.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.schedule.BriefKind
import io.github.arcbjorn.chuikanri.core.schedule.LocalSchedule
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.store.AppSettings
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

fun briefTitle(kind: BriefKind): String = when (kind) {
    BriefKind.MORNING -> "Morning brief"
    BriefKind.CLOSEOUT -> "Evening brief"
    BriefKind.DIGEST -> "Digest"
    BriefKind.CATCH_UP -> "Catch-up"
    BriefKind.CUSTOM -> "Custom range"
}

@Composable
fun BriefingsScreen(model: AppModel, session: Session) {
    val graph = model.graph
    val now by rememberNow(graph.clock)
    val zone = graph.zone()
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val loadedBriefs by session.briefs.collectAsStateWithLifecycle()
    val loadedItems by session.items.collectAsStateWithLifecycle()
    val loadedConversations by session.conversations.collectAsStateWithLifecycle()
    val viewed by produceState<Instant?>(null, session) { value = model.lastSeen() }
    val oldest = Retention.cutoff(now, settings.retentionHours)
    val today = now.atZone(zone).toLocalDate()
    val evening = maxOf(LocalSchedule.on(today.minusDays(1), settings.schedule.closeout, zone), oldest)
    Page("Briefings") {
        val briefs = loadedBriefs ?: return@Page
        val items = loadedItems ?: return@Page
        val conversations = loadedConversations ?: return@Page
        item {
            LinkRow("Morning catch-up", "Since ${Format.moment(evening, now, zone)}") { model.open(Screen.Range("Morning catch-up", evening, now, Screen.Range.By.ARRIVAL)) }
            val since = maxOf(viewed ?: oldest, oldest)
            LinkRow("Since you last looked", if (viewed == null) "Everything that is still kept" else "Since ${Format.moment(since, now, zone)}") {
                model.open(Screen.Range("Since you last looked", since, now, Screen.Range.By.ARRIVAL))
            }
            val open = items.count { it.status == Status.OPEN && it.priority <= Priority.P2 }
            LinkRow("Still open", if (open == 1) "1 item that needs you or matters to you" else "$open items that need you or matter to you") { model.open(Screen.Range("Still open", oldest, now, Screen.Range.By.OPEN)) }
        }
        item {
            Heading("Choose a period")
            CustomRange(settings.retentionHours, now, zone) { from, to -> model.open(Screen.Range("Custom range", from, to)) }
        }
        if (briefs.isNotEmpty()) item { Heading("Prepared for you") }
        items(briefs, key = { "b-${it.id}" }) { b ->
            LinkRow(briefTitle(b.kind), "From ${Format.moment(b.from, now, zone)} to ${Format.moment(b.to, now, zone)}" + if (b.viewedAt == null) ", not opened yet" else "") { model.open(Screen.Brief(b.id)) }
        }
        if (conversations.isNotEmpty()) item { Heading("By conversation") }
        val several = Reader.severalWorkspaces(conversations)
        items(conversations.sortedBy { Reader.place(it) }, key = { "c-${it.id}" }) { c ->
            val here = items.filter { it.conversationId == c.id && it.status == Status.OPEN && it.priority != Priority.P3 }
            val detail = here.firstOrNull()?.let { Format.safe(it.title) + if (here.size > 1) ", and ${here.size - 1} more" else "" } ?: "Nothing open"
            val place = Reader.place(c)
            val label = c.label
            val name = if (label != null && c.channel == null && label !in place) "$place with $label" else place
            LinkRow(Format.safe(if (several) "$name, ${Reader.workspaceName(c)}" else name), detail) { model.open(Screen.ConversationView(c.id)) }
        }
        if (conversations.isEmpty()) item { Body("No conversation was captured in this period.", Modifier.padding(horizontal = Edge, vertical = 16.dp)) }
    }
}

@Composable
private fun CustomRange(hours: Int, now: Instant, zone: java.time.ZoneId, open: (Instant, Instant) -> Unit) {
    // Counted from the left edge, which is the oldest hour that is still kept.
    val range = remember(hours) { RangeSliderState(0f, hours.toFloat(), hours - 1, 0f..hours.toFloat()) }
    fun at(position: Float) = now.minus(Duration.ofHours((hours - position.roundToInt()).toLong()))
    val from = at(range.startValue)
    val to = at(range.endValue)
    Column(Modifier.padding(horizontal = Edge)) {
        Body("From ${Format.moment(from, now, zone)} to ${if (range.endValue.roundToInt() == hours) "now" else Format.moment(to, now, zone)}")
        RangeSlider(
            state = range, onValueChange = { range.startValue = it.start; range.endValue = it.endInclusive },
            modifier = Modifier.semantics { contentDescription = "Period" },
        )
        OutlinedButton(onClick = { open(from, to) }, enabled = to.isAfter(from), modifier = Modifier.padding(bottom = 8.dp)) { Text("Show this period") }
    }
}
