package io.github.arcbjorn.chuikanri.core.rank

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.IncidentRule
import io.github.arcbjorn.chuikanri.core.model.Observation

enum class IncidentState { ACTIVE, RESOLVED, DRILL, NEGATED, MENTIONED }

data class IncidentSignal(
    val incidentId: String,
    val state: IncidentState,
    /** The rule whose sender, channel and workspace all match, or null for ordinary chatter about an incident. */
    val rule: IncidentRule?,
    val sentence: String,
) {
    val isPage: Boolean get() = rule != null && state == IncidentState.ACTIVE
}

/** Reads incident identity and state. Only a matching rule can turn a message into a page. */
class IncidentReader(rules: List<IncidentRule>) {
    private class Compiled(val rule: IncidentRule, val id: Regex, val active: List<Regex>, val rotation: List<Regex>)

    private val rules = rules.filter { it.enabled && it.problem() == null }.map { r ->
        Compiled(
            rule = r,
            id = Regex(r.idPattern, RegexOption.IGNORE_CASE),
            active = r.activeTerms.filter { it.isNotBlank() }.map(Words::wordRegex),
            rotation = r.rotationTerms.filter { it.isNotBlank() }.map(Words::wordRegex),
        )
    }
    private val idPatterns = (this.rules.map { it.id } + Regex(IncidentRule.DEFAULT_ID_PATTERN, RegexOption.IGNORE_CASE))
        .distinctBy { it.pattern }

    fun read(o: Observation, c: Conversation): List<IncidentSignal> {
        val whole = Words.normalize(o.text)
        val own = Words.withoutQuotes(whole)
        val ids = ids(own)
        if (ids.isEmpty()) return emptyList()

        val rule = if (o.fromSelf) null else rules.firstOrNull { it.matchesSource(o, c) && it.rotation.any { r -> r.containsMatchIn(own) } }
        // A resolution often leaves the rotation out, so its source alone has to match.
        val source = rule ?: if (o.fromSelf) null else rules.firstOrNull { it.matchesSource(o, c) }
        val sentences = Words.sentences(own)
        val drill = DRILL.containsMatchIn(own)
        var pageTaken = false
        return ids.map { id ->
            val word = Words.wordRegex(id)
            val about = sentences.filter { word.containsMatchIn(it) }
            val scope = about.joinToString("\n")
            val activeText = if (ids.size == 1) own else scope
            val state = when {
                drill -> IncidentState.DRILL
                NEGATED.containsMatchIn(scope) -> IncidentState.NEGATED
                resolved(if (ids.size == 1) own else scope) -> IncidentState.RESOLVED
                HISTORIC.containsMatchIn(scope) -> IncidentState.MENTIONED
                rule != null && !pageTaken && rule.active.any { it.containsMatchIn(activeText) } -> IncidentState.ACTIVE
                else -> IncidentState.MENTIONED
            }
            if (state == IncidentState.ACTIVE) pageTaken = true
            val trusted = if (state == IncidentState.ACTIVE) rule?.rule else source?.rule
            IncidentSignal(id, state, trusted, about.firstOrNull() ?: own.trim())
        }
    }

    /** Incident talk without a usable identifier. It can inform, it can never page. */
    fun mentions(text: String): String? {
        val own = Words.withoutQuotes(Words.normalize(text))
        if (DRILL.containsMatchIn(own)) return null
        return Words.sentences(own).firstOrNull { TALK.containsMatchIn(it) && !NEGATED.containsMatchIn(it) && !resolved(it) }
    }

    private fun Compiled.matchesSource(o: Observation, c: Conversation): Boolean {
        val sender = o.sender?.trim() ?: return false
        return rule.trustedSenders.any { it.trim().equals(sender, ignoreCase = true) } &&
            (rule.channel.isNullOrBlank() || rule.channel.trim().removePrefix("#").equals(c.channel, ignoreCase = true)) &&
            (rule.workspace.isNullOrBlank() || rule.workspace.trim().equals(c.workspace?.trim(), ignoreCase = true))
    }

    private fun ids(text: String): List<String> =
        idPatterns.flatMap { p -> p.findAll(text).map { it.range.first to it.value.uppercase() } }
            .filter { it.second.isNotBlank() }.sortedBy { it.first }.map { it.second }.distinct().take(10)

    private fun resolved(text: String) = RESOLVED.containsMatchIn(NOT_RESOLVED.replace(text, " "))

    private companion object {
        fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)
        val DRILL = rx("\\b(?:drill|fire ?drill|exercise|game ?day|test (?:page|alert|incident)|this is (?:only )?a test|simulation|simulated|dry[- ]run|tabletop|training)\\b")
        val NEGATED = rx("\\b(?:no|not an?|not|isn't an?|wasn't an?|without|never an?|zero)\\s+(?:active |ongoing |current |new |known |real |open )?(?:(?:outages?|incidents?|sev ?-?\\d)\\b|page\\b(?! (?:loads?|views?)))|\\bfalse (?:alarm|positive|page)\\b")

        /** Words like "closed" also describe symptoms ("connections closed"), so they need an incident as their subject. */
        val RESOLVED = rx(
            "\\b(?:resolved|mitigated|all clear)\\b" +
                "|(?:\\b[A-Z]{2,10}-\\d+|\\b(?:incident|issue|alert|page|outage|status|this|it))\\]?:?\\s+(?:is |has |been |was |now |marked |as )*+(?:recovered|closed|restored|back to normal)\\b" +
                "|^\\W*(?:recovered|closed|restored)\\b",
        )
        val NOT_RESOLVED = rx("\\b(?:not|isn't|hasn't|never|yet to be|until|once|when|if|before|after|to be|being|cannot|can't|couldn't|will|nothing|could)\\s+(?:not |it's |it is |yet |been |be |fully |completely |is )*+(?:resolved|mitigated|recovered|closed|restored|back to normal)\\b|\\bunresolved\\b")
        val HISTORIC = rx("\\b(?:post-?mortem|retro(?:spective)?|rca|upcoming|scheduled for|tomorrow|next week)\\b|\\b(?:last (?:week|month|night|year)|yesterday)'s\\b")
        val TALK = rx("\\b(?:sev ?-?[0-4]|incident|outage|degraded|major disruption|service is down)\\b")
    }
}
