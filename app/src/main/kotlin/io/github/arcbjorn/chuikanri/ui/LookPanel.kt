package io.github.arcbjorn.chuikanri.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.arcbjorn.chuikanri.capture.CaptureController.Looked
import io.github.arcbjorn.chuikanri.core.capture.Look
import io.github.arcbjorn.chuikanri.store.AppSettings
import kotlinx.coroutines.launch

/**
 * Lets the user compare how this app reads Slack's notifications with what Slack shows. A workspace that is spelled
 * differently would otherwise drop everything without a visible reason.
 */
@Composable
fun LookPanel(model: AppModel, s: AppSettings) {
    var looked by remember(s.scope) { mutableStateOf<Looked?>(null) }
    val scope = rememberCoroutineScope()
    // Names of people and channels do not stay in memory behind another app.
    LifecycleStartEffect(Unit) { onStopOrDispose { looked = null } }
    Heading("Compare with Slack")
    Column(Modifier.padding(horizontal = Edge), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Body("Reads the Slack notifications that are on this phone right now and shows how the app understands them. This stores nothing.")
        OutlinedButton(onClick = { scope.launch { looked = model.graph.capture.look() } }) { Text(if (looked != null) "Look again" else "Look now") }
        when (val result = looked) {
            null -> Unit
            Looked.NotConnected -> Body("Android has not connected the app to the notifications yet. Wait a moment and look again.")
            Looked.NoSource -> Body("There is no Slack app here that this app trusts. The health check below says why.")
            is Looked.Found -> {
                val found = result.looks
                if (found.isEmpty()) Body("There is no Slack notification right now. Leave a message in Slack unread and look again.")
                found.forEach { look ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text(Format.safe(look.place), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                        look.details?.let { Small(Format.safe(it)) }
                        Small(Format.safe(look.verdict(s.scope)), color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                Look.respelled(s.scope, found)?.let { changed ->
                    val name = changed.rules.single().workspace
                    Notice(Format.safe("Slack names the workspace “$name”. You entered “${s.scope.rules.single().workspace}”. Change it only if both are the same workspace."), urgent = true)
                    Button(onClick = { model.update(narrowing = true) { it.copy(scope = changed) } }) { Text(Format.safe("Use “$name”")) }
                }
            }
        }
    }
}
