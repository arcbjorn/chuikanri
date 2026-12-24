package io.github.arcbjorn.chuikanri.store

import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

data class ItemWithEvidence(
    @Embedded val item: ItemRow,
    @Relation(parentColumn = "conversationId", entityColumn = "id") val conversation: ConversationRow,
    @Relation(parentColumn = "id", entityColumn = "itemId") val evidence: List<EvidenceRow>,
    @Relation(parentColumn = "id", entityColumn = "itemId") val decision: DecisionRow?,
)

@Database(
    version = 1,
    exportSchema = true,
    entities = [
        ConversationRow::class, ObservationRow::class, ContainerRow::class, ItemRow::class, EvidenceRow::class, DecisionRow::class,
        ClaimRow::class, ClaimEvidenceRow::class, CursorRow::class, CoverageRow::class, CounterRow::class, AlertRow::class,
        BriefRow::class, BriefItemRow::class, SettingsRow::class, StateRow::class,
    ],
)
@TypeConverters(Converters::class)
abstract class BriefDatabase : RoomDatabase() {
    abstract fun dao(): BriefDao

    companion object {
        const val FILE = "brief.db"
    }
}
