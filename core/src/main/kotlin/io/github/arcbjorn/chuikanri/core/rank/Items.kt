package io.github.arcbjorn.chuikanri.core.rank

import io.github.arcbjorn.chuikanri.core.model.Deadline
import io.github.arcbjorn.chuikanri.core.model.Evidence
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Ids
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Origin
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import kotlinx.serialization.Serializable
import java.time.Instant

/** Why an item has its place. The wording lives here so that rules and explanations are tested together. */
enum class ReasonCode(private val template: String) {
    INCIDENT_RULE("Active page that matches your rule \"%s\""),
    INCIDENT_RESOLVED("A resolution for %s was reported"),
    INCIDENT_AGAIN("%s was reported active again after a resolution"),
    INCIDENT_DRILL("%s is described as a drill"),
    INCIDENT_UNVERIFIED("Mentions an incident, but none of your rules confirm a page"),
    ASKS_YOU("Asks you directly"),
    NAMES_YOU("Names you in a request"),
    QUESTION("Asks you a question"),
    DEPENDS_ON_YOU("Suggests that something depends on you"),
    MENTIONS_YOU("Mentions you with @"),
    BLOCKED_ON_YOU("Says work is blocked on you"),
    BLOCKED("Says work is blocked"),
    DEADLINE("Gives a deadline: %s"),
    UNCLEAR_OWNER("A request that does not say who should act"),
    FOR_SOMEONE_ELSE("Addressed to %s, not to you"),
    DECISION("Reports a decision"),
    PROPOSAL("A proposal, not a decision"),
    CHANGE("Reports a change"),
    PROBLEM("Reports a problem or its cause"),
    UPCOMING("Mentions something that is still to come"),
    VIP("From %s, who is on your VIP list"),
    CRITICAL_CHANNEL("In #%s, one of your critical channels"),
    WITHDRAWN("The sender may have withdrawn this"),
    SETTLED("A later message suggests that this is settled"),
    MODEL_FOUND("Found by the local model, not by a rule"),
    SENT_BY_YOU("You sent this"),
    ACKNOWLEDGMENT("Acknowledgment or small talk"),
    GENERAL("General message");

    fun text(detail: String?): String = if ("%s" in template) template.replace("%s", detail ?: "unknown") else template
}

@Serializable
data class Reason(val code: ReasonCode, val detail: String? = null) {
    val text: String get() = code.text(detail)
}

/** Caveats shown with the evidence. They never change what the user decided. */
enum class NoteCode(private val template: String) {
    UNCONFIRMED("No matching resolution was captured. That does not confirm the incident is still active."),
    UNVERIFIED_RESOLUTION("Someone other than your trusted source says it is resolved."),
    OTHER_RESOLUTION("A resolution was captured for %s, which is a different incident."),
    MAY_BE_SUPERSEDED("A later message may supersede this."),
    /** Captured words, with the name of whoever wrote them. */
    LATER("%s"),
    EDITED("This message may have been edited. Both versions are kept."),
    OWN_MESSAGE("You wrote in this conversation later. That is not treated as a reply."),
    REPEATED("Asked again later."),
    MAYBE_REPOST("One message could be a repeated post."),
    WITHDRAWN_BY_SLACK("Slack removed its notification. That often means it was read on some device, not that it was answered.");

    /** Says that the sources contradict or replace each other, not only that something is unknown. */
    val conflicting: Boolean get() = this == UNVERIFIED_RESOLUTION || this == MAY_BE_SUPERSEDED || this == EDITED

    fun text(detail: String?): String = if ("%s" in template) template.replace("%s", detail ?: "another incident") else template
}

@Serializable
data class Note(val code: NoteCode, val detail: String? = null) {
    val text: String get() = code.text(detail)
}

/** A model statement that already passed validation. */
data class Claim(
    val id: String,
    val conversationId: String,
    val kind: ItemKind,
    val summary: String,
    val owner: Owner,
    val evidence: List<Evidence>,
    val model: String,
    /** The exact words of one cited message, or null. What they mean is worked out by [Deadlines], not by the model. */
    val deadline: String? = null,
)

data class DerivedItem(
    val conversationId: String,
    /** Who wrote the primary evidence. */
    val sender: String?,
    val kind: ItemKind,
    val priority: Priority,
    val owner: Owner,
    /** Always the captured wording. A request that does not name its subject comes with the message that does. */
    val summary: String,
    val aiSummary: String? = null,
    val aiModel: String? = null,
    val origin: Origin = Origin.RULES,
    val deadline: Deadline? = null,
    val reasons: List<Reason>,
    val notes: List<Note> = emptyList(),
    val evidence: List<Evidence>,
    val incidentKey: String? = null,
    val incidentId: String? = null,
    val firstAt: Instant,
    val lastAt: Instant,
    /** When the latest genuinely new request or page behind this item was made. */
    val askedAt: Instant,
    /** When that request or page reached this phone. Slack holds notifications back, so this can be much later. */
    val newsAt: Instant,
    /** When the latest message behind this item reached this phone. */
    val arrivedAt: Instant,
)

/**
 * Item identity depends on evidence, never on wording, so user decisions survive a new summary. One message can
 * support two items, and messages can arrive in any order. Still no name is ever given to two items, because
 * the second would replace the first in the store.
 */
object ItemIdentity {
    data class Existing(val id: String, val evidence: Set<String>)

    /** What a request only brings along does not make it the same item. Whoever moved a remark down did not mean the request after it. */
    fun counts(role: EvidenceRole) = role != EvidenceRole.CONTEXT && role != EvidenceRole.LATER

    private class Match(val item: Int, val old: Int, val same: Boolean, val started: Boolean, val shared: Int)

    /** What rests on the same messages stays the same item, then what was started by the same message, then what shares the most. */
    private val closest = compareByDescending<Match> { it.same }.thenByDescending { it.started }.thenByDescending { it.shared }

    fun assign(derived: List<DerivedItem>, existing: List<Existing>): List<Pair<String, DerivedItem>> {
        val items = derived.sortedBy { it.firstAt }
        val citing = HashMap<String, MutableList<Int>>()
        existing.forEachIndexed { i, e -> e.evidence.forEach { citing.getOrPut(it) { ArrayList() } += i } }
        val evidence = items.map { item -> if (item.incidentKey != null) emptySet() else item.evidence.filter { counts(it.role) }.mapTo(HashSet()) { it.observationId } }
        val shared = evidence.map { ids -> HashMap<Int, Int>().also { for (id in ids) citing[id]?.forEach { old -> it.merge(old, 1, Int::plus) } } }
        val rivals = IntArray(existing.size)
        shared.forEach { for (old in it.keys) rivals[old]++ }

        val names = arrayOfNulls<String>(items.size)
        val taken = HashSet<String>()
        fun give(item: Int, name: String) {
            if (names[item] == null && taken.add(name)) names[item] = name
        }
        fun started(item: Int) = Ids.hash("item", items[item].evidence.first().observationId)

        val unclear = ArrayList<Match>()
        shared.forEachIndexed { i, olds ->
            val only = olds.keys.singleOrNull()
            when {
                items[i].incidentKey != null -> names[i] = items[i].incidentKey
                // A hash for every item on every message adds up, and most of them have one obvious predecessor.
                only != null && rivals[only] == 1 -> give(i, existing[only].id)
                else -> olds.forEach { (old, n) -> unclear += Match(i, old, existing[old].evidence == evidence[i], existing[old].id == started(i), n) }
            }
        }
        unclear.sortedWith(closest).forEach { give(it.item, existing[it.old].id) }
        return items.mapIndexed { i, item ->
            if (names[i] == null) generateSequence(started(i)) { Ids.hash("item", it) }.first { give(i, it); names[i] != null }
            names[i]!! to item
        }
    }
}

data class Decision(
    val status: Status,
    val at: Instant,
    val snoozedUntil: Instant? = null,
    val priority: Priority? = null,
)

data class Effective(val status: Status, val priority: Priority, val explanation: String?)

/**
 * Combines what we derived with what the user decided. The user wins unless something new was asked. New
 * means that it reached the phone after the decision. A request sent earlier but delivered later was not
 * on the screen when the user decided.
 */
object Decisions {
    fun effective(priority: Priority, newsAt: Instant, decision: Decision?, now: Instant): Effective {
        if (decision == null) return Effective(Status.OPEN, priority, null)
        val shown = decision.priority ?: priority
        return when (decision.status) {
            Status.OPEN -> Effective(Status.OPEN, shown, null)
            Status.DONE, Status.DISMISSED -> if (newsAt.isAfter(decision.at)) {
                val verb = if (decision.status == Status.DONE) "marked this done" else "dismissed this"
                Effective(Status.OPEN, shown, "Reopened: a new request arrived after you $verb.")
            } else {
                Effective(decision.status, shown, null)
            }
            Status.SNOOZED -> when {
                newsAt.isAfter(decision.at) -> Effective(Status.OPEN, shown, "Back early: a new request arrived while this was snoozed.")
                decision.snoozedUntil == null || !now.isBefore(decision.snoozedUntil) -> Effective(Status.OPEN, shown, "Back from snooze.")
                else -> Effective(Status.SNOOZED, shown, null)
            }
        }
    }
}
