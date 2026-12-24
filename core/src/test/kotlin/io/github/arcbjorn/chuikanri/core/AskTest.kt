package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.ask.Answers
import io.github.arcbjorn.chuikanri.core.ask.Intent
import io.github.arcbjorn.chuikanri.core.ask.LexicalSearch
import io.github.arcbjorn.chuikanri.core.ask.QuestionReader
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Owner
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskTest {
    /** Thursday noon. */
    private val now = LocalDateTime.parse("2026-12-24T12:00").atZone(PARIS).toInstant()
    private fun read(q: String) = QuestionReader.read(q, now, PARIS)

    @Test fun `everyday questions`() {
        val cases = """
            Who might be waiting on me?|WAITING_ON_ME||
            who is waiting on me in #payments|WAITING_ON_ME|payments|
            What do I owe Sam?|WAITING_ON_ME|sam|
            what does Leo need from me|WAITING_ON_ME|leo|
            What is due today?|DUE||
            which requests are due on Friday|DUE||
            Any deadlines for the ledger this week?|DUE|ledger|
            What did I miss?|OVERVIEW||
            Catch me up on checkout|OVERVIEW|checkout|
            summarize this morning|OVERVIEW||24T00:00/24T12:00
            What changed since 07:30?|CHANGES||24T07:30/
            Which requests mention checkout latency?|REQUESTS|checkout latency|
            What did Sam ask yesterday?|REQUESTS|sam|23T00:00/24T00:00
            what did sam say about the rollout|GENERAL|sam rollout|
            any updates since yesterday|CHANGES||23T00:00/
            decisions since Monday|CHANGES||21T00:00/
            what did the team decide about caching|CHANGES|team caching|
            what broke due to the rollback|GENERAL|broke rollback|
            what changed since Thursday 9:00|CHANGES||24T09:00/
            what changed since yesterday at 5pm|CHANGES||23T17:00/
            what changed since 5pm yesterday|CHANGES||23T17:00/
            what happened last night|CHANGES||23T18:00/24T06:00
            messages between 9 and 11:30|GENERAL||24T09:00/24T11:30
            messages between 2 and 4pm|GENERAL||23T14:00/23T16:00
            requests before 9am|REQUESTS||/24T09:00
            requests in the last two hours|REQUESTS||24T10:00/
            requests in the past 45 minutes|REQUESTS||24T11:15/
            changes in the last half hour|CHANGES||24T11:30/
            changes in the last hour|CHANGES||24T11:00/
            changes over the last day|CHANGES||23T12:00/
            yesterday afternoon in payments|GENERAL|payments|23T12:00/23T18:00
            anything after 22:00|GENERAL||23T22:00/
            the 3 failing tests from sprint 12|GENERAL|failing tests sprint 12|
            ledger rollback|GENERAL|ledger rollback|
        """.trimIndent().lines()
        for (line in cases) {
            val (text, intent, terms, span) = line.split('|')
            val q = read(text)
            fun day(part: String) = part.ifEmpty { null }?.let { LocalDateTime.parse("2026-12-$it").atZone(PARIS).toInstant() }
            assertEquals(text, Intent.valueOf(intent), q.intent)
            assertEquals(text, terms.split(' ').filter { it.isNotEmpty() }, q.terms)
            assertEquals(text, day(span.substringBefore('/', "")) to day(span.substringAfter('/', "")), q.since to q.until)
        }
    }

    @Test fun `requests are found by sender and channel too`() {
        val words = LexicalSearch.words("Can you review #42?", "Sam Rivera", "payments-api")
        fun ask(q: String, owner: Owner = Owner.SELF, open: Boolean = true, deadline: Boolean = false) =
            Answers.accepts(read(q), ItemKind.REQUEST, owner, open, deadline, now.minusSeconds(60), words)
        assertTrue(ask("who is waiting on me in #payments"))
        assertTrue(ask("what do I owe sam?"))
        assertTrue(ask("which requests mention reviews"))
        assertFalse(ask("who is waiting on me in #infra"))
        assertFalse(ask("who is waiting on me?", owner = Owner.UNCERTAIN))
        assertFalse(ask("who is waiting on me?", open = false))
        assertFalse(ask("what is due today?"))
        assertTrue(ask("what is due today?", deadline = true))
        assertFalse(ask("what did sam ask yesterday?"))
        assertFalse(ask("what changed?"))
        assertTrue(ask("what did I miss?"))
        assertFalse(Answers.fromItems(read("ledger rollback").intent))
    }
}
