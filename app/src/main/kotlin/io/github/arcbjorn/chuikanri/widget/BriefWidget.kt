package io.github.arcbjorn.chuikanri.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import io.github.arcbjorn.chuikanri.Graph
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.rank.Decisions
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.graph
import io.github.arcbjorn.chuikanri.store.Records.Companion.model
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.ui.MainActivity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Numbers at most, and only when the user asked for them. The widget keeps no state of its own. */
class BriefWidget : GlanceAppWidget() {
    override val stateDefinition = null

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val graph = context.graph
        graph.store.openRecords()
        // Glance keeps a session alive for a while and does not call this again on update. Watching the
        // state is what makes the numbers disappear at once on pause, lost access and erase.
        val live = counts(graph)
        provideContent {
            val counts by live.collectAsState(null)
            GlanceTheme { Content(counts) }
        }
    }

    private data class Counts(val needsYou: Int, val updates: Int)

    /** Null means the neutral text: counts are off, capture is not running, or there is nothing to read from. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun counts(graph: Graph): Flow<Counts?> =
        combine(graph.store.state, graph.store.settings, graph.capture.accessGranted) { state, settings, granted ->
            (state as? StoreState.Open)?.records?.takeIf { settings.alerts.showCounts && settings.capture.running && granted }?.let { it to settings.retentionHours }
        }.distinctUntilChanged().flatMapLatest { allowed ->
            val (records, hours) = allowed ?: return@flatMapLatest flowOf(null)
            records.watch { items(Retention.cutoff(graph.clock.instant(), hours)) }.map { rows ->
                val now = graph.clock.instant()
                val open = rows.map { Decisions.effective(it.item.priority, it.item.newsAt, it.decision?.model(), now) }.filter { it.status == Status.OPEN }
                Counts(open.count { it.priority <= Priority.P1 }, open.count { it.priority == Priority.P2 })
            }
        }

    @Composable
    private fun Content(counts: Counts?) {
        val context = LocalContext.current
        Column(
            modifier = GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(20.dp)
                .padding(16.dp).clickable(actionStartActivity(MainActivity.intent(context, MainActivity.SHOW_TODAY))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (counts == null) context.getString(R.string.brief_ready) else context.resources.getQuantityString(R.plurals.widget_needs_you, counts.needsYou, counts.needsYou),
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Medium),
            )
            Text(
                text = if (counts == null) context.getString(R.string.unlock_to_read) else context.resources.getQuantityString(R.plurals.widget_updates, counts.updates, counts.updates),
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp),
            )
        }
    }

    companion object {
        suspend fun refresh(context: Context) {
            BriefWidget().updateAll(context)
        }
    }
}

class BriefWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BriefWidget()
}
