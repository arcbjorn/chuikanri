package io.github.arcbjorn.chuikanri.demo

import android.content.Context
import androidx.room.Room
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.SlackAdapter
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.inference.Batch
import io.github.arcbjorn.chuikanri.core.inference.ClaimValidator
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.core.synthetic.Corpus
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.BriefDatabase
import io.github.arcbjorn.chuikanri.store.CaptureSettings
import io.github.arcbjorn.chuikanri.store.CoverageRow
import io.github.arcbjorn.chuikanri.store.Period
import io.github.arcbjorn.chuikanri.store.Records
import io.github.arcbjorn.chuikanri.store.Records.Companion.model
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import java.time.Clock
import java.time.Duration
import java.time.ZoneId

/**
 * Invented messages in a database that exists only in memory. It takes the same path as live data, from
 * snapshot to screen, and it is gone when the demo closes.
 */
class Demo(private val context: Context, private val clock: Clock, private val zone: () -> ZoneId) {
    class Running(val records: Records, val settings: AppSettings, private val database: BriefDatabase) {
        fun close() = database.close()
    }

    suspend fun open(): Running {
        val database = Room.inMemoryDatabaseBuilder(context, BriefDatabase::class.java).build()
        val records = Records(database, "demo")
        val now = clock.instant()
        val started = now.minus(Duration.ofHours(12))
        val settings = AppSettings(
            onboarded = true,
            profile = Corpus.profile,
            scope = Scope(ScopeMode.ALL_ON_PROFILE),
            capture = CaptureSettings(listOf(Period(started.toEpochMilli()))),
        )
        val adapter = SlackAdapter("demo")
        Corpus.demo.forEachIndexed { i, c ->
            val messages = c.messages.map { SnapshotMessage(it.sender, it.text, now.minus(Duration.ofMinutes(it.minutesAgo)), it.sender == null) }
            val snapshot = NotificationSnapshot(
                sourceId = "demo", key = "demo-$i", groupKey = null, shortcutId = null, postTime = messages.last().at!!, whenTime = null,
                conversationTitle = c.title, isGroupConversation = c.kind != ConversationKind.DM, subText = Corpus.WORKSPACE, messages = messages,
            )
            records.ingest(snapshot, adapter, settings, now)
        }
        // One visible gap, so the demo also shows what missing coverage looks like.
        records.dao.insertCoverage(CoverageRow(start = started, aliveAt = now.minus(Duration.ofMinutes(200)), end = now.minus(Duration.ofMinutes(200)), endReason = io.github.arcbjorn.chuikanri.core.schedule.GapReason.DISCONNECTED))
        records.dao.insertCoverage(CoverageRow(start = now.minus(Duration.ofMinutes(170)), aliveAt = now, end = null, endReason = null))
        simulateModel(records, settings, now)
        records.deriveAll(settings, now, zone())
        return Running(records, settings, database)
    }

    /** Canned output that still has to pass the real validator. The screen names it as simulated. */
    private suspend fun simulateModel(records: Records, settings: AppSettings, now: java.time.Instant) {
        val cutoff = Retention.cutoff(now, settings.retentionHours)
        val validator = ClaimValidator(settings.profile.aliases)
        for (row in records.dao.allConversations()) {
            val rows = records.dao.conversationObservations(row.id, cutoff)
            val batch = Batch(row.model(), rows.map { it.model() })
            val output = buildJsonObject {
                putJsonArray("items") {
                    batch.records.forEach { (id, o) ->
                        val (kind, summary) = canned[o.text] ?: return@forEach
                        addJsonObject {
                            put("kind", kind)
                            put("summary", summary)
                            put("owner", if (kind == "request") "self" else null)
                            put("deadline_text", null as String?)
                            putJsonArray("evidence") { addJsonObject { put("id", id); put("quote", o.text) } }
                        }
                    }
                }
            }
            val checked = validator.extraction(output.toString(), batch, MODEL)
            records.commitClaims(row.id, checked.claims, rows.maxOf { it.seq }, "demo", now, cutoff)
        }
    }

    companion object {
        const val MODEL = "Simulated model"

        private val canned = mapOf(
            "Ada, can you review #42 today? We're blocked." to ("request" to "Review #42"),
            "Could you confirm the rollout window for the tax rounding change?" to ("request" to "Confirm the rollout window for the tax rounding change"),
            "Ada, please confirm the new p95 on the dashboard before 17:00 UTC" to ("request" to "Confirm the new p95 on the dashboard"),
            "We decided to roll back the connection pool change and keep query caching off this week" to ("decision" to "Roll back the connection pool change and keep query caching off this week"),
            "Proposal: move session state from Redis to the new KV store in Q1" to ("proposal" to "Move session state from Redis to the new KV store in Q1"),
        )
    }
}
