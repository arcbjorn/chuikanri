package io.github.arcbjorn.chuikanri.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.store.AppSettings
import java.time.Instant

@Composable
fun ItemScreen(model: AppModel, session: Session, id: String) {
    val now by rememberNow(model.graph.clock)
    val zone = model.graph.zone()
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val items by session.items.collectAsStateWithLifecycle()
    val item = items?.firstOrNull { it.id == id }
    val messages by produceState<List<MessageView>?>(null, item?.evidence, settings.retentionHours) {
        value = item?.let { session.reader.messages(it.evidence.map { e -> e.observationId }, settings) }
    }
    Page("Evidence", model::back) {
        if (items == null) return@Page
        if (item == null) {
            item { Body("This item is gone. Its messages have expired or fell out of scope.", Modifier.padding(Edge)) }
            return@Page
        }
        item(key = "summary") {
            Column(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PriorityLabel(item)
                Text(Format.safe(item.captured), style = MaterialTheme.typography.titleLarge)
                item.deadline?.let { Body("Due ${Format.deadline(it, now, zone)}", color = MaterialTheme.colorScheme.onSurface) }
                item.explanation?.let { Body(Format.safe(it), color = MaterialTheme.colorScheme.tertiary) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.status == Status.OPEN) {
                        Button(onClick = { model.done(item.id) }) { Text("Done") }
                        SnoozeButton(model, item.id, now, zone, settings.schedule.morning, settings.schedule.closeout)
                    } else {
                        Button(onClick = { model.reopen(item.id) }) { Text("Reopen") }
                        Small(statusText(item, now, zone), Modifier.padding(start = 12.dp))
                    }
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) { MoreMenu(model, item) }
                }
            }
        }
        if (item.reading != null) item(key = "reading") {
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 8.dp), shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Model interpretation", style = MaterialTheme.typography.labelLarge)
                    Text(Format.safe(item.reading), Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyLarge)
                    Small("Written by ${item.readingBy ?: "the local model"}. The messages below are what was actually captured.")
                }
            }
        }
        item(key = "why") {
            Heading("Why it is here")
            Column(Modifier.padding(horizontal = Edge)) {
                item.reasons.forEach { Body(Format.safe(it)) }
                if (item.corrected) Body("The rules said “${Format.priority(item.rulePriority)}”. You changed it.")
                if (item.foundByModel) Body("Found by the local model, not by the rules.")
                item.notes.forEach { Body(Format.safe(it), Modifier.padding(top = 4.dp), MaterialTheme.colorScheme.tertiary) }
                if (item.priority == Priority.P0) Body("This is not a paging tool. Check your on-call system.", Modifier.padding(top = 4.dp))
            }
        }
        item(key = "sources") { Heading("Captured messages") }
        items(messages.orEmpty(), key = { it.id }) { m ->
            val cited = item.evidence.firstOrNull { it.observationId == m.id }
            MessageRow(m, now, zone, model, session.demo, cited?.role?.let(::roleText), cited?.quote)
        }
        item(key = "conversation") {
            TextButton(onClick = { model.open(Screen.ConversationView(item.conversationId)) }, Modifier.padding(horizontal = 8.dp)) { Text("Everything captured from this conversation") }
        }
    }
}

private fun roleText(role: EvidenceRole): String = when (role) {
    EvidenceRole.PRIMARY -> "Main source"
    EvidenceRole.SUPPORTING -> "Also supports this"
    EvidenceRole.FOLLOW_UP -> "Later message about this"
    EvidenceRole.RESOLUTION -> "Says it is resolved"
    EvidenceRole.CONFLICT -> "Does not fit the others"
    EvidenceRole.SUPERSEDES -> "Replaces an earlier message"
    EvidenceRole.CONTEXT -> "Goes with it"
    EvidenceRole.LATER -> "Written later"
}

@Composable
fun SourcesScreen(model: AppModel, session: Session, ids: List<String>) {
    val now by rememberNow(model.graph.clock)
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val messages by produceState<List<MessageView>?>(null, ids, now, settings.retentionHours) { value = session.reader.messages(ids, settings) }
    Page("Source", model::back) {
        val list = messages ?: return@Page
        if (list.isEmpty()) item { Body("This message has expired.", Modifier.padding(Edge)) }
        items(list, key = { it.id }) { MessageRow(it, now, model.graph.zone(), model, session.demo) }
    }
}

@Composable
fun ConversationScreen(model: AppModel, session: Session, id: String) {
    val now by rememberNow(model.graph.clock)
    val zone = model.graph.zone()
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val items by session.items.collectAsStateWithLifecycle()
    val messages by produceState<List<MessageView>?>(null, id, items, settings.retentionHours) { value = session.reader.conversationMessages(id, settings) }
    val list = messages
    Page(list?.firstOrNull()?.place?.let(Format::safe) ?: "Conversation", model::back) {
        if (list == null) return@Page
        list.firstOrNull()?.workspace?.let { w -> item { Small(Format.safe(w), Modifier.padding(horizontal = Edge)) } }
        val here = items.orEmpty().filter { it.conversationId == id }
        section("Open", here.filter { it.status == Status.OPEN && it.priority != Priority.P3 }, now, zone, model, settings)
        item { Heading("Captured messages") }
        if (list.isEmpty()) item { Body("Everything from this conversation has expired.", Modifier.padding(horizontal = Edge)) }
        items(list, key = { "m-${it.id}" }) { MessageRow(it, now, zone, model, session.demo) }
    }
}

@Composable
fun BriefScreen(model: AppModel, session: Session, id: Long) {
    val now by rememberNow(model.graph.clock)
    val zone = model.graph.zone()
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val ids by remember(id) { session.reader.briefItems(id) }.collectAsStateWithLifecycle(null)
    val briefs by session.briefs.collectAsStateWithLifecycle()
    val items by session.items.collectAsStateWithLifecycle()
    val today by session.today.collectAsStateWithLifecycle()
    val fyi = remember { mutableStateOf(false) }
    val brief = briefs?.firstOrNull { it.id == id }
    LaunchedEffect(id) { model.briefOpened(id) }
    LaunchedEffect(brief) { if (brief != null) model.seen(brief.from, brief.to) }
    Page(brief?.let { briefTitle(it.kind) } ?: "Brief", model::back) {
        val inside = ids ?: return@Page
        val all = items ?: return@Page
        if (briefs == null) return@Page
        if (brief == null) {
            item { Body("This brief has expired.", Modifier.padding(Edge)) }
            return@Page
        }
        grouped(all.filter { it.id in inside }, brief.from, brief.to, now, model, settings, zone, today, fyi)
    }
}

@Composable
fun RangeScreen(model: AppModel, session: Session, range: Screen.Range) {
    val now by rememberNow(model.graph.clock)
    val zone = model.graph.zone()
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val items by session.items.collectAsStateWithLifecycle()
    val today by session.today.collectAsStateWithLifecycle()
    val fyi = remember { mutableStateOf(false) }
    // Only a list by arrival shows everything that reached this phone in its period.
    LaunchedEffect(range) { if (range.by == Screen.Range.By.ARRIVAL) model.seen(range.from, range.to) }
    Page(range.title, model::back) {
        val list = (items ?: return@Page).filter {
            when (range.by) {
                Screen.Range.By.OPEN -> it.status == Status.OPEN
                Screen.Range.By.ARRIVAL -> !it.arrivedAt.isBefore(range.from)
                Screen.Range.By.SENT -> !it.lastAt.isBefore(range.from) && !it.lastAt.isAfter(range.to)
            }
        }
        grouped(list, range.from, range.to, now, model, settings, zone, today, fyi)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.grouped(
    list: List<ItemView>, from: Instant, to: Instant, now: Instant, model: AppModel, settings: AppSettings, zone: java.time.ZoneId,
    today: Today?, fyi: MutableState<Boolean>,
) {
    item(key = "period") {
        Column(Modifier.padding(horizontal = Edge)) {
            Body("From ${Format.moment(from, now, zone)} to ${Format.moment(to, now, zone)}. Based on captured notifications.")
            Basis(today, from, to, now, zone)
            Small("Reading this does not mark anything as done.")
        }
    }
    if (list.isEmpty()) item(key = "none") { Body("Nothing to show for this period. That does not mean nothing was sent.", Modifier.padding(Edge), MaterialTheme.colorScheme.onSurface) }
    val unclear = list.filter { it.conflicting }
    if (unclear.isNotEmpty()) item(key = "unclear") {
        Text(
            if (unclear.size == 1) "One item has sources that do not agree or were replaced later" else "${unclear.size} items have sources that do not agree or were replaced later",
            Modifier.padding(horizontal = Edge, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.tertiary,
        )
    }
    section("Needs you", list.filter { it.priority <= Priority.P1 }, now, zone, model, settings)
    section("Requests and changes", list.filter { it.priority == Priority.P2 }, now, zone, model, settings)
    fold("FYI", list.filter { it.priority == Priority.P3 }, fyi.value, { fyi.value = !fyi.value }, now, zone, model, settings)
}
