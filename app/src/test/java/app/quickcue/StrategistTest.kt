package app.quickcue

import app.quickcue.ai.AiError
import app.quickcue.ai.LedgerOp
import app.quickcue.ai.Pricing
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
import app.quickcue.data.Pace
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
    fun thereAreThreeTypesAndOlderOnesReadAsProfessional() {
        assertEquals(listOf("Project", "Professional", "Personal"), Vibe.all.map(Vibe::label))
        assertEquals("Auto", Vibe.label(Vibe.AUTO))
        // Meetings saved by earlier versions.
        listOf(Vibe.TEAM, Vibe.GROUP, Vibe.DYNAMIC_1ON1, Vibe.EXEC_VISIBILITY).forEach {
            assertEquals("Professional", Vibe.label(it))
            assertTrue(Strategist.systemPrompt(null, it, "").contains("not about one project's deliverables"))
        }
        assertTrue((Vibe.all + Vibe.AUTO).all { Vibe.blurb(it).isNotBlank() })
        val professional = Strategist.systemPrompt(null, Vibe.PROFESSIONAL, "")
        assertTrue(professional.contains("Meeting vibe: Professional."))
        assertTrue(professional.contains("talking points"))
        assertTrue(Strategist.systemPrompt(null, Vibe.PROJECT_DELIVERY, "").contains("the user's own deliverables"))
        assertTrue(Strategist.systemPrompt(null, Vibe.AUTO, "").contains("started without saying what kind of conversation this is"))
        assertTrue(app.quickcue.ai.Agent.reviewSystemPrompt(null, Vibe.AUTO, "").contains("work it out from the transcript"))
        assertEquals("Decisions Made", app.quickcue.data.LedgerCategory.label("DECISION", Vibe.GROUP))
        assertEquals("Decisions Made", app.quickcue.data.LedgerCategory.label("DECISION", Vibe.AUTO))
    }

    @Test
    fun personalSessionsNeverSeeAboutMe() {
        val about = app.quickcue.data.AboutMeProfile(role = "Director of Widgets", redLines = "No weekend launches")
        listOf(
            Strategist.systemPrompt(about, Vibe.PERSONAL, ""),
            app.quickcue.ai.Agent.chatSystemPrompt(about, Vibe.PERSONAL, ""),
            app.quickcue.ai.Agent.reviewSystemPrompt(about, Vibe.PERSONAL, ""),
        ).forEach {
            assertFalse(it.contains("Director of Widgets"))
            assertFalse(it.contains("No weekend launches"))
            assertTrue(it.contains("left out on purpose"))
        }
        assertEquals(null, Strategist.aboutFor(about, Vibe.PERSONAL))
        // Every other type, Auto included, still gets it.
        listOf(Vibe.PROJECT_DELIVERY, Vibe.PROFESSIONAL, Vibe.AUTO).forEach {
            assertTrue(Strategist.systemPrompt(about, it, "").contains("Director of Widgets"))
            assertEquals(about, Strategist.aboutFor(about, it))
        }
    }

    @Test
    fun alertsOnScreenAreNumberedSoTheModelCanRetireThem() {
        fun alert(id: Long, title: String, dismissed: Boolean) = app.quickcue.data.SignalItem(
            id = id, sessionId = 1, type = app.quickcue.data.SignalType.WATCH_OUT, title = title, detail = "Detail $id.", isDismissed = dismissed, createdAt = 0,
        )
        val block = Strategist.stateBlock(emptyList(), listOf(alert(4, "Date slipping", false), alert(5, "Scope creep", true)))
        assertTrue(block.contains("<alerts_on_screen>\n[4] Date slipping: Detail 4.\n</alerts_on_screen>"))
        assertTrue(block.contains("<alerts_cleared>\n- Scope creep\n</alerts_cleared>"))
        val update = Strategist.parseUpdate("""{"askNext":[],"watchOut":[],"resolvedAlerts":[{"number":4,"how":"Dana confirmed May 30"}],"ledgerOperations":[]}""")
        assertEquals(4L, update.resolvedAlerts.single().number)
        // Answers without the field (older shape) still parse.
        assertTrue(Strategist.parseUpdate("""{"askNext":[],"watchOut":[],"ledgerOperations":[]}""").resolvedAlerts.isEmpty())
        assertTrue(Strategist.systemPrompt(null, Vibe.AUTO, "").contains("resolvedAlerts:"))
    }

    @Test
    fun costIsWorkedOutFromTokenCountsAtListPrices() {
        val dec2026 = 1_797_000_000_000L
        val jan2027 = 1_799_000_000_000L
        val claude = app.quickcue.data.ApiUsage(1, Pricing.CLAUDE, "claude-opus-5-5", calls = 3, inputTokens = 1_000_000, cacheReadTokens = 1_000_000, cacheWriteTokens = 1_000_000, outputTokens = 1_000_000)
        assertEquals(4.0 + 0.20 + 5.0 + 20.0, Pricing.cost(claude, dec2026)!!, 1e-9)
        val gemini = app.quickcue.data.ApiUsage(1, Pricing.GEMINI, "gemini-3.8-flash", inputTokens = 2_000_000, outputTokens = 1_000_000)
        assertEquals(1.5 + 3.75, Pricing.cost(gemini, dec2026)!!, 1e-9)
        assertEquals(3.0 + 7.5, Pricing.cost(gemini, jan2027)!!, 1e-9)      // the launch price ends with 2026
        assertEquals(null, Pricing.cost(gemini.copy(model = "some-future-model"), dec2026))
        assertEquals("$1.82", Pricing.dollars(1.8249))
        assertEquals("under $0.01", Pricing.dollars(0.004))
        assertEquals("$0.00", Pricing.dollars(0.0))
    }

    @Test
    fun theClosingInstructionSaysWhatKindOfRequestThisIs() {
        fun line(text: String) = app.quickcue.data.TranscriptSegment(id = 1, sessionId = 1, text = text, createdAt = 1)
        fun message(fresh: List<app.quickcue.data.TranscriptSegment>, final: Boolean = false, more: Boolean = false, asked: Boolean = false) =
            Strategist.syncUserMessage(emptyList(), emptyList(), emptyList(), fresh, isFinalPass = final, moreFollows = more, onRequest = asked)
                .substringAfter("</new_transcript>")
        val said = listOf(line("Dana: The date holds."))
        assertTrue(message(said).contains("Process the new transcript and return this sync's update."))
        assertTrue(message(said, asked = true).contains("The user asked for an update now"))
        assertTrue(message(emptyList(), asked = true).contains("tapped Refresh"))
        assertTrue(message(said, final = true, asked = true).contains("The meeting has ended"))
        // A part with more to follow says so whatever the request is, so questions wait for the last part.
        assertTrue(message(said, final = true, more = true, asked = true).contains("one part of a longer stretch"))
        assertFalse(message(said, final = true, more = true).contains("The meeting has ended"))
    }

    @Test
    fun thePaceHasADefaultPerTypeAndReadsSafely() {
        assertEquals(Pace.ON_DEMAND, Pace.defaultFor(Vibe.PERSONAL))
        listOf(Vibe.PROJECT_DELIVERY, Vibe.PROFESSIONAL, Vibe.AUTO, Vibe.TEAM, "").forEach { assertEquals(Pace.LIVE, Pace.defaultFor(it)) }
        assertEquals(listOf("Live", "On demand", "Record only"), Pace.all.map(Pace::label))
        assertEquals("Live", Pace.label(""))
        // The export says how a meeting ran when it was not Live, so a short ledger explains itself.
        val session = app.quickcue.data.MeetingSession(title = "t", vibe = Vibe.PERSONAL, briefMarkdown = "", providerUsed = "CLAUDE", captureMode = "CHUNK", startedAt = 0, endedAt = 60_000)
        assertEquals("", app.quickcue.Export.paceNote(session))
        assertTrue(app.quickcue.Export.markdown(session.copy(pace = Pace.RECORD_ONLY), emptyList(), emptyList(), emptyList(), emptyList()).contains("Personal \u00b7 Record only"))
    }
}
