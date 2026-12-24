package io.github.arcbjorn.chuikanri.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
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
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.rank.Decisions
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.graph
import io.github.arcbjorn.chuikanri.store.Records.Companion.model
import io.github.arcbjorn.chuikanri.ui.MainActivity
import kotlinx.coroutines.flow.first

/** Numbers at most, and only when the user asked for them. The widget keeps no state of its own. */
class BriefWidget : GlanceAppWidget() {
    override val stateDefinition = null

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val counts = counts(context)
        provideContent { GlanceTheme { Content(counts) } }
    }

    private data class Counts(val needsYou: Int, val updates: Int)

    /** Null means the neutral text: counts are off, capture is not running, or there is nothing to read from. */
    private suspend fun counts(context: Context): Counts? {
        val graph = context.graph
        val records = graph.store.openRecords() ?: return null
        val settings = graph.store.settingsNow()
        if (!settings.alerts.showCounts || !settings.capture.running || !graph.capture.hasAccess()) return null
        val now = graph.clock.instant()
        val open = records.dao.items(Retention.cutoff(now, settings.retentionHours)).first().map {
            Decisions.effective(it.item.priority, it.item.askedAt, it.decision?.model(), now)
        }.filter { it.status == Status.OPEN }
        return Counts(open.count { it.priority <= Priority.P1 }, open.count { it.priority == Priority.P2 })
    }

    @Composable
    private fun Content(counts: Counts?) {
        val context = LocalContext.current
        Column(
            modifier = GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(20.dp)
                .padding(16.dp).clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (counts == null) context.getString(R.string.brief_ready) else context.getString(R.string.widget_needs_you, counts.needsYou),
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Medium),
            )
            Text(
                text = if (counts == null) context.getString(R.string.unlock_to_read) else context.getString(R.string.widget_updates, counts.updates),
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
