package io.github.arcbjorn.chuikanri.store

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Origin
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.model.TimeSource
import io.github.arcbjorn.chuikanri.core.schedule.BriefKind
import io.github.arcbjorn.chuikanri.core.schedule.GapReason
import java.time.Instant

class Converters {
    @TypeConverter fun toInstant(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)
    @TypeConverter fun fromInstant(value: Instant?): Long? = value?.toEpochMilli()
}

@Entity(tableName = "conversation", indices = [Index("partition")])
data class ConversationRow(
    @PrimaryKey val id: String,
    val partition: String,
    val source: String,
    val workspace: String?,
    val workspaceStatedByUser: Boolean,
    val kind: ConversationKind,
    val channel: String?,
    val label: String?,
)

@Entity(
    tableName = "observation",
    indices = [Index("id", unique = true), Index("conversationId", "anchorAt"), Index("anchorAt")],
    foreignKeys = [ForeignKey(ConversationRow::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE)],
)
data class ObservationRow(
    /** Capture order. Analysis cursors point at this. */
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val id: String,
    val conversationId: String,
    val containerId: String,
    val sender: String?,
    val fromSelf: Boolean,
    val text: String,
    val truncated: Boolean,
    val reportedAt: Instant?,
    val timeSource: TimeSource,
    val capturedAt: Instant,
    val eventAt: Instant,
    val anchorAt: Instant,
    val identity: Identity,
    val revisionOf: String?,
    val withdrawnAt: Instant?,
)

/** Hashes of what a notification last contained. No text. */
@Entity(tableName = "container")
data class ContainerRow(@PrimaryKey val id: String, val window: String, val seenAt: Instant)

@Entity(
    tableName = "item",
    indices = [Index("conversationId")],
    foreignKeys = [ForeignKey(ConversationRow::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE)],
)
data class ItemRow(
    @PrimaryKey val id: String,
    val conversationId: String,
    val sender: String?,
    val kind: ItemKind,
    val priority: Priority,
    val owner: Owner,
    val summary: String,
    val aiSummary: String?,
    val aiModel: String?,
    val origin: Origin,
    val deadlineLiteral: String?,
    val deadlineAt: Instant?,
    val deadlineDate: String?,
    val deadlineIssue: String?,
    val deadlineNear: Boolean,
    val reasons: String,
    val notes: String,
    val incidentId: String?,
    val firstAt: Instant,
    val lastAt: Instant,
    val newsAt: Instant,
    val arrivedAt: Instant,
)

@Entity(
    tableName = "evidence",
    primaryKeys = ["itemId", "observationId"],
    indices = [Index("observationId")],
    foreignKeys = [
        ForeignKey(ItemRow::class, ["id"], ["itemId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(ObservationRow::class, ["id"], ["observationId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class EvidenceRow(val itemId: String, val observationId: String, val role: EvidenceRole, val quote: String, val position: Int)

/** What the user decided about an item. Separate from the item so that new analysis cannot touch it. */
@Entity(
    tableName = "decision",
    foreignKeys = [ForeignKey(ItemRow::class, ["id"], ["itemId"], onDelete = ForeignKey.CASCADE)],
)
data class DecisionRow(
    @PrimaryKey val itemId: String,
    val status: Status,
    val at: Instant,
    val snoozedUntil: Instant?,
    val priority: Priority?,
)

@Entity(
    tableName = "claim",
    indices = [Index("conversationId")],
    foreignKeys = [ForeignKey(ConversationRow::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE)],
)
data class ClaimRow(
    @PrimaryKey val id: String,
    val conversationId: String,
    val kind: ItemKind,
    val summary: String,
    val owner: Owner,
    val model: String,
    val promptVersion: Int,
    /** When fewer citations are left than this, the claim lost evidence and has to go. */
    val citations: Int,
    val deadline: String? = null,
)

@Entity(
    tableName = "claim_evidence",
    primaryKeys = ["claimId", "observationId"],
    indices = [Index("observationId")],
    foreignKeys = [
        ForeignKey(ClaimRow::class, ["id"], ["claimId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(ObservationRow::class, ["id"], ["observationId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class ClaimEvidenceRow(val claimId: String, val observationId: String, val role: EvidenceRole, val quote: String)

@Entity(
    tableName = "cursor",
    foreignKeys = [ForeignKey(ConversationRow::class, ["id"], ["conversationId"], onDelete = ForeignKey.CASCADE)],
)
data class CursorRow(
    @PrimaryKey val conversationId: String,
    val lastSeq: Long,
    /** Model, prompt version and aliases. A different fingerprint means the conversation is read again. */
    val fingerprint: String,
    val at: Instant,
)

@Entity(tableName = "coverage")
data class CoverageRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val start: Instant,
    val aliveAt: Instant,
    val end: Instant?,
    val endReason: GapReason?,
)

/** Counts only. The name is always one of our own constants. */
@Entity(tableName = "counter", primaryKeys = ["hour", "name"])
data class CounterRow(val hour: Instant, val name: String, val count: Int)

@Entity(tableName = "alert")
data class AlertRow(@PrimaryKey val key: String, val at: Instant)

@Entity(tableName = "brief", indices = [Index("slot", unique = true)])
data class BriefRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: BriefKind,
    val slot: String,
    @ColumnInfo(name = "fromAt") val from: Instant,
    @ColumnInfo(name = "toAt") val to: Instant,
    val viewedAt: Instant?,
    /** Covered by a later brief, so it is not listed. */
    val replaced: Boolean,
)

/** A brief stores references, never text. When an item expires, it disappears from every brief as well. */
@Entity(
    tableName = "brief_item",
    primaryKeys = ["briefId", "itemId"],
    indices = [Index("itemId")],
    foreignKeys = [
        ForeignKey(BriefRow::class, ["id"], ["briefId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(ItemRow::class, ["id"], ["itemId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class BriefItemRow(val briefId: Long, val itemId: String)

@Entity(tableName = "settings")
data class SettingsRow(@PrimaryKey val id: Int = 1, val json: String)

@Entity(tableName = "state")
data class StateRow(@PrimaryKey val name: String, val value: Long)
