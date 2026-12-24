package io.github.arcbjorn.chuikanri.work

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.ui.MainActivity
import java.time.Duration

/** Generic notifications only. Names, channels and message text never leave the locked app. */
class Alerts(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun allowed(): Boolean = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** [keep] is how long the evidence exists. An alert must not stay behind when there is nothing left to open. */
    fun incident(keep: Duration) =
        post(INCIDENT_ID, INCIDENTS, MainActivity.SHOW_TODAY, context.getString(R.string.alert_incident_title), context.getString(R.string.alert_incident_text), keep)

    fun brief(count: Int?, keep: Duration) = post(
        BRIEF_ID, BRIEFS, MainActivity.SHOW_BRIEF, context.getString(R.string.brief_ready),
        if (count == null) context.getString(R.string.unlock_to_read) else context.resources.getQuantityString(R.plurals.brief_items, count, count), keep,
    )

    fun cancelAll() = manager.cancelAll()

    private fun post(id: Int, channel: String, action: String, title: String, text: String, keep: Duration) {
        if (!allowed()) return
        channels()
        val open = PendingIntent.getActivity(context, id, MainActivity.intent(context, action), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            id,
            Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(keep.toMillis())
                .setLocalOnly(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .build(),
        )
    }

    private fun channels() {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(INCIDENTS, context.getString(R.string.channel_incidents), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(BRIEFS, context.getString(R.string.channel_briefs), NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    private companion object {
        const val INCIDENTS = "incidents"
        const val BRIEFS = "briefs"
        const val INCIDENT_ID = 1
        const val BRIEF_ID = 2
    }
}
