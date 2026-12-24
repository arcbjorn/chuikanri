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
    val withdrawal: String? = null,
    val acknowledgment: Boolean = false,
    /** The message says that no action is needed, or answers its own question. */
    val declined: Boolean = false,
    /** Talks to a model instead of a person, so nothing a model says about it counts. */
    val toModel: Boolean = false,
    val references: Set<String> = emptySet(),
) {
    /** How a message shows that it wants something. The explanation on the screen depends on it. */
    enum class Form { REQUEST, QUESTION, INDIRECT, MENTION }

    data class Asked(val sentence: String, val addressing: Addressing, val name: String?, val explicit: Boolean, val form: Form = Form.REQUEST)
}

/** Reads one message. It never decides priority, it only reports what the words say and to whom. */
class SignalReader(aliases: List<String>) {
    private val aliases = aliases.map { it.trim().removePrefix("@") }.filter { it.isNotEmpty() }
    private val self = this.aliases.joinToString("|") { Regex.escape(Words.normalize(it)) }.ifEmpty { "(?!)" }
    private val selfWord = Regex("(?<![\\p{L}\\p{N}_])@?(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    private val selfAssigned = Regex(
        "(?:\\b(?:can|could|would|will|should|needs?|need|asking|assigned to|assign to|assigning to|waiting (?:on|for)|blocked (?:on|by)|over to|up to|owner:?|owned by)\\s+)@?(?:$self)(?![\\p{L}\\p{N}_])" +
            "|(?<![\\p{L}\\p{N}_])@?(?:$self),? (?:to|please|pls|(?:can|could|would|will|are|do|did|have) you|(?:still )?(?:has|needs) to|should|must)\\b" +
            "|\\bonly @?(?:$self)(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE,
    )
    private val selfTrailing = Regex(",\\s*@?(?:$self)\\s*[?.!]*$", RegexOption.IGNORE_CASE)
    private val reported = "(?:'s\\b|\\s+(?:is|was|has(?! to\\b)|had|said|says|already|did|does|approved|reviewed|mentioned|wants|wanted|asked|merged|fixed|suggested|thinks|will|would|and i|joined|left|found|wrote|told|confirmed|gave|helped)\\b(?!\\s+you))"
    private val selfThirdPerson = Regex("^@?(?:$self)$reported", RegexOption.IGNORE_CASE)

    /** "@ada" anywhere in a sentence. Slack notifies her because somebody wanted her to see it. */
    private val selfTag = Regex("(?<![\\p{L}\\p{N}_.])@(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    private val selfCredited = Regex("\\b${Phrases.CREDIT}@(?:$self)(?![\\p{L}\\p{N}_])|@(?:$self)$reported", RegexOption.IGNORE_CASE)

    /** An item in a list that is still open and carries the user's name, such as "docs (open, Ada)". */
    private val selfOpen = Regex(
        "\\b(?:open|pending|to ?do|missing|left|outstanding|remaining|owner|assignee|reviewer|next)\\W{1,3}(?:(?:on|for|from|with|is) )?@?(?:$self)(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE,
    )
    private val waitsForSelf = Regex("(?:blocked (?:on|by)|waiting (?:on|for))\\s+@?(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    private val doneBySelf = Regex("\\bby @?(?:$self)(?![\\p{L}\\p{N}_])|^@?(?:$self)$reported|^@?(?:$self) \\w+ed\\b", RegexOption.IGNORE_CASE)
    private val selfStuck = Regex("(?<![\\p{L}\\p{N}_])@?(?:$self)(?:'s| is| was| got)? (?:\\w+ )?(?:blocked|stuck)\\b", RegexOption.IGNORE_CASE)

    fun read(text: String, kind: ConversationKind): Signals {
        val normalized = Words.normalize(text)
        val own = Words.withoutQuotes(normalized)
        val direct = kind == ConversationKind.DM
        var inherited = Target(Addressing.NOBODY, null)
        var request: Signals.Asked? = null
        var blocker: Signals.Asked? = null
        var deadline: String? = null
        var result = Signals(references = references(own))

        val sentences = Words.sentences(own)
        sentences.forEachIndexed { index, sentence ->
            val target = target(sentence, inherited, direct)
            inherited = target
            val withdrawn = Phrases.WITHDRAWAL.containsMatchIn(sentence)
            if (withdrawn) result = result.copy(withdrawal = result.withdrawal ?: sentence)
            val refused = Phrases.NOT_REQUEST.containsMatchIn(sentence)
            // "Is it in UTC? Yes it is." leaves nothing to answer, and the model may not claim otherwise.
            val answered = isQuestion(sentence) && sentences.drop(index + 1).take(2).any { Phrases.SELF_ANSWERED.containsMatchIn(it) }
            if (refused || answered) result = result.copy(declined = true)
            if (Phrases.TO_A_MODEL.containsMatchIn(sentence)) result = result.copy(toModel = true)

            val form = if (refused || withdrawn || Phrases.SOCIAL.containsMatchIn(sentence)) null else form(sentence, target, direct)
            val open = form != null && !(answered && form == Signals.Form.QUESTION)
            if (open && better(target, request)) request = Signals.Asked(sentence, target.addressing, target.name, target.named, form)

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
        return result.copy(
            request = request,
            blocker = blocker,
            deadline = deadline,
            acknowledgment = request == null && blocker == null && isAcknowledgment(own),
        )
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

    /** True when the message names the user anywhere outside quoted text. */
    fun namesSelf(text: String): Boolean = selfWord.containsMatchIn(Words.withoutQuotes(Words.normalize(text)))

    private data class Target(val addressing: Addressing, val name: String?, val named: Boolean = false, val rest: String = "")

    private fun better(target: Target, current: Signals.Asked?): Boolean =
        current == null || (current.addressing != Addressing.SELF && target.addressing == Addressing.SELF)

    private fun target(sentence: String, inherited: Target, direct: Boolean): Target {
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
                "(?:\\s*(?:,|and|&|/|\\+)\\s*(?:@[\\p{L}\\p{N}._'-]{2,30}|\\p{Lu}[\\p{L}\\p{N}._'-]{1,30})){0,9})\\s*(?:,|(?<=@[\\p{L}\\p{N}._'-]{2,30})\\s*[:–-]?)\\s+",
        )
        private val AT_NAME = Regex("(?<![\\p{L}\\p{N}_.])@([\\p{L}\\p{N}][\\p{L}\\p{N}._-]{0,29}[\\p{L}\\p{N}]|[\\p{L}\\p{N}])")
        private val ASSIGNED_NAME = Regex(
            "\\b(?:[Cc]an|[Cc]ould|[Ww]ould|[Ww]ill|[Ss]hould|[Nn]eeds?|[Aa]ssign(?:ed|ing)? to|[Ww]aiting (?:on|for)|[Bb]locked (?:on|by)|[Oo]ver to|[Oo]wned by) (\\p{Lu}\\p{Ll}{1,20})\\b" +
                "|^(\\p{Lu}\\p{Ll}{1,20}) (?:to (?:review|approve|check|fix|follow|own|take)|please|pls|can you|could you)\\b",
        )
        private val EVERYONE_WORDS = setOf("here", "channel", "everyone", "all", "team", "folks", "guys", "everybody", "anyone", "someone")
        private val EVERYONE = rx("\\b(?:anyone|anybody|someone|somebody|everyone|everybody|folks|one of you|the team)\\b")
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

        private val BLOCKED_ON = rx("\\b(?:blocked|stuck|waiting) (?:on|by|for|until)\\b")
        private val COLON = Regex(":\\s+")
        private val CLAUSE = Regex("[,(]\\s*|\\s[–—-]+\\s+")
        private val LEAD_IN = rx("^(?:(?:hey|hi|hello|morning|so|also|and|but|or|btw|ok|okay|wait|hmm+|um|oh|sorry|quick one|(?:quick|random|dumb|one|another|small)? ?question|just wondering)\\b[\\s,.–-]+)++")
    }
}
