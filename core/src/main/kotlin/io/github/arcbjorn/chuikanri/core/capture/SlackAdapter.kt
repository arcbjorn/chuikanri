package io.github.arcbjorn.chuikanri.core.capture

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Ids

/**
 * Reads Slack notifications without assuming that Slack fills any particular field.
 * MessagingStyle entries win. Everything else is a cautious fallback that prefers "unknown" to a guess.
 */
class SlackAdapter(override val sourceId: String = "slack") : SourceAdapter {

    override fun parse(snapshot: NotificationSnapshot, onlyWorkspace: String?): ParseOutcome {
        if (snapshot.isGroupSummary) return ParseOutcome.Skipped(SkipReason.GROUP_SUMMARY)
        if (snapshot.isOngoing) return ParseOutcome.Skipped(SkipReason.ONGOING)

        val structured = snapshot.messages.isNotEmpty()
        val rawEntries = if (structured) fromMessages(snapshot) else fromPlainFields(snapshot)
        val present = rawEntries.filter { it.text.isNotBlank() }
        if (present.isEmpty()) return ParseOutcome.Skipped(SkipReason.EMPTY)

        val (hidden, rest) = present.partition { Placeholders.isHidden(it.text) }
        val (counts, entries) = rest.partition { Placeholders.isCountOnly(it.text) }
        if (entries.isEmpty()) {
            return ParseOutcome.Skipped(if (hidden.isNotEmpty()) SkipReason.HIDDEN_PREVIEW else SkipReason.COUNT_ONLY)
        }

        val place = locate(snapshot, structured, entries)
        val conversation = conversation(snapshot, place, onlyWorkspace)
        return ParseOutcome.Parsed(
            conversation = conversation,
            entries = entries.map { if (it.sender == null && !it.fromSelf) it.copy(sender = place.sender) else it },
            hidden = hidden.size,
            dropped = snapshot.droppedMessages + counts.size,
        )
    }

    private fun fromMessages(s: NotificationSnapshot) = s.messages.map { m ->
        ParsedEntry(
            sender = m.sender?.trim()?.ifEmpty { null },
            fromSelf = m.fromSelf,
            text = m.text,
            reportedAt = m.at,
            messageTime = m.at != null,
            truncated = m.truncated,
            claimedAt = m.claimedAt,
        )
    }

    private fun fromPlainFields(s: NotificationSnapshot): List<ParsedEntry> {
        // Inbox lines are separate messages. Big text is the longer version of text, never an extra message.
        val several = s.lines.count { it.isNotBlank() } > 1
        val bodies = when {
            several -> s.lines
            !s.bigText.isNullOrBlank() -> listOf(s.bigText)
            !s.text.isNullOrBlank() -> listOf(s.text)
            else -> s.lines
        }
        return bodies.map { body ->
            val prefix = senderPrefix.find(body)
            ParsedEntry(
                sender = prefix?.groupValues?.get(1)?.trim(),
                fromSelf = false,
                text = if (prefix != null) body.substring(prefix.range.last + 1) else body,
                // One notification time cannot be shared out over several lines.
                reportedAt = if (several) null else s.whenTime,
                messageTime = false,
                truncated = s.truncated,
            )
        }
    }

    private data class Place(
        val kind: ConversationKind,
        val channel: String?,
        val label: String?,
        val sender: String?,
    )

    private fun locate(s: NotificationSnapshot, structured: Boolean, entries: List<ParsedEntry>): Place {
        val label = (s.conversationTitle?.ifBlank { null } ?: s.title?.ifBlank { null })?.trim()
        if (label == null) return Place(ConversationKind.UNKNOWN, null, null, null)

        val channel = channelName.find(label)
        if (channel != null) {
            val before = label.substring(0, channel.range.first).trim()
            val thread = threadWord.containsMatchIn(before)
            val sender = personBefore.find(before)?.groupValues?.get(1)?.trim()
            return Place(
                kind = if (thread) ConversationKind.THREAD else ConversationKind.CHANNEL,
                channel = channel.groupValues[1].lowercase(),
                label = label,
                sender = sender?.takeUnless { notAPerson.containsMatchIn(it) },
            )
        }

        val others = entries.filterNot { it.fromSelf }.mapNotNull { it.sender }.distinct()
        val several = label.contains(',') || others.size > 1
        return when {
            s.isGroupConversation == true && several -> Place(ConversationKind.GROUP_DM, null, label, null)
            // A group without a "#" could be a private channel. Say so instead of guessing.
            s.isGroupConversation == true -> Place(ConversationKind.UNKNOWN, null, label, null)
            structured && others.size <= 1 && others.all { samePerson(label, it) } ->
                Place(ConversationKind.DM, null, label, label)
            // A bare title may be a person, a private channel or a workspace name.
            else -> Place(ConversationKind.UNKNOWN, null, label, if (structured) null else label.takeIf { others.isEmpty() })
        }
    }

    /**
     * The title may show a full name and the message a short one, or "Rivera, Sam", or a status behind the name.
     * A title with several people must not pass, because "you" would then mean any of them.
     */
    private fun samePerson(title: String, sender: String): Boolean {
        val a = nameParts(title)
        val b = nameParts(sender)
        if (a.isEmpty() || b.isEmpty()) return title.equals(sender, ignoreCase = true)
        return a == b || (!severalPeople.containsMatchIn(title) && (a.containsAll(b) || b.containsAll(a)))
    }

    private fun nameParts(name: String) = name.lowercase().split(notInName).filterTo(HashSet()) { it.isNotEmpty() }

    private fun conversation(s: NotificationSnapshot, place: Place, onlyWorkspace: String?): Conversation {
        val reported = s.subText?.trim()?.takeIf {
            it.isNotEmpty() && it.length <= 80 && !Placeholders.isCountOnly(it) && !Placeholders.isHidden(it) && !it.startsWith("#")
        }
        val workspace = reported ?: onlyWorkspace?.trim()?.ifEmpty { null }
        val name = place.channel?.let { "#$it" } ?: place.label
        val thread = if (place.kind == ConversationKind.THREAD) s.shortcutId ?: s.key else null
        val id = if (workspace != null && name != null && place.kind != ConversationKind.UNKNOWN) {
            Ids.hash("conversation", s.sourceId, workspace.lowercase(), place.kind.name, name.lowercase(), thread)
        } else {
            // Without a workspace or a clear name, two conversations may only look alike. Keep them apart.
            Ids.hash("unmerged", s.sourceId, workspace?.lowercase(), s.shortcutId ?: s.key, name?.lowercase())
        }
        return Conversation(
            id = id,
            source = s.sourceId,
            workspace = workspace,
            workspaceStatedByUser = reported == null && workspace != null,
            kind = place.kind,
            channel = place.channel,
            label = place.label,
        )
    }

    private companion object {
        val channelName = Regex("(?<![\\p{L}\\p{N}_])#([\\p{L}\\p{N}][\\p{L}\\p{N}._-]{0,79})")
        val threadWord = Regex("\\b(thread|replied|reply)\\b", RegexOption.IGNORE_CASE)

        /** "Sam Rivera in", "Sam Rivera mentioned you in", "Sam Rivera replied to a thread in". */
        val personBefore = Regex("^(.{1,80}?) (?:(?:replied|mentioned|posted|sent|wrote)\\b.*|in)$", RegexOption.IGNORE_CASE)
        val notAPerson = Regex("\\b(thread|repl(?:y|ies|ied)|messages?|mentions?|notifications?|activity)\\b|^(?:you|someone)\\b|^\\d", RegexOption.IGNORE_CASE)
        val severalPeople = Regex("[,&+]|\\b(?:and|others?)\\b", RegexOption.IGNORE_CASE)
        val notInName = Regex("[^\\p{L}\\p{M}\\p{N}]+")

        /** "Sam Rivera: text". One to four capitalized words, so "Note: x" style prose is handled by the caller's rules. */
        val senderPrefix = Regex("^(\\p{Lu}[\\p{L}\\p{N}.'’_-]{0,30}(?: \\p{Lu}[\\p{L}\\p{N}.'’_-]{0,30}){0,3}): (?=\\S)")
    }
}
