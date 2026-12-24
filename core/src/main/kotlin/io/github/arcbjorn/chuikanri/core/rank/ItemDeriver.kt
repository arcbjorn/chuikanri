package io.github.arcbjorn.chuikanri.core.rank

import io.github.arcbjorn.chuikanri.core.capture.ScopeFilter
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Deadline
import io.github.arcbjorn.chuikanri.core.model.Evidence
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.Ids
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Origin
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Profile
import io.github.arcbjorn.chuikanri.core.model.TimeSource
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Turns the currently valid observations into items. It is a pure function of its input, so expiry,
 * scope changes and corrections only need a new run and nothing stale can survive in between.
 */
class ItemDeriver(private val profile: Profile, private val zone: ZoneId) {
    private val reader = SignalReader(profile.aliases)
    private val incidents = IncidentReader(profile.incidentRules)

    /** [burst] is the same for messages that one person wrote in a row, without anybody else or a long pause in between. */
    private class Seen(val o: Observation, val c: Conversation, val burst: Int, val reading: Reading)

    /** What one message says. It depends on the message, its place and whom the message right before it spoke to. */
    private class Reading(val carried: Signals.SpokenTo?, val signals: Signals, val incidents: List<IncidentSignal>, val talk: String?, val references: Set<String>) {
        /** What parts of the message are about. */
        val subjects = HashMap<String, Set<String>>(2)
    }

    /** Reading a message costs many patterns, and all but the newest were already read last time. */
    private val readings = HashMap<String, Reading>()

    /** Readings contain sentences, so they go together with their messages. */
    fun forget(observationIds: Collection<String>) {
        readings.keys.removeAll(observationIds.toSet())
    }

    /** How many readings are kept. For tests. */
    internal val remembered get() = readings.size

    private fun read(o: Observation, c: Conversation, carried: Signals.SpokenTo?): Reading = readings[o.id]?.takeIf { it.carried == carried } ?: Reading(
        carried, reader.read(o.text, c.kind, carried), incidents.read(o, c), incidents.mentions(o.text), SignalReader.references(Words.normalize(o.text)),
        // When it is full, the rest is read every time. Making room would push out what the same run needs next.
    ).also { if (readings.size < MOST_READINGS || o.id in readings) readings[o.id] = it }

    private fun read(c: Conversation, list: List<Observation>): List<Seen> {
        var before: Seen? = null
        return list.sortedWith(ORDER).map { o ->
            val same = before?.takeIf { it.o.fromSelf == o.fromSelf && o.sender != null && it.o.sender.equals(o.sender, ignoreCase = true) && within(it.o.eventAt, o.eventAt, PAUSE) }
            // Everything in a direct message is meant for the user anyway.
            val carried = same?.reading?.signals?.spokenTo.takeIf { c.kind != ConversationKind.DM }
            Seen(o, c, same?.burst ?: ((before?.burst ?: 0) + 1), read(o, c, carried)).also { before = it }
        }
    }

    private class Draft(
        val c: Conversation,
        val sender: String?,
        var kind: ItemKind,
        var priority: Priority,
        var owner: Owner,
        var summary: String,
        var deadline: Deadline?,
        val references: MutableSet<String>,
        val reasons: MutableList<Reason>,
        val evidence: MutableList<Evidence>,
        /** See [Seen.burst]. */
        val burst: Int,
        /** The request does not say what it is about. */
        var bare: Boolean,
        var form: Signals.Form?,
        /** What this message says about the end of an earlier matter. */
        var end: Signals.End?,
        /** When something is due, also when the message asks for nothing: "It has to be out before noon." */
        var due: Deadline?,
        /** When its own message was written, whatever it cites. */
        val firstOwn: Instant,
        /** See [Observation.seq]. */
        val seq: Long,
        var firstAt: Instant,
        var lastAt: Instant,
        var askedAt: Instant,
        var newsAt: Instant,
        var arrivedAt: Instant,
        var text: String,
        /** The message this item is about, in all its captured versions. */
        val versions: MutableSet<String>,
        var declined: Boolean = false,
        var small: Boolean = false,
    ) {
        var ended: Signals.End.How? = null
        var subjects: Set<String> = emptySet()
        var subjectsOf = 0
        /** What explains this request, the closest first. */
        val around = ArrayList<Draft>()

        /** "The export is empty again … can you have a look?" Both parts are captured words, in the order they were written. */
        fun withSubject(subjects: (Draft, String) -> Set<String>): String {
            val subject = around.maxByOrNull { subjects(it, it.text).size.coerceAtMost(ENOUGH_WORDS) } ?: return summary
            val parts = listOf(this, subject).sortedWith(compareBy({ it.firstOwn }, { it.seq })).map { d ->
                val name = d.sender?.takeIf { d === subject && !wroteSame(d) }
                (if (name != null) "$name: " else "") + excerpt(d.summary, SUMMARY / 2)
            }
            return parts.joinToString(if (parts.first().endsWith("…")) " " else " … ")
        }
        val notes = LinkedHashSet<Note>()
        var aiSummary: String? = null
        var aiModel: String? = null
        var aiCovers = 0
        var origin = Origin.RULES
        val action get() = kind == ItemKind.REQUEST || kind == ItemKind.BLOCKER
        val mine get() = action && owner == Owner.SELF

        fun add(o: Observation, role: EvidenceRole, quote: String) {
            if (evidence.none { it.observationId == o.id }) evidence += Evidence(o.id, role, quote)
            if (o.eventAt.isAfter(lastAt)) lastAt = o.eventAt
            if (o.capturedAt.isAfter(arrivedAt)) arrivedAt = o.capturedAt
        }

        fun askedAgain(o: Observation) {
            askedAt = o.eventAt
            if (o.capturedAt.isAfter(newsAt)) newsAt = o.capturedAt
        }

        /** With [news] an item that the user closed before this message arrived opens again. */
        fun cite(d: Draft, role: EvidenceRole = EvidenceRole.CONTEXT, news: Boolean) {
            for (e in d.evidence) if (evidence.none { it.observationId == e.observationId }) evidence += if (e.role == EvidenceRole.PRIMARY) e.copy(role = role) else e
            if (role == EvidenceRole.CONTEXT) around += d
            firstAt = minOf(firstAt, d.firstAt)
            lastAt = maxOf(lastAt, d.lastAt)
            arrivedAt = maxOf(arrivedAt, d.arrivedAt)
            if (news) newsAt = maxOf(newsAt, d.newsAt)
        }

        fun wroteSame(d: Draft) = sender != null && sender.equals(d.sender, ignoreCase = true)

        /** Takes over another request, which has no item of its own afterwards. */
        fun join(d: Draft, role: EvidenceRole) {
            cite(d, role, news = true)
            askedAt = maxOf(askedAt, d.askedAt)
            references += d.references
            priority = minOf(priority, d.priority)
            if (d.owner == Owner.SELF) owner = Owner.SELF
            reasons += d.reasons
            notes += d.notes
            deadline = deadline ?: d.deadline
        }
    }

    /** All conversations must belong to one [Conversation.partition]. */
    fun derive(conversations: Map<Conversation, List<Observation>>, claims: List<Claim> = emptyList()): List<DerivedItem> {
        require(conversations.keys.map { it.partition }.distinct().size <= 1) { "Conversations from different workspaces" }
        val all = conversations.flatMap { (c, list) -> read(c, list) }.sortedWith(compareBy(ORDER) { it.o })
        val (incidentItems, consumed) = incidents(all)
        val drafts = all.groupBy { it.c.id }.values.flatMap { group ->
            conversation(group.filter { s -> consumed[s.o.id]?.let { byRule -> asksMe(s, byRule) } ?: true }, group, claims)
        }
        merge(claims, drafts, all)
        return incidentItems + drafts.map { it.finish() }
    }

    /** A person who writes about an incident may want something as well. A page that says "acknowledge" is only a page. */
    private fun asksMe(s: Seen, byRule: Boolean): Boolean {
        val request = s.reading.signals.request ?: return false
        return !s.o.fromSelf && if (byRule) request.addressing == Addressing.SELF else owner(request, s.c) == Owner.SELF
    }

    // Incidents

    /** Also returns the messages that belong to an incident, and whether one of the user's rules matched them. */
    private fun incidents(all: List<Seen>): Pair<List<DerivedItem>, Map<String, Boolean>> {
        val read = all.flatMap { s -> s.reading.incidents.map { s to it } }
        val consumed = HashMap<String, Boolean>()
        val items = read.groupBy { it.second.incidentId }.mapNotNull { (id, reports) ->
            val pages = reports.filter { it.second.isPage }
            if (pages.isEmpty()) return@mapNotNull null
            val rule = pages.first().second.rule!!
            val lastPage = pages.last().first
            val trusted = reports.filter { it.second.state == IncidentState.RESOLVED && it.second.rule?.id == rule.id }
            val claimed = reports.filter { it.second.state == IncidentState.RESOLVED && it.second.rule?.id != rule.id }
            val drill = reports.any { it.second.state == IncidentState.DRILL && it.second.rule?.id == rule.id }
            val resolution = trusted.lastOrNull()
            val resolved = resolution != null && !resolution.first.o.eventAt.isBefore(lastPage.o.eventAt)

            val reasons = mutableListOf<Reason>()
            val notes = mutableListOf<Note>()
            when {
                drill -> reasons += Reason(ReasonCode.INCIDENT_DRILL, id)
                resolved -> reasons += Reason(ReasonCode.INCIDENT_RESOLVED, id)
                resolution != null -> reasons += Reason(ReasonCode.INCIDENT_AGAIN, id)
            }
            reasons += Reason(ReasonCode.INCIDENT_RULE, rule.name)
            if (!resolved && !drill) {
                if (claimed.isNotEmpty()) notes += Note(NoteCode.UNVERIFIED_RESOLUTION) else notes += Note(NoteCode.UNCONFIRMED)
                read.filter { it.second.state == IncidentState.RESOLVED && it.second.incidentId != id && it.second.rule?.id == rule.id }
                    .map { it.second.incidentId }.distinct().forEach { notes += Note(NoteCode.OTHER_RESOLUTION, it) }
            }
            val evidence = reports.distinctBy { it.first.o.id }.map { (s, signal) ->
                val role = when {
                    s === pages.first().first -> EvidenceRole.PRIMARY
                    signal.state == IncidentState.RESOLVED && signal.rule?.id == rule.id -> EvidenceRole.RESOLUTION
                    signal.state == IncidentState.RESOLVED -> EvidenceRole.CONFLICT
                    signal.isPage -> EvidenceRole.FOLLOW_UP
                    else -> EvidenceRole.SUPPORTING
                }
                Evidence(s.o.id, role, quote(s.o.text, signal.sentence))
            }.sortedBy { if (it.role == EvidenceRole.PRIMARY) 0 else 1 }
            for ((s, signal) in reports) consumed.merge(s.o.id, signal.rule != null, Boolean::or)
            val first = pages.first()
            // Repeated updates belong to the same page. Only a page after a resolution is news.
            val news = if (resolution != null && !resolved) pages.first { it.first.o.eventAt.isAfter(resolution.first.o.eventAt) } else first
            DerivedItem(
                conversationId = first.first.c.id,
                sender = first.first.o.sender,
                kind = ItemKind.INCIDENT,
                priority = when {
                    drill -> Priority.P3
                    resolved -> Priority.P2
                    else -> Priority.P0
                },
                owner = Owner.SELF,
                summary = excerpt(first.second.sentence),
                reasons = reasons,
                notes = notes,
                evidence = evidence,
                incidentKey = Ids.hash("incident", first.first.c.partition, id),
                incidentId = id,
                firstAt = reports.first().first.o.eventAt,
                lastAt = reports.last().first.o.eventAt,
                askedAt = news.first.o.eventAt,
                newsAt = news.first.o.capturedAt,
                arrivedAt = reports.maxOf { it.first.o.capturedAt },
            )
        }
        return items to consumed
    }

    // Ordinary messages

    private fun conversation(messages: List<Seen>, everything: List<Seen>, claims: List<Claim>): List<Draft> {
        val drafts = ArrayList<Draft>()
        for (s in messages) {
            if (attach(s, s.reading, drafts)) continue
            drafts += draft(s, s.reading)
        }
        gather(drafts, claims.filter { it.owner == Owner.SELF && (it.kind == ItemKind.REQUEST || it.kind == ItemKind.BLOCKER) }.groupBy { it.evidence.first().observationId })
        val own = everything.filter { it.o.fromSelf }.maxOfOrNull { it.o.eventAt }
        drafts.filter { it.action && it.owner == Owner.SELF }.forEach { d ->
            if (own != null && own.isAfter(d.askedAt)) d.notes += Note(NoteCode.OWN_MESSAGE)
        }
        for (d in drafts) {
            val how = d.ended ?: continue
            d.reasons.add(0, Reason(if (how in OFF) ReasonCode.WITHDRAWN else ReasonCode.SETTLED))
            if (how in OFF) d.notes += Note(NoteCode.MAY_BE_SUPERSEDED)
            if (d.priority < Priority.P2) d.priority = Priority.P2
        }
        val ambiguous = messages.filter { it.o.identity == Identity.AMBIGUOUS }.map { it.o.id }.toSet()
        drafts.filter { d -> d.evidence.any { it.observationId in ambiguous } }.forEach { it.notes += Note(NoteCode.MAYBE_REPOST) }
        val withdrawn = messages.filter { it.o.withdrawnAt != null && !it.o.fromSelf }.map { it.o.id }.toSet()
        drafts.filter { d -> d.evidence.all { it.observationId in withdrawn } }.forEach { it.notes += Note(NoteCode.WITHDRAWN_BY_SLACK) }
        return drafts
    }

    /** Adds the message to an earlier item when the link is explicit. Returns false when it stands alone. */
    private fun attach(s: Seen, reading: Reading, drafts: List<Draft>): Boolean {
        val o = s.o
        val read = reading.signals
        if (o.revisionOf != null) {
            val edited = drafts.lastOrNull { o.revisionOf in it.versions }
            if (edited != null) {
                val now = draft(s, reading)
                edited.add(o, EvidenceRole.SUPERSEDES, quote(o.text, o.text))
                edited.versions += o.id
                // An edit can turn a remark into a request. The user has not seen that request yet.
                if (now.mine && !edited.mine) edited.askedAgain(o)
                edited.references.clear()
                edited.references += now.references
                edited.declined = now.declined
                edited.small = now.small
                edited.bare = now.bare
                edited.form = now.form
                edited.end = now.end
                edited.due = now.due
                edited.text = now.text
                edited.kind = now.kind
                edited.priority = now.priority
                edited.owner = now.owner
                edited.summary = now.summary
                edited.deadline = now.deadline
                edited.reasons.clear()
                edited.reasons += now.reasons
                edited.notes += Note(NoteCode.EDITED)
                return true
            }
            // The edited message only supported another item. That item keeps its meaning.
            val supported = drafts.lastOrNull { d -> d.evidence.any { it.observationId == o.revisionOf } }
            if (supported != null && read.request == null) {
                supported.add(o, EvidenceRole.SUPERSEDES, quote(o.text, o.text))
                supported.notes += Note(NoteCode.EDITED)
                return true
            }
        }
        if (o.fromSelf) return false
        /** The latest thing that the same person asked for, if it [fits]. */
        fun earlier(fits: (Draft) -> Boolean) = drafts.lastOrNull { it.action && it.sender != null && it.sender.equals(o.sender, ignoreCase = true) && fits(it) }

        if (read.reversal != null) {
            val target = drafts.lastOrNull { it.kind == ItemKind.DECISION && related(it, read) }
            if (target != null) {
                target.add(o, EvidenceRole.CONFLICT, quote(o.text, read.reversal))
                target.notes += Note(NoteCode.MAY_BE_SUPERSEDED)
                // "We changed our minds. Ada, can you pull the branch?" is a request of its own as well.
                if (read.request == null) return true
            }
        }
        if (read.nudge) {
            val target = earlier { it.owner != Owner.OTHER && it.burst != s.burst }
            if (target != null) {
                target.add(o, EvidenceRole.FOLLOW_UP, quote(o.text, o.text))
                target.askedAgain(o)
                target.ended = null
                target.notes += Note(NoteCode.REPEATED)
                return true
            }
        }
        val request = read.request
        if (request != null && read.references.isNotEmpty()) {
            val target = earlier { it.references.any(read.references::contains) }
            if (target != null && owner(request, s.c) == target.owner) {
                target.add(o, EvidenceRole.FOLLOW_UP, quote(o.text, request.sentence))
                target.askedAgain(o)
                target.notes += Note(NoteCode.REPEATED)
                read.deadline?.let { target.deadline = deadline(it, o) }
                if (target.priority > Priority.P1 && target.owner == Owner.SELF) target.priority = Priority.P1
                return true
            }
        }
        val blocker = read.blocker
        // "Still stuck on the webhook, and you wrote that part" is a matter of its own.
        val own = blocker?.addressing == Addressing.SELF && !read.bare
        if (request == null && blocker != null && blocker.addressing != Addressing.OTHER) {
            val target = earlier { it.owner == Owner.SELF && related(it, read) && within(it.lastAt, o.eventAt, Duration.ofMinutes(15)) && (!own || subjects(o.id, o.text).any(subjects(it)::contains)) }
            if (target != null) {
                target.add(o, EvidenceRole.SUPPORTING, quote(o.text, blocker.sentence))
                if (target.reasons.none { it.code == ReasonCode.BLOCKED }) target.reasons += Reason(ReasonCode.BLOCKED)
                return true
            }
        }
        return false
    }

    /**
     * People spread one thought over several messages. In what one person wrote in a row, a request that does not
     * say what it is about belongs to the message before it, or after it when it came first. Remarks around a
     * request explain it and have no item of their own then, except decisions and incidents. A message that says
     * a matter is over goes to the request that it means.
     */
    private fun gather(drafts: MutableList<Draft>, asked: Map<String, List<Claim>>) {
        val gone = HashSet<Draft>()
        /** Only the newest ones, or a busy channel would compare every message with every request. */
        val asks = ArrayDeque<Draft>()
        fun explain(ask: Draft, remarks: List<Draft>) {
            for (r in remarks) {
                // What is worth knowing keeps its place, unless it is clearly the subject. A bot reports many things in a row.
                val words = subjects(r, r.text)
                // The model reads this as a request of its own. It says so of many short additions as well, so it has to be a story of its own.
                val apart = !ask.bare && Words.tokens(r.text).size > STORY && asked[r.evidence.first().observationId].orEmpty().any { claim -> claim.evidence.none { it.observationId == ask.evidence.first().observationId } }
                val same = !apart && r.kind != ItemKind.DECISION && r.kind != ItemKind.INCIDENT && (r.priority > Priority.P2 || ask.bare || subjects(ask).any(words::contains))
                if (same) gone += r
                // It must not vanish in an item that the user already closed. With a place of its own it cannot.
                ask.cite(r, news = same)
                if (ask.deadline == null && r.due != null) {
                    ask.deadline = r.due
                    ask.reasons += Reason(ReasonCode.DEADLINE, r.due!!.literal)
                }
            }
        }
        fun join(ask: Draft, other: Draft, role: EvidenceRole) {
            ask.join(other, role)
            gone += other
            asks -= other
        }
        for (group in drafts.groupBy { it.burst }.values) {
            var ask: Draft? = null
            val waiting = ArrayList<Draft>()
            for (d in group) {
                val end = d.end
                val over = end?.let { ended(d, it, asks) }
                if (over != null) {
                    over.ended = end.how
                    over.cite(d, if (end.how in OFF) EvidenceRole.SUPERSEDES else EvidenceRole.RESOLUTION, news = false)
                    if (!d.action) {
                        if (d.kind != ItemKind.DECISION) gone += d
                        ask?.let { explain(it, waiting) }
                        waiting.clear()
                        ask = null
                        continue
                    }
                }
                if (!d.action) {
                    if (!d.small) waiting += d
                    continue
                }
                val last = ask
                if (d.owner == Owner.OTHER) {
                    ask = null
                    waiting.clear()
                    continue
                }
                asks += d
                if (asks.size > MOST_ASKS) asks.removeFirst()
                when {
                    last == null -> { explain(d, waiting.asReversed()); ask = d }
                    // "Got a minute?" and then the matter itself
                    last.bare && !d.bare -> { explain(d, waiting.asReversed()); join(d, last, EvidenceRole.CONTEXT); ask = d }
                    waiting.isEmpty() && (d.bare && Phrases.belongsToLast(d.text) || Phrases.goesOn(d.text)) -> join(last, d, EvidenceRole.CONTEXT)
                    d.bare -> { explain(d, waiting.asReversed()); ask = d }
                    else -> {
                        val (before, after) = waiting.partition { closer(it, last, d) }
                        explain(last, before)
                        explain(d, after.asReversed())
                        ask = d
                    }
                }
                waiting.clear()
            }
            ask?.let { explain(it, waiting) }
        }
        // "Can you have a look at it?" after a pause or after somebody else still means what was written before.
        drafts.forEachIndexed { i, d ->
            if (d in gone || !d.bare || !d.action || d.owner == Owner.OTHER || d.around.isNotEmpty()) return@forEachIndexed
            val earlier = drafts.subList(0, i).asReversed().asSequence().takeWhile { within(it.lastAt, d.firstAt, LATER) }.filter { it !in gone && !it.small }
            val own = earlier.firstOrNull { it.wroteSame(d) && it.owner != Owner.OTHER }
            when {
                own?.action == true -> if (Phrases.belongsToLast(d.text)) {
                    join(own, d, EvidenceRole.FOLLOW_UP)
                    own.notes += Note(NoteCode.REPEATED)
                    own.ended = null
                }
                own != null -> explain(d, listOf(own))
                // Somebody else's message keeps its own item.
                else -> earlier.firstOrNull { it.kind != ItemKind.INCIDENT }?.let { d.cite(it, news = false) }
            }
        }
        drafts.removeAll(gone)
        drafts.forEach { if (it.around.isNotEmpty() && it.action && (it.bare || reader.isShort(it.summary))) it.summary = it.withSubject(::subjects) }
    }

    /** Finds the request that a message ends, or null when that is not clear. It is only marked as settled, never closed. */
    private fun ended(d: Draft, end: Signals.End, drafts: List<Draft>): Draft? {
        // Whoever asked again afterwards still wants it.
        val open = drafts.filter { it.ended == null && !it.askedAt.isAfter(d.firstOwn) }
        val own = open.filter { it.wroteSame(d) }
        val others = if (d.c.kind == ConversationKind.DM) emptyList() else open.filter { !it.wroteSame(d) && within(it.lastAt, d.firstAt, LATER) }
        val words = subjects(d, d.text)
        // Somebody who reports more than a few words about something else does not mean this request.
        val short = subjects(d, end.sentence).size <= FEW_WORDS
        fun shared(ask: Draft) = subjects(ask).count(words::contains)
        fun named(asks: List<Draft>) = asks.filter { shared(it) > 0 }.maxWithOrNull(compareBy<Draft> { shared(it) }.thenBy { it.askedAt })
        return when (end.how) {
            Signals.End.How.WITHDRAWN -> named(own) ?: own.lastOrNull { within(it.lastAt, d.firstAt, LATER) && (it.references.isEmpty() || d.references.isEmpty()) }
            Signals.End.How.UNWANTED -> named(own) ?: own.singleOrNull()?.takeIf { words.size <= FEW_WORDS && within(it.lastAt, d.firstAt, LATER) }
            Signals.End.How.TAKEN -> named(own + others) ?: (own + others).maxByOrNull { it.askedAt }?.takeIf { short }
            Signals.End.How.TAKEN_BY_ANOTHER -> named(others) ?: others.maxByOrNull { it.askedAt }?.takeIf { short }
            Signals.End.How.DONE -> named(own + others) ?: (own + others).singleOrNull()?.takeIf { short }
            Signals.End.How.HELPED -> named(own) ?: own.lastOrNull()
            Signals.End.How.REPORT -> named(own + others)
            // Thanks after a question mean an answer. After "can you" they may only mean that somebody promised it.
            Signals.End.How.THANKS -> own.lastOrNull()?.takeIf { it.form == Signals.Form.QUESTION && it.burst != d.burst && d.small }
        }
    }

    private fun subjects(observationId: String, text: String): Set<String> =
        readings[observationId]?.subjects?.getOrPut(text) { reader.subjects(text) } ?: reader.subjects(text)

    private fun subjects(d: Draft, text: String) = subjects(d.evidence.first().observationId, text)

    /** What everything behind an item is about. */
    private fun subjects(d: Draft): Set<String> {
        // Evidence is only ever added.
        if (d.subjectsOf != d.evidence.size) {
            d.subjects = d.evidence.flatMapTo(HashSet()) { subjects(it.observationId, it.quote) }
            d.subjectsOf = d.evidence.size
        }
        return d.subjects
    }

    /** Whether a remark between two requests of the same person belongs to the first one. */
    private fun closer(remark: Draft, first: Draft, second: Draft): Boolean {
        val words = subjects(remark, remark.text)
        val before = subjects(first).count(words::contains)
        val after = subjects(second).count(words::contains)
        return if (before != after) before > after else !Phrases.pointsBack(second.summary)
    }

    private fun related(d: Draft, read: Signals) = read.references.isEmpty() || d.references.any(read.references::contains)

    private fun within(from: Instant, to: Instant, limit: Duration) = Duration.between(from, to) <= limit

    private fun owner(asked: Signals.Asked, c: Conversation): Owner = when (asked.addressing) {
        Addressing.SELF -> Owner.SELF
        Addressing.OTHER -> Owner.OTHER
        Addressing.EVERYONE -> Owner.UNCERTAIN
        // "You" means the user in a direct message and nobody in particular everywhere else.
        Addressing.NOBODY -> if (c.kind == ConversationKind.DM) Owner.SELF else Owner.UNCERTAIN
    }

    private fun deadline(literal: String, o: Observation) =
        Deadlines.resolve(literal, o.eventAt, o.timeSource != TimeSource.CAPTURE, zone)

    private fun draft(s: Seen, reading: Reading): Draft {
        val o = s.o
        val read = reading.signals
        val reasons = mutableListOf<Reason>()
        var kind = ItemKind.FYI
        var priority = Priority.P3
        var owner = Owner.NONE
        var sentence = o.text
        var deadline: Deadline? = null

        val request = read.request
        val blocker = read.blocker
        val requestOwner = request?.let { owner(it, s.c) }
        val blockedOnMe = blocker != null && blocker.addressing == Addressing.SELF
        val talk = reading.talk

        when {
            o.fromSelf -> reasons += Reason(ReasonCode.SENT_BY_YOU)

            requestOwner == Owner.SELF || blockedOnMe -> {
                kind = if (requestOwner == Owner.SELF) ItemKind.REQUEST else ItemKind.BLOCKER
                priority = Priority.P1
                owner = Owner.SELF
                sentence = if (requestOwner == Owner.SELF) request.sentence else blocker!!.sentence
                if (requestOwner == Owner.SELF) {
                    reasons += Reason(
                        when (request.form) {
                            Signals.Form.REQUEST -> if (request.explicit) ReasonCode.NAMES_YOU else ReasonCode.ASKS_YOU
                            Signals.Form.QUESTION -> ReasonCode.QUESTION
                            Signals.Form.INDIRECT -> ReasonCode.DEPENDS_ON_YOU
                            Signals.Form.MENTION -> ReasonCode.MENTIONS_YOU
                        },
                    )
                }
                if (read.blockedOnYou) reasons += Reason(ReasonCode.BLOCKED_ON_YOU)
                else if (blocker != null && blocker.addressing != Addressing.OTHER) reasons += Reason(ReasonCode.BLOCKED)
                deadline = read.deadline?.let { deadline(it, o) }
                deadline?.let { reasons += Reason(ReasonCode.DEADLINE, it.literal) }
            }

            requestOwner == Owner.OTHER -> {
                kind = ItemKind.REQUEST
                owner = Owner.OTHER
                sentence = request.sentence
                reasons += Reason(ReasonCode.FOR_SOMEONE_ELSE, request.name ?: "someone else")
            }

            requestOwner == Owner.UNCERTAIN || (blocker != null && blocker.addressing != Addressing.OTHER) -> {
                kind = if (requestOwner != null) ItemKind.REQUEST else ItemKind.BLOCKER
                priority = Priority.P2
                owner = Owner.UNCERTAIN
                sentence = request?.sentence ?: blocker!!.sentence
                reasons += Reason(ReasonCode.UNCLEAR_OWNER)
                if (blocker != null) reasons += Reason(ReasonCode.BLOCKED)
                deadline = read.deadline?.let { deadline(it, o) }
                deadline?.let { reasons += Reason(ReasonCode.DEADLINE, it.literal) }
            }

            talk != null -> {
                kind = ItemKind.INCIDENT
                priority = Priority.P2
                sentence = talk
                reasons += Reason(ReasonCode.INCIDENT_UNVERIFIED)
            }

            read.decision != null || read.reversal != null -> {
                kind = ItemKind.DECISION
                priority = Priority.P2
                sentence = read.decision ?: read.reversal!!
                reasons += Reason(ReasonCode.DECISION)
            }

            read.proposal != null -> {
                kind = ItemKind.PROPOSAL
                priority = Priority.P2
                sentence = read.proposal
                reasons += Reason(ReasonCode.PROPOSAL)
            }

            read.change != null -> {
                kind = ItemKind.CHANGE
                priority = Priority.P2
                sentence = read.change
                reasons += Reason(ReasonCode.CHANGE)
            }

            read.problem != null -> {
                kind = ItemKind.CHANGE
                priority = Priority.P2
                sentence = read.problem
                reasons += Reason(ReasonCode.PROBLEM)
            }

            read.acknowledgment -> reasons += Reason(ReasonCode.ACKNOWLEDGMENT)

            read.upcoming != null -> {
                kind = ItemKind.CHANGE
                priority = Priority.P2
                sentence = read.upcoming
                reasons += Reason(ReasonCode.UPCOMING)
            }

            else -> reasons += Reason(ReasonCode.GENERAL)
        }

        // "The ladder is still in your office. Could someone bring it down?" needs its first sentence as well.
        if (request?.bare == true && sentence == request.sentence && !read.bare) {
            val all = Words.sentences(o.text)
            val at = all.indexOfFirst { sentence in Words.normalize(it) }
            sentence = when {
                at > 0 -> all[at - 1] + " " + all[at]
                at == 0 && all.size > 1 -> all[0] + " " + all[1]
                else -> sentence
            }
        }

        if (!o.fromSelf) {
            val vip = profile.vips.any { it.isNotBlank() && it.trim().equals(o.sender?.trim(), ignoreCase = true) }
            val critical = s.c.channel != null && profile.criticalChannels.any { ScopeFilter.normalizeChannel(it) == s.c.channel }
            // Both make a plain message worth reading. Neither creates a request, an owner or a page.
            if ((vip || critical) && kind == ItemKind.FYI && !read.acknowledgment) {
                priority = Priority.P2
                // The list is the reason then, so "General message" would explain nothing.
                reasons.clear()
            }
            if (vip) reasons += Reason(ReasonCode.VIP, o.sender)
            if (critical) reasons += Reason(ReasonCode.CRITICAL_CHANNEL, s.c.channel)
        }
        return Draft(
            c = s.c, sender = o.sender, kind = kind, priority = priority, owner = owner,
            summary = excerpt(sentence), deadline = deadline,
            references = reading.references.toMutableSet(),
            reasons = reasons,
            evidence = mutableListOf(Evidence(o.id, EvidenceRole.PRIMARY, quote(o.text, sentence))),
            burst = s.burst, bare = request != null && read.bare, form = request?.form, end = read.end.takeIf { !o.fromSelf },
            due = deadline ?: read.deadline?.takeIf { !o.fromSelf }?.let { deadline(it, o) },
            firstOwn = o.eventAt, seq = o.seq, firstAt = o.eventAt, lastAt = o.eventAt, askedAt = o.eventAt, newsAt = o.capturedAt, arrivedAt = o.capturedAt, text = o.text, versions = mutableSetOf(o.id),
            declined = read.declined || read.end?.how in OFF,
            small = read.acknowledgment || o.fromSelf,
        )
    }

    // Model claims

    /**
     * A claim can add a readable summary or lift something the rules missed. It can never create a page,
     * lower what the rules found, or make the user the owner without support in the captured words.
     */
    private fun merge(claims: List<Claim>, drafts: List<Draft>, all: List<Seen>) {
        if (claims.isEmpty()) return
        val position = HashMap<String, Int>()
        all.forEachIndexed { i, s -> position[s.o.id] = i }
        val citing = HashMap<String, MutableList<Int>>()
        drafts.forEachIndexed { i, d -> d.evidence.forEach { citing.getOrPut(it.observationId) { ArrayList() } += i } }
        for (claim in claims) {
            val cited = claim.evidence.mapTo(LinkedHashSet()) { it.observationId }
            val target = cited.flatMap { citing[it].orEmpty() }.distinct().sorted().map { drafts[it] }
                .filter { it.c.id == claim.conversationId }
                .minWithOrNull(compareBy({ !fits(claim, it) }, { it.evidence.first().observationId !in cited }, { it.priority })) ?: continue
            merge(claim, target, cited.mapNotNull { position[it] }.sorted().map { all[it] })
        }
    }

    /** Several items can cite one message. The claim is about the one of its kind. */
    private fun fits(claim: Claim, d: Draft) =
        claim.kind == d.kind || d.kind == ItemKind.FYI || (d.action && (claim.kind == ItemKind.REQUEST || claim.kind == ItemKind.BLOCKER))

    private fun merge(claim: Claim, target: Draft, sources: List<Seen>) {
        val claimsAction = claim.kind == ItemKind.REQUEST || claim.kind == ItemKind.BLOCKER
        if (sources.any { it.reading.signals.toModel }) return

        if (target.kind == ItemKind.FYI) {
            if (target.small || claim.kind == ItemKind.FYI || claim.kind == ItemKind.INCIDENT || claim.kind == ItemKind.RESOLUTION) return
            if (claimsAction && target.declined) return
            val mine = claimsAction && claim.owner == Owner.SELF && sources.any { supportsMe(it) }
            target.kind = claim.kind
            target.origin = Origin.MODEL
            target.owner = when {
                mine -> Owner.SELF
                claimsAction && claim.owner == Owner.OTHER -> Owner.OTHER
                claimsAction -> Owner.UNCERTAIN
                else -> Owner.NONE
            }
            target.priority = if (mine) Priority.P1 else if (target.owner == Owner.OTHER) Priority.P3 else Priority.P2
            target.reasons.removeAll { it.code == ReasonCode.GENERAL }
            target.reasons.add(0, Reason(ReasonCode.MODEL_FOUND))
        } else if (claim.kind != target.kind && !(claimsAction && target.action)) {
            // Rules and model disagree about what this is. The rules stand and no summary is attached.
            return
        } else if (claimsAction && claim.owner == Owner.SELF && target.owner == Owner.OTHER) {
            return
        }
        // Several claims can rest on one item, because a thought is spread over several messages. The one that saw most of it wins.
        // It also has to cite the request itself and to say more than "Which one?".
        val clear = claim.evidence.any { it.observationId == target.evidence.first().observationId } && !reader.isBare(claim.summary) &&
            !reader.speaksToSelf(claim.summary) && (!ASK.matchesAt(claim.summary, 0) || sources.any { ASK.containsMatchIn(it.o.text) })
        val covers = target.evidence.count { e -> claim.evidence.any { it.observationId == e.observationId } }
        if (clear && covers >= target.aiCovers) {
            target.aiSummary = claim.summary
            target.aiModel = claim.model
            target.aiCovers = covers
        }
        if (target.deadline == null && target.action && target.owner != Owner.OTHER) {
            val stated = claim.deadline?.let { words -> sources.firstOrNull { statesDeadline(it.o.text, words) }?.let { deadline(words, it.o) } } ?: return
            target.deadline = stated
            target.reasons += Reason(ReasonCode.DEADLINE, stated.literal)
        }
    }

    /** "Not needed before Friday" names a day, but nothing is due then. */
    private fun statesDeadline(text: String, words: String): Boolean =
        Words.sentences(text).any { words in it && !Phrases.NOT_DUE.containsMatchIn(Words.normalize(it)) }

    private fun supportsMe(s: Seen): Boolean {
        val request = s.reading.signals.request
        if (request?.addressing == Addressing.OTHER) return false
        return s.c.kind == ConversationKind.DM || reader.namesSelf(s.o.text)
    }

    private fun Draft.finish() = DerivedItem(
        conversationId = c.id, sender = sender, kind = kind, priority = priority, owner = owner, summary = summary,
        aiSummary = aiSummary, aiModel = aiModel, origin = origin, deadline = deadline,
        reasons = reasons.distinct(), notes = notes.toList(), evidence = evidence.toList(),
        firstAt = firstAt, lastAt = lastAt, askedAt = askedAt, newsAt = newsAt, arrivedAt = arrivedAt,
    )

    companion object {
        const val SUMMARY = 180
        const val QUOTE = 600

        /** Whoever writes again within this time is still on the same thought. */
        private val PAUSE: Duration = Duration.ofMinutes(5)
        /** How long a request without a subject can still mean what was written before. */
        private val LATER: Duration = Duration.ofHours(4)

        /** "Fixed the typo" may end a request that does not mention it. A sentence with more to say is about something else. */
        private const val FEW_WORDS = 3
        private const val MOST_ASKS = 40
        /** Words. Additions are shorter. */
        private const val STORY = 15
        private val OFF = setOf(Signals.End.How.WITHDRAWN, Signals.End.How.UNWANTED)
        /** More words than this do not make a remark a better explanation. */
        private const val ENOUGH_WORDS = 5
        private val ASK = Regex("\\bask", RegexOption.IGNORE_CASE)
        private val ORDER = compareBy<Observation>({ it.eventAt }, { it.capturedAt }, { it.seq }, { it.id })
        private const val MOST_READINGS = 20_000
        private val BLANK = Regex("\\s+")

        fun excerpt(text: String, max: Int = SUMMARY): String {
            val flat = text.trim().replace(BLANK, " ")
            if (flat.length <= max) return flat
            val cut = flat.take(max - 1)
            return cut.substringBeforeLast(' ', cut).trimEnd(',', ';', ':') + "…"
        }

        /** Always an exact substring of the captured text. */
        fun quote(source: String, sentence: String): String =
            if (sentence.isNotEmpty() && sentence.length <= QUOTE && source.contains(sentence)) {
                sentence
            } else {
                val cut = source.take(QUOTE)
                if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
            }
    }
}

/** Order inside a list: ownership class first, then what seems settled last, then stated deadlines, then unseen before seen, then recency. */
object ItemOrder {
    fun <T> comparator(
        priority: (T) -> Priority,
        deadline: (T) -> Deadline?,
        blocked: (T) -> Boolean,
        withdrawn: (T) -> Boolean,
        over: (T) -> Boolean,
        lastAt: (T) -> Instant,
        zone: ZoneId,
    ): Comparator<T> = compareBy<T> { priority(it) }
        .thenBy { if (over(it)) 1 else 0 }
        .thenBy { due(deadline(it), zone) ?: Instant.MAX }
        .thenBy { if (deadline(it)?.nearTerm == true) 0 else 1 }
        .thenBy { if (blocked(it)) 0 else 1 }
        // Read somewhere is not done, but what nobody has seen yet comes first.
        .thenBy { if (withdrawn(it)) 1 else 0 }
        .thenByDescending { lastAt(it) }

    private fun due(d: Deadline?, zone: ZoneId): Instant? =
        d?.at ?: d?.date?.plusDays(1)?.atStartOfDay(zone)?.toInstant()
}
