package io.github.arcbjorn.chuikanri.capture

import android.annotation.SuppressLint
import android.app.Notification
import android.content.res.Resources
import android.os.Bundle
import android.service.notification.StatusBarNotification
import io.github.arcbjorn.chuikanri.core.capture.Limits
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.Placeholders
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.capture.TrueClock
import io.github.arcbjorn.chuikanri.core.capture.bounded
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/** Copies a few bounded text fields out of a notification. Images, links, actions and the Bundle stay behind. */
object SnapshotReader {
    private const val REDACTED = "redacted_notification_message"
    private const val JUST_NOW = 120_000L
    private val EARLIEST = Instant.parse("2015-01-01T00:00:00Z")

    /** Returns null when the extras cannot be read. They come from another process and may be malformed. */
    fun read(sbn: StatusBarNotification, sourceId: String, clock: Clock): NotificationSnapshot? = try {
        val now = clock.instant()
        val n = sbn.notification
        val extras = n.extras ?: Bundle.EMPTY
        var truncated = false
        fun text(key: String, max: Int): String? = visible(extras.getCharSequence(key))?.bounded(max)?.let {
            truncated = truncated || it.truncated
            it.value
        }

        val all = messages(extras)
        // The phone notes the time of a post, and an app may use the same clock for its messages. Slack may also
        // send the time of its servers. The newest message tells which it is, because it has just arrived.
        val error = TrueClock.correction(clock).toMillis()
        fun corrected(millis: Long, newest: Long) = if (error != 0L && abs(newest - sbn.postTime) < JUST_NOW) millis + error else millis
        val newest = all.maxOfOrNull { it.timestamp } ?: 0
        val self = extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, android.app.Person::class.java)
        val kept = all.takeLast(Limits.MESSAGES).mapNotNull { m ->
            val body = visible(m.text)?.bounded(Limits.TEXT) ?: return@mapNotNull null
            val person = m.senderPerson
            val at = corrected(m.timestamp, newest)
            SnapshotMessage(
                sender = person?.name?.bounded(Limits.TITLE)?.value,
                text = body.value,
                at = plausible(at, now),
                fromSelf = person == null || (self?.key != null && person.key == self.key),
                truncated = body.truncated,
                claimedAt = Instant.ofEpochMilli(at).takeIf { it.isAfter(now) },
            )
        }
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty()
        NotificationSnapshot(
            sourceId = sourceId,
            key = sbn.key,
            groupKey = sbn.groupKey,
            shortcutId = n.shortcutId?.bounded(Limits.TITLE)?.value,
            postTime = plausible(sbn.postTime + error, now) ?: now,
            whenTime = plausible(corrected(n.`when`, n.`when`), now),
            isGroupSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            isOngoing = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0,
            conversationTitle = text(Notification.EXTRA_CONVERSATION_TITLE, Limits.TITLE),
            isGroupConversation = if (all.isNotEmpty()) extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) else null,
            title = text(Notification.EXTRA_TITLE, Limits.TITLE),
            text = text(Notification.EXTRA_TEXT, Limits.TEXT),
            bigText = text(Notification.EXTRA_BIG_TEXT, Limits.TEXT),
            lines = lines.takeLast(Limits.LINES).mapNotNull { visible(it)?.bounded(Limits.TEXT)?.value },
            subText = text(Notification.EXTRA_SUB_TEXT, Limits.TITLE),
            messages = kept,
            droppedMessages = (all.size - kept.size) + (lines.size - Limits.LINES).coerceAtLeast(0),
            truncated = truncated,
        )
    } catch (_: RuntimeException) {
        null
    }

    /**
     * From Android 15 on, the system replaces text that looks like a login code before a listener gets it. It
     * does so in the language of the phone, so its own wording is looked up and not guessed.
     */
    private fun visible(text: CharSequence?): CharSequence? =
        if (text != null && text.isNotEmpty() && text.toString() == systemText(REDACTED)) Placeholders.HIDDEN else text

    @SuppressLint("DiscouragedApi")
    private fun systemText(name: String): String? = Resources.getSystem().run {
        getIdentifier(name, "string", "android").takeIf { it != 0 }?.let(::getString)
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
