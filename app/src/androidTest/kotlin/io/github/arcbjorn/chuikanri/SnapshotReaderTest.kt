package io.github.arcbjorn.chuikanri

import android.app.Notification
import android.app.Person
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arcbjorn.chuikanri.capture.SnapshotReader
import io.github.arcbjorn.chuikanri.core.capture.ParseOutcome
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.capture.TrueClock
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SnapshotReaderTest {
    @Suppress("DEPRECATION")
    private fun posted(style: Notification.Style, text: String, at: Instant = Instant.now(), stated: Instant = at) = StatusBarNotification(
        "slack", "slack", 1, null, 10_001, 1, 0,
        Notification.Builder(target, "c").setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("Slack").setContentText(text).setStyle(style).setWhen(stated.toEpochMilli()).build(),
        Process.myUserHandle(), at.toEpochMilli(),
    )

    /** Nobody outside knows which clock Slack uses for its messages. Both have to come out right. */
    @Test fun aWrongClockOfThePhoneChangesNoTimes() {
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val mika = Person.Builder().setName("Mika").build()
        for (error in listOf(Duration.ofDays(-2), Duration.ofHours(-1), Duration.ofHours(1), Duration.ofDays(2))) {
            val phone = now + error
            val clock = TrueClock(Clock.fixed(phone, ZoneOffset.UTC)) { now }
            for (sender in listOf(phone, now)) {
                fun at(minutesAgo: Long) = sender.minusSeconds(60 * minutesAgo).toEpochMilli()
                val style = Notification.MessagingStyle(mika).addMessage("Older", at(30), mika).addMessage("Newer", at(0), mika)
                val listed = SnapshotReader.read(posted(style, "Newer", at = phone, stated = sender), "test", clock)!!
                assertEquals("$error $sender", listOf(now.minusSeconds(1800), now), listed.messages.map { it.at })
                assertEquals("$error $sender", listOf(now, now), listOf(listed.postTime, listed.whenTime))
            }
        }
    }

    /** Built like Android's own replacement: the name of the app, one entry without a name, and the system's words. */
    @Suppress("DEPRECATION")
    @Test fun textThatAndroidHidIsNoMessageInAnyLanguage() {
        assumeTrue("Android hides sensitive text from version 15 on", Build.VERSION.SDK_INT >= 35)
        val system = Resources.getSystem()
        val before = Configuration(system.configuration)
        try {
            for (language in listOf("en", "de", "fr", "ja", "ar")) {
                system.updateConfiguration(Configuration(before).apply { setLocale(Locale.forLanguageTag(language)) }, system.displayMetrics)
                val words = system.getString(system.getIdentifier("redacted_notification_message", "string", "android"))
                if (language != "en") assertNotEquals("Sensitive notification content hidden", words)
                val nobody = Person.Builder().setName("").build()
                val styles = listOf(Notification.MessagingStyle(nobody).addMessage(Notification.MessagingStyle.Message(words, System.currentTimeMillis(), nobody)), Notification.BigTextStyle().bigText(words))
                for (style in styles) {
                    val outcome = ADAPTER.parse(SnapshotReader.read(posted(style, words), "test", Clock.systemUTC())!!, "Acme")
                    assertEquals("$language $words", ParseOutcome.Skipped(SkipReason.HIDDEN_PREVIEW), outcome)
                }
            }
        } finally {
            system.updateConfiguration(before, system.displayMetrics)
        }
    }
}
