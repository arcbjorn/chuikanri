package io.github.arcbjorn.chuikanri.capture

import android.app.Notification
import android.os.Bundle
import android.service.notification.StatusBarNotification
import io.github.arcbjorn.chuikanri.core.capture.Limits
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.capture.bounded
import java.time.Duration
import java.time.Instant

/** Copies a few bounded text fields out of a notification. Images, links, actions and the Bundle stay behind. */
object SnapshotReader {
    private val EARLIEST = Instant.parse("2015-01-01T00:00:00Z")

    /** Returns null when the extras cannot be read. They come from another process and may be malformed. */
    fun read(sbn: StatusBarNotification, sourceId: String, now: Instant): NotificationSnapshot? = try {
        val n = sbn.notification
        val extras = n.extras ?: Bundle.EMPTY
        var truncated = false
        fun text(key: String, max: Int): String? = extras.getCharSequence(key)?.bounded(max)?.let {
            truncated = truncated || it.truncated
            it.value
        }

        val all = messages(extras)
        val self = extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, android.app.Person::class.java)
        val kept = all.takeLast(Limits.MESSAGES).mapNotNull { m ->
            val body = m.text?.bounded(Limits.TEXT) ?: return@mapNotNull null
            val person = m.senderPerson
            SnapshotMessage(
                sender = person?.name?.bounded(Limits.TITLE)?.value,
                text = body.value,
                at = plausible(m.timestamp, now),
                fromSelf = person == null || (self?.key != null && person.key == self.key),
                truncated = body.truncated,
            )
        }
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty()
        NotificationSnapshot(
            sourceId = sourceId,
            key = sbn.key,
            groupKey = sbn.groupKey,
            shortcutId = n.shortcutId?.bounded(Limits.TITLE)?.value,
            postTime = plausible(sbn.postTime, now) ?: now,
            whenTime = plausible(n.`when`, now),
            isGroupSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            isOngoing = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0,
            conversationTitle = text(Notification.EXTRA_CONVERSATION_TITLE, Limits.TITLE),
            isGroupConversation = if (all.isNotEmpty()) extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) else null,
            title = text(Notification.EXTRA_TITLE, Limits.TITLE),
            text = text(Notification.EXTRA_TEXT, Limits.TEXT),
            bigText = text(Notification.EXTRA_BIG_TEXT, Limits.TEXT),
            lines = lines.takeLast(Limits.LINES).mapNotNull { it?.bounded(Limits.TEXT)?.value },
            subText = text(Notification.EXTRA_SUB_TEXT, Limits.TITLE),
            messages = kept,
            droppedMessages = (all.size - kept.size) + (lines.size - Limits.LINES).coerceAtLeast(0),
            truncated = truncated,
        )
    } catch (_: RuntimeException) {
        null
    }

    private fun messages(extras: Bundle): List<Notification.MessagingStyle.Message> {
        val raw = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java) ?: return emptyList()
        return Notification.MessagingStyle.Message.getMessagesFromBundleArray(raw)
    }

    /** A time in the far past or future is a bug or a lie, so it is treated as not reported. */
    private fun plausible(millis: Long, now: Instant): Instant? {
        if (millis <= 0) return null
        val at = Instant.ofEpochMilli(millis)
        return at.takeIf { it.isAfter(EARLIEST) && it.isBefore(now.plus(Duration.ofMinutes(10))) }
    }
}
