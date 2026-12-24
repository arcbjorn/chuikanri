package io.github.arcbjorn.chuikanri.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.arcbjorn.chuikanri.store.AppSettings

private val examples = listOf("Who might be waiting on me?", "What is due?", "What changed since 07:30?", "Which requests mention checkout latency?")

@Composable
fun AskScreen(model: AppModel, session: Session) {
    val now by rememberNow(model.graph.clock)
    val zone = model.graph.zone()
    val answer by model.ask.collectAsStateWithLifecycle()
    val busy by model.asking.collectAsStateWithLifecycle()
    val filters by model.filters.collectAsStateWithLifecycle()
    val settings by session.settings.collectAsStateWithLifecycle(AppSettings())
    val conversations by session.conversations.collectAsStateWithLifecycle()
    val today by session.today.collectAsStateWithLifecycle()
    // Nothing is drawn before it was checked again, neither after coming back nor while time goes on.
    val items by session.items.collectAsStateWithLifecycle()
    val result by produceState<AskResult?>(null, answer, now, items) { value = answer?.let { model.current(session, it) } }
    // Kept in memory only. Leaving the screen forgets what was typed.
    var text by remember { mutableStateOf(answer?.question.orEmpty()) }
    var showFilters by remember { mutableStateOf(filters != AskFilters()) }
    Page("Ask") {
        item(key = "input") {
            Column(Modifier.padding(horizontal = Edge), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(300) }, modifier = Modifier.fillMaxWidth(), label = { Text("Question or words to find") },
                    singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { model.ask(text) }),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { model.ask(text) }, enabled = text.isNotBlank() && !busy) { Text("Search") }
                    TextButton(onClick = { showFilters = !showFilters }) { Text(if (showFilters) "Hide filters" else "Filters") }
                    if (answer != null) TextButton(onClick = { text = ""; model.ask.value = null }) { Text("Clear") }
                }
                if (showFilters) Filters(filters, settings.retentionHours, conversations.orEmpty().map { it.partition to (it.workspace ?: it.label ?: "Unknown workspace") }.distinctBy { it.first }) { model.filters.value = it }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        val r = result
        if (r == null && answer != null) return@Page
        if (r == null) {
            item(key = "examples") {
                Column(Modifier.padding(horizontal = Edge, vertical = 12.dp)) {
                    examples.forEach { AssistChip(onClick = { text = it; model.ask(it) }, label = { Text(it) }) }
                    Small("Searches only what was captured and is still kept. Questions are not saved.", Modifier.padding(top = 8.dp))
                }
            }
            return@Page
        }
        item(key = "head") {
            Column(Modifier.padding(horizontal = Edge, vertical = 12.dp)) {
                Text(r.question, style = MaterialTheme.typography.titleMedium)
                Small("From ${Format.moment(r.from, now, zone)} to ${Format.moment(r.to, now, zone)}. Based on captured notifications.")
                Basis(today, r.from, r.to, now, zone)
                r.note?.let { Body(it, Modifier.padding(top = 8.dp), MaterialTheme.colorScheme.onSurface) }
            }
        }
        items(r.claims) { line ->
            Column(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 6.dp)) {
                Text(Format.safe(line.text), style = MaterialTheme.typography.bodyLarge)
                line.detail?.let { Small(Format.safe(it), Modifier.padding(top = 2.dp)) }
                TextButton(onClick = { model.open(Screen.Sources(line.sources)) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text(if (line.sources.size == 1) "Show the source" else "Show ${line.sources.size} sources")
                }
            }
        }
        item(key = "by") { Small(r.by, Modifier.padding(horizontal = Edge)) }
        if (r.matches.isNotEmpty()) {
            item(key = "matches") {
                Heading("Matching messages")
                if (r.matching > r.matches.size) Small("The ${r.matches.size} best of ${r.matching}. More words or a filter narrow it down.", Modifier.padding(horizontal = Edge))
            }
            items(r.matches, key = { it.id }) { m ->
                LinkRow(listOfNotNull("${Format.safe(m.sender)} in ${Format.safe(m.place)}", m.apart?.let(Format::safe), Format.moment(m.sentAt ?: m.capturedAt, now, zone)).joinToString(", "), Format.safe(m.text)) { model.open(Screen.Sources(listOf(m.id))) }
            }
        }
    }
}

@Composable
private fun Filters(f: AskFilters, retention: Int, workspaces: List<Pair<String, String>>, change: (AskFilters) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(f.hours == null, { change(f.copy(hours = null)) }, { Text("Any time") })
            listOf(1, 4, 12, 24, 48).filter { it < retention }.forEach { h -> FilterChip(f.hours == h, { change(f.copy(hours = h)) }, { Text("Last $h h") }) }
        }
        if (workspaces.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(f.partition == null, { change(f.copy(partition = null)) }, { Text("All workspaces") })
            workspaces.forEach { (id, name) -> FilterChip(f.partition == id, { change(f.copy(partition = id)) }, { Text(Format.safe(name)) }) }
        }
        val options = KeyboardOptions(autoCorrectEnabled = false)
        OutlinedTextField(f.person, { change(f.copy(person = it.take(80))) }, Modifier.fillMaxWidth(), label = { Text("Person") }, singleLine = true, keyboardOptions = options)
        OutlinedTextField(f.channel, { change(f.copy(channel = it.take(80))) }, Modifier.fillMaxWidth(), label = { Text("Channel") }, singleLine = true, keyboardOptions = options)
    }
}
