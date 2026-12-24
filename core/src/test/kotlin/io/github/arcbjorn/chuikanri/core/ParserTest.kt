package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.capture.Look
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.ParseOutcome
import io.github.arcbjorn.chuikanri.core.capture.ScopeFilter
import io.github.arcbjorn.chuikanri.core.capture.Shape
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.capture.SlackAdapter
import io.github.arcbjorn.chuikanri.core.capture.bounded
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.model.WorkspaceRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParserTest {
    private val adapter = SlackAdapter()
    private fun parsed(s: NotificationSnapshot, only: String? = null) = adapter.parse(s, only) as ParseOutcome.Parsed
    private fun skipped(s: NotificationSnapshot) = (adapter.parse(s, null) as ParseOutcome.Skipped).reason
    private fun plain(title: String?, text: String?, sub: String? = null, lines: List<String> = emptyList(), big: String? = null) =
        NotificationSnapshot("slack", "k", null, null, T0, T0, title = title, text = text, bigText = big, lines = lines, subText = sub)

    @Test fun `direct message with structured fields`() {
        val p = parsed(snapshot(message("Hi")))
        assertEquals(ConversationKind.DM, p.conversation.kind)
        assertEquals("Acme", p.conversation.workspace)
        assertEquals("Sam Rivera", p.entries.single().sender)
        assertTrue(p.entries.single().messageTime)
    }

    @Test fun `channel thread and group conversations`() {
        assertEquals("payments", parsed(snapshot(message("x"), title = "#payments", group = true)).conversation.channel)
        assertEquals(ConversationKind.THREAD, parsed(snapshot(message("x"), title = "Thread in #payments", group = true)).conversation.kind)
        assertEquals(ConversationKind.GROUP_DM, parsed(snapshot(message("x"), title = "Sam, Dana", group = true)).conversation.kind)
        // A group without "#" may be a private channel, so the kind stays unknown.
        assertEquals(ConversationKind.UNKNOWN, parsed(snapshot(message("x"), title = "launch", group = true)).conversation.kind)
    }

    /** Nobody has published how Slack fills these fields, so close variants must not change what a conversation is. */
    @Test fun `a direct message is recognized in close variants of a name`() {
        fun kind(title: String, sender: String, group: Boolean = false) =
            parsed(snapshot(message("x", sender = sender), title = title, group = group)).conversation.kind
        for ((title, sender) in listOf(
            "Sam Rivera" to "Sam Rivera", "Sam Rivera" to "sam rivera", "Sam Rivera" to "Sam", "Sam" to "Sam Rivera", "Rivera, Sam" to "Rivera, Sam",
            "Rivera, Sam" to "Sam Rivera", "Sam Rivera (she/her)" to "Sam Rivera", "Sam Rivera \uD83C\uDF34" to "Sam Rivera", "Sam Rivera" to "sam.rivera",
            "José Núñez" to "José Núñez", "佐藤 健" to "佐藤 健",
        )) assertEquals("$title / $sender", ConversationKind.DM, kind(title, sender))
        // Several people, a private channel or a workspace name. "You" is not only the user there.
        for ((title, sender) in listOf("Sam, Dana" to "Sam", "Sam & Dana" to "Sam", "Sam and Dana" to "Sam", "Sam +2" to "Sam", "Sam and 2 others" to "Sam", "launch" to "Sam", "Acme" to "Sam Rivera")) {
            assertEquals("$title / $sender", ConversationKind.UNKNOWN, kind(title, sender))
        }
        assertEquals(ConversationKind.UNKNOWN, kind("Sam", "Sam", group = true))
    }

    @Test fun `words around a channel name are not a person`() {
        fun sender(title: String) = parsed(snapshot(message("x", sender = null), title = title, group = true)).entries.single().sender
        assertEquals("Sam Rivera", sender("Sam Rivera in #payments"))
        assertEquals("Sam Rivera", sender("Sam Rivera mentioned you in #payments"))
        assertEquals("Sam Rivera", sender("Sam Rivera replied to a thread in #payments"))
        for (title in listOf("#payments", "New message in #payments", "New mention in #payments", "Thread in #payments", "2 new messages in #payments", "Message in #payments", "You were mentioned in #payments", "New reply in #payments")) {
            assertNull(title, sender(title))
        }
    }

    @Test fun `plain fields fall back cautiously`() {
        val p = parsed(plain("Sam Rivera", "Can you look?"))
        assertEquals(ConversationKind.UNKNOWN, p.conversation.kind)
        assertEquals("Sam Rivera", p.entries.single().sender)
        assertFalse(p.entries.single().messageTime)
        val c = parsed(plain("#payments", "Sam Rivera: deploy is done"))
        assertEquals("Sam Rivera", c.entries.single().sender)
        assertEquals("deploy is done", c.entries.single().text)
        assertEquals("the long version", parsed(plain("#a", "the long…", big = "the long version")).entries.single().text)
    }

    @Test fun `summaries counts and placeholders are not messages`() {
        assertEquals(SkipReason.GROUP_SUMMARY, skipped(plain("Slack", "x").copy(isGroupSummary = true)))
        assertEquals(SkipReason.COUNT_ONLY, skipped(plain("Slack", "5 new messages")))
        assertEquals(SkipReason.COUNT_ONLY, skipped(plain("Slack", "12 messages from 3 conversations")))
        for (t in listOf("New message", "You have a new message from Sam", "Sam sent you a message", "Sensitive notification content hidden", "Content hidden", "New notification.")) {
            assertEquals(t, SkipReason.HIDDEN_PREVIEW, skipped(plain("Slack", t)))
        }
        assertEquals(SkipReason.EMPTY, skipped(plain(null, null)))
        assertEquals(SkipReason.EMPTY, skipped(plain("Slack", "   ")))
        assertTrue(adapter.parse(plain("#a", "Sam: the new message format is live"), null) is ParseOutcome.Parsed)
    }

    @Test fun `hidden entries inside a readable notification are counted`() {
        val p = parsed(snapshot(message("New message"), message("Real text", minute = 1)))
        assertEquals(1, p.hidden)
        assertEquals(listOf("Real text"), p.entries.map { it.text })
    }

    @Test fun `workspace never comes from message text`() {
        val p = parsed(snapshot(message("In workspace Globex: please review"), sub = null))
        assertNull(p.conversation.workspace)
        val stated = parsed(snapshot(message("x"), sub = null), only = "Acme").conversation
        assertEquals("Acme", stated.workspace)
        assertTrue(stated.workspaceStatedByUser)
        assertNull(parsed(snapshot(message("x"), sub = "3 new messages")).conversation.workspace)
    }

    @Test fun `unknown workspaces are never merged`() {
        val a = parsed(snapshot(message("x"), title = "#general", group = true, sub = null, key = "a")).conversation
        val b = parsed(snapshot(message("x"), title = "#general", group = true, sub = null, key = "b")).conversation
        assertNotEquals(a.id, b.id)
        assertNotEquals(a.partition, b.partition)
        val c = parsed(snapshot(message("x"), title = "#general", group = true, sub = "Acme", key = "a")).conversation
        val d = parsed(snapshot(message("x"), title = "#general", group = true, sub = "Globex", key = "b")).conversation
        assertNotEquals(c.id, d.id)
    }

    @Test fun `restricted scope drops what it cannot place`() {
        val scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("acme", channels = listOf("#Payments"))))
        fun check(s: NotificationSnapshot) = ScopeFilter.reject(scope, parsed(s).conversation)
        assertNull(check(snapshot(message("x"))))
        assertNull(check(snapshot(message("x"), title = "#payments", group = true)))
        assertEquals(SkipReason.OUT_OF_SCOPE, check(snapshot(message("x"), title = "#random", group = true)))
        assertEquals(SkipReason.OUT_OF_SCOPE, check(snapshot(message("x"), sub = "Globex")))
        assertEquals(SkipReason.WORKSPACE_UNKNOWN, check(snapshot(message("x"), sub = null)))
        assertEquals(SkipReason.OUT_OF_SCOPE, check(snapshot(message("x"), title = "launch", group = true)))
        assertEquals(SkipReason.NOTHING_IN_SCOPE, ScopeFilter.reject(Scope(), parsed(snapshot(message("x"))).conversation))
        assertNull(ScopeFilter.reject(Scope(ScopeMode.ALL_ON_PROFILE), parsed(snapshot(message("x"), sub = null)).conversation))
    }

    @Test fun `a scope that lets nothing through is recognized`() {
        assertFalse(Scope().allowsAnything)
        assertFalse(Scope(ScopeMode.SELECTED).allowsAnything)
        assertFalse(Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme", channels = listOf(" "), directMessages = false))).allowsAnything)
        assertTrue(Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme", channels = listOf("payments"), directMessages = false))).allowsAnything)
        assertTrue(Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme"))).allowsAnything)
        assertTrue(Scope(ScopeMode.ALL_ON_PROFILE).allowsAnything)
    }

    @Test fun `a private channel without a hash is allowed by its exact name only`() {
        val scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme", channels = listOf("Launch"), directMessages = false)))
        fun check(title: String, group: Boolean = true) = ScopeFilter.reject(scope, parsed(snapshot(message("x"), title = title, group = group)).conversation)
        assertNull(check("launch"))
        assertNull(check("#launch"))
        assertEquals(SkipReason.OUT_OF_SCOPE, check("launch-party"))
        assertEquals(SkipReason.OUT_OF_SCOPE, check("Sam, launch"))
        assertEquals(SkipReason.OUT_OF_SCOPE, check("Sam Rivera", group = false))
        assertEquals(ConversationKind.UNKNOWN, parsed(snapshot(message("x"), title = "launch", group = true)).conversation.kind)
    }

    @Test fun `shape says which fields were there and nothing else`() {
        fun shape(s: NotificationSnapshot, only: String? = null) = Shape.of(s, parsed(s, only))
        assertEquals(Shape.entries.toSet(), shape(snapshot(message("x"))))
        assertEquals(Shape.entries.toSet() - Shape.WORKSPACE_NAMED, shape(snapshot(message("x"), sub = null)))
        // What the user stated is not something Slack sent.
        assertFalse(Shape.WORKSPACE_NAMED in shape(snapshot(message("x"), sub = null), only = "Acme"))
        assertFalse(Shape.PLACE_CLEAR in shape(snapshot(message("x"), title = "launch", group = true)))
        assertFalse(Shape.SENDERS_NAMED in shape(snapshot(message("x", sender = null), title = "#payments", group = true)))
        assertTrue(Shape.SENDERS_NAMED in shape(snapshot(message("x", sender = null, self = true), title = "#payments", group = true)))
        assertEquals(setOf(Shape.NOTIFICATION, Shape.SENDERS_NAMED), shape(plain("Sam Rivera", "Can you look?")))
    }

    @Test fun `a look says what would happen and why`() {
        val scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme Corp", channels = listOf("payments"), directMessages = false)))
        fun look(s: NotificationSnapshot, with: Scope = scope) = Look.at(s, adapter, with)
        val named = scope.copy(rules = scope.rules.map { it.copy(workspace = "acme") })
        val dm = look(snapshot(message("secret canary"), message("x", minute = 1)))
        assertEquals("Direct message with Sam Rivera", dm.place)
        assertEquals("Workspace “Acme”. 2 messages, from Sam Rivera.", dm.details)
        assertEquals("Dropped, because “Acme” is not one of your workspaces", dm.verdict(scope))
        assertFalse("canary" in dm.toString())
        assertEquals("Dropped, because direct messages are switched off for this workspace", look(snapshot(message("x")), named).verdict(named))
        assertEquals("Dropped, because “#random” is not one of your channels", look(snapshot(message("x"), title = "#random", group = true), named).verdict(named))
        assertEquals("A new message like this would be stored", look(snapshot(message("x"), title = "#payments", group = true), named).verdict(named))
        assertTrue(look(snapshot(message("x"), sub = null), named).verdict(named).startsWith("Dropped, because Slack does not name the workspace"))
        val hidden = look(snapshot(message("You have a new message")), named)
        assertNull(hidden.details)
        assertEquals("Skipped, because the text is hidden", hidden.verdict(named))
        assertEquals("“launch”, type not clear", look(snapshot(message("x"), title = "launch", group = true)).place)

        // Slack writes the only workspace differently: offer its spelling, and keep everything else.
        val fixed = Look.respelled(scope.copy(onlyWorkspace = "Acme Corp"), listOf(dm))!!
        assertEquals(listOf(WorkspaceRule("Acme", channels = listOf("payments"), directMessages = false)), fixed.rules)
        assertEquals("Acme", fixed.onlyWorkspace)
        assertNull(Look.respelled(named, listOf(dm)))
        val globex = look(snapshot(message("x"), sub = "Globex"))
        assertEquals("Acme", Look.respelled(scope, listOf(globex, dm))!!.rules.single().workspace)
        assertEquals("Globex", Look.respelled(scope, listOf(globex))!!.rules.single().workspace)
        assertNull(Look.respelled(scope, listOf(globex, look(snapshot(message("x"), sub = "Initech")))))
        assertNull(Look.respelled(named, listOf(globex, dm)))
        assertNull(Look.respelled(scope, listOf(look(snapshot(message("x"), sub = null)))))
        assertNull(Look.respelled(scope.copy(rules = scope.rules + WorkspaceRule("Globex")), listOf(dm)))
        assertNull(Look.respelled(Scope(ScopeMode.ALL_ON_PROFILE), listOf(dm)))
    }

    @Test fun `bounded text keeps surrogate pairs whole`() {
        val b = "ab\uD83D\uDE00cd".bounded(3)
        assertEquals("ab", b.value)
        assertTrue(b.truncated)
        assertFalse("abc".bounded(3).truncated)
        assertEquals("ab", "a\u0000b".bounded(5).value)
    }

    @Test fun `snapshots never print content`() {
        assertFalse(snapshot(message("secret canary")).toString().contains("canary"))
    }
}
