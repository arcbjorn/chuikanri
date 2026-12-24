package io.github.arcbjorn.chuikanri.capture

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the tap action of notifications that are on screen right now, in memory only.
 *
 * An entry leaves together with its notification. Slack may use the same notification or the same PendingIntent
 * for another conversation later, so a link only counts for the conversation it was read with.
 */
class LiveLinks {
    class Link internal constructor(internal val source: String, internal val container: String, internal val intent: PendingIntent) {
        /** Known once the notification was read. Until then the link leads nowhere. */
        @Volatile var conversation: String? = null
    }

    private val links = ConcurrentHashMap<String, Link>()

    fun remember(sbn: StatusBarNotification, containerId: String): Link? {
        val link = usable(sbn.notification, sbn.packageName)?.let { Link(sbn.packageName, containerId, it) }
        if (link == null) links.remove(sbn.key) else links[sbn.key] = link
        return link
    }

    fun forget(key: String) {
        links.remove(key)
    }

    fun clear() = links.clear()

    private fun find(containerId: String, conversationId: String) = links.values.firstOrNull { it.container == containerId && it.conversation == conversationId }

    fun has(containerId: String, conversationId: String): Boolean = find(containerId, conversationId) != null

    /** Opens the exact message if its notification is still there. Returns false when it is not. */
    fun open(context: Context, containerId: String, conversationId: String): Boolean {
        val link = find(containerId, conversationId) ?: return false
        if (link.intent.creatorPackage != link.source) return false
        val options = startOptions()
        return try {
            link.intent.send(context, 0, null, null, null, null, options)
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        }
    }

    private fun usable(n: Notification, source: String): PendingIntent? = n.contentIntent?.takeIf {
        it.creatorPackage == source && it.creatorUserHandle == Process.myUserHandle() && it.isActivity && it.isImmutable
    }

    companion object {
        /** The plain fallback: start the app itself, with nothing taken from a message. */
        fun launch(context: Context, packageName: String): Boolean {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        }

        /** From Android 14 on, the sender has to say that the user's tap may bring the other app to the front. */
        private fun startOptions(): Bundle? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
            } else {
                @Suppress("DEPRECATION")
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            return ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
        }
    }
}
