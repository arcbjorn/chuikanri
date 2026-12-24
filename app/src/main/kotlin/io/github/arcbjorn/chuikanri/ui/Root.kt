package io.github.arcbjorn.chuikanri.ui

import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.store.StoreProblem
import io.github.arcbjorn.chuikanri.store.StoreState

/** Asks the keyboard not to learn from what is typed here. A keyboard is free to ignore that. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PrivateInput(content: @Composable () -> Unit) = InterceptPlatformTextInput(
    interceptor = { request, next ->
        next.startInputMethod(
            PlatformTextInputMethodRequest { info ->
                request.createInputConnection(info).also { info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
            },
        )
    },
    content = content,
)

/** The surface gives every screen readable text colors, also those without a scaffold. */
@Composable
fun Root(model: AppModel, unlock: () -> Unit, canUnlock: () -> Boolean) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Screens(model, unlock, canUnlock) }
}

@Composable
private fun Screens(model: AppModel, unlock: () -> Unit, canUnlock: () -> Boolean) {
    val state by model.storeState.collectAsStateWithLifecycle()
    val session by model.session.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val unlocked by model.unlocked.collectAsStateWithLifecycle()
    val s = session
    val current = settings
    when {
        s?.demo == true -> key("demo") { Main(model, s) }
        state is StoreState.Unavailable -> Recovery(model, (state as StoreState.Unavailable).problem)
        state is StoreState.Erasing -> Centered { Text("Erasing everything") }
        state is StoreState.FirstRun -> Onboarding(model, canUnlock)
        s == null || current == null || state !is StoreState.Open -> Centered { }
        !current.onboarded -> Onboarding(model, canUnlock)
        current.lock.enabled && !unlocked -> Locked(model, unlock, canUnlock)
        else -> key(s.generation) { Main(model, s) }
    }
}

@Composable
fun Centered(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
private fun Locked(model: AppModel, unlock: () -> Unit, canUnlock: () -> Boolean) {
    val context = LocalContext.current
    val possible = canUnlock()
    LaunchedEffect(Unit) { unlock() }
    Centered {
        Icon(painterResource(R.drawable.ic_mark), null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("Locked", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(24.dp))
        if (possible) {
            Button(onClick = unlock) { Text("Unlock") }
        } else {
            Body("This phone has no screen lock, so the app cannot check that it is you. Set one up to read your briefs.")
            Spacer(Modifier.height(16.dp))
            Button(onClick = { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }) { Text("Open security settings") }
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = model::startDemo) { Text("Open the demo") }
    }
}

/** Shown when the key or the database cannot be read. Nothing is deleted unless the user says so. */
@Composable
private fun Recovery(model: AppModel, problem: StoreProblem) {
    Centered {
        Text("Your data cannot be opened", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(12.dp))
        Body(
            when (problem) {
                StoreProblem.KEY_MISSING -> "The key for the encrypted database is missing. Without it the stored messages cannot be read by anyone, including this app."
                StoreProblem.KEY_UNUSABLE -> "Android no longer releases the key for the encrypted database. This can happen after the phone was restored or its keystore was reset."
                StoreProblem.DATABASE_UNREADABLE -> "The encrypted database is damaged or does not match its key."
                StoreProblem.NOT_NOW -> "The encrypted database could not be opened this time. Often the phone has no space left. Free some space or restart the phone, then try again."
            } + " Nothing was deleted, and nothing is being captured.",
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = { model.retryStore() }) { Text("Try again") }
        Spacer(Modifier.height(8.dp))
        ConfirmButton("Erase and start over", "Erase everything?", "This removes the unreadable data, all settings and any imported model.", "Erase", model::eraseAll)
    }
}

private class Tab(val screen: Screen, val label: String, val icon: Int)

private val tabs = listOf(
    Tab(Screen.Today, "Today", R.drawable.ic_mark),
    Tab(Screen.Briefings, "Briefings", R.drawable.ic_briefings),
    Tab(Screen.Ask, "Ask", R.drawable.ic_ask),
    Tab(Screen.Settings, "Settings", R.drawable.ic_settings),
)

@Composable
private fun Main(model: AppModel, session: Session) {
    val stack by model.screens.collectAsStateWithLifecycle()
    val screen = stack.last()
    // Whoever reads this screen has seen what the notifications were about.
    if (!session.demo) LifecycleStartEffect(Unit) {
        model.graph.alerts.cancelAll()
        onStopOrDispose { }
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(session, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { session.keepReady() } }
    BackHandler(stack.size > 1, model::back)
    Scaffold(
        topBar = { if (session.demo) DemoBar(model) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                val root = stack.lastOrNull { s -> tabs.any { it.screen == s } }
                tabs.forEach { tab ->
                    NavigationBarItem(
                        selected = root == tab.screen, onClick = { model.tab(tab.screen) },
                        icon = { Icon(painterResource(tab.icon), null) }, label = { NavigationLabel(tab.label) },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            key(screen) {
                when (screen) {
                    Screen.Today -> TodayScreen(model, session)
                    Screen.Briefings -> BriefingsScreen(model, session)
                    Screen.Ask -> AskScreen(model, session)
                    Screen.Settings -> SettingsScreen(model, session)
                    is Screen.Item -> ItemScreen(model, session, screen.id)
                    is Screen.Brief -> BriefScreen(model, session, screen.id)
                    is Screen.Range -> RangeScreen(model, session, screen)
                    is Screen.ConversationView -> ConversationScreen(model, session, screen.id)
                    is Screen.Sources -> SourcesScreen(model, session, screen.ids)
                    is Screen.Setting -> SettingScreen(model, session, screen.page)
                }
            }
        }
    }
}

/** Stays on every demo screen, so invented messages can never be taken for real ones. */
@Composable
private fun DemoBar(model: AppModel) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).statusBarsPadding().padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "DEMO", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
        Text(
            "Invented messages, simulated model", Modifier.weight(1f).padding(start = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
        val ink = MaterialTheme.colorScheme.onTertiaryContainer
        OutlinedButton(onClick = model::stopDemo, colors = ButtonDefaults.outlinedButtonColors(contentColor = ink), border = BorderStroke(1.dp, ink)) { Text("Close demo") }
    }
}

/** Four tabs leave no room for the largest text sizes, and a word broken in the middle is harder to read than a smaller one. */
@Composable
private fun NavigationLabel(text: String) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) { Text(text, maxLines = 1, softWrap = false) }
}
