package io.github.arcbjorn.chuikanri.core.model

import kotlinx.serialization.Serializable

/** Everything the user tells us about themselves. Stored only in the encrypted database. */
@Serializable
data class Profile(
    val aliases: List<String> = emptyList(),
    val vips: List<String> = emptyList(),
    val criticalChannels: List<String> = emptyList(),
    val incidentRules: List<IncidentRule> = emptyList(),
)

/**
 * The only route to P0. Every condition has to hold at once: trusted sender, matching channel,
 * an active-page word, the user's rotation and an incident identifier.
 */
@Serializable
data class IncidentRule(
    val id: String,
    val name: String,
    val trustedSenders: List<String>,
    val channel: String? = null,
    val workspace: String? = null,
    val rotationTerms: List<String>,
    val activeTerms: List<String> = DEFAULT_ACTIVE,
    val idPattern: String = DEFAULT_ID_PATTERN,
    val enabled: Boolean = true,
) {
    fun problem(): String? = when {
        name.isBlank() -> "Give the rule a name."
        trustedSenders.none { it.isNotBlank() } -> "Add the exact sender name of your paging tool."
        rotationTerms.none { it.isNotBlank() } -> "Add a word that identifies your rotation."
        activeTerms.none { it.isNotBlank() } -> "Add at least one word that marks an active page."
        idPattern.length > 100 || runCatching { Regex(idPattern) }.isFailure -> "The incident ID pattern is not valid."
        Regex(idPattern).matches("") -> "The incident ID pattern must not match empty text."
        else -> null
    }

    companion object {
        const val DEFAULT_ID_PATTERN = "\\bINC-\\d{1,10}\\b"
        val DEFAULT_ACTIVE = listOf("triggered", "firing", "page", "paging", "active")
    }
}

@Serializable
enum class ScopeMode { NOTHING, SELECTED, ALL_ON_PROFILE }

@Serializable
data class WorkspaceRule(
    val workspace: String,
    /** When true every conversation of the workspace is eligible and [channels] is ignored. */
    val allConversations: Boolean = false,
    val channels: List<String> = emptyList(),
    val directMessages: Boolean = true,
)

@Serializable
data class Scope(
    val mode: ScopeMode = ScopeMode.NOTHING,
    val rules: List<WorkspaceRule> = emptyList(),
    /** Set only when the user states that this Slack app holds exactly one workspace. */
    val onlyWorkspace: String? = null,
) {
    /** False when no notification could ever pass. */
    val allowsAnything: Boolean get() = when (mode) {
        ScopeMode.NOTHING -> false
        ScopeMode.ALL_ON_PROFILE -> true
        ScopeMode.SELECTED -> rules.any { r -> r.allConversations || r.directMessages || r.channels.any { it.isNotBlank() } }
    }
}
