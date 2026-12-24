package io.github.arcbjorn.chuikanri.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.arcbjorn.chuikanri.BuildConfig
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.schedule.LocalSchedule
import io.github.arcbjorn.chuikanri.core.schedule.StatusText
import kotlinx.coroutines.delay
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

val Edge = 20.dp

@Composable
fun rememberNow(clock: Clock): State<Instant> = produceState(clock.instant()) {
    while (true) {
        delay(15_000)
        value = clock.instant()
    }
}

@Composable
fun Body(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, lines: Int = Int.MAX_VALUE) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun Small(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.semantics { heading() }.padding(horizontal = Edge).padding(top = 24.dp, bottom = 6.dp),
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
)

/** A scrolling page with a title and, on inner pages, a way back. */
@Composable
fun Page(title: String, back: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title") {
            Row(Modifier.fillMaxWidth().padding(start = if (back == null) Edge else 8.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (back != null) IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), "Back") }
                Text(
                    title, Modifier.weight(1f).padding(vertical = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                )
                trailing()
            }
        }
        content()
    }
}

/** Android lets a computer with USB debugging read the files of a debug build and use its key. */
@Composable
fun DebugBuildNotice() {
    if (BuildConfig.DEBUG) Notice("This is a debug build. A computer that is allowed to debug this phone can read everything it stores. Use it for invented messages, and a release build for real ones.", urgent = true)
}

@Composable
fun Notice(text: String, urgent: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 6.dp), shape = RoundedCornerShape(12.dp),
        color = if (urgent) colors.errorContainer else colors.secondaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Body(text, color = if (urgent) colors.onErrorContainer else colors.onSecondaryContainer)
            if (action != null) TextButton(onClick = onAction, contentPadding = PaddingValues(0.dp)) { Text(action) }
        }
    }
}

/** Priority as words. The color only repeats what the words already say. */
@Composable
fun PriorityLabel(item: ItemView) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (item.priority) {
        Priority.P0 -> colors.errorContainer to colors.onErrorContainer
        Priority.P1 -> colors.primaryContainer to colors.onPrimaryContainer
        Priority.P2 -> colors.secondaryContainer to colors.onSecondaryContainer
        Priority.P3 -> colors.surfaceContainerHigh to colors.onSurfaceVariant
    }
    Surface(color = container, shape = RoundedCornerShape(6.dp)) {
        Text(
            Format.priority(item.priority) + if (item.corrected) ", set by you" else "",
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = content,
        )
    }
}

@Composable
fun ItemRow(item: ItemView, now: Instant, zone: ZoneId, model: AppModel, morning: Int, closeout: Int) {
    val open = item.status == Status.OPEN
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Show the evidence") { model.open(Screen.Item(item.id)) }.padding(start = Edge, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PriorityLabel(item)
            Small(Format.age(item.lastAt, now), Modifier.weight(1f))
        }
        Text(
            Format.safe(item.title), Modifier.padding(top = 6.dp, end = 12.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        Body(Format.safe(Reader.source(item)), Modifier.padding(top = 2.dp, end = 12.dp))
        item.deadline?.let { Body("Due ${Format.deadline(it, now, zone)}", Modifier.padding(top = 2.dp, end = 12.dp), MaterialTheme.colorScheme.onSurface) }
        item.later.forEach { Body(Format.safe(it), Modifier.padding(top = 4.dp, end = 12.dp), MaterialTheme.colorScheme.onSurface, lines = 4) }
        val why = item.explanation ?: item.reasons.firstOrNull()
        Small(listOfNotNull(why?.let(Format::safe), StatusText.plural(item.sources, "source")).joinToString(". "), Modifier.padding(top = 2.dp, end = 12.dp))
        if (item.notes.isNotEmpty()) Small(Format.safe(item.notes.first()), Modifier.padding(top = 2.dp, end = 12.dp), MaterialTheme.colorScheme.tertiary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (open) {
                TextButton(onClick = { model.done(item.id) }, modifier = Modifier.offset(x = (-12).dp)) { Text("Done") }
                SnoozeButton(model, item.id, now, zone, morning, closeout)
            } else {
                Small(statusText(item, now, zone), Modifier.padding(end = 12.dp))
                TextButton(onClick = { model.reopen(item.id) }) { Text("Reopen") }
            }
            Box(Modifier.weight(1f))
            MoreMenu(model, item)
        }
    }
    HorizontalDivider(Modifier.padding(start = Edge), color = MaterialTheme.colorScheme.outlineVariant)
}

fun statusText(item: ItemView, now: Instant, zone: ZoneId): String = when (item.status) {
    Status.OPEN -> "Open"
    Status.DONE -> "Done"
    Status.DISMISSED -> "Dismissed"
    Status.SNOOZED -> "Snoozed until ${item.snoozedUntil?.let { Format.moment(it, now, zone) } ?: "later"}"
}

@Composable
fun SnoozeButton(model: AppModel, id: String, now: Instant, zone: ZoneId, morning: Int, closeout: Int) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("Snooze") }
        DropdownMenu(expanded, { expanded = false }) {
            val hour = now.plus(Duration.ofHours(1))
            val choices = listOf(hour, LocalSchedule.next(now, closeout, zone), LocalSchedule.next(now, morning, zone)).distinct().sorted()
            choices.forEach { at ->
                DropdownMenuItem(
                    text = { Text(if (at == hour) "For 1 hour" else "Until ${Format.moment(at, now, zone)}") },
                    onClick = { expanded = false; model.snooze(id, at) },
                )
            }
        }
    }
}

@Composable
fun MoreMenu(model: AppModel, item: ItemView) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(painterResource(R.drawable.ic_more), "More actions") }
        DropdownMenu(expanded, { expanded = false }) {
            if (item.status == Status.OPEN) DropdownMenuItem(text = { Text("Dismiss") }, onClick = { expanded = false; model.dismiss(item.id) })
            // The incident class belongs to the configured rules. It cannot be handed out by hand.
            listOf(Priority.P1, Priority.P2, Priority.P3).filter { it != item.priority }.forEach { p ->
                DropdownMenuItem(text = { Text("Mark as “${Format.priority(p)}”") }, onClick = { expanded = false; model.setPriority(item.id, p) })
            }
            if (item.corrected) DropdownMenuItem(text = { Text("Undo my priority") }, onClick = { expanded = false; model.setPriority(item.id, null) })
        }
    }
}

@Composable
fun MessageRow(message: MessageView, now: Instant, zone: ZoneId, model: AppModel, demo: Boolean, role: String? = null, quote: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 12.dp)) {
        if (role != null) Text(role, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(Format.safe(message.sender), style = MaterialTheme.typography.titleSmall)
        Small(listOfNotNull(Format.safe(message.place), message.workspace?.let(Format::safe)).joinToString(", "))
        Surface(Modifier.fillMaxWidth().padding(vertical = 8.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Text(Format.safe(message.text), Modifier.padding(14.dp), style = MaterialTheme.typography.bodyLarge)
        }
        if (quote != null && quote != message.text) Small("Cited: “${Format.safe(quote)}”")
        val sent = message.sentAt?.let { "Sent ${Format.moment(it, now, zone)}, as reported by Slack" } ?: "Slack did not report when this was sent"
        Small("$sent. Captured ${Format.moment(message.capturedAt, now, zone)}.")
        if (message.truncated) Small("This excerpt was cut off. Open Slack for the rest.", color = MaterialTheme.colorScheme.tertiary)
        if (message.edited) Small("Probably an edited version of an earlier message.", color = MaterialTheme.colorScheme.tertiary)
        if (message.ambiguous) Small("Slack gave too little detail to tell whether this repeats another message.", color = MaterialTheme.colorScheme.tertiary)
        if (!demo) {
            val exact = model.hasExactLink(message)
            OutlinedButton(onClick = { model.openInSlack(message) }, Modifier.padding(top = 8.dp)) { Text(if (exact) "Open in Slack" else "Open Slack") }
            if (!exact) Small("The notification is gone, so this opens Slack where you left it, not at this message.")
        }
    }
    HorizontalDivider(Modifier.padding(start = Edge), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun LinkRow(title: String, detail: String?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = Edge, vertical = 12.dp), verticalArrangement = Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Body(detail)
    }
    HorizontalDivider(Modifier.padding(start = Edge), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun ConfirmButton(label: String, title: String, text: String, confirm: String, onConfirm: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { asking = true }) { Text(label, color = MaterialTheme.colorScheme.error) }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(title) }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { asking = false; onConfirm() }) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Keep") } },
        )
    }
}
