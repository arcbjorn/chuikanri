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
        /** The first names of those who wrote so far. */
        val people = HashSet<String>()
        return list.sortedWith(ORDER).map { o ->
            val same = before?.takeIf { it.o.fromSelf == o.fromSelf && o.sender != null && it.o.sender.equals(o.sender, ignoreCase = true) && within(it.o.eventAt, o.eventAt, PAUSE) }
            // Everything in a direct message is meant for the user anyway.
            val carried = if (c.kind == ConversationKind.DM) null else SignalReader.spokenTo(o.text, people) ?: same?.reading?.signals?.spokenTo
            if (!o.fromSelf) o.sender?.let { name -> Words.tokens(name).firstOrNull()?.let(people::add) }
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
        var nudge: Boolean,
        var pointsOn: Boolean,
        var reopens: Boolean,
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
        /** "Ok, thanks" and the like. */
        var thanks: Boolean = false,
        /** The user wrote it. */
        val own: Boolean = false,
    ) {
        var ended: Signals.End.How? = null
        var endedAt: Instant? = null
        var endedBy: Draft? = null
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
            heardMore(o)
        }

        /** What has no item of its own must be able to open this one again. */
        fun heardMore(o: Observation) {
            if (o.capturedAt.isAfter(newsAt)) newsAt = o.capturedAt
        }

        /** The same matter comes up once more. */
        fun again(d: Draft) {
            cite(d, EvidenceRole.FOLLOW_UP, news = true)
            askedAt = maxOf(askedAt, d.askedAt)
            ended = null
            endedBy = null
            notes += Note(NoteCode.REPEATED)
        }

        /** With [news] an item that the user closed before this message arrived opens again. */
        fun cite(d: Draft, role: EvidenceRole = EvidenceRole.CONTEXT, news: Boolean) {
            for (e in d.evidence) if (evidence.none { it.observationId == e.observationId }) evidence += if (e.role == EvidenceRole.PRIMARY || role == EvidenceRole.CONTEXT) e.copy(role = role) else e
            if (role == EvidenceRole.CONTEXT) around += d
            firstAt = minOf(firstAt, d.firstAt)
            lastAt = maxOf(lastAt, d.lastAt)
            arrivedAt = maxOf(arrivedAt, d.arrivedAt)
            if (news) newsAt = maxOf(newsAt, d.newsAt)
        }

        /** Adds nothing to the item but these words. They are no source, no news and no reason to open the item again. */
        fun wroteLater(said: List<Draft>) {
            for (d in said) {
                // After an edit, the words shown are those of the last version.
                val e = d.evidence.last { it.observationId in d.versions }
                if (evidence.none { it.observationId == e.observationId }) evidence += Evidence(e.observationId, EvidenceRole.LATER, e.quote)
            }
            for ((name, list) in said.groupBy { if (it.own) "You" else it.sender ?: "Somebody" }) {
                val words = list.map { excerpt(it.text, SUMMARY / 2) }
                notes += Note(NoteCode.LATER, "$name wrote later: “${words.reduce { a, b -> a + (if (a.endsWith("…")) " " else " … ") + b }}”")
            }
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
        drafts.groupBy { it.c.id }.values.forEach(::afterwards)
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
                edited.thanks = now.thanks
                edited.bare = now.bare
                edited.form = now.form
                edited.end = now.end
                edited.nudge = now.nudge
                edited.pointsOn = now.pointsOn
                edited.reopens = now.reopens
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
            val words = subjects(o.id, read.reversal)
            // "We changed our minds, no trip in March" has nothing to do with whatever somebody else decided last.
            val target = drafts.lastOrNull { it.kind == ItemKind.DECISION && related(it, read) }
                ?.takeIf { it.references.any(read.references::contains) || shared(it, words) > 0 || Phrases.subjectsBesidesEnd(words).size <= 1 || (it.sender.equals(o.sender, ignoreCase = true) && within(it.lastAt, o.eventAt, LATER)) }
            if (target != null) {
                target.add(o, EvidenceRole.CONFLICT, quote(o.text, read.reversal))
                target.heardMore(o)
                target.notes += Note(NoteCode.MAY_BE_SUPERSEDED)
                // "We changed our minds. Ada, can you pull the branch?" is a request of its own as well.
                if (read.request == null) return true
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
                // It only supports the request. But whoever is still stuck after the user closed it did not get what they need.
                target.heardMore(o)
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
        /** What was said last. "On it" and "never mind" mean that, even if it was no request. */
        val said = ArrayDeque<Draft>()
        fun answersOther(ask: Draft, d: Draft): Boolean = said.asReversed().asSequence().takeWhile { it !== ask }.any { x ->
            x !== d && x !in gone && !x.small && x.ended == null && x.burst != ask.burst &&
                (if (ask.wroteSame(d)) x.wroteSame(d) else !x.wroteSame(d)) && shared(ask, subjects(x, x.text)) == 0
        }
        /** [remarks] come with the closest first. */
        fun explain(ask: Draft, remarks: List<Draft>) {
            // What a request without a subject is about. Another thing that was said before it keeps its place.
            val subject = if (ask.bare) remarks.maxByOrNull { subjects(it, it.text).size.coerceAtMost(ENOUGH_WORDS) } else null
            for (r in remarks.take(MOST_REMARKS)) {
                // The model reads this as a request of its own. It says so of many short additions as well, and is wrong then.
                val apart = !ask.bare && Words.tokens(r.text).size > STORY && asked[r.evidence.first().observationId].orEmpty().any { claim -> claim.evidence.none { it.observationId == ask.evidence.first().observationId } }
                // What is worth knowing keeps its place as well, unless both name the same thing. A bot reports many things in a row.
                val same = !apart && r.kind != ItemKind.DECISION && r.kind != ItemKind.INCIDENT && (r.priority > Priority.P2 || r === subject || shared(ask, subjects(r, r.text)) > 0)
                if (same) gone += r
                // It must not vanish in an item that the user already closed. With a place of its own it cannot.
                if (same || r === subject) ask.cite(r, news = same)
                if (same && ask.deadline == null && r.due != null) {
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
                said += d
                if (said.size > MOST_ASKS) said.removeFirst()
                val again = if (d.nudge) nudged(d, asks) else if (d.reopens) reopened(d, asks) else null
                if (again != null) {
                    if (again.owner == Owner.UNCERTAIN && d.owner == Owner.SELF) {
                        again.owner = Owner.SELF
                        again.priority = Priority.P1
                    }
                    again.again(d)
                    gone += d
                    ask?.let { explain(it, waiting) }
                    waiting.clear()
                    ask = null
                    continue
                }
                val end = d.end
                val over = end?.let { ended(d, it, asks, ::answersOther) }
                if (over != null) {
                    over.ended = end.how
                    over.endedAt = d.firstOwn
                    over.endedBy = d
                    over.cite(d, if (end.how in OFF) EvidenceRole.SUPERSEDES else EvidenceRole.RESOLUTION, news = false)
                    if (!d.action) {
                        // "Thanks! By the way, the payout job is failing" has more to say, which must not vanish in an item that the user already closed.
                        fun besides(text: String) = Phrases.named(subjects(d, text) - subjects(over)).size
                        val more = when (d.kind) {
                            ItemKind.DECISION, ItemKind.INCIDENT -> true
                            ItemKind.FYI -> besides(d.text) > 1
                            else -> besides(d.evidence.first().quote) > 0 || besides(d.text) > 1
                        }
                        if (!more) gone += d
                    }
                    // A request in the same message is a new one: "Scrap that. Are you free tomorrow?"
                    if (!d.action || over === ask) {
                        ask?.let { explain(it, waiting) }
                        waiting.clear()
                        ask = null
                    }
                    if (!d.action) continue
                }
                if (!d.action) {
                    if (!d.small) waiting += d
                    continue
                }
                val last = ask
                // Requests to others count as well, because the next "on it" may be the answer to them.
                asks += d
                if (asks.size > MOST_ASKS) asks.removeFirst()
                if (d.owner == Owner.OTHER) {
                    ask = null
                    waiting.clear()
                    continue
                }
                when {
                    last == null -> { explain(d, waiting.asReversed()); ask = d }
                    // "Got a minute?" and then the matter itself
                    last.bare && !d.bare && last.around.isEmpty() && (d.owner == Owner.SELF || d.owner == last.owner) -> { explain(d, waiting.asReversed()); join(d, last, EvidenceRole.CONTEXT); ask = d }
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
            if (d in gone || !d.bare || !d.action || d.owner == Owner.OTHER || d.around.isNotEmpty() || !Phrases.belongsToLast(d.text)) return@forEachIndexed
            val earlier = drafts.subList(0, i).asReversed().asSequence().takeWhile { recent(it, d) }.filter { it !in gone && !it.small }
            val own = earlier.firstOrNull { it.wroteSame(d) && it.owner != Owner.OTHER }
            when {
                own?.action == true && (own.owner == Owner.SELF || own.owner == d.owner) -> {
                    join(own, d, EvidenceRole.FOLLOW_UP)
                    own.notes += Note(NoteCode.REPEATED)
                    own.ended = null
                    own.endedBy = null
                }
                // "Can someone water the plants?" and later "@ada can you do it?" is a new request, now to her.
                own?.action == true -> d.cite(own, news = false)
                own != null -> explain(d, listOf(own))
                // Somebody else's message keeps its own item.
                else -> earlier.firstOrNull { it.kind != ItemKind.INCIDENT && !it.bare }?.let { d.cite(it, news = false) }
            }
        }
        drafts.removeAll(gone)
        drafts.forEach { if (it.around.isNotEmpty() && it.action && (it.bare || reader.isShort(it.summary))) it.summary = it.withSubject(::subjects) }
    }

    /**
     * Most ends of a matter follow no pattern: "Caps lock. I'm so sorry". But whoever reads that knows at once. So a request
     * shows what was written last and could belong to it, in the captured words and without saying what they mean.
     */
    private fun afterwards(drafts: List<Draft>) {
        val asks = ArrayDeque<Draft>()
        val later = HashMap<Draft, MutableList<Draft>>()
        val answering = HashMap<Draft, String?>()
        for (d in drafts) {
            if (d.action && d.owner != Owner.OTHER) {
                asks += d
                if (asks.size > MOST_ASKS) asks.removeFirst()
                continue
            }
            if (asks.isEmpty()) continue
            val ask = named(asks, subjects(d, d.text)) ?: when {
                d.kind != ItemKind.FYI && d.kind != ItemKind.CHANGE -> null
                d.end == null && Phrases.SOCIAL.containsMatchIn(d.text) -> null
                else -> meant(d, asks, answering)
            }
            if (ask != null) later.getOrPut(ask) { ArrayList() } += d
        }
        for (ask in drafts) if (ask.action && ask.owner != Owner.OTHER) {
            val joined = ask.around.filter { it.firstOwn.isAfter(ask.firstOwn) && excerpt(it.summary, SUMMARY / 2) !in ask.summary }
            val all = ask.endedBy?.let(::listOf) ?: (joined + later[ask].orEmpty()).sortedWith(compareBy({ it.firstOwn }, { it.seq }))
            // "Haha" after "caps lock, sorry" says nothing more. But the user's own "done" says the most.
            all.filter { it.own || !it.thanks || it.end != null }.ifEmpty { all }.takeLast(MOST_LATER).let(ask::wroteLater)
        }
    }

    /** The request that a remark can belong to when it names none: the last one of the same person, or the one that somebody is answering. */
    private fun meant(d: Draft, asks: List<Draft>, answering: MutableMap<Draft, String?>): Draft? {
        asks.lastOrNull { recent(it, d) && (it.wroteSame(d) || d.c.kind == ConversationKind.DM) }?.let { return it }
        val last = asks.last().takeIf { recent(it, d) } ?: return null
        if (d.own) return last
        val toThem = last.sender?.let { Words.tokens(it).firstOrNull() }?.let { Words.containsWord(d.text, it) } == true
        // Whoever writes next is probably answering. What others add to a busy channel is not.
        return last.takeIf { answering.getOrPut(it) { d.sender } == d.sender || toThem }
    }

    /** The request that "Any news?" means: the latest that is still open, or else the latest of all. */
    private fun nudged(d: Draft, asks: List<Draft>): Draft? {
        val own = asks.filter { it.wroteSame(d) && it.burst != d.burst && (it.owner == Owner.SELF || (it.owner == Owner.UNCERTAIN && (d.owner != Owner.SELF || d.c.kind == ConversationKind.DM))) }
        // "Did you see that? The server room is flooded"
        if (d.pointsOn) return named(own, subjects(d, d.text))
        return own.lastOrNull { it.ended == null } ?: own.lastOrNull()
    }

    /** The request that is not over after all. */
    private fun reopened(d: Draft, asks: List<Draft>): Draft? {
        val last = asks.filter { it.ended != null && it.wroteSame(d) && within(it.endedAt!!, d.firstOwn, LATER) }.maxByOrNull { it.endedAt!! } ?: return null
        val words = subjects(d, d.text)
        // "Still no sound" goes on. "Production is down again" is another matter.
        return last.takeIf { shared(it, words) > 0 || Phrases.named(words).isEmpty() || (Phrases.named(words).size <= 1 && Phrases.GOES_BACK.containsMatchIn(d.text)) }
    }

    /**
     * Finds the request that a message ends, or null when that is not clear. It is only marked as settled, never closed.
     * People say many things after a request that only sound like its end, so nothing in the message may point elsewhere.
     */
    private fun ended(d: Draft, end: Signals.End, asks: List<Draft>, answersOther: (Draft, Draft) -> Boolean): Draft? {
        val open = asks.filter { it.ended == null && !it.firstOwn.isAfter(d.firstOwn) && (it.references.isEmpty() || d.references.isEmpty() || it.references.any(d.references::contains)) }
        val (own, others) = open.partition { it.wroteSame(d) }
        val words = subjects(d, end.sentence)
        val back = Phrases.pointsBack(end.clause)
        fun about(ask: Draft) = if (ask.around.isEmpty()) subjects(ask) else ask.around.flatMapTo(HashSet(subjects(ask))) { subjects(it, it.text) }
        fun besides(ask: Draft) = Phrases.subjectsBesidesEnd(subjects(d, end.clause) - about(ask)).size
        fun shared(ask: Draft) = about(ask).count(words::contains)
        fun named(from: List<Draft>) = from.filter { shared(it) > 0 }.maxWithOrNull(compareBy<Draft> { shared(it) }.thenBy { it.askedAt })
        /** From the person who asked. When it names nothing, there must be only one request that it can mean. */
        fun mine(most: Int) = (named(own) ?: own.singleOrNull()?.takeIf { recent(it, d) && !answersOther(it, d) })?.takeIf { besides(it) <= most }
        /** From somebody else, who answers the latest request, whoever that was meant for. */
        fun answered(most: Int): Draft? {
            if (d.c.kind == ConversationKind.DM) return null
            val near = others.filter { recent(it, d) }
            return (named(near) ?: near.maxByOrNull { it.askedAt }?.takeIf { !answersOther(it, d) })?.takeIf { besides(it) <= most && !reader.asksSeveral(it.text) }
        }
        val some = if (back) 2 else 0
        val target = when (end.how) {
            Signals.End.How.WITHDRAWN -> named(own) ?: own.lastOrNull { recent(it, d) }?.takeIf { !answersOther(it, d) }
            Signals.End.How.UNWANTED -> mine(some)?.takeIf { ask -> Phrases.NO_NEED_TO.find(end.sentence).let { it == null || Words.stem(it.groupValues[1].lowercase()) in subjects(ask) } }
            Signals.End.How.ON_IT -> answered(2)
            Signals.End.How.SENDS -> answered(2)?.takeIf { it.wantsAThing() }
            Signals.End.How.TAKEN -> if (own.isEmpty()) answered(2) else mine(2)
            Signals.End.How.DONE -> if (own.isEmpty()) answered(if (Phrases.ALREADY.containsMatchIn(end.sentence)) 2 else some) else mine(if (Phrases.DID.containsMatchIn(end.clause) && !back) 0 else if (named(own) != null) 2 else some)
            Signals.End.How.RECEIVED -> mine(if (Phrases.GOT_FROM.containsMatchIn(end.sentence)) 2 else some)?.takeIf { it.wantsAThing() }
            // "Thanks for the quick fix @omar"
            Signals.End.How.HELPED -> mine(2)?.takeIf { !reader.namesOther(d.text) }
            Signals.End.How.REPORT -> named(own)?.takeIf { it.wantsAThing() && besides(it) <= 2 }
            // Thanks after a question mean an answer. After "can you" they may only mean that somebody promised it.
            Signals.End.How.THANKS -> own.singleOrNull()?.takeIf { it.form == Signals.Form.QUESTION && d.small && recent(it, d) && !Phrases.WISHES.containsMatchIn(it.text) }
        } ?: return null
        // Right after the request people explain it. Only clear words end it that soon.
        val clear = when (end.how) {
            Signals.End.How.WITHDRAWN -> true
            Signals.End.How.UNWANTED -> Phrases.AFTER_ALL.containsMatchIn(end.clause)
            // "I already fixed it" explains what there is to look at.
            Signals.End.How.DONE -> back && !Phrases.DID.containsMatchIn(end.clause) && !Phrases.ALREADY.containsMatchIn(end.sentence)
            else -> false
        }
        if (target.burst == d.burst && !clear) return null
        if (end.how == Signals.End.How.DONE || end.how == Signals.End.How.REPORT) {
            val merged = Phrases.MERGED.containsMatchIn(end.clause)
            // "Can you merge it when it's green?" is over when it is merged, not when it is green.
            if (Phrases.WAITS_FOR.find(target.text)?.let { !merged || Phrases.MERGED.containsMatchIn(it.value) } == true) return null
            // After "can you test the login page?" it only says that the page is there now.
            if (merged && target.references.isEmpty() && !Phrases.REVIEW.containsMatchIn(target.text)) return null
        }
        // Whoever asked again afterwards still wants it.
        return target.takeIf { it.owner != Owner.OTHER && !it.askedAt.isAfter(d.firstOwn) }
    }

    private fun Draft.wantsAThing() = form == Signals.Form.QUESTION || Phrases.WANTS_A_THING.containsMatchIn(text)

    /** Whether [d] can still mean [before] without naming it. */
    private fun recent(before: Draft, d: Draft): Boolean = within(if (before.askedAt.isAfter(d.firstOwn)) before.firstOwn else before.askedAt, d.firstOwn, LATER)

    private fun named(asks: List<Draft>, words: Set<String>) = asks.filter { shared(it, words) > 0 }.maxWithOrNull(compareBy<Draft> { shared(it, words) }.thenBy { it.askedAt })

    /** How many words of a request come up in what somebody writes. */
    private fun shared(ask: Draft, words: Set<String>) = subjects(ask).count(words::contains)

    private fun subjects(observationId: String, text: String): Set<String> =
        readings[observationId]?.subjects?.getOrPut(text) { reader.subjects(text) } ?: reader.subjects(text)

    private fun subjects(d: Draft, text: String) = subjects(d.evidence.first().observationId, text)

    /** What a request is about, in its own words. What was cited to explain it does not count, or it would attract more and more. */
    private fun subjects(d: Draft): Set<String> {
        // Evidence is only ever added.
        if (d.subjectsOf != d.evidence.size) {
            d.subjects = subjects(d, d.text) + d.evidence.filter { it.role == EvidenceRole.FOLLOW_UP }.flatMap { subjects(it.observationId, it.quote) }
            d.subjectsOf = d.evidence.size
        }
        return d.subjects
    }

    /** Whether a remark between two requests of the same person belongs to the first one. */
    private fun closer(remark: Draft, first: Draft, second: Draft): Boolean {
        val words = subjects(remark, remark.text)
        val before = shared(first, words)
        val after = shared(second, words)
        return if (before != after) before > after else !Phrases.pointsBack(second.summary)
    }

    private fun related(d: Draft, read: Signals) = read.references.isEmpty() || d.references.any(read.references::contains)

    private fun within(from: Instant, to: Instant, limit: Duration) = !to.isBefore(from) && Duration.between(from, to) <= limit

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
            burst = s.burst, bare = request != null && read.bare, form = request?.form, end = read.end.takeIf { !o.fromSelf }, nudge = read.nudge && !o.fromSelf, pointsOn = read.pointsOn, reopens = read.reopens && !o.fromSelf,
            due = deadline ?: read.deadline?.takeIf { !o.fromSelf }?.let { deadline(it, o) },
            firstOwn = o.eventAt, seq = o.seq, firstAt = o.eventAt, lastAt = o.eventAt, askedAt = o.eventAt, newsAt = o.capturedAt, arrivedAt = o.capturedAt, text = o.text, versions = mutableSetOf(o.id),
            declined = read.declined || read.end?.how in OFF,
            small = read.acknowledgment || o.fromSelf, thanks = read.acknowledgment, own = o.fromSelf,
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

        private const val MOST_ASKS = 40
        private const val MOST_LATER = 2
        /** Words. Additions are shorter. */
        private const val STORY = 15
        /** A bot can write hundreds of messages in a row. */
        private const val MOST_REMARKS = 8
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
