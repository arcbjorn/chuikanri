package io.github.arcbjorn.chuikanri.core.capture

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode

/** Decides from metadata alone whether a conversation may be stored. Null means it is allowed. */
object ScopeFilter {
    fun reject(scope: Scope, conversation: Conversation): SkipReason? = when (scope.mode) {
        ScopeMode.NOTHING -> SkipReason.NOTHING_IN_SCOPE
        ScopeMode.ALL_ON_PROFILE -> null
        ScopeMode.SELECTED -> selected(scope, conversation)
    }

    private fun selected(scope: Scope, c: Conversation): SkipReason? {
        val workspace = c.workspace ?: return SkipReason.WORKSPACE_UNKNOWN
        val rules = scope.rules.filter { it.workspace.trim().equals(workspace.trim(), ignoreCase = true) }
        if (rules.isEmpty()) return SkipReason.OUT_OF_SCOPE
        val allowed = rules.any { rule ->
            when {
                rule.allConversations -> true
                c.kind == ConversationKind.DM || c.kind == ConversationKind.GROUP_DM -> rule.directMessages
                // Slack marks a private channel with a lock instead of a "#", so its type stays unknown.
                // The exact name that the user typed is enough to let it in, its type still is not claimed.
                else -> rule.channels.any { normalizeChannel(it) == (c.channel ?: c.label?.let(::normalizeChannel)) }
            }
        }
        return if (allowed) null else SkipReason.OUT_OF_SCOPE
    }

    fun normalizeChannel(name: String): String = name.trim().removePrefix("#").lowercase()
}
