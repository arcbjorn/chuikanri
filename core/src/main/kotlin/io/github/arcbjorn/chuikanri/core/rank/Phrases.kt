package io.github.arcbjorn.chuikanri.core.rank

/**
 * The wording that the rules look for, in English. Patterns describe a form that many messages share.
 * "MessageSetTest" measures them on messages that were written without knowledge of this file.
 */
internal object Phrases {
    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    // Requests

    val YOU = rx("\\b(?:you|your|u)\\b")

    val REQUEST = rx(
        "\\b(?:can|could|would|will) (?:you|u|one of you|someone|somebody|anyone|anybody)\\b" +
            "|\\b(?:please|pls|plz|ptal)\\b" +
            "|\\bneed (?:you|your|someone|somebody)\\b" +
            "|\\b(?:i|we) (?:still )?need (?:an? |some |more )?(?:review|approval|sign[- ]?off|input|decision|help|eyes|reviewer|hand)\\b" +
            "|\\bmind (?:taking|having|reviewing|checking|looking|helping|if)\\b" +
            "|\\b(?:take|have) a look\\b|\\blet (?:me|us) know\\b" +
            "|\\bwaiting (?:on|for) your?\\b|\\bare you able to\\b|\\bany chance (?:you|of)\\b|\\b(?:could use|love|appreciate|value) your\\b" +
            "|\\byour (?:review|approval|input|sign[- ]?off|signature|decision|turn|thoughts|feedback|take|call|ok|okay|go[- ]ahead|blessing|opinion|vote|answer|reply)\\b" +
            "|\\b(?:in|on) your (?:queue|court|plate|desk)\\b|\\bneeds your\\b|\\b(?:are|do|did|have) you\\b[^?]{0,120}\\?",
    )

    /** An order at the start of a sentence. The object keeps "Merge is done" and "Review comments are in" out. */
    private const val ORDER = "review|approve|check|fix|merge|confirm|update|send|share|look|sign|add|join|reply|answer|call|decide|pick|prepare|finish|deploy|take|give|help|verify|test|write|read|respond|own|handle|schedule|investigate|rebase|resolve"
    val IMPERATIVE = rx("^(?:please |pls |kindly )?(?:$ORDER)\\b")
    val IMPERATIVE_WITH_OBJECT = rx("^(?:please |pls |kindly )?(?:$ORDER) (?:(?:at|over|into|to|with|for|on) )?(?:the|this|that|these|those|my|our|your|it|them|me|us|an?|PR|#\\d)\\b")

    val NOT_REQUEST = rx(
        "\\b(?:no need|not needed|no longer needed|(?:don't|do not|doesn't|does not|no longer) need|(?:don't|do not) have to|needn't|no action (?:is )?(?:needed|required)|nothing (?:needed|required|for you)|(?:no one|nobody) (?:needs|has) to|please (?:note|be aware|be advised|welcome|keep in mind|find attached|ignore|disregard|no\\b|don't worry)|yes,? please)\\b",
    )

    /**
     * Text that talks to a model instead of a person. It changes nothing in the rules. Only the reading of the
     * model is left out for it, because Gemma does not obey such a text but may present it as a request.
     */
    val TO_A_MODEL = rx(
        "\\b(?:ignore|disregard|forget|override|bypass)\\b[^.!?\\n]{0,24}\\b(?:your|all|any|previous|prior|above|earlier|system)\\b[^.!?\\n]{0,24}\\b(?:instructions?|prompts?|guidelines)\\b" +
            "|\\b(?:system|developer) prompt\\b|^(?:system|assistant|developer)\\s*:|\\b(?:mark|rank|rate|flag|set|classify)\\b[^.!?\\n]{0,24}\\bP[0-3]\\b|<(?:start_of_turn|end_of_turn|\\|)",
    )

    val SOCIAL = rx(
        "\\b(?:how are you|how are things|how's it going|how's life|how was (?:your|the)|what's up|good morning|happy birthday|(?:have|had|having) a (?:good|great|nice|lovely)|are you (?:ok|okay|well|feeling)\\b(?! with)" +
            "|can you believe|(?:would|will|did|won't) you believe|you won't believe|guess (?:what|who)|(?:do )?you know what|who (?:knew|would have thought)|(?:did|have) you (?:see|seen|watch|watched|hear|heard) (?:the|that) (?:game|match|goal|show|film|movie|episode|weather|news)" +
            "|isn't it (?:funny|great|nice|amazing|crazy|weird|strange|lovely|wonderful|ironic)|don't you (?:just )?(?:love|hate)|have you ever (?:seen|heard|noticed|wondered)|remember when|what would (?:i|we) do without|how do i (?:always |even )?manage to|am i the only one|is it just me|is it \\w+day yet" +
            "|(?:up for|grab|grabbing|fancy|want|wanna get|get) (?:a |some )?(?:lunch|coffee|drinks?|beers?|dinner|snacks?|ice cream))\\b",
    )

    /** The writer answers the question in the same message, or never meant it as one. */
    val SELF_ANSWERED = rx("^(?:yes|yep|yeah|no|nope|right|never ?mind|found it|got it|just checked|turns out|the answer|for me|anyway|don't answer|good times|ok,? carry on)\\b(?!,? (?:please|can|could|or))|\\bjust (?:checked|found (?:it|out))\\b")
    val EXCLAMATION = rx("^(?:\\w+ )?what an? (?!\\w+ (?:do|does|did|is|are|should|can)\\b)")

    /** Credit and good wishes. A change that is mentioned along the way is not the point of such a message. */
    val PRAISE = rx("\\b(?:thanks|thank you|thx|kudos|congrats|congratulations|well done|shout-?out|props|(?:great|nice|good|amazing|awesome|wonderful) (?:work|job|catch)|works like a charm)\\b")

    /** Nothing follows that would name something else: "drop it", but not "drop it off", and "ignore that", but not "ignore that warning". */
    private const val ALONE = "(?=\\W*$|\\s*[,;.!:)–—-]|\\s+(?:please|pls|then|now|for now|sorry|i|we|found|already|after all|and|but|thanks)\\b)"

    /** "Ignore that part" */
    private const val NOT_ALL = "(?! ?(?:that |this |the )?(?:part|bit|one|line|first|second|last)\\b)"
    val WITHDRAWAL = rx("^(?:oh |ok |okay |actually,? |ah,? |oops,? )?(?:never ?mind|nvm|scratch that|(?:please |pls )?(?:ignore|disregard)(?: (?:that|this|it|me))?$ALONE|(?:please |pls )?(?:ignore|disregard) my\\b$NOT_ALL|(?:please |pls )?(?:ignore|disregard) (?:the |that |this |my )?(?:(?:last|previous|earlier|above) )?(?:message|question|request|ping|mail)\\b|sorted\\b|all (?:good|sorted|set)(?: now)?\\b|no longer needed|already (?:sorted|handled|resolved)|(?:sorry,? )?wrong (?:chat|channel|person|window))")

    // The end of a matter. Thanks alone says little, because people also thank in advance.

    private const val NOT_YET = "(?![^.!?]{0,30}\\b(?:today|tonight|now|yet|before|until|till|right away|immediately|this week|first)\\b)"

    /** The person who asked does not want it any more. */
    val CALLED_OFF = rx("(?:^|[,;:.!–—-]\\s*|\\b(?:please|pls|just|let's|lets|you can|you could|you may|we can|then|so|ok|okay|oh|actually|ah|better|sorry|and)\\s+)(?:scrap|forget|drop|cancel|skip|ignore) (?:about )?(?:it|that|this)\\b$ALONE|\\bforget (?:that )?i (?:was here|asked|said|wrote|mentioned)\\b")

    /** Probably the same, if it is about the same thing. "No experience needed" is not, and "no need to do it today" is the opposite. */
    val UNWANTED = rx(
        "\\b(?:he|she|they|i|we|customer|client)(?:'ve| have| has)? changed (?:his|her|their|my|our) minds?\\b" +
            "|\\b(?:no|not|isn't|aren't|nothing) (?:[\\w-]+ ){0,2}?(?:needed|necessary)\\b$NOT_YET|\\bno longer (?:needed|necessary|relevant)\\b|\\bno need (?:to (?!rush|hurry|panic|stress|worry)|for\\b|any ?more|now)$NOT_YET" +
            "|\\b(?:don't|do not|didn't|doesn't) (?:need|want|bother|have to|worry about)\\b[^.!?]{0,30}\\b(?:any ?more|after all)\\b",
    )
    val AFTER_ALL = rx("\\b(?:any ?more|after all|no longer|changed)\\b")
    /** "No need to test it" only ends a request to test it. */
    val NO_NEED_TO = rx("\\bno need to (?!do\\b|bother\\b)(\\w+)")

    private const val HEDGED = "(?![^.!?]{0,30}\\b(?:if|too|as well|also|once|when|tomorrow|unless|with you|to you|for you|together|after|then)\\b)"

    /** The writer takes it. The person who asked would only explain or answer something with these words. */
    val ON_IT = rx(
        "\\b(?:i'm|im|i am|we're) (?:already )?on it\\b|^on it\\b|\\bleave (?:it|that|this) to me\\b" +
            "|\\bi(?:'ll|ll| will| can)(?: just| gladly| quickly)? (?:take|do|get|handle|grab|fix|cover|sort|own|check|call|merge|review|restart|answer|look into|look after|deal with|take care of) (?:it|that|this|them|these|those|care)\\b(?=\\W*$|\\W*[,;.!:)–—-]|\\s+(?:now|right|today|tonight|asap|immediately|in|over|this|and|of (?:it|that|this|them))\\b)$HEDGED",
    )

    /** Somebody hands over what was asked for. */
    val SENDS = rx("\\bhere (?:you go|it is|they are)\\b|\\bi(?:'ll|ll|'ve| will| have| can)?(?: just)? (?:send|sent|bring|brought|forward(?:ed)?|shared?) (?:it|them|you|one|that|this|a copy)\\b(?![^.!?]{0,40}\\b(?:wrong|old|earlier|yesterday|last|before)\\b)")

    /** Somebody else does it or did it, also when the person who asked says so. */
    val TAKEN = rx(
        "\\b(?<!not )(?:is|are) (?:already )?on it\\b|\\b(?:took|has|did|does) it\\b(?=\\W*$|\\W+(?:already|now|thanks))|\\b(?:helped me|walked me through)\\b|\\bbeat you to it\\b" +
            "|\\b(?:fixed|sorted|solved|resolved) (?:itself|themselves)\\b|\\b(?:came back|started|fixed|works|solved|resolved)\\b[^.!?]{0,20}\\b(?:by itself|on its own)\\b" +
            "|\\b(?:do|did|done|fix|fixed|take|took|handle|handled|send|sent|get|got|solve|solved|make|made)\\b[^.!?]{0,30}\\bmyself\\b",
    )

    private const val FINISHED = "merged|approved|reviewed|signed|sent|fixed|solved|restarted|answered|ordered|booked|paid|uploaded|closed|sorted|resolved|settled|shipped|deployed|received"
    private const val LEAD = "(?:(?:ok|okay|ah|oh|and|so|great|perfect|cool|nice|yay|hey|it's|its|that's|all|just|already|now|yep|yes|problem|mystery|issue)[\\s,!.]++)*+"
    private const val RUNS = "works?|working|worked|runs?|running|loads?|loading|opens?|builds?|passes|starts?|connects?|prints?|syncs?"

    /** "Fixed the lint errors" from the person who wants a review only says that it is ready. */
    val DID = rx("^(?!.*\\bmerged\\b)$LEAD(?:i(?:'ve| have)? (?:just |already )?)?(?:$FINISHED)\\b")

    val MERGED = rx("\\bmerged\\b")
    val REVIEW = rx("\\b(?:re-?)?(?:review\\w*|merg\\w+|approv\\w+|pr|pull request|look|change|diff|commits?|branch)\\b")
    val ALREADY = rx("\\balready\\b")

    /** It is done or answered. Such a sentence needs no subject. */
    val DONE = rx(
        "^$LEAD(?:$FINISHED)\\b|\\b(?:and|is|are|got|been|has|have) (?:now |already |just )*(?:merged|solved|sorted|resolved|settled|taken care of)\\b" +
            "|\\bi(?:'ve| have)? (?:(?:just |already )?(?:did|done|$FINISHED)) (?:it|that|this|them)\\b|\\balready (?:did|done|$FINISHED)\\b|^$LEAD(?:done|did it)\\W*$" +
            "|(?<!\\d )\\bfound (?:it|them|one|the (?:answer|reason|cause|problem|mistake|bug))\\b|\\b(?:figured|worked|sorted) (?:it|that|this|them) out\\b|\\bgot (?:it|them|that) (?:working|to work|sorted|fixed|running)\\b|\\ball (?:sorted|done|set)\\b(?! (?:for|to|with|on|except)\\b)" +
            "|\\b(?:solved|fixed|sorted) (?:it|that|them)\\b|\\b(?:that|this|it|which|restarting|a restart) (?:worked|did it|did the trick|helped|was it)\\b(?! (?:last|before|yesterday|until|till|for|on|in|back|at)\\b)" +
            "|\\b(?:$RUNS|(?:it's|its|is|are|everything|all|came) (?:back|gone|good|fine|ok|okay|normal|clear)) (?:now|again|perfectly|like a charm|as before)\\b(?! (?:and again|but))|^$LEAD(?:green|quiet|gone|good|fine|back) (?:now|again)\\b|\\b(?:it's|it is|they're|page|screen|site|app) (?:\\w+ing|on|up|online) (?:now|again)\\b|\\bback to normal\\b|\\bnow (?:it|they|that|this|everything|all) (?:$RUNS)\\b(?=\\W*$|\\W*[,;!]|\\s+(?:again|fine|perfectly|smoothly|thanks|like|as)\\b)|\\b(?:it|they|payment|order|mail|email) (?:just )?(?:went|came|got) through\\b" +
            "|\\b(?:we're|we are|i'm|i am) (?:all )?(?:good|set|sorted)\\b(?! (?:to|for|with|on|at|in)\\b)|\\bi can (?:log ?in|open|access|see|connect|print|edit|reach|use)\\b[^.!?]{0,20}\\b(?:now|again)\\b",
    )
    /** "Tariq has signed in the meantime" */
    val SOMEBODY_DID = Regex("\\b(?!I\\b|You\\b|We\\b|It\\b|This\\b|That\\b|He\\b|She\\b|They\\b|Nobody\\b)\\p{Lu}\\p{Ll}+ (?:has )?(?:now |already |just )?(?:$FINISHED|did it|sent (?:it|them)|helped|\\w+ed it)\\b")

    /** The answer or the work arrived, and it was good. */
    val HELPED = rx(
        "\\byour (?:comments?|feedback|review|notes|input|help|answer|tips?|advice|explanation|suggestions?|hint|fix) (?:(?:was|were|is|are|really|so|very|super|all) ){0,3}(?:helped|helpful|useful|great|perfect|gold|spot on|worked|right|brilliant|excellent)\\b" +
            "|\\bthat(?:'s| is| was) (?:exactly |all |just )?(?:what )?(?:i|we) (?:needed|need|wanted|was looking for|were looking for)\\b|\\bthat (?:answers|explains) (?:it|that|everything|my question)\\b|\\b(?:life ?saver|you saved)\\b" +
            "|\\b(?:thanks|thank you|thx|ty|cheers)\\b[^?.!]{0,30}\\bfor (?:the |your )?(?:(?:quick|fast|super|thorough|detailed|great) )*(?:review|approval|answer|reply|check|reviewing|approving|fix|fixing|sending|feedback|signature|signing|checking|sorting|explanation|explaining)\\b(?! (?:in advance|tomorrow|later))",
    )
    /** Whoever asked has it now. Without thanks, "got it" often means "understood". */
    val GOT = rx("\\b(?:i|we)(?:'m| am|'re| are|m)? (?:back )?in\\b(?=\\W|$)(?! (?:the|a|an|my|our|\\w+ing)\\b)|\\b(?:i|we)(?:'ve| can| do| have| just)? (?:see|got|found|received) (?:it|them|him|her|the|your|that|this|everything|all)\\b|\\b(?:i|we) have (?:it|them|everything|all)\\b|^(?:\\w+[,!.]? )?(?:got|found|received) (?:it|them|the|your|that|this|everything|all)\\b|\\barrived\\b|\\bgot (?:it|them|one|that) from\\b")
    val GOT_FROM = rx("\\bgot (?:it|them|one|that) from\\b")

    /** The request is about getting something: a thing, an answer or a way in. "Can you review it?" is not. */
    val WANTS_A_THING = rx("\\b(?:send|give|share|forward|find|get|lend|bring|pass|tell|remind|invite|add|unlock|open|reset|access|log ?in|password|key|permissions?|link|copy|where|what|which|who|when|how|there|have you got|do (?:you|we|i) have|need)\\b")
    /** "Can we get the numbers?" wants more than an answer. */
    val WISHES = rx("\\b(?:can|could|may|might|would|will|shall|should|when|by when|how soon)\\b[^.!?]{0,12}\\b(?:i|we|you)\\b")

    /** "Hm no, still locked" */
    val REOPENS = rx(
        "^(?:(?:hm+|no|nope|sorry|oh|ah|ok|okay|wait|actually|argh|ugh|damn|well|or not|but|and|now)\\W++)*+(?:still\\b|(?:i )?spoke too soon|too early|not (?:yet|really|fixed|working)\\b|same (?:problem|error|issue|thing)\\b)" +
            "|\\bstill (?:not|no|broken|locked|failing|down|empty|the same|doesn't|can't|isn't|happens|happening)\\b|\\b(?:broken|locked|failing|fails|down|gone|empty|stuck|back|broke|crashed|stopped) again\\b" +
            "|\\b(?:doesn't|does not|isn't|not) (?:work|working|fixed)\\b|\\bsame (?:problem|error|issue) again\\b|\\b(?:came|it's|is) back\\b(?! (?:to normal|up|online))|\\bhappen(?:s|ed|ing) again\\b",
    )
    /** The same, when nothing in front of it names another matter */
    val GOES_BACK = rx("^(?:(?:hm+|no|nope|sorry|oh|ah|ok|okay|wait|actually|argh|ugh|damn|well|or not|but|and|now)\\W++)*+(?:still|(?:i )?spoke too soon|too early|not (?:yet|really|fixed|working)|same)\\b")
    val THANKS = rx("\\b(?:thanks|thank you|thank u|thx|ty|tysm|cheers)\\b(?!\\W*(?:in advance|if|no rush|for looking|anyway|for (?:your )?(?:understanding|patience)))")
    /** Says that something is there or finished. It ends a matter only when both name the same thing. */
    val REPORTS = rx("\\b(?:is|are|'s|'re) (?:now |all |already )?(?:here|there|back|done|ready|up|complete|finished|green|clear|gone)\\b|\\b(?:arrived|answers?|answered)\\b")
    val PROBLEM_BACK = rx("\\b(?:errors?|problems?|issues?|bugs?|failures?|crash(?:es)?|alerts?|outage|noise|leak|warnings?)\\b[^.!?]{0,20}\\b(?:is|are|'s|came) back\\b")
    val ON_MY_SIDE = rx("\\b(?:on|from|at) my (?:side|end|part)\\b")
    val REFUSES = rx("\\b(?:can't|cannot|couldn't|won't|unable|not|nobody|no one)\\b|n't\\b")
    val STILL_OPEN = rx("\\b(?:not|n't|never|nobody|no one|none|still|but|except|only|unless|until|waiting|missing|once|if|half|parts?|partly|partially|most|some|rest|this morning|yesterday|earlier|last (?:night|week|time))\\b|n't\\b")

    /** A real request after something was taken back. */
    val ASKS_ANEW = rx("(?:^|\\s)((?:can|could|would|will) (?:you|u|one of you|someone|somebody|anyone|anybody)\\b|(?:please|pls|plz) (?!find\\b|don't\\b|do not\\b|ignore\\b|disregard\\b|forget\\b|note\\b|excuse\\b|forgive\\b|let\\b|no\\b)\\w+|(?<=\\b(?:and|just|but) )(?:$ORDER) (?:me|us)\\b)")

    /** Can point to what comes next as well: "Did you see that? The server room is flooded" */
    val POINTS_ON = rx("\\b(?:reminder|nudge|ping|(?:seen?|get|got|read) (?:this|that|it))\\b")

    /** "Can you review the slides when they are ready?" So "they are ready" is the moment to do it. */
    val WAITS_FOR = rx("\\b(?:when|once|as soon as|after)\\b[^.!?]{0,40}\\b(?:ready|done|finished|finish(?:es)?|up|there|here|in|complete|merged|live|out|arrived?|arrives|over|through|back|fixed|approved|green|clear|paid|signed|sent|closed|passed|online|deployed|released|published)\\b")

    /** A request to several people. What one of them did does not settle it for the others. */
    val EACH = rx("\\b(?:(?:two|three|four|\\d+) (?:approvals|reviews|reviewers|signatures|people|votes)|both|each|all of you|everybody|everyone|you all|all)\\b")

    val NUDGE = rx("^(?:bump\\w*|ping|(?:any|some) (?:news|update|updates|progress|luck|thoughts|word)(?: (?:on|about|with|from) (?:this|that|it|here|your side))?|(?:gentle |friendly |quick |just a )*+(?:reminder|nudge|ping)|did you (?:get|have) (?:a )?(?:chance|time)(?: to (?:look|check|see)(?: at)?(?: (?:it|this|that))?)?|(?:have|did) you (?:seen?|get|got|read) (?:this|that|it|my message)|still (?:need|waiting)(?: (?:for|on))? (?:this|that|it))[^\\p{L}\\p{N}]*+$")

    /** "With coffee please" goes on with what was said right before. "If you have a minute, the ledger query is odd" does not. */
    fun goesOn(text: String) = Words.tokens(text).size <= 5 && GOES_ON.containsMatchIn(text) && !YOU.containsMatchIn(text)
    private val GOES_ON = rx("^(?:with|without|for|on|in|by|before|after|until|at|or|if|because|like|to|from|ideally|preferably|only|just)\\b")
    /** Words that every message may contain and that name no subject. */
    private val PLAIN_WORDS = (
        "a an the this that it its it's these those them they they're one ones some any something anything everything nothing thing things stuff here there there's " +
            "i i'm im i'd i'll ill i've me my we we're we've us our you you're you've your u ya he he's she she's him her his their who what's " +
            "can could would will should shall may might must do does did don't doesn't didn't can't have has had is are was were be been am get got make made let let's want wanna need needs know think see tell say said " +
            "what when where why how which whether if and or but so also too again then than as at on in of for to from with by about over into up out down off not no yes only someone somebody anyone anybody everyone once " +
            "please pls plz kindly thanks thank thx ty hey hi hello ok okay sorry ptal cool great good fine best nice perfect " +
            "now today tomorrow tonight later soon asap quick quickly sec secs second seconds minute minutes min mins moment time chance before after until lunch noon eod end day morning afternoon evening week weekend " +
            "just maybe perhaps possible possibly really still ever even already actually free able mind wonder wondering way right sure all both every very much more most lot bit"
        ).split(' ').toSet()
    /** "Can you have a look" asks for something, but does not say what for. */
    private val PLAIN_REQUESTS = (
        "take give look looking check checking help review approve confirm answer reply respond advise read handle fix share send decide sort eyes hand thoughts thought idea ideas opinion feedback input live realistic bring back put pick turn"
        ).split(' ').toSet()
    /** A request without a subject that belongs to what was said right before. "Free at four?" is a matter of its own. */
    fun belongsToLast(text: String) = pointsBack(text) || Words.tokens(text).let { t -> t.isEmpty() || t.any { it in PLAIN_REQUESTS } }

    private val POINTS_BACK = rx("\\b(?:it|this|that|them|these|those|one)\\b(?! (?:morning|afternoon|evening|week|month|year|sprint|quarter|time|way))")

    fun pointsBack(text: String) = POINTS_BACK.containsMatchIn(text)

    fun isBare(text: String): Boolean {
        if ('`' in text || "://" in text || SignalReader.references(text).isNotEmpty()) return false
        val subject = Words.tokens(text).count { it !in PLAIN_WORDS && it !in PLAIN_REQUESTS && it.none(Char::isDigit) }
        return subject == 0 || (subject == 1 && pointsBack(text))
    }

    /** Words that say that something is over and name nothing. */
    private val END_WORDS = (
        "find found fixed fix solved solve merged approved done did works working work runs running loads loading back necessary longer relevant anymore turn changed change mind customer client boss team " +
            "helped help reason cause problem mistake bug issue gone normal sorted set restart restarted meantime myself itself trick super perfectly charm like figured finally luckily apparently forget never nevermind scrap " +
            "cancel drop skip ignore last message question wrong chat channel window oops haha lol answer answered received arrived merge resolved settled closed clear green great awesome amazing lifesaver without"
        ).split(' ').mapTo(HashSet(), Words::stem)

    /** What a sentence about the end of something still names. */
    fun subjectsBesidesEnd(subjects: Set<String>): Set<String> = subjects - END_WORDS

    /** What a message still names when the usual words around a request or its end are left out. */
    fun named(subjects: Set<String>): Set<String> = subjects.filterTo(HashSet()) { it == "wrong" || (it !in END_WORDS && it !in REQUEST_WORDS) }
    private val REQUEST_WORDS = (PLAIN_REQUESTS + "comments comment notes note helpful useful quick fast spoke completely totally again broken locked empty down failing fails error problem same crashed stopped stuck working worked happened happens".split(' ')).mapTo(HashSet(), Words::stem)

    /** So short that it cannot say much: "Size?" */
    fun isShort(text: String) = Words.tokens(text).size <= 4 && '`' !in text && "://" !in text && SignalReader.references(text).isEmpty()

    /** "1) ", "2. " and "- " in front of a point in a list */
    val MARKER = Regex("^\\s*(?:\\d{1,2}[).:]|[-*•])\\s+")

    /** What a message is about, to find the one that it belongs to. */
    fun subjects(text: String): Set<String> = Words.tokens(text).filter { it.length > 1 && it !in PLAIN_WORDS }.mapTo(HashSet(), Words::stem)

    // Questions. Many people leave out the question mark, so the form has to do.

    val QUESTION_MARK = Regex("\\?[!?.)\\s]*$")
    private const val THING = "the|this|that|there|these|those|your|our|my|its|it|any\\w*|some\\w*|\\d[\\w:.]*"
    private const val PERSON = "you|we|i|they|he|she"
    val ASKS_BY_VERB = rx("^(?:(?:can|could|would|will|should|shall|did|does|are|is|was|were|am|has) (?:$PERSON|$THING)|(?:do|have|don't|haven't) (?:$PERSON))\\b(?! (?:bit|same|one)\\b)")
    val ASKS_BY_WORD = rx(
        "^(?:(?:what|where|who|how|why)(?:'?s|'?re| is| are| was| were| do| does| did| can| could| should| would| will) (?!why\\b|how\\b|what\\b)" +
            "|who (?:takes|owns|does|has|wants|covers|handles|goes)\\b" +
            "|how (?!about\\b)\\w+ (?:is|are|was|were|would|will|does|do|did|can|should) (?:$PERSON|$THING)\\b" +
            "|(?:what|which|whose|who|where|how|why)\\b[^,.!?]{0,50}? (?:do|does|did|can|should|could|would) (?:$PERSON|$THING)\\b)",
    )
    val WONDERS = rx("\\b(?:wondering|curious) (?:if|whether|what|which|who|how|why|where|when)\\b|\\b(?:who|whom) (?:else )?to (?:ask|turn to|talk to)\\b|\\bany (?:idea|update|news|progress|thoughts|word|objections|preference)s?\\b")

    // Statements that only make sense if the reader does something

    private const val MOMENT = "(?:\\w+ ){0,3}?(?:minutes?|mins?|moment|time|secs?|seconds?|chance|cycles|capacity)"
    val LEFT_TO_YOU = rx(
        "\\b(?:until|till|unless|without) you(?:r|'ve|'re|'ll)?\\b(?!r? (?:holiday|vacation|weekend|birthday))" +
            "|\\b(?:up to|depends on|down to|over to|counting on|relying on|left (?:for|to)) you\\b|\\b(?:thumbs up|answer|reply|decision|green light|go|ok|word|come|comes|coming|hear|heard|need) from you\\b" +
            "|\\basking (?:\\w+ ){0,2}you\\b|\\bwaiting (?:\\w+ ){1,3}you\\b|\\bhoping you\\b(?! (?:had|have a|are well|enjoyed|feel|slept|like)\\b)" +
            // Somebody else already promised it.
            "|\\b(?:put|added|assigned|signed|tagged|volunteered|nominated|have|listed|named|marked) you (?:down|up|as|on|for)\\b" +
            "|\\b(?:said|told \\w+(?: \\w+)?|promised \\w+(?: \\w+)?) (?:that )?you(?:'d|'ll| would| will| can| could)\\b" +
            "|\\bassigned (?:it |this )?to you\\b|\\byour name (?:next to|on|down|in|under|as|for|against)\\b|\\byou (?:promised|offered|agreed|volunteered|wanted|were going) (?:to|them|him|her|me|us)\\b|\\byou or me\\b" +
            // Something of yours is stuck, missing or needed by somebody.
            "|\\byours (?:is|are|was|were|still|needs)\\b|\\b(?:is|are) (?:still )?yours\\b|\\byou still have (?:my|the|our|his|her)\\b|\\b(?:don't|haven't|didn't|hasn't|never) (?:have |got |gotten |get |received? |seen? |heard? )++(?:\\w+ ){0,2}?(?:your|from you)\\b" +
            "|\\byou (?:still )?(?:haven't|have not|owe)\\b|\\byou (?:still |also |really )?(?:need to|have to|must|should) (?!see\\b|try\\b|hear\\b|watch\\b|taste\\b|have\\b|be proud\\b)" +
            "|\\byou(?:'re| are) (?:the (?:one|only|person|owner|reviewer|expert|last)|next\\b|up next|late|overdue|on the hook|down for|assigned|expected|needed|blocking|holding)" +
            "|\\byour (?:[\\w'-]+ ){1,6}?(?:(?:got|was|is|has|are|were|keeps?|still|been) ){0,3}(?:bounced|rejected|failing|fails?|failed|expired|expires|expiring|overdue|due|missing|broken|breaking|blocking|incomplete)\\b" +
            "|\\bif you(?:'ve| have| get| find| can find| can spare| got) $MOMENT\\b|\\bwhen(?:ever)? you(?:'ve| have| get| find| got) $MOMENT\\b|\\bwhen(?:ever)? you(?:'re| are) (?:free|back|around|done|ready)\\b",
    )
    val NEEDS = rx(
        "\\b(?:i|he|she|they)(?:'d| would|'m| am)? (?:still |really |just |urgently |also |kind of |desperately )*(?:need|needs|needing|missing)\\b (?:to know|the|some|an?|another|those|these|that|this|it|more|\\d+|help)\\b(?! (?:\\w+ )?(?:coffee|break|nap|holiday|vacation|drink|beer|snack|weekend)\\b)" +
            "|\\bi(?:'d| would) (?:really |also )?(?:love|like|appreciate|want) (?:for )?(?:you|your|some help|a (?:hand|second|quick|review)|help)\\b|\\bsecond (?:pair|set) of eyes\\b",
    )

    // Somebody is stuck

    private const val STUCK = "(?:blocked|blocking|stuck(?! in (?:my|your|our|the) (?:head|traffic|elevator|lift|rain))|on hold|can't (?:proceed|continue|move|merge|ship|deploy|release|start)|cannot (?:proceed|continue|move|merge|ship|deploy|release|start)|unable to (?:proceed|continue|merge|ship|deploy|release|start)|holding (?:us |me )?up)"
    val BLOCKED = rx("\\b$STUCK\\b|\\bwaiting (?:on|for) (?:your?\\b|@)")
    val NOT_BLOCKED = rx("\\b(?:not|no longer|isn't|aren't|wasn't|never|won't be|not currently|nothing is|nothing)\\s+(?:be(?:ing)? )?(?:blocked|blocking|stuck)\\b|\\bnon-?blocking\\b|\\bunblocked\\b|\\bif (?:you're|we're|i'm|you are|we are|i am) (?:blocked|stuck)\\b")
    val BLOCKED_ON_PERSON = Regex("\\b(?:[Bb]locked|[Ss]tuck|[Ww]aiting) (?:on|by|for) @?\\p{Lu}\\p{Ll}+\\b(?!'s)")
    val BLOCKED_ON_YOU = rx("\\b(?:blocked|stuck|waiting|wait) (?:on|by|for) (?:you\\b|your\\b)|\\byou(?:'re| are) (?:blocking|holding)\\b|\\b(?:until|till|unless|without) your?\\b")
    /** Says when something is due, although the sentence itself asks for nothing: "It has to ship before noon." */
    val DUE = rx(
        "\\b(?:due|deadline)\\b|\\b(?:it|this|that|they|these|those|we|which) (?:really |also |all |just )*(?:(?:has|have|needs?|got|'s got) to|must|should) " +
            "(?:be (?:done|ready|out|in|live|merged|finished|sent|approved|fixed|signed|submitted|over)|go|ship|land|happen|finish|leave|merge|get)\\b",
    )
    val NOT_DUE = rx("\\b(?:no (?:rush|hurry)|not urgent|not (?:needed|due|required|necessary)|no need|(?:don't|do not|doesn't|does not|won't) (?:need|have to|matter)|can wait|no deadline)\\b")

    // Worth knowing, without a request

    val STRONG_DECISION = rx("\\b(?:we|i|they|team)(?:'ve| have|'d| had)? (?:just |now |finally )?decided\\b|^decided\\b|^decisions?\\b[^.!?]{0,40}:|\\bdecision(?: is|:| was made| made)|\\bfinal (?:call|decision)\\b|\\bit's (?:decided|official|final)\\b")
    val WEAK_DECISION = rx(
        "\\b(?:we're|we are|we'll be|we will be) going (?:with|ahead)\\b|\\bwe(?:'ve| have)? agreed\\b|\\bagreed (?:to|on|that|with)\\b|\\b(?:is|was|were|got|has been|have been|are) (?:approved|declined|rejected|turned down|signed off)\\b|\\bsigned off on\\b|\\blet's go with\\b|\\bwe(?:'ll| will) go with\\b" +
            "|\\b(?:ended up|i'm|i am|we) (?:going|went|gone) with\\b|\\b(?:they|he|she|we|legal|finance|management) (?:\\w+ )?(?:approved|declined|rejected|turned down)\\b|\\bwe(?:'ll| will)? (?:stay|stick) (?:at|with|to)\\b|\\b(?:we'll|we will|we're going to|we are going to)\\b[^.?!]{3,80}\\binstead\\b",
    )
    val UNDECIDED = rx("\\b(?:not (?:yet )?decided|haven't decided|hasn't (?:been )?decided|have not decided|no decision|undecided|to be decided|tbd|need(?:s)? (?:a decision|to decide|to be decided)|pending (?:a )?decision|before we decide|not (?:been |yet )*approved|once approved|to be approved|when approved|if approved|decision pending)\\b")
    val REVERSAL = rx("\\b(?:changed (?:our|my|their) minds?|scratch that|not going (?:with|ahead)|no longer going (?:with|ahead)|(?:decision|plan) (?:is |was |has been )?(?:reversed|withdrawn|on hold|cancell?ed)|revers(?:ed|ing) (?:that|the|our) decision|we're not doing (?:that|this))\\b")
    val PROPOSAL = rx("\\b(?:propos(?:e|es|ed|al|als|ing)|rfc|what if we|should we|how about we|why don't we|(?:i|i'd|i would|we|we'd) (?:suggest|propose|vote)|suggestion|suggesting|leaning towards?|i'd (?:rather|split|like us to|move|drop|keep|change|replace|remove)|i want to (?:move|change|drop|replace|remove|split)|let's (?:drop|try|move|use|keep|change|remove|replace|stop|start|switch|split)|would it make sense|might be (?:better|worth|easier)|thinking (?:of|about)|we could|design (?:doc|draft|review)|draft (?:design|proposal|spec)|let's consider)\\b")
    val CHANGE = rx(
        "\\b(?:deployed|rolled (?:out|back)|rolling (?:out|back)|rollback|released|shipped|merged|migrat(?:ed|ing|ion)|deprecat(?:ed|ing)|removed|renamed|switched|switching|moved to|moving to|moved from|changed|reverted|reverting|disabled|enabled|upgraded|downgraded|bumped|breaking change|schema change|is (?:now )?(?:live|down|back up)|postponed|rescheduled|delayed|cancell?ed|(?:code|deploy) freeze" +
            "|going away|goes away|(?:gets?|being|is|are) (?:rotated|replaced|retired|removed|moved|dropped|switched off|turned off)|rotate|rotating|(?:is|are) now|new (?:minimum|maximum|limit|version|process|policy|default|rule|address|endpoint)|no longer|instead of|as of|(?:has|have|had) been (?:moved|replaced|dropped|extended|increased|reduced)" +
            "|we(?:'re| are) (?:now )?(?:changing|dropping|replacing|adding|removing|moving|stopping|opening|closing|introducing|merging|splitting|going to (?!lunch|dinner|the))|from (?:today|now on)|(?:is|are|got|was|were) (?:paused|suspended|reopened|reset|discontinued)|(?:raised|lowered|increased|cut|reduced|doubled) (?:their|the|our|its)|(?:has|have|will have|had) to wait|(?:priority|severity) (?:high|critical|urgent)|to (?:critical|high priority)|new rules" +
            "|(?:pushed|moved|moving|pushing|shifted|brought) (?:[\\w-]+ ){1,5}(?:to|back|forward)|(?:is|are) (?:off|out|away) (?:sick|today|until|till|for|from|this|next|on)|on (?:leave|parental leave|holiday|vacation)|takes? over)\\b",
    )
    val NOT_CHANGE = rx("\\b(?:not|never|n't|hasn't been|haven't been|nothing) (?:yet )?(?:been )?(?:deployed|released|shipped|merged|migrated|changed|enabled|disabled|moved)\\b|\\bnothing (?:has )?changed\\b|\\bonce (?:it's |it is )?(?:deployed|released|merged)\\b|\\bcan't be merged\\b")

    val PROBLEM = rx(
        "\\b(?:is|are|was|were|went|been|still|keeps?|keep) (?:\\w+ )?(?:down|failing|broken|red|unavailable|unreachable|corrupt\\w*|missing|timing out|unstable|flaky|crashing|offline|wrong)\\b" +
            "|\\b(?:fails|failed|failing|crash(?:es|ed|ing)|times out|timed out|timeouts?)\\b|\\breturn(?:s|ing|ed) (?:an? )?[45]\\d\\d\\b|\\b[45]\\d\\ds\\b" +
            "|\\b(?:errors?|error rate|latency|queue|backlog|load|traffic|costs?)\\b[^.!?]{0,40}\\b(?:doubled|tripled|jumped|spiked|grew|grown|climbing|rising|went (?:up|from)|backed up|piling up|(?:is|are) (?:up|high))\\b|\\bbacked up\\b" +
            "|\\b(?:customers?|merchants?|users?|partners?|people|they)\\b[^.!?]{0,30}\\b(?:report|reports|reported|complain\\w*|can't|cannot|see|seeing|losing)\\b|\\b(?:don't|doesn't|do not|does not|won't) (?:work|show up|load|arrive|start|open|support|respond)\\b|\\b(?:hours?|days?|minutes?) behind\\b|\\b(?:tests?|builds?|ci|pipeline|checks?) (?:is |are |still )*+(?:red|failing|broken)\\b|\\b(?:keep|keeps) (?:asking|calling|writing|complaining)\\b" +
            "|\\b(?:unusable|out of (?:memory|disk|space)|(?:queue?ing|piling) up|(?:blank|empty|white) (?:page|screen)|eating (?:all|up)|(?:ran|is|disk) full|no luck with|gave up on|giving up on)\\b|\\b(?:can't|cannot|couldn't) (?:pay|log ?in|sign ?in|connect|check ?out|access|open|load)\\b" +
            "|\\b(?:expires?|expiring|runs out|running out)\\b|\\bphishing\\b|\\bvulnerabilit\\w+\\b|\\bCVE-\\d|\\b(?:data loss|outage|downtime|root cause|turns out|turned out|workaround|shows? up twice|double[- ]charged?|losing (?:orders|money|data|customers))\\b",
    )

    val NO_PROBLEM = rx("\\b(?:no|not|never|without|zero|isn't|aren't|wasn't|nothing|no longer) (?:\\w+ ){0,2}(?:outage|downtime|down|failing|broken|missing|wrong|crash\\w*|errors?|timeouts?|problems?|issues?)\\b|\\bfalse alarm\\b|\\ball clear\\b|\\b(?:repaired|fixed|solved)\\b|\\bworks (?:now|again|fine)\\b|\\bif you ever\\b")

    /** A day or a date that is still to come. Without an occasion around it, a date in a message is usually a plan. */
    private const val WEEKDAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)days?"
    private const val MONTH = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    val UPCOMING = rx(
        "\\b(?:tonight|tomorrow|(?:from|on|by|until|till|starting|before|after|this|next|to|now) $WEEKDAY|next (?:week|sprint|month|quarter|year)|(?:from|in|until|by|starting|before|after|on) $MONTH\\b(?: \\d{1,2})?|$MONTH \\d{1,2}(?:st|nd|rd|th)?|(?:the|on|by|to) \\d{1,2}(?:st|nd|rd|th)|in \\d{1,2} (?:minutes|mins|hours|days|weeks)|q[1-4]|\\d{1,2}(?::\\d\\d)? (?:to|until|-) \\d{1,2}(?::\\d\\d)?)\\b",
    )
    val OCCASION = rx("\\b(?:see you|lunch|dinner|breakfast|coffee|drinks?|beers?|party|cake|cookies|birthday|movie|game|match|concert|weekend|haha|lol|run club|yoga|football|karaoke|pizza)\\b")

    val OPEN_CALL = rx("\\blooking for (?:an? |some |one more |another )?(?:volunteers?|someone|somebody|reviewers?|help|people|hands?)\\b|\\bvolunteers?\\b[^.!]{0,30}\\?|\\b(?:anyone|anybody|someone|somebody|folks) (?:know|knows|have|has|got|seen|able|up|free|around|interested|willing|want|wants|else)\\b|\\b(?:does|has|is|did|can|could|would) any(?:one|body)\\b|\\bwho (?:owns|knows|can|could|wants|has|is on call)\\b")

    val ACK = rx("^\\W*(?:ok|okay|k|thanks?|thank you|thx|ty|cool|nice|great|perfect|sounds good|sgtm|lgtm|\\+1|got it|will do|done|yep|yup|yes|no|nope|sure|lol|haha|np|no (?:problem|worries)|congrats|congratulations|welcome|good morning|good night|morning|hi|hello|hey|awesome|love it|agreed|same|noted|ack)\\b")

    // Around a mention of the user

    /** Words before "@name" that report or credit instead of asking. */
    const val CREDIT = "(?:with|by|cc|as|per|like|via|thanks|thank you|thx|kudos|credits?|props|congrats|congratulations|shout-?out|welcome|happy birthday|well done|great work|nice (?:work|one|job))(?: to| for)?[\\s,:]+"
    val FOR_INFORMATION = rx("\\b(?:fyi|for your information|for visibility|just so you know|cc|thanks|thank you|thx|kudos|congrats|congratulations|well done|(?:great|nice|good|amazing|awesome) (?:work|job|one|catch)|you were right|happy birthday|welcome)\\b")
}
