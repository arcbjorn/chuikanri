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
    val withdrawal: String? = null,
    val acknowledgment: Boolean = false,
    /** The message says that no action is needed. */
    val declined: Boolean = false,
    val references: Set<String> = emptySet(),
) {
    data class Asked(val sentence: String, val addressing: Addressing, val name: String?, val explicit: Boolean)
}

/** Reads one message. It never decides priority, it only reports what the words say and to whom. */
class SignalReader(aliases: List<String>) {
    private val aliases = aliases.map { it.trim().removePrefix("@") }.filter { it.isNotEmpty() }
    private val self = this.aliases.joinToString("|") { Regex.escape(Words.normalize(it)) }.ifEmpty { "(?!)" }
    private val selfWord = Regex("(?<![\\p{L}\\p{N}_])@?(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    private val selfAssigned = Regex(
        "(?:\\b(?:can|could|would|will|should|needs?|need|asking|assigned to|assign to|assigning to|waiting (?:on|for)|blocked (?:on|by)|over to|up to|owner:?|owned by)\\s+)@?(?:$self)(?![\\p{L}\\p{N}_])" +
            "|(?<![\\p{L}\\p{N}_])@?(?:$self) (?:to|please|pls)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val selfTrailing = Regex(",\\s*@?(?:$self)\\s*[?.!]*$", RegexOption.IGNORE_CASE)
    private val selfThirdPerson = Regex(
        "^@?(?:$self)(?:'s\\b|\\s+(?:is|was|has|had|said|says|already|did|does|approved|reviewed|mentioned|wants|wanted|asked|merged|fixed|suggested|thinks|will|would|and i|joined|left)\\b(?!\\s+you))",
        RegexOption.IGNORE_CASE,
    )

    fun read(text: String, kind: ConversationKind): Signals {
        val normalized = Words.normalize(text)
        val own = Words.withoutQuotes(normalized)
        val direct = kind == ConversationKind.DM
        var inherited = Target(Addressing.NOBODY, null)
        var request: Signals.Asked? = null
        var blocker: Signals.Asked? = null
        var deadline: String? = null
        var result = Signals(references = references(own))

        for (sentence in Words.sentences(own)) {
            val target = target(sentence, inherited, direct)
            inherited = target
            val withdrawn = WITHDRAWAL.containsMatchIn(sentence)
            if (withdrawn) result = result.copy(withdrawal = result.withdrawal ?: sentence)

            if (NOT_REQUEST.containsMatchIn(sentence)) result = result.copy(declined = true)

            val selfNamed = target.addressing == Addressing.SELF
            val asks = !NOT_REQUEST.containsMatchIn(sentence) && !withdrawn && !SOCIAL.containsMatchIn(sentence) && (
                REQUEST.containsMatchIn(sentence) ||
                    (selfNamed && selfAssigned.containsMatchIn(sentence)) ||
                    (target.named && IMPERATIVE.containsMatchIn(target.rest)) ||
                    (sentence.endsWith("?") && (selfNamed || (direct && YOU.containsMatchIn(sentence))))
                )
            if (asks && better(target, request)) request = Signals.Asked(sentence, target.addressing, target.name, target.named)

            if (BLOCKED.containsMatchIn(sentence) && !NOT_BLOCKED.containsMatchIn(sentence)) {
                val onSelf = BLOCKED_ON_YOU.containsMatchIn(sentence) && (direct || selfNamed) ||
                    Regex("(?:blocked (?:on|by)|waiting (?:on|for))\\s+@?(?:$self)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE).containsMatchIn(sentence)
                if (onSelf) result = result.copy(blockedOnYou = true)
                val onSomethingElse = !onSelf && BLOCKED_ON.containsMatchIn(sentence)
                val addressing = when {
                    onSelf -> Addressing.SELF
                    onSomethingElse -> Addressing.OTHER
                    else -> target.addressing
                }
                val asked = Signals.Asked(sentence, addressing, target.name.takeIf { !onSelf }, onSelf || target.named)
                if (blocker == null || (blocker.addressing != Addressing.SELF && addressing == Addressing.SELF)) blocker = asked
            }

            if (asks || (BLOCKED.containsMatchIn(sentence) && !NOT_BLOCKED.containsMatchIn(sentence)) || DUE.containsMatchIn(sentence)) {
                if (deadline == null) deadline = Deadlines.find(sentence)
            }
            result = topics(result, sentence)
        }
        return result.copy(
            request = request,
            blocker = blocker,
            deadline = deadline,
            acknowledgment = request == null && blocker == null && isAcknowledgment(own),
        )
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
        if (selfAssigned.containsMatchIn(body) || selfTrailing.containsMatchIn(body)) return Target(Addressing.SELF, null, true, "")

        val mention = AT_NAME.findAll(body).map { it.groupValues[1] }.toList()
        if (mention.any { selfWord.matches(it) }) return Target(Addressing.SELF, null, true, "")
        if (mention.any { it.lowercase() in EVERYONE_WORDS }) return Target(Addressing.EVERYONE, null, true, "")
        if (mention.isNotEmpty()) return Target(Addressing.OTHER, mention.first(), true, "")
        ASSIGNED_NAME.find(body)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.let { name ->
            if (name.lowercase() !in NOT_NAMES) return Target(Addressing.OTHER, name, true, "")
        }
        if (EVERYONE.containsMatchIn(body)) return Target(Addressing.EVERYONE, null, false, "")
        return inherited.copy(named = false, rest = "")
    }

    private fun topics(s: Signals, sentence: String): Signals {
        var r = s
        if (REVERSAL.containsMatchIn(sentence)) return r.copy(reversal = r.reversal ?: sentence)
        val strong = STRONG_DECISION.containsMatchIn(sentence)
        val proposal = PROPOSAL.containsMatchIn(sentence)
        val undecided = UNDECIDED.containsMatchIn(sentence)
        when {
            undecided -> if (proposal) r = r.copy(proposal = r.proposal ?: sentence)
            strong -> r = r.copy(decision = r.decision ?: sentence)
            proposal -> r = r.copy(proposal = r.proposal ?: sentence)
            WEAK_DECISION.containsMatchIn(sentence) -> r = r.copy(decision = r.decision ?: sentence)
        }
        if (CHANGE.containsMatchIn(sentence) && !NOT_CHANGE.containsMatchIn(sentence) && !sentence.endsWith("?")) {
            r = r.copy(change = r.change ?: sentence)
        }
        return r
    }

    private fun isAcknowledgment(text: String): Boolean {
        val t = text.trim()
        if (t.none { it.isLetterOrDigit() }) return true
        return Words.tokens(t).size <= 6 && ACK.containsMatchIn(t)
    }

    companion object {
        private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

        /** PR 42, PR#42 and #42 are the same thing to a reader. INC-17 style keys stay as they are. */
        fun references(text: String): Set<String> {
            val found = LinkedHashSet<String>()
            Regex("(?i)(?:\\b(?:PR|MR|pull request|issue)\\s?[#!]?|(?<![\\p{L}\\p{N}_&])#)(\\d{1,7})\\b").findAll(text).forEach { found += "#" + it.groupValues[1] }
            Regex("\\b([A-Z][A-Z0-9]{1,9}-\\d{1,8})\\b").findAll(text).forEach { found += it.groupValues[1] }
            return found
        }

        private val GREETING = rx("^(?:(?:hey|hi|hello|yo|good (?:morning|afternoon|evening)|morning|ok|okay|so|also|and|btw|thanks|thank you|quick one|ping|fyi|sorry)\\b(?:\\s*[,!.:–-]+\\s*|\\s+))+")
        private const val PERSON = "@?[\\p{L}][\\p{L}\\p{N}._'-]{1,30}"
        private val NAME = Regex(PERSON)

        /** "Sam," or "Sam and Ada," or "@sam:" at the start. Bare names must be capitalized and use a comma. */
        private val VOCATIVE = Regex(
            "^((?:@[\\p{L}\\p{N}._'-]{2,30}|\\p{Lu}[\\p{L}\\p{N}._'-]{1,30}(?: \\p{Lu}[\\p{L}'-]{1,30})?)" +
                "(?:\\s*(?:,|and|&|/|\\+)\\s*(?:@[\\p{L}\\p{N}._'-]{2,30}|\\p{Lu}[\\p{L}\\p{N}._'-]{1,30}))*)\\s*(?:,|(?<=@[\\p{L}\\p{N}._'-]{2,30})\\s*[:–-]?)\\s+",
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

        private val YOU = rx("\\b(?:you|your|u)\\b")
        private val REQUEST = rx(
            "\\b(?:can|could|would|will) (?:you|u|one of you|someone|somebody|anyone|anybody)\\b" +
                "|\\b(?:please|pls|plz|ptal)\\b" +
                "|\\bneed (?:you|your|someone|somebody)\\b" +
                "|\\b(?:i|we) (?:still )?need (?:an? |some |more )?(?:review|approval|sign[- ]?off|input|decision|help|eyes|reviewer|hand)\\b" +
                "|\\bmind (?:taking|having|reviewing|checking|looking|helping|if)\\b" +
                "|\\b(?:take|have) a look\\b|\\blet (?:me|us) know\\b" +
                "|\\bwaiting (?:on|for) your?\\b|\\bare you able to\\b|\\bany chance (?:you|of)\\b|\\bcould use your\\b" +
                "|\\byour (?:review|approval|input|sign[- ]?off|decision|turn|thoughts|feedback|take)\\b|\\b(?:in|on) your (?:queue|court|plate|desk)\\b|\\bneeds your\\b|\\b(?:are|do|did|have) you\\b[^?]{0,120}\\?",
        )
        private val IMPERATIVE = rx("^(?:please |pls |kindly )?(?:review|approve|check|fix|merge|confirm|update|send|share|look|sign|add|join|reply|answer|call|decide|pick|prepare|finish|deploy|take|give|help|verify|test|write|read|respond|own|handle|schedule|investigate|rebase|resolve)\\b")
        private val NOT_REQUEST = rx(
            "\\b(?:no need|not needed|no longer needed|(?:don't|do not|doesn't|does not|no longer) need|(?:don't|do not) have to|needn't|no action (?:is )?(?:needed|required)|nothing (?:needed|required|for you)|please (?:note|be aware|be advised|welcome|keep in mind|find attached|ignore|disregard)|yes,? please)\\b",
        )
        private val SOCIAL = rx("\\b(?:how are you|how's it going|how was (?:your|the)|what's up|good morning|happy birthday|have a (?:good|great|nice)|are you (?:ok|well|feeling))\\b")
        private val WITHDRAWAL = rx("^(?:oh |ok |okay |actually,? |ah,? )?(?:never ?mind|nvm|scratch that|ignore (?:that|this|my|me)|disregard|please (?:ignore|disregard)|sorted\\b|all (?:good|sorted|set)(?: now)?\\b|no longer needed|already (?:sorted|handled|resolved))")

        private const val STUCK = "(?:blocked|blocking|stuck|can't (?:proceed|continue|move|merge|ship|deploy|release)|cannot (?:proceed|continue|move|merge|ship|deploy|release)|unable to (?:proceed|continue|merge|ship|deploy|release)|holding (?:us |me )?up)"
        private val BLOCKED = rx("\\b$STUCK\\b|\\bwaiting (?:on|for) (?:your?\\b|@)")
        private val NOT_BLOCKED = rx("\\b(?:not|no longer|isn't|aren't|wasn't|never|won't be|not currently|nothing is|nothing)\\s+(?:be(?:ing)? )?(?:blocked|blocking|stuck)\\b|\\bnon-?blocking\\b|\\bunblocked\\b|\\bif (?:you're|we're|i'm|you are|we are|i am) (?:blocked|stuck)\\b")
        private val BLOCKED_ON = rx("\\b(?:blocked|stuck|waiting) (?:on|by|for|until)\\b")
        private val BLOCKED_ON_YOU = rx("\\b(?:blocked|stuck|waiting|wait) (?:on|by|for) (?:you\\b|your\\b)|\\byou(?:'re| are) (?:blocking|holding)\\b")
        private val DUE = rx("\\b(?:due|deadline)\\b")

        private val STRONG_DECISION = rx("\\b(?:we|i|they|team)(?:'ve| have|'d| had)? (?:just |now |finally )?decided\\b|^decided\\b|\\bdecision(?: is|:| was made| made)|\\bfinal (?:call|decision)\\b|\\bit's (?:decided|official|final)\\b")
        private val WEAK_DECISION = rx("\\b(?:we're|we are|we'll be|we will be) going (?:with|ahead)\\b|\\bwe(?:'ve| have)? agreed\\b|^agreed (?:to|on|that)\\b|\\b(?:has|have) been approved\\b|\\b(?:was|is|got) approved\\b|\\bsigned off on\\b|\\blet's go with\\b|\\bwe(?:'ll| will) go with\\b")
        private val UNDECIDED = rx("\\b(?:not (?:yet )?decided|haven't decided|hasn't (?:been )?decided|have not decided|no decision|undecided|to be decided|tbd|need(?:s)? (?:a decision|to decide|to be decided)|pending (?:a )?decision|before we decide|not (?:been |yet )*approved|once approved|to be approved|when approved|if approved|decision pending)\\b")
        private val REVERSAL = rx("\\b(?:changed (?:our|my|their) minds?|scratch that|not going (?:with|ahead)|no longer going (?:with|ahead)|(?:decision|plan) (?:is |was |has been )?(?:reversed|withdrawn|on hold|cancell?ed)|revers(?:ed|ing) (?:that|the|our) decision|we're not doing (?:that|this))\\b")
        private val PROPOSAL = rx("\\b(?:propos(?:e|es|ed|al|als|ing)|rfc|what if we|should we|how about we|(?:i|i'd|i would|we) suggest|suggestion|thinking (?:of|about)|we could|design (?:doc|draft|review)|draft (?:design|proposal|spec)|let's consider)\\b")
        private val CHANGE = rx("\\b(?:deployed|rolled (?:out|back)|rolling (?:out|back)|rollback|released|shipped|merged|migrat(?:ed|ing|ion)|deprecat(?:ed|ing)|removed|renamed|switched|switching|moved to|moving to|changed|reverted|reverting|disabled|enabled|upgraded|downgraded|bumped|breaking change|schema change|is (?:now )?(?:live|down|back up)|postponed|rescheduled|delayed|cancell?ed|(?:code|deploy) freeze)\\b")
        private val NOT_CHANGE = rx("\\b(?:not|never|n't|hasn't been|haven't been|nothing) (?:yet )?(?:been )?(?:deployed|released|shipped|merged|migrated|changed|enabled|disabled|moved)\\b|\\bnothing (?:has )?changed\\b|\\bonce (?:it's |it is )?(?:deployed|released|merged)\\b|\\bcan't be merged\\b")
        private val ACK = rx("^\\W*(?:ok|okay|k|thanks?|thank you|thx|ty|cool|nice|great|perfect|sounds good|sgtm|lgtm|\\+1|got it|will do|done|yep|yup|yes|no|nope|sure|lol|haha|np|no (?:problem|worries)|congrats|congratulations|welcome|good morning|good night|morning|hi|hello|hey|awesome|love it|agreed|same|noted|ack)\\b")
    }
}
