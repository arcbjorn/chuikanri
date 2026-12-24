package io.github.arcbjorn.chuikanri.store

import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

data class ItemWithEvidence(
    @Embedded val item: ItemRow,
    @Relation(parentColumn = "conversationId", entityColumn = "id") val conversation: ConversationRow,
    @Relation(parentColumn = "id", entityColumn = "itemId") val evidence: List<EvidenceRow>,
    @Relation(parentColumn = "id", entityColumn = "itemId") val decision: DecisionRow?,
)

@Database(
    version = 3,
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

        /**
         * Version 2 tells apart when a message was sent and when it reached the phone. Old rows only know the
         * first, which is close enough until the items are derived again.
         */
        private val ARRIVAL_TIMES = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE observation ADD COLUMN withdrawnAt INTEGER")
                db.execSQL("ALTER TABLE item RENAME COLUMN askedAt TO newsAt")
                db.execSQL("ALTER TABLE item ADD COLUMN arrivedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE item SET arrivedAt = lastAt")
            }
        }

        /** Version 3 keeps the deadline words that the model pointed at. */
        private val CLAIMED_DEADLINES = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE claim ADD COLUMN deadline TEXT")
        }

        val MIGRATIONS = arrayOf(ARRIVAL_TIMES, CLAIMED_DEADLINES)
    }
}
