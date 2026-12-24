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
import io.github.arcbjorn.chuikanri.store.ItemWithEvidence
import io.github.arcbjorn.chuikanri.store.Records.Companion.model
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.ui.MainActivity
import java.time.Instant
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
        val live = faces(graph)
        provideContent {
            val face by live.collectAsState(Face.Neutral)
            GlanceTheme { Content(face) }
        }
    }

    private sealed interface Face {
        /** Capture is not running, there is nothing to read from, or no brief waits. */
        data object Neutral : Face
        data object BriefReady : Face
        data class Counts(val needsYou: Int, val updates: Int) : Face
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun faces(graph: Graph): Flow<Face> =
        combine(graph.store.state, graph.store.settings, graph.capture.accessGranted) { state, settings, granted ->
            (state as? StoreState.Open)?.records?.takeIf { settings.capture.running && granted }?.let { Triple(it, settings.retentionHours, settings.alerts.showCounts) }
        }.distinctUntilChanged().flatMapLatest { allowed ->
            val (records, hours, counts) = allowed ?: return@flatMapLatest flowOf(Face.Neutral)
            val cutoff = Retention.cutoff(graph.clock.instant(), hours)
            if (counts) records.watch { items(cutoff) }.map { rows -> count(rows, graph.clock.instant()) }
            else records.watch { briefs(cutoff) }.map { briefs -> if (briefs.any { it.viewedAt == null }) Face.BriefReady else Face.Neutral }
        }

    private fun count(rows: List<ItemWithEvidence>, now: Instant): Face {
        val open = rows.map { Decisions.effective(it.item.priority, it.item.newsAt, it.decision?.model(), now) }.filter { it.status == Status.OPEN }
        return Face.Counts(open.count { it.priority <= Priority.P1 }, open.count { it.priority == Priority.P2 })
    }

    @Composable
    private fun Content(face: Face) {
        val context = LocalContext.current
        val (title, detail) = when (face) {
            Face.Neutral -> context.getString(R.string.app_name) to context.getString(R.string.open_app)
            Face.BriefReady -> context.getString(R.string.brief_ready) to context.getString(R.string.unlock_to_read)
            is Face.Counts -> context.resources.getQuantityString(R.plurals.widget_needs_you, face.needsYou, face.needsYou) to
                context.resources.getQuantityString(R.plurals.widget_updates, face.updates, face.updates)
        }
        Column(
            modifier = GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(20.dp)
                .padding(16.dp).clickable(actionStartActivity(MainActivity.intent(context, MainActivity.SHOW_TODAY))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Medium),
            )
            Text(
                text = detail,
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
