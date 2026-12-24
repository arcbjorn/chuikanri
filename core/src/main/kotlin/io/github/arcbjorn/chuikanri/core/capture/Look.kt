package io.github.arcbjorn.chuikanri.core.capture

import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode

/**
 * How one notification is read and what would happen to it. The user compares this with what Slack shows.
 * It is made on request, lives in memory only and never holds message text.
 */
data class Look(
    val kind: ConversationKind,
    val channel: String?,
    val label: String?,
    val workspace: String?,
    val workspaceStatedByUser: Boolean,
    val senders: List<String>,
    val messages: Int,
    /** Null when it would be stored. */
    val skipped: SkipReason?,
) {
    val place: String get() = when (kind) {
        ConversationKind.DM -> "Direct message with $label"
        ConversationKind.GROUP_DM -> "Group message with $label"
        ConversationKind.CHANNEL -> "Channel #$channel"
        ConversationKind.THREAD -> "Thread in #$channel"
        ConversationKind.UNKNOWN -> label?.let { "“$it”, type not clear" } ?: "A notification without a readable message"
    }

    /** Null when there was nothing to read. */
    val details: String? get() {
        if (messages == 0) return null
        val from = if (senders.isEmpty()) "sender not named" else "from " + senders.joinToString(", ")
        val where = when {
            workspace == null -> "Slack names no workspace"
            workspaceStatedByUser -> "Slack names no workspace, you said it is “$workspace”"
            else -> "Workspace “$workspace”"
        }
        return "$where. ${if (messages == 1) "1 message" else "$messages messages"}, $from."
    }

    fun verdict(scope: Scope): String = when (skipped) {
        null -> "A new message like this would be stored"
        SkipReason.GROUP_SUMMARY -> "Skipped, because it only sums up other notifications"
        SkipReason.HIDDEN_PREVIEW -> "Skipped, because the text is hidden"
        SkipReason.COUNT_ONLY -> "Skipped, because it only says how many messages there are"
        SkipReason.ONGOING -> "Skipped, because it belongs to a call or a running task"
        SkipReason.NOTHING_IN_SCOPE -> "Dropped, because nothing is in scope yet"
        SkipReason.WORKSPACE_UNKNOWN -> "Dropped, because Slack does not name the workspace. If you use only one, say so under “What is captured”."
        SkipReason.OUT_OF_SCOPE -> when {
            scope.rules.none { it.workspace.trim().equals(workspace?.trim(), ignoreCase = true) } -> "Dropped, because “$workspace” is not one of your workspaces"
            kind == ConversationKind.DM || kind == ConversationKind.GROUP_DM -> "Dropped, because direct messages are switched off for this workspace"
            else -> "Dropped, because “${channel?.let { "#$it" } ?: label}” is not one of your channels"
        }
        SkipReason.EMPTY, SkipReason.MALFORMED, SkipReason.BEFORE_CAPTURE, SkipReason.EXPIRED, SkipReason.QUEUE_FULL -> "Skipped, because there is no text to read"
    }

    companion object {
        fun at(snapshot: NotificationSnapshot, adapter: SourceAdapter, scope: Scope): Look =
            when (val read = adapter.parse(snapshot, scope.onlyWorkspace)) {
                is ParseOutcome.Skipped -> Look(ConversationKind.UNKNOWN, null, null, null, false, emptyList(), 0, read.reason)
                is ParseOutcome.Parsed -> {
                    val c = read.conversation
                    val senders = read.entries.filterNot { it.fromSelf }.mapNotNull { it.sender }.distinct()
                    Look(c.kind, c.channel, c.label, c.workspace, c.workspaceStatedByUser, senders, read.entries.size, ScopeFilter.reject(scope, c))
                }
            }

        private fun words(name: String) = name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filterTo(HashSet()) { it.isNotEmpty() }

        /**
         * The user has one rule, and it fits no workspace that Slack shows. Returns the scope with Slack's spelling of
         * the one that shares a word with it, or of the only one. Otherwise nobody can tell which one was meant.
         */
        fun respelled(scope: Scope, looks: List<Look>): Scope? {
            val rule = scope.rules.singleOrNull()?.takeIf { scope.mode == ScopeMode.SELECTED } ?: return null
            val names = looks.filterNot { it.workspaceStatedByUser }.mapNotNull { it.workspace?.trim() }.distinctBy { it.lowercase() }
            if (names.any { it.equals(rule.workspace.trim(), ignoreCase = true) }) return null
            val shown = names.filter { words(it).any(words(rule.workspace)::contains) }.singleOrNull() ?: names.singleOrNull() ?: return null
            return scope.copy(rules = listOf(rule.copy(workspace = shown)), onlyWorkspace = scope.onlyWorkspace?.let { shown })
        }
    }
}
