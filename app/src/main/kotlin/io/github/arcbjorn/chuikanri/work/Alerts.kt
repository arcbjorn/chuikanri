package io.github.arcbjorn.chuikanri.work

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.arcbjorn.chuikanri.R
import io.github.arcbjorn.chuikanri.ui.MainActivity

/** Generic notifications only. Names, channels and message text never leave the locked app. */
class Alerts(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun allowed(): Boolean = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun incident() = post(INCIDENT_ID, INCIDENTS, context.getString(R.string.alert_incident_title), context.getString(R.string.alert_incident_text))

    fun brief(count: Int?) = post(
        BRIEF_ID, BRIEFS, context.getString(R.string.brief_ready),
        if (count == null) context.getString(R.string.unlock_to_read) else context.resources.getQuantityString(R.plurals.brief_items, count, count),
    )

    fun cancelAll() = manager.cancelAll()

    private fun post(id: Int, channel: String, title: String, text: String) {
        if (!allowed()) return
        channels()
        val open = PendingIntent.getActivity(
            context, id, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            id,
            Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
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
