package io.github.arcbjorn.chuikanri.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.schedule.StatusText
import io.github.arcbjorn.chuikanri.store.AppSettings

private const val STEPS = 5

/** One decision per screen. Capture stays off until the very last one, and every step can be left out. */
@Composable
fun Onboarding(model: AppModel, canUnlock: () -> Boolean) {
    val loaded by model.settings.collectAsStateWithLifecycle()
    val s = loaded ?: AppSettings()
    val chosen by model.setupStep.collectAsStateWithLifecycle()
    // The first page promises that nothing is captured yet. After a restart in the middle that may no longer be true.
    val step = if (chosen == 0 && s.capture.enabled) STEPS else chosen
    fun go(to: Int) { model.setupStep.value = to }
    BackHandler(step > 0) { go(step - 1) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        when (step) {
            0 -> Welcome(model) { go(1) }
            1 -> Names(model, s, { go(0) }) { go(2) }
            2 -> Page("What may be captured?", { go(1) }) {
                item { Step(2) }
                item { Body("Everything else is dropped before it is stored. Only a count remains.", Modifier.padding(horizontal = Edge, vertical = 4.dp)) }
                item { ScopeForm(s.scope, "Continue") { scope -> model.update(narrowing = true) { it.copy(scope = scope) }; go(3) } }
            }
            3 -> Policy(model, s, { go(2) }) { go(4) }
            4 -> Access(model, { go(3) }) { go(5) }
            else -> Finish(model, s, canUnlock, { go(2) }) { go(4) }
        }
    }
}

@Composable
private fun Step(n: Int) = Small("Step $n of $STEPS", Modifier.padding(horizontal = Edge))

@Composable
private fun Welcome(model: AppModel, next: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Bottom) {
        Icon(painterResource(R.drawable.ic_mark), null, Modifier.padding(bottom = 20.dp), tint = MaterialTheme.colorScheme.primary)
        Text("See what needs you in Slack", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
        Body(
            "Chūi kanri reads Slack notifications on this phone, sorts them and shows the original message behind every line. It has no internet access.",
            Modifier.padding(top = 12.dp),
        )
        Body("Nothing is captured until you turn it on at the end of the setup.", Modifier.padding(top = 8.dp))
        Button(onClick = model::startDemo, Modifier.padding(top = 28.dp)) { Text("Try it with invented messages") }
        OutlinedButton(onClick = next, Modifier.padding(top = 8.dp, bottom = 16.dp)) { Text("Set it up") }
    }
}

@Composable
private fun Names(model: AppModel, s: AppSettings, back: () -> Unit, next: () -> Unit) {
    var aliases by remember(s.profile.aliases) { mutableStateOf(s.profile.aliases.joinToString(", ")) }
    Page("What do people call you?", back) {
        item { Step(1) }
        item {
            Body("A request counts as yours when it uses one of these names, or when it comes in a direct message.", Modifier.padding(horizontal = Edge, vertical = 8.dp))
            Field("Your names", aliases, "For example Ada, @ada. Separate them with commas.") { aliases = it }
            Button(onClick = { model.update { it.copy(profile = it.profile.copy(aliases = split(aliases))) }; next() }, Modifier.padding(Edge)) { Text("Continue") }
        }
    }
}

@Composable
private fun Policy(model: AppModel, s: AppSettings, back: () -> Unit, next: () -> Unit) {
    var confirmed by remember { mutableStateOf(s.policyAcknowledgedAt != null) }
    Page("Are you allowed to do this?", back) {
        item { Step(3) }
        item {
            Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PolicyText()
                Body("Rules for a work computer do not automatically cover a phone.")
                // The words belong to the box, for a finger and for a screen reader.
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(confirmed, role = Role.Checkbox) { confirmed = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(confirmed, null)
                    Text("I checked, and it is allowed", Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.onBackground)
                }
                Button(
                    onClick = { model.update { it.copy(policyAcknowledgedAt = model.graph.clock.millis()) }; next() }, enabled = confirmed,
                ) { Text("Continue") }
                TextButton(onClick = { model.update { it.copy(onboarded = true) } }) { Text("Not sure yet, finish without capture") }
            }
        }
    }
}

@Composable
private fun Access(model: AppModel, back: () -> Unit, next: () -> Unit) {
    val context = LocalContext.current
    val granted by model.graph.capture.accessGranted.collectAsStateWithLifecycle()
    Page("Give notification access", back) {
        item { Step(4) }
        item {
            Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Body("Android has no Slack-only option. This access covers the notifications of every app on the phone, including private messages and codes.")
                Body("This app checks which app a notification comes from and drops everything except Slack without reading it. You are trusting the app to do that. Android does not enforce it.")
                Text(if (granted) "Access is granted" else "Access is not granted yet", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                if (granted) Button(onClick = next) { Text("Continue") }
                OutlinedButton(onClick = { openListenerSettings(context, model.graph.capture.component) }) { Text(if (granted) "Review access" else "Open Android settings") }
                if (!granted) TextButton(onClick = next) { Text("Later") }
            }
        }
    }
}

@Composable
private fun Finish(model: AppModel, s: AppSettings, canUnlock: () -> Boolean, chooseScope: () -> Unit, back: () -> Unit) {
    var allowed by remember { mutableStateOf(model.graph.alerts.allowed()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        if (ok) model.update { it.copy(alerts = it.alerts.copy(briefs = true)) }
    }
    val session by model.session.collectAsStateWithLifecycle()
    val capture by model.graph.capture.state.collectAsStateWithLifecycle(CaptureState.OFF)
    Page("Start", back) {
        item { Step(5) }
        item { DebugBuildNotice() }
        if (!s.scope.allowsAnything) item {
            Notice("Nothing is in scope yet, so every notification would be dropped.", urgent = true, action = "Choose what is captured", onAction = chooseScope)
        }
        item {
            Column(Modifier.padding(horizontal = Edge, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Body("Scope: ${scopeText(s.scope)}", color = MaterialTheme.colorScheme.onBackground)
                Body("Kept for ${s.retentionHours} hours, then deleted")
                Body(if (canUnlock()) "The app asks for your fingerprint, face or screen lock" else "This phone has no screen lock. Set one up, or you will not be able to open your briefs.")
            }
        }
        item {
            Toggle("Tell me when a brief is ready", "Optional. The notification never contains message text.", s.alerts.briefs && allowed) { on ->
                if (on && !allowed) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else model.update { it.copy(alerts = it.alerts.copy(briefs = on)) }
            }
        }
        item {
            Column(Modifier.padding(horizontal = Edge, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!s.capture.running) {
                    Button(onClick = model::startCapture, enabled = s.policyAcknowledgedAt != null) { Text("Start capture") }
                    TextButton(onClick = { model.update { it.copy(onboarded = true) } }) { Text("Finish without capture") }
                } else {
                    val status = when (capture) {
                        CaptureState.LISTENING -> "Listening"
                        CaptureState.DISCONNECTED -> "Started, waiting for Android"
                        else -> "Started, but nothing can be captured yet"
                    }
                    Text(status, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                    if (capture != CaptureState.DISCONNECTED) StatusText.headline(facts(capture))?.let { Body(it) }
                    Button(onClick = { model.unlock(); model.update { it.copy(onboarded = true) } }) { Text("Open Today") }
                }
            }
        }
        val live = session
        if (s.capture.running && capture != CaptureState.NO_ACCESS) item(key = "look") { LookPanel(model, s) }
        if (s.capture.running && live != null) item { HealthCounts(model, live, s) }
    }
}
