package io.github.arcbjorn.chuikanri.capture

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.arcbjorn.chuikanri.graph

/**
 * The system entry point. Callbacks only check a package name against memory, copy bounded text and hand
 * it on. Android delivers notifications of every app here, so the first check decides before any extra is read.
 */
class CaptureListener : NotificationListenerService() {
    private val capture get() = graph.capture

    override fun onListenerConnected() {
        capture.onConnected(this)
    }

    override fun onListenerDisconnected() {
        capture.onDisconnected(this)
    }

    override fun onDestroy() {
        capture.onDisconnected(this)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        capture.onPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, ranking: RankingMap, reason: Int) {
        capture.onRemoved(sbn, byItsApp = reason == REASON_APP_CANCEL || reason == REASON_APP_CANCEL_ALL)
    }

    /** The notifications on screen now, from allowed packages only. */
    fun active(allowed: Set<String>, summaries: Boolean = false): List<StatusBarNotification> = try {
        activeNotifications.orEmpty().filter { it.packageName in allowed && (summaries || it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) }
    } catch (_: RuntimeException) {
        // The binding can disappear between the callback and this call.
        emptyList()
    }
}
