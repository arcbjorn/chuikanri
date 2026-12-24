package io.github.arcbjorn.chuikanri.store

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.model.StateNames
import kotlinx.coroutines.flow.Flow
import java.time.Instant

data class Pending(val conversationId: String, val lastSeq: Long)

data class NamedCount(val name: String, val total: Int)

/** Every query that returns captured content takes the retention cutoff, so late cleanup never shows. */
@Dao
interface BriefDao {
    // Settings and state

    @Query("SELECT json FROM settings WHERE id = 1") fun settings(): Flow<String?>
    @Query("SELECT json FROM settings WHERE id = 1") suspend fun settingsNow(): String?
    @Upsert suspend fun putSettings(row: SettingsRow)
    @Query("SELECT value FROM state WHERE name = :name") suspend fun state(name: String): Long?
    @Query("SELECT * FROM state") fun states(): Flow<List<StateRow>>
    @Upsert suspend fun putState(row: StateRow)
    @Query("DELETE FROM state WHERE name = :name") suspend fun clearState(name: String)

    // Times that were noted while the clock ran ahead, see [Records.correctTimes]

    @Query(
        """SELECT MAX(at) FROM (
            SELECT MAX(capturedAt) AS at FROM observation UNION ALL SELECT MAX(at) FROM decision UNION ALL SELECT MAX(toAt) FROM brief
            UNION ALL SELECT MAX(aliveAt) FROM coverage UNION ALL SELECT MAX(value) FROM state WHERE name IN ('last_analysis', 'last_viewed'))""",
    )
    suspend fun latestTime(): Instant?

    @Query(
        """UPDATE observation SET capturedAt = capturedAt - :by, eventAt = CASE WHEN eventAt > :limit THEN eventAt - :by ELSE eventAt END,
            anchorAt = CASE WHEN anchorAt > :limit THEN anchorAt - :by ELSE anchorAt END,
            reportedAt = CASE WHEN reportedAt > :limit THEN reportedAt - :by ELSE reportedAt END,
            withdrawnAt = CASE WHEN withdrawnAt > :limit THEN withdrawnAt - :by ELSE withdrawnAt END WHERE capturedAt > :limit""",
    )
    suspend fun correctObservations(limit: Instant, by: Long)
    @Query("UPDATE decision SET snoozedUntil = snoozedUntil - :by, at = at - :by WHERE at > :limit") suspend fun correctDecisions(limit: Instant, by: Long)
    @Query("UPDATE coverage SET start = CASE WHEN start > :limit THEN start - :by ELSE start END, aliveAt = aliveAt - :by, `end` = `end` - :by WHERE aliveAt > :limit")
    suspend fun correctCoverage(limit: Instant, by: Long)
    @Query("UPDATE state SET value = value - :by WHERE name IN ('last_analysis', 'last_viewed') AND value > :limit") suspend fun correctStates(limit: Instant, by: Long)
    @Query("DELETE FROM brief WHERE toAt > :limit") suspend fun deleteBriefsAfter(limit: Instant)
    @Query("DELETE FROM counter WHERE hour > :limit") suspend fun deleteCountersAfter(limit: Instant)
    /** Workspaces whose messages have changed since they were ranked, see [Records.settle]. */
    @Query("SELECT * FROM state WHERE substr(name, 1, length(:prefix)) = :prefix") suspend fun owed(prefix: String = StateNames.OWED): List<StateRow>

    @Query("SELECT DISTINCT c.partition FROM item i JOIN conversation c ON c.id = i.conversationId WHERE i.incidentId IS NOT NULL AND i.priority = :priority AND i.lastAt >= :since")
    suspend fun partitionsWithIncidents(priority: Priority, since: Instant): List<String>

    // Capture

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertConversation(row: ConversationRow)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertObservations(rows: List<ObservationRow>): List<Long>
    @Query("SELECT * FROM container WHERE id = :id") suspend fun container(id: String): ContainerRow?
    @Upsert suspend fun putContainer(row: ContainerRow)

    /** Later messages in the same notification are not affected, they come with rows of their own. */
    @Query("UPDATE observation SET withdrawnAt = :at WHERE containerId = :containerId AND withdrawnAt IS NULL")
    suspend fun withdraw(containerId: String, at: Instant): Int

    @Query("UPDATE observation SET withdrawnAt = NULL WHERE id IN (:ids) AND withdrawnAt IS NOT NULL")
    suspend fun shownAgain(ids: List<String>): Int

    @Query("SELECT DISTINCT c.partition FROM observation o JOIN conversation c ON c.id = o.conversationId WHERE o.containerId = :containerId")
    suspend fun partitionsOf(containerId: String): List<String>

    @Query("INSERT INTO counter(hour, name, count) VALUES(:hour, :name, :by) ON CONFLICT(hour, name) DO UPDATE SET count = count + :by")
    suspend fun count(hour: Instant, name: String, by: Int)

    @Query("SELECT name, SUM(count) AS total FROM counter WHERE hour >= :since GROUP BY name")
    fun counts(since: Instant): Flow<List<NamedCount>>

    // Reading

    @Query("SELECT * FROM conversation WHERE id IN (SELECT conversationId FROM observation WHERE anchorAt >= :cutoff)")
    fun conversations(cutoff: Instant): Flow<List<ConversationRow>>

    @Query("SELECT * FROM conversation") suspend fun allConversations(): List<ConversationRow>
    @Query("SELECT * FROM conversation WHERE partition = :partition") suspend fun conversationsIn(partition: String): List<ConversationRow>

    @Query("SELECT o.* FROM observation o JOIN conversation c ON c.id = o.conversationId WHERE c.partition = :partition AND o.anchorAt >= :cutoff ORDER BY o.eventAt, o.seq")
    suspend fun observationsIn(partition: String, cutoff: Instant): List<ObservationRow>

    @Query("SELECT * FROM observation WHERE anchorAt >= :cutoff ORDER BY eventAt DESC LIMIT :limit")
    suspend fun observations(cutoff: Instant, limit: Int): List<ObservationRow>

    /** One page of everything, newest rows first. */
    @Query("SELECT * FROM observation WHERE anchorAt >= :cutoff AND seq < :before ORDER BY seq DESC LIMIT :limit")
    suspend fun observationsBefore(before: Long, cutoff: Instant, limit: Int): List<ObservationRow>

    @Query("SELECT * FROM observation WHERE id IN (:ids) AND anchorAt >= :cutoff")
    suspend fun observationsById(ids: List<String>, cutoff: Instant): List<ObservationRow>

    @Query("SELECT COUNT(*) FROM observation WHERE anchorAt >= :cutoff AND eventAt >= :since")
    fun observationCount(cutoff: Instant, since: Instant): Flow<Int>

    @Query("SELECT MAX(eventAt) FROM observation WHERE anchorAt >= :cutoff") fun lastEvent(cutoff: Instant): Flow<Instant?>
    @Query("SELECT MAX(capturedAt) FROM observation WHERE anchorAt >= :cutoff") suspend fun lastCapture(cutoff: Instant): Instant?

    // Items. An item that cites anything expired stays hidden until it is derived again.

    @Transaction
    @Query(
        "SELECT * FROM item WHERE NOT EXISTS (SELECT 1 FROM evidence e JOIN observation o ON o.id = e.observationId WHERE e.itemId = item.id AND o.anchorAt < :cutoff)",
    )
    fun items(cutoff: Instant): Flow<List<ItemWithEvidence>>

    @Query("SELECT * FROM item WHERE conversationId IN (SELECT id FROM conversation WHERE partition = :partition)")
    suspend fun itemsIn(partition: String): List<ItemRow>

    @Query("SELECT * FROM evidence WHERE itemId IN (SELECT i.id FROM item i JOIN conversation c ON c.id = i.conversationId WHERE c.partition = :partition)")
    suspend fun evidenceIn(partition: String): List<EvidenceRow>

    @Upsert suspend fun putItems(rows: List<ItemRow>)
    @Query("DELETE FROM item WHERE id IN (:ids)") suspend fun deleteItems(ids: List<String>)
    @Query("DELETE FROM evidence WHERE itemId IN (:ids)") suspend fun clearEvidence(ids: List<String>)
    @Insert suspend fun insertEvidence(rows: List<EvidenceRow>)

    @Upsert suspend fun putDecision(row: DecisionRow)
    @Query("SELECT * FROM decision WHERE itemId = :id") suspend fun decision(id: String): DecisionRow?
    @Query("SELECT EXISTS(SELECT 1 FROM item WHERE id = :id)") suspend fun hasItem(id: String): Boolean

    // Model claims

    @Query(
        "SELECT conversationId, MAX(seq) AS lastSeq FROM observation o WHERE anchorAt >= :cutoff AND NOT EXISTS " +
            "(SELECT 1 FROM cursor c WHERE c.conversationId = o.conversationId AND c.fingerprint = :fingerprint AND c.lastSeq >= o.seq) " +
            "GROUP BY conversationId ORDER BY MAX(eventAt) DESC",
    )
    suspend fun pending(cutoff: Instant, fingerprint: String): List<Pending>

    @Query(
        "SELECT COUNT(*) FROM observation o WHERE anchorAt >= :cutoff AND NOT EXISTS " +
            "(SELECT 1 FROM cursor c WHERE c.conversationId = o.conversationId AND c.fingerprint = :fingerprint AND c.lastSeq >= o.seq)",
    )
    suspend fun pendingCount(cutoff: Instant, fingerprint: String): Int

    @Query("SELECT * FROM observation WHERE conversationId = :conversationId AND anchorAt >= :cutoff ORDER BY seq")
    suspend fun conversationObservations(conversationId: String, cutoff: Instant): List<ObservationRow>

    @Query("SELECT * FROM cursor WHERE conversationId = :conversationId") suspend fun cursor(conversationId: String): CursorRow?
    @Upsert suspend fun putCursor(row: CursorRow)
    @Query("SELECT partition FROM conversation WHERE id = :conversationId") suspend fun partitionOf(conversationId: String): String?
    @Upsert suspend fun putClaims(rows: List<ClaimRow>)
    @Upsert suspend fun putClaimEvidence(rows: List<ClaimEvidenceRow>)
    @Query("DELETE FROM claim WHERE conversationId = :conversationId") suspend fun deleteClaims(conversationId: String)
    @Query("DELETE FROM claim") suspend fun deleteAllClaims()
    @Query("DELETE FROM cursor") suspend fun deleteAllCursors()

    @Query("SELECT * FROM claim WHERE conversationId IN (SELECT id FROM conversation WHERE partition = :partition)")
    suspend fun claimsIn(partition: String): List<ClaimRow>

    @Query("SELECT * FROM claim_evidence WHERE claimId IN (SELECT cl.id FROM claim cl JOIN conversation c ON c.id = cl.conversationId WHERE c.partition = :partition)")
    suspend fun claimEvidenceIn(partition: String): List<ClaimEvidenceRow>

    // Expiry

    @Query("SELECT DISTINCT c.partition FROM observation o JOIN conversation c ON c.id = o.conversationId WHERE o.anchorAt < :cutoff")
    suspend fun partitionsToExpire(cutoff: Instant): List<String>

    @Query("SELECT id FROM observation WHERE anchorAt < :cutoff") suspend fun expired(cutoff: Instant): List<String>
    @Query("DELETE FROM observation WHERE anchorAt < :cutoff") suspend fun deleteExpired(cutoff: Instant): Int
    @Query("DELETE FROM claim WHERE (SELECT COUNT(*) FROM claim_evidence e WHERE e.claimId = claim.id) < citations") suspend fun deleteBrokenClaims()
    @Query("DELETE FROM item WHERE NOT EXISTS (SELECT 1 FROM evidence e WHERE e.itemId = item.id)") suspend fun deleteUnsupportedItems()
    @Query("DELETE FROM conversation WHERE NOT EXISTS (SELECT 1 FROM observation o WHERE o.conversationId = conversation.id)") suspend fun deleteEmptyConversations()
    @Query("DELETE FROM conversation WHERE id IN (:ids)") suspend fun deleteConversations(ids: List<String>)
    @Query("DELETE FROM container WHERE seenAt < :before") suspend fun deleteOldContainers(before: Instant)
    @Query("DELETE FROM counter WHERE hour < :before") suspend fun deleteOldCounters(before: Instant)
    @Query("DELETE FROM coverage WHERE `end` IS NOT NULL AND `end` < :before") suspend fun deleteOldCoverage(before: Instant)
    @Query("DELETE FROM alert WHERE at < :before") suspend fun deleteOldAlerts(before: Instant)
    @Query("DELETE FROM brief WHERE toAt < :before") suspend fun deleteOldBriefs(before: Instant)
    @Query("SELECT MIN(anchorAt) FROM observation") suspend fun oldestAnchor(): Instant?

    // Coverage

    @Insert suspend fun insertCoverage(row: CoverageRow): Long
    @Query("SELECT EXISTS(SELECT 1 FROM coverage WHERE `end` IS NULL)") suspend fun hasOpenCoverage(): Boolean
    @Query("UPDATE coverage SET aliveAt = :at WHERE `end` IS NULL") suspend fun touchCoverage(at: Instant)
    @Query("UPDATE coverage SET `end` = :at, endReason = :reason WHERE `end` IS NULL") suspend fun closeCoverage(at: Instant, reason: String)
    @Query("UPDATE coverage SET `end` = aliveAt, endReason = 'PROCESS_ENDED' WHERE `end` IS NULL") suspend fun closeAbandonedCoverage()
    @Query("SELECT * FROM coverage ORDER BY start") fun coverage(): Flow<List<CoverageRow>>

    // Alerts and briefs

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAlert(row: AlertRow): Long
    @Query("SELECT EXISTS(SELECT 1 FROM alert WHERE `key` = :key)") suspend fun alerted(key: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertBrief(row: BriefRow): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertBriefItems(rows: List<BriefItemRow>)
    @Query("SELECT * FROM brief ORDER BY toAt DESC") suspend fun briefsNow(): List<BriefRow>
    @Query("SELECT * FROM brief WHERE replaced = 0 AND toAt >= :cutoff ORDER BY toAt DESC") fun briefs(cutoff: Instant): Flow<List<BriefRow>>
    @Query("SELECT itemId FROM brief_item WHERE briefId = :id") fun briefItems(id: Long): Flow<List<String>>
    @Query("UPDATE brief SET viewedAt = :at WHERE id = :id") suspend fun viewed(id: Long, at: Instant)
}
