package io.github.arcbjorn.chuikanri.core.rank

import io.github.arcbjorn.chuikanri.core.model.ConversationKind

enum class Addressing { SELF, OTHER, EVERYONE, NOBODY }

/** What the wording of one message supports. Each field holds the sentence that supports it, or null. */
data class Signals(
    val request: Asked? = null,
    val blocker: Asked? = null,
    /** Only when the words say so. "We're blocked" next to a request is not the same claim. */
    val blockedOnYou: Boolean = false,
    val deadline: String? = null,
    val decision: String? = null,
    val reversal: String? = null,
    val proposal: String? = null,
    val change: String? = null,
    val problem: String? = null,
    /** Names a day or a date that is still to come. */
    val upcoming: String? = null,
    /** Says that an earlier matter is over. */
    val end: End? = null,
    /** Only asks about something that was asked before: "Any news?", "bump". */
    val nudge: Boolean = false,
    /** Such a message that says something else as well. It means the earlier request only if it names it. */
    val pointsOn: Boolean = false,
    /** Says that something is not over: "Hm no, still locked". */
    val reopens: Boolean = false,
    val acknowledgment: Boolean = false,
    /** The message says that no action is needed, or answers its own question. */
    val declined: Boolean = false,
    /** Talks to a model instead of a person, so nothing a model says about it counts. */
    val toModel: Boolean = false,
    val references: Set<String> = emptySet(),
    /** Nothing in the whole message says what it is about. */
    val bare: Boolean = false,
    /** The person that the last sentence is meant for, when a name says so. */
    val spokenTo: SpokenTo? = null,
) {
    /** [clause] is the part of the sentence that says it: "Fixed" in "Fixed, there was a comma too much". */
    data class End(val sentence: String, val how: How, val clause: String = sentence) {
        enum class How {
            /** Not wanted any more. */
            WITHDRAWN,
            /** Sounds as if it were not wanted any more. */
            UNWANTED,
            /** The writer does it. It counts when somebody else has asked. */
            ON_IT,
            /** The writer hands it over. It counts when somebody else has asked for a thing. */
            SENDS,
            /** Somebody else does it or did it. */
            TAKEN,
            DONE,
            /** The thing that was asked for has arrived. */
            RECEIVED,
            /** The work was done, and it was good. */
            HELPED,
            /** Says that something is there. It has to name the same thing as the request. */
            REPORT,
            /** Nothing but thanks. */
            THANKS,
        }
    }

    data class SpokenTo(val addressing: Addressing, val name: String?)

    /** How a message shows that it wants something. The explanation on the screen depends on it. */
    enum class Form { REQUEST, QUESTION, INDIRECT, MENTION }

    data class Asked(val sentence: String, val addressing: Addressing, val name: String?, val explicit: Boolean, val form: Form = Form.REQUEST,
        /** Does not say what it is about: "Can you have a look at it?" */
        val bare: Boolean = false,
    )
}

/** Reads one message. It never decides priority, it only reports what the words say and to whom. */
class SignalReader(aliases: List<String>) {
    private val aliases = aliases.map { it.trim().removePrefix("@") }.filter { it.isNotEmpty() }
    private val self = this.aliases.joinToString("|") { Regex.escape(Words.normalize(it)) }.ifEmpty { "(?!)" }
    private val selfWord = Regex("(?<![\\p{L}\\p{N}_])@?(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    private val selfAssigned = Regex(
        "(?:\\b(?:can|could|would|will|should|needs?|need|asking|assigned to|assign to|assigning to|waiting (?:on|for)|blocked (?:on|by)|over to|up to|owner:?|owned by)\\s+)@?(?:$self)(?![\\p{L}\\p{N}_])" +
            "|(?<![\\p{L}\\p{N}_])@?(?:$self),? (?:to|please|pls|(?:can|could|would|will|are|do|did|have) you|(?:is|was|are|were) (?:that|this|it|these|those) you|(?:still )?(?:has|needs) to|should|must)\\b" +
            "|\\bonly @?(?:$self)(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE,
    )
    /** "..., Ada?" and "both of you, Sam and Ada" */
    private val selfTrailing = Regex(",\\s*(?:@?[\\p{L}][\\p{L}'-]{1,30}(?:,\\s*|\\s+(?:and|or|&)\\s+)){0,4}@?(?:$self)\\s*[?.!]*$", RegexOption.IGNORE_CASE)
    private val reported = "(?:'s\\b|\\s+(?:is|was|has(?! to\\b)|had|said|says|already|did|does|approved|reviewed|mentioned|wants|wanted|asked|merged|fixed|suggested|thinks|will|would|and i|joined|left|found|wrote|told|confirmed|gave|helped)\\b(?!\\s+you))"
    private val selfLeading = Regex("^@?(?:$self)[\\s,:–-]++", RegexOption.IGNORE_CASE)
    /** "The export is empty @ada", but not "thanks to @ada" or "cc @ada" */
    private val selfLast = Regex("(?<!\\b(?:to|with|from|by|for|cc|ask|like|and|per|via|fyi|than|as|of)\\s{1,3})(?<![\\p{L}\\p{N}_.])@(?:$self)\\W*$", RegexOption.IGNORE_CASE)
    private val selfThirdPerson = Regex("^@?(?:$self)$reported", RegexOption.IGNORE_CASE)

    /** "@ada" anywhere in a sentence. Slack notifies her because somebody wanted her to see it. */
    private val selfTag = Regex("(?<![\\p{L}\\p{N}_.])@(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    private val selfCredited = Regex("\\b${Phrases.CREDIT}@(?:$self)(?![\\p{L}\\p{N}_])|@(?:$self)$reported", RegexOption.IGNORE_CASE)

    /** An item in a list that is still open and carries the user's name, such as "docs (open, Ada)". */
    private val selfOpen = Regex(
        "\\b(?:open|pending|to ?do|missing|left|outstanding|remaining|owner|assignee|reviewer|next)\\W{1,3}(?:(?:on|for|from|with|is) )?@?(?:$self)(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE,
    )
    private val selfAndOthers = Regex("\\p{Lu}\\p{L}+,? (?:(?i:and)|&|\\+) @?(?i:$self)(?![\\p{L}\\p{N}_])|(?<![\\p{L}\\p{N}_])(?i:$self),? (?:(?i:and)|&|\\+) @?\\p{Lu}\\p{L}+")
    private val waitsForSelf = Regex("(?:blocked (?:on|by)|waiting (?:on|for))\\s+@?(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    private val doneBySelf = Regex("\\bby @?(?:$self)(?![\\p{L}\\p{N}_])|^@?(?:$self)$reported|^@?(?:$self) \\w+ed\\b", RegexOption.IGNORE_CASE)
    private val selfToldTo = Regex("^(?:tell|ask|inform|remind|notify|send|give|show|help|let|wait for|check with) (?:$self)\\b|\\bthe user\\b", RegexOption.IGNORE_CASE)
    private val selfStuck = Regex("(?<![\\p{L}\\p{N}_])@?(?:$self)(?:'s| is| was| got)? (?:\\w+ )?(?:blocked|stuck)\\b", RegexOption.IGNORE_CASE)

    /**
     * [carried] is whom the same person spoke to in the message right before this one. "@ada the export is empty"
     * and then "can you have a look?" asks Ada, although the second message does not name her.
     */
    fun read(text: String, kind: ConversationKind, carried: Signals.SpokenTo? = null): Signals {
        val normalized = Words.normalize(text)
        val own = Words.withoutQuotes(normalized)
        val direct = kind == ConversationKind.DM
        // "@sam thanks" and then "please fill in your timesheets" is no longer meant for Sam. "Can you check?" is.
        val same = carried?.takeIf { it.addressing == Addressing.SELF || Phrases.YOU.containsMatchIn(own) }
        var inherited = Target(same?.addressing ?: Addressing.NOBODY, same?.name)
        var request: Signals.Asked? = null
        var blocker: Signals.Asked? = null
        var deadline: String? = null
        var asksMore = false
        var result = Signals(references = references(own))

        val sentences = Words.sentences(own).map { Phrases.MARKER.replace(it, "") }.filter { it.isNotEmpty() }.flatMap(::newRequestApart)
        sentences.forEachIndexed { index, sentence ->
            val target = target(sentence, inherited, direct)
            inherited = target
            val withdrawn = Phrases.WITHDRAWAL.containsMatchIn(sentence) && !Phrases.ON_MY_SIDE.containsMatchIn(sentence)
            val refused = Phrases.NOT_REQUEST.containsMatchIn(sentence)
            // "Is it in UTC? Yes it is." leaves nothing to answer, and the model may not claim otherwise.
            val answered = isQuestion(sentence) && sentences.drop(index + 1).take(2).any { Phrases.SELF_ANSWERED.containsMatchIn(it) }
            if (refused || answered) result = result.copy(declined = true)
            if (Phrases.TO_A_MODEL.containsMatchIn(sentence)) result = result.copy(toModel = true)

            val form = if (refused || withdrawn || Phrases.SOCIAL.containsMatchIn(sentence)) null else form(sentence, target, direct)
            // "Can you check? No need to hurry" ends nothing. "Scrap that. Can you check the other one?" does.
            if (form != null && !isNudge(sentence) && !Phrases.isBare(selfWord.replace(sentence, " "))) asksMore = true
            if (form == null && request == null) end(sentence, withdrawn)?.let {
                if (result.end == null || it == Signals.End.How.WITHDRAWN) result = result.copy(end = Signals.End(sentence, it, clause(sentence, it)))
            }
            val open = form != null && !(answered && form == Signals.Form.QUESTION)
            if (open && better(target, request)) request = Signals.Asked(sentence, target.addressing, target.name, target.named, form, Phrases.isBare(selfWord.replace(sentence, " ")))

            val stuck = Phrases.BLOCKED.containsMatchIn(sentence) && !Phrases.NOT_BLOCKED.containsMatchIn(sentence)
            if (stuck) {
                val asked = blocker(sentence, target, direct)
                if (asked.addressing == Addressing.SELF && asked.explicit) result = result.copy(blockedOnYou = true)
                if (blocker == null || (blocker.addressing != Addressing.SELF && asked.addressing == Addressing.SELF)) blocker = asked
            }

            if (form != null || stuck || Phrases.DUE.containsMatchIn(sentence)) {
                if (deadline == null) deadline = Deadlines.find(sentence)
            }
            result = topics(result, sentence, refused)
        }
        if (request == null && blocker == null && result.end == null && Phrases.THANKS.containsMatchIn(own)) {
            val got = sentences.firstOrNull { Phrases.GOT.containsMatchIn(it) }
            val how = when {
                got != null -> Signals.End.How.RECEIVED
                // "Thanks Marco" is meant for somebody else.
                Phrases.subjects(selfWord.replace(own, " ")).isEmpty() -> Signals.End.How.THANKS
                else -> null
            }
            if (how != null) result = result.copy(end = Signals.End(got ?: own.trim(), how, got?.split(PART)?.firstOrNull { Phrases.GOT.containsMatchIn(it.trim()) }?.trim() ?: own.trim()))
        }
        return result.copy(
            request = request,
            blocker = blocker,
            deadline = deadline,
            acknowledgment = request == null && blocker == null && isAcknowledgment(own),
            // "Thanks @ada, that fixed it" speaks about her. The "you" of the next message can be anybody.
            spokenTo = inherited.takeIf { it.lasts }?.takeIf { it.addressing == Addressing.SELF || it.addressing == Addressing.OTHER }?.let { Signals.SpokenTo(it.addressing, it.name) },
            bare = Phrases.isBare(selfWord.replace(normalized, " ").let { text -> request?.name?.let { text.replace(it, " ", ignoreCase = true) } ?: text }),
            nudge = if (own.none { it.isLetterOrDigit() }) '?' in own else sentences.size <= 3 && sentences.any(::isNudge) && !asksMore && deadline == null &&
                listOf(result.change, result.problem, result.decision, result.proposal, result.upcoming).all { it == null },
            pointsOn = pointsOn(sentences),
            reopens = request == null && result.end == null && sentences.any { Phrases.REOPENS.containsMatchIn(it) },
        )
    }

    private fun clause(sentence: String, how: Signals.End.How): String =
        sentence.split(PART).map { it.trim() }.firstOrNull { it.isNotEmpty() && end(it, false) == how } ?: sentence

    /** "Ignore that, can you send me the March numbers instead?" takes one thing back and asks for another. */
    private fun newRequestApart(sentence: String): List<String> {
        // "Nvm, was my mistake" only looks like a question, and "please don't bother" like a request.
        val at = Phrases.ASKS_ANEW.find(sentence)?.groups?.get(1)?.range?.first ?: return listOf(sentence)
        val head = sentence.substring(0, at).trimEnd { !it.isLetterOrDigit() }.replace(AND, "").trimEnd { !it.isLetterOrDigit() }
        val over = head.isNotEmpty() && (Phrases.WITHDRAWAL.containsMatchIn(head) || Phrases.CALLED_OFF.containsMatchIn(head))
        return if (over) listOf(head, sentence.substring(at)) else listOf(sentence)
    }

    /** "Did you see that? The server room is flooded": what follows is the matter, not something that was asked before. */
    private fun pointsOn(sentences: List<String>): Boolean {
        val (nudges, others) = sentences.partition(::isNudge)
        return nudges.isNotEmpty() && nudges.all { Phrases.POINTS_ON.containsMatchIn(it) } && others.any { "://" in it || Phrases.named(subjects(it)).isNotEmpty() }
    }

    private fun isNudge(sentence: String) = Phrases.NUDGE.containsMatchIn(GREETING.replace(sentence, "").let { selfLeading.replace(it, "") })

    private fun end(sentence: String, withdrawn: Boolean): Signals.End.How? = when {
        // "Or should we cancel it?"
        Phrases.QUESTION_MARK.containsMatchIn(sentence) -> null
        withdrawn || Phrases.CALLED_OFF.containsMatchIn(sentence) -> Signals.End.How.WITHDRAWN
        Phrases.UNWANTED.containsMatchIn(sentence) -> Signals.End.How.UNWANTED
        Phrases.ON_MY_SIDE.containsMatchIn(sentence) -> null
        Phrases.PROBLEM_BACK.containsMatchIn(sentence) -> null
        Phrases.HELPED.containsMatchIn(sentence) -> Signals.End.How.HELPED
        Phrases.ON_IT.containsMatchIn(sentence) && !Phrases.REFUSES.containsMatchIn(sentence) -> Signals.End.How.ON_IT
        Phrases.TAKEN.containsMatchIn(sentence) && !Phrases.STILL_OPEN.containsMatchIn(sentence) -> Signals.End.How.TAKEN
        Phrases.GOT_FROM.containsMatchIn(sentence) && !Phrases.STILL_OPEN.containsMatchIn(sentence) -> Signals.End.How.RECEIVED
        Phrases.DONE.containsMatchIn(sentence) && !Phrases.STILL_OPEN.containsMatchIn(sentence) -> Signals.End.How.DONE
        Phrases.SOMEBODY_DID.containsMatchIn(sentence) && !Phrases.STILL_OPEN.containsMatchIn(sentence) -> Signals.End.How.TAKEN
        Phrases.SENDS.containsMatchIn(sentence) && !Phrases.REFUSES.containsMatchIn(sentence) -> Signals.End.How.SENDS
        Phrases.REPORTS.containsMatchIn(sentence) && !Phrases.STILL_OPEN.containsMatchIn(sentence) -> Signals.End.How.REPORT
        else -> null
    }

    /** Says how a sentence asks for something, or null when it does not. */
    private fun form(sentence: String, target: Target, direct: Boolean): Signals.Form? {
        val selfNamed = target.addressing == Addressing.SELF
        val toMe = direct || selfNamed
        val body = GREETING.replace(sentence, "")
        return when {
            Phrases.REQUEST.containsMatchIn(sentence) || Phrases.OPEN_CALL.containsMatchIn(sentence) -> Signals.Form.REQUEST
            selfNamed && selfAssigned.containsMatchIn(sentence) -> Signals.Form.REQUEST
            target.named && Phrases.IMPERATIVE.containsMatchIn(target.rest) -> Signals.Form.REQUEST
            direct && Phrases.IMPERATIVE_WITH_OBJECT.containsMatchIn(body) -> Signals.Form.REQUEST
            toMe && isQuestion(sentence) && !Phrases.EXCLAMATION.containsMatchIn(body) -> Signals.Form.QUESTION
            toMe && listOf(Phrases.LEFT_TO_YOU, Phrases.NEEDS, Phrases.WONDERS).any { it.containsMatchIn(sentence) } -> Signals.Form.INDIRECT
            // "Tests are red on your branch"
            direct && Phrases.YOU.containsMatchIn(sentence) && isProblem(sentence) -> Signals.Form.INDIRECT
            selfOpen.containsMatchIn(sentence) -> Signals.Form.INDIRECT
            selfNamed && mentions(sentence) -> Signals.Form.MENTION
            else -> null
        }
    }

    private fun isProblem(sentence: String): Boolean =
        Phrases.PROBLEM.containsMatchIn(sentence) && !Phrases.NO_PROBLEM.containsMatchIn(sentence) && !Phrases.PRAISE.containsMatchIn(sentence)

    private fun mentions(sentence: String): Boolean =
        selfTag.containsMatchIn(sentence) && !selfCredited.containsMatchIn(sentence) && !Phrases.FOR_INFORMATION.containsMatchIn(sentence)

    /** By its mark or, because many people leave that out, by its word order. */
    private fun isQuestion(sentence: String): Boolean {
        if (Phrases.QUESTION_MARK.containsMatchIn(sentence)) return true
        return sentence.split(COLON).any { part ->
            part.split(CLAUSE).withIndex().any { (i, clause) ->
                val start = LEAD_IN.replace(clause.trim(), "")
                Phrases.ASKS_BY_VERB.containsMatchIn(start) || (i == 0 && Phrases.ASKS_BY_WORD.containsMatchIn(start))
            }
        }
    }

    /** Works out who a stuck person is waiting for. Explicit means that the words say it is the user. */
    private fun blocker(sentence: String, target: Target, direct: Boolean): Signals.Asked {
        val you = direct || target.addressing == Addressing.SELF
        val onSelf = (you && Phrases.BLOCKED_ON_YOU.containsMatchIn(sentence)) || waitsForSelf.containsMatchIn(sentence)
        val named = !direct && selfWord.containsMatchIn(sentence) && !selfStuck.containsMatchIn(sentence)
        val onPerson = Phrases.BLOCKED_ON_PERSON.find(sentence)?.value?.substringAfterLast(' ')?.removePrefix("@")?.takeIf { it.lowercase() !in NOT_NAMES }
        val addressing = when {
            onSelf || named -> Addressing.SELF
            onPerson != null -> Addressing.OTHER
            // "Stuck on the webhook, and you wrote that part"
            direct && Phrases.YOU.containsMatchIn(sentence) -> Addressing.SELF
            BLOCKED_ON.containsMatchIn(sentence) -> Addressing.NOBODY
            else -> target.addressing
        }
        return Signals.Asked(sentence, addressing, (onPerson ?: target.name).takeIf { addressing == Addressing.OTHER }, onSelf, Signals.Form.INDIRECT)
    }

    /** Whether a text says anything when the user's own name is left out. */
    fun isBare(text: String): Boolean = Phrases.isBare(selfWord.replace(Words.normalize(text), " "))

    /** What a message is about. The user's own name is in many messages and says nothing about that. */
    fun subjects(text: String): Set<String> = Phrases.subjects(selfWord.replace(Words.normalize(text), " "))

    fun isShort(text: String): Boolean = Phrases.isShort(selfWord.replace(Words.normalize(text), " "))

    /** "Tell Ada how many it are" turns the request around when Ada is the one who was asked. */
    fun speaksToSelf(text: String): Boolean = selfToldTo.containsMatchIn(Words.normalize(text))

    /** Whether a request is meant for others as well: "@ada and @omar please approve it". */
    fun asksSeveral(text: String): Boolean {
        val own = Words.withoutQuotes(Words.normalize(text))
        return Phrases.EACH.containsMatchIn(own) || selfAndOthers.containsMatchIn(own) || namesOther(own)
    }

    /** Whether a text mentions somebody else: "thanks for the quick fix @omar" */
    fun namesOther(text: String): Boolean = AT_NAME.findAll(text).any { !selfWord.matches(it.groupValues[1]) }

    /** True when the message names the user anywhere outside quoted text. */
    fun namesSelf(text: String): Boolean = selfWord.containsMatchIn(Words.withoutQuotes(Words.normalize(text)))

    private data class Target(val addressing: Addressing, val name: String?, val named: Boolean = false, val rest: String = "", /** Whether the next sentence is still meant for the same person. */ val lasts: Boolean = true)

    private fun better(target: Target, current: Signals.Asked?): Boolean =
        current == null || (current.addressing != Addressing.SELF && target.addressing == Addressing.SELF)

    private fun target(sentence: String, inherited: Target, direct: Boolean): Target {
        val target = find(sentence, inherited, direct)
        if (direct || target.addressing != Addressing.SELF || !target.named) return target
        val body = GREETING.replace(sentence, "")
        val absent = selfThirdPerson.containsMatchIn(body) && !Phrases.QUESTION_MARK.containsMatchIn(sentence)
        val thanked = selfCredited.containsMatchIn(sentence) || (Phrases.THANKS.containsMatchIn(sentence) && !selfLeading.containsMatchIn(sentence))
        val about = absent || thanked
        val to = selfLeading.containsMatchIn(body) || selfAssigned.containsMatchIn(body) || selfTrailing.containsMatchIn(body) || selfLast.containsMatchIn(body) || VOCATIVE.containsMatchIn(body)
        return target.copy(lasts = to && !about)
    }

    private fun find(sentence: String, inherited: Target, direct: Boolean): Target {
        val body = GREETING.replace(sentence, "")
        val vocative = VOCATIVE.find(body)
        if (vocative != null) {
            val names = NAME.findAll(vocative.groupValues[1]).map { it.value.removePrefix("@") }.toList()
            val rest = body.substring(vocative.range.last + 1).trim()
            if (names.any { selfWord.matches(it) }) return Target(Addressing.SELF, null, true, rest)
            if (names.any { it.lowercase() in EVERYONE_WORDS }) return Target(Addressing.EVERYONE, null, true, rest)
            val name = names.firstOrNull { it.lowercase() !in NOT_NAMES && !(it.length > 3 && it == it.uppercase()) }
            // Without configured aliases a name in a DM may well be the user's own.
            if (name != null && !(direct && aliases.isEmpty())) return Target(Addressing.OTHER, name, true, rest)
        }
        val leading = selfWord.find(body)
        if (leading != null && leading.range.first == 0) {
            if (selfThirdPerson.containsMatchIn(body)) return Target(Addressing.NOBODY, null)
            return Target(Addressing.SELF, null, true, body.substring(leading.range.last + 1).trim(' ', ',', ':', '-', '–'))
        }
        if (selfAssigned.containsMatchIn(body) || selfTrailing.containsMatchIn(body) || selfOpen.containsMatchIn(body)) return Target(Addressing.SELF, null, true, "")

        val mention = AT_NAME.findAll(body).map { it.groupValues[1] }.toList()
        if (mention.any { selfWord.matches(it) }) return Target(Addressing.SELF, null, true, "")
        if (mention.any { it.lowercase() in EVERYONE_WORDS }) return Target(Addressing.EVERYONE, null, true, "")
        if (mention.isNotEmpty()) return Target(Addressing.OTHER, mention.first(), true, "")
        ASSIGNED_NAME.find(body)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.let { name ->
            if (name.lowercase() !in NOT_NAMES) return Target(Addressing.OTHER, name, true, "")
        }
        // "Has anyone looked at this?" in a direct message is still a question to its only reader.
        if (!direct && EVERYONE.containsMatchIn(body)) return Target(Addressing.EVERYONE, null, false, "")
        // "jonas can you restart it?" Whoever that is, it need not be the person who was spoken to before.
        val first = SOMEBODY_CAN_YOU.find(body)?.groupValues?.get(1)?.lowercase()
        if (inherited.addressing == Addressing.SELF && !direct && first != null && first !in NOT_NAMES && first !in FILLERS) return Target(Addressing.NOBODY, null)
        return inherited.copy(named = false, rest = "")
    }

    private fun topics(s: Signals, sentence: String, refused: Boolean): Signals {
        var r = s
        if (Phrases.REVERSAL.containsMatchIn(sentence)) return r.copy(reversal = r.reversal ?: sentence)
        val strong = Phrases.STRONG_DECISION.containsMatchIn(sentence)
        val proposal = Phrases.PROPOSAL.containsMatchIn(sentence)
        val undecided = Phrases.UNDECIDED.containsMatchIn(sentence)
        when {
            undecided -> if (proposal) r = r.copy(proposal = r.proposal ?: sentence)
            strong -> r = r.copy(decision = r.decision ?: sentence)
            proposal -> r = r.copy(proposal = r.proposal ?: sentence)
            Phrases.WEAK_DECISION.containsMatchIn(sentence) -> r = r.copy(decision = r.decision ?: sentence)
        }
        if (refused || Phrases.QUESTION_MARK.containsMatchIn(sentence) || Phrases.SOCIAL.containsMatchIn(sentence)) return r
        // What the user did, or is thanked for, is not news to them.
        if (Phrases.PRAISE.containsMatchIn(sentence) || doneBySelf.containsMatchIn(sentence)) return r
        if (Phrases.CHANGE.containsMatchIn(sentence) && !Phrases.NOT_CHANGE.containsMatchIn(sentence)) r = r.copy(change = r.change ?: sentence)
        if (isProblem(sentence)) r = r.copy(problem = r.problem ?: sentence)
        val plan = Phrases.UPCOMING.containsMatchIn(sentence) && !Phrases.OCCASION.containsMatchIn(sentence)
        if (plan && Words.tokens(sentence).size >= 5) r = r.copy(upcoming = r.upcoming ?: sentence)
        return r
    }

    private fun isAcknowledgment(text: String): Boolean {
        val t = text.trim()
        if (t.none { it.isLetterOrDigit() }) return true
        return Words.tokens(t).size <= 6 && Phrases.ACK.containsMatchIn(t)
    }

    companion object {
        private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

        /** PR 42, PR#42 and #42 are the same thing to a reader. INC-17 style keys stay as they are. */
        fun references(text: String): Set<String> {
            val found = LinkedHashSet<String>()
            NUMBER.findAll(text).forEach { found += "#" + it.groupValues[1] }
            KEY.findAll(text).forEach { found += it.groupValues[1] }
            return found
        }

        private val NUMBER = Regex("(?i)(?:\\b(?:PR|MR|pull request|issue)\\s?[#!]?|(?<![\\p{L}\\p{N}_&])#)(\\d{1,7})\\b")
        private val KEY = Regex("\\b([A-Z][A-Z0-9]{1,9}-\\d{1,8})\\b")

        private val GREETING = rx("^(?:(?:hey|hi|hello|yo|good (?:morning|afternoon|evening)|morning|ok|okay|so|also|and|btw|thanks|thank you|quick one|ping|fyi|sorry)\\b(?:\\s*[,!.:–-]+\\s*|\\s+))++")
        private const val PERSON = "@?[\\p{L}][\\p{L}\\p{N}._'-]{1,30}"
        private val NAME = Regex(PERSON)

        /** "Sam," or "Sam and Ada," or "@sam:" at the start. Bare names must be capitalized and use a comma. */
        private val VOCATIVE = Regex(
            "^((?:@[\\p{L}\\p{N}._'-]{2,30}|\\p{Lu}[\\p{L}\\p{N}._'-]{1,30}(?: \\p{Lu}[\\p{L}'-]{1,30})?)" +
                "(?:(?:\\s*(?:,|and|&|/|\\+)\\s*|\\s+(?=@))(?:@[\\p{L}\\p{N}._'-]{2,30}|\\p{Lu}[\\p{L}\\p{N}._'-]{1,30})){0,9})\\s*(?:,|(?<=@[\\p{L}\\p{N}._'-]{2,30})\\s*[:–-]?)\\s+",
        )
        private val AT_NAME = Regex("(?<![\\p{L}\\p{N}_.])@([\\p{L}\\p{N}][\\p{L}\\p{N}._-]{0,29}[\\p{L}\\p{N}]|[\\p{L}\\p{N}])")
        private val ASSIGNED_NAME = Regex(
            "\\b(?:[Cc]an|[Cc]ould|[Ww]ould|[Ww]ill|[Ss]hould|[Nn]eeds?|[Aa]ssign(?:ed|ing)? to|[Ww]aiting (?:on|for)|[Bb]locked (?:on|by)|[Oo]ver to|[Oo]wned by) (\\p{Lu}\\p{Ll}{1,20})\\b" +
                "|^(\\p{Lu}\\p{Ll}{1,20}) (?:to (?:review|approve|check|fix|follow|own|take)|please|pls|can you|could you)\\b",
        )
        private val EVERYONE_WORDS = setOf("here", "channel", "everyone", "all", "team", "folks", "guys", "everybody", "anyone", "someone")
        private val EVERYONE = rx("\\b(?:anyone|anybody|someone|somebody|everyone|everybody|folks|one of you|the team|you (?:all|guys|both)|all of you)\\b")
        private val NOT_NAMES = setOf(
            "please", "also", "yes", "no", "ok", "okay", "thanks", "thank", "sorry", "actually", "well", "so", "hey", "hi", "hello",
            "today", "tomorrow", "yesterday", "tonight", "fyi", "btw", "update", "note", "reminder", "decision", "decided", "proposal",
            "heads", "finally", "however", "anyway", "great", "good", "nice", "sure", "morning", "hmm", "oh", "question", "quick",
            "then", "next", "first", "second", "last", "once", "after", "before", "if", "when", "while", "since", "for", "in", "on",
            "at", "as", "unfortunately", "resolved", "incident", "alert", "warning", "release", "deploy", "again", "alternatively",
            "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "january", "february", "march", "april",
            "may", "june", "july", "august", "september", "october", "november", "december", "you", "we", "they", "it", "this", "that",
            "the", "these", "those", "there", "everything", "nothing", "ptal", "meanwhile", "otherwise", "honestly", "basically", "right", "cool", "perfect",
        )

        private val SOMEBODY_CAN_YOU = rx("^(\\p{L}{2,20}),? (?:can|could|would|will|do|did|are|have) you\\b")

        /** "omar can you restart it?" Without the "@" it takes a name that is known from the conversation. "pls can you" looks the same. */
        fun spokenTo(text: String, people: Set<String>): Signals.SpokenTo? =
            SOMEBODY_CAN_YOU.find(Words.normalize(text).trimStart())?.groupValues?.get(1)?.lowercase()?.takeIf(people::contains)?.let { Signals.SpokenTo(Addressing.OTHER, it) }
        private val FILLERS = (
            "pls plz plss kindly wait quickly quick and but or then else maybe perhaps now how what where when why who which whom whose plus finally lastly later afterwards alright guys " +
                "um uh erm hm otherwise therefore instead besides still even just only until unless because though although as whether lol haha oops argh ugh hopefully ideally surely"
            ).split(' ').toSet()
        private val AND = rx("\\s+(?:and|but|so|then)$")
        private val BLOCKED_ON = rx("\\b(?:blocked|stuck|waiting) (?:on|by|for|until)\\b")
        private val COLON = Regex(":\\s+")
        private val PART = Regex("[,;:(]\\s|\\s[–—-]+\\s|\\.{2,}")
        private val CLAUSE = Regex("[,(]\\s*|\\s[–—-]+\\s+")
        private val LEAD_IN = rx("^(?:(?:hey|hi|hello|morning|so|also|and|but|or|btw|ok|okay|wait|hmm+|um|oh|sorry|quick one|(?:quick|random|dumb|one|another|small)? ?question|just wondering)\\b[\\s,.–-]+)++")
    }
}
