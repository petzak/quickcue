package app.quickcue

import app.quickcue.ai.AiError
import app.quickcue.ai.LedgerOp
import app.quickcue.ai.Strategist
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.TranscriptSegment
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import app.quickcue.data.Vibe
import org.junit.Test

class StrategistTest {
    private fun item(key: String, text: String, id: Long = 1) =
        LiveTruthItem(id = id, sessionId = 1, stableKey = key, category = "DECISION", text = text, updatedAt = 0)

    @Test
    fun parsesAStructuredUpdate() {
        val u = Strategist.parseUpdate(
            """{"askNext":[{"question":"Q?","why":"w"}],"watchOut":[],"ledgerOperations":[
               {"op":"ADD","stableKey":"k","category":"MY_PROMISE","text":"Send deck","owner":"me","dueDate":"Friday"}],"extra":1}"""
        )
        assertEquals("Q?", u.askNext.single().question)
        assertEquals("Friday", u.ledgerOperations.single().dueDate)
    }

    @Test
    fun unreadableAnswerBecomesAFriendlyError() {
        assertThrows(AiError.BadResponse::class.java) { Strategist.parseUpdate("Sorry, I can't") }
    }

    @Test
    fun reviseOfUnknownKeyIsAddedAndAddOfKnownKeyIsRevised() {
        val out = Strategist.mergeLedger(
            existing = listOf(item("a", "old")),
            ops = listOf(
                LedgerOp("REVISE", "ghost", "DECISION", "new thing"),
                LedgerOp("ADD", "a", "DECISION", "changed"),
            ),
            sessionId = 1, now = 5,
        )
        assertEquals(0L, out[0].id); assertNull(out[0].previousText)
        assertEquals(1L, out[1].id); assertEquals("old", out[1].previousText); assertEquals("changed", out[1].text)
    }

    @Test
    fun identicalOpAndBlankTextAreIgnoredAndBlankKeysGetUniqueOnes() {
        val out = Strategist.mergeLedger(
            existing = listOf(item("a", "same")),
            ops = listOf(
                LedgerOp("REVISE", "a", "DECISION", "same"),
                LedgerOp("ADD", "b", "DECISION", "  "),
                LedgerOp("ADD", "", "BOGUS", "one"),
                LedgerOp("ADD", "", "MY_PROMISE", "two"),
            ),
            sessionId = 1, now = 5,
        )
        assertEquals(listOf("one", "two"), out.map { it.text })
        assertEquals(2, out.map { it.stableKey }.toSet().size)
        assertEquals("DECISION", out[0].category)
    }

    @Test
    fun schemaIsStrictEverywhere() {
        val s = Strategist.updateSchema
        assertEquals("false", s["additionalProperties"].toString())
        val ledgerItem = s["properties"]!!.jsonObject["ledgerOperations"]!!.jsonObject["items"]!!.jsonObject
        assertEquals("false", ledgerItem["additionalProperties"].toString())
        assertEquals(6, ledgerItem["required"]!!.jsonArray.size)
    }

    @Test
    fun longEarlierTranscriptIsTrimmedButNewTranscriptNeverIs() {
        val old = TranscriptSegment(id = 1, sessionId = 1, text = "§".repeat(20_000), createdAt = 0, isSynced = true)
        val fresh = TranscriptSegment(id = 2, sessionId = 1, text = "¤".repeat(30_000), createdAt = 0)
        val msg = Strategist.syncUserMessage(emptyList(), emptyList(), listOf(old), listOf(fresh), isFinalPass = false)
        assertTrue(msg.contains("earlier parts omitted"))
        assertEquals(Strategist.CONTEXT_TAIL_CHARS, msg.count { it == '§' })
        assertEquals(30_000, msg.count { it == '¤' })
    }

    @Test
    fun personalModeDropsTheWorkFramingAndRelabelsTheLedger() {
        val prompt = Strategist.systemPrompt(null, Vibe.PERSONAL, "")
        assertTrue(prompt.contains("Meeting vibe: Personal. This is NOT a work meeting"))
        assertTrue(prompt.contains("thinking out loud"))
        assertFalse(Strategist.systemPrompt(null, Vibe.PROJECT_DELIVERY, "").contains("NOT a work meeting"))
        assertTrue(app.quickcue.ai.Agent.chatSystemPrompt(null, Vibe.PERSONAL, "").contains("This is not a work meeting"))
        assertTrue(Vibe.all.contains(Vibe.PERSONAL))
        assertEquals("My To-Dos", app.quickcue.data.LedgerCategory.label("MY_PROMISE", Vibe.PERSONAL))
        assertEquals("What I Promised", app.quickcue.data.LedgerCategory.label("MY_PROMISE", Vibe.PROJECT_DELIVERY))
        assertEquals("What I Promised", app.quickcue.data.LedgerCategory.label("MY_PROMISE"))
    }

    @Test
    fun meetingTypesHavePlainNamesAndTheirOwnGuidance() {
        assertEquals(listOf("Project", "Team", "Group", "1:1", "Personal"), Vibe.all.map(Vibe::label))
        assertEquals("Quick record", Vibe.label(Vibe.AUTO))
        assertEquals("Exec Visibility", Vibe.label(Vibe.EXEC_VISIBILITY))          // older meetings keep their name
        assertTrue(Vibe.all.all { Vibe.blurb(it).isNotBlank() })
        assertTrue(Strategist.systemPrompt(null, Vibe.TEAM, "").contains("Meeting vibe: Team. This is a recurring team or department meeting"))
        assertTrue(Strategist.systemPrompt(null, Vibe.GROUP, "").contains("the user mostly listens"))
        assertTrue(Strategist.systemPrompt(null, Vibe.AUTO, "").contains("tapped Record now"))
        assertTrue(app.quickcue.ai.Agent.reviewSystemPrompt(null, Vibe.AUTO, "").contains("work it out from the transcript"))
        assertEquals("Key Takeaways", app.quickcue.data.LedgerCategory.label("DECISION", Vibe.GROUP))
        assertEquals("Decisions Made", app.quickcue.data.LedgerCategory.label("DECISION", Vibe.AUTO))
    }
}
