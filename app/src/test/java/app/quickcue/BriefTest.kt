package app.quickcue

import app.quickcue.ai.Agent
import app.quickcue.ai.GeminiClient
import app.quickcue.ai.Strategist
import app.quickcue.audio.RecordingName
import app.quickcue.data.CaptureMode
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.MeetingSession
import app.quickcue.data.PrivateQaEntry
import app.quickcue.data.Vibe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** The structured brief, the recording's name, and what goes into a shared copy. All names are made up. */
class BriefTest {
    private val brief = """
        # Transcription Brief: Rollout sync

        File name: 2026-05-04_1530_AB12-CD34_Rollout-Sync
        Date: Mon 5/4/26, 3:30-4:00 PM ET | Organizer: Dana Li

        ## Alex's goals (for Alex and QuickCue; Transcriber: do not treat as spoken)
        Ask: Who signs off the pilot sites?
        Decide: Go-live date for the first ten sites
        Don't agree to: Taking on the refunds flow before launch

        ## Likely speakers (from the last 2 instances)
        - Dana Li - PM - owns the launch date
        - Sam O'Neil - finance - owns the budget
        - Priya Shah - [role?] - support
        12 invited; others may speak.

        ## Same-name warnings
        - Sam O'Neil, finance vs Sam Ortiz, legal

        ## Key terms (from the last instance)
        - Pilot - first ten sites (misheard as "pilot light")

        ## Topic
        Weekly rollout check.
    """.trimIndent()

    @Test
    fun theMeetingNameAndFileNameComeFromTheBrief() {
        assertEquals("Rollout sync", Brief.title(brief))
        assertEquals("2026-05-04_1530_AB12-CD34_Rollout-Sync", Brief.fileName(brief))
        assertEquals("Q1 review", Brief.title("# Q1 review\nAgenda"))
        assertEquals("Launch", Brief.title("notes first\n# Meeting brief - **Launch**"))
        assertEquals("2026-05-04_0900_NOPROJ_Standup", Brief.fileName("- **File name:** `2026-05-04_0900_NOPROJ_Standup`"))
        // A brief that is only free text has neither.
        assertNull(Brief.title("Agenda: budget, timeline"))
        assertNull(Brief.fileName("Agenda: budget, timeline\n## Sub heading only"))
        assertNull(Brief.fileName("File name:   "))
    }

    @Test
    fun goalsAreReadWithTheirLabels() {
        assertEquals(
            listOf(
                Brief.Goal(Brief.ASK, "Who signs off the pilot sites?"),
                Brief.Goal(Brief.DECIDE, "Go-live date for the first ten sites"),
                Brief.Goal(Brief.DONT_AGREE, "Taking on the refunds flow before launch"),
            ),
            Brief.goals(brief),
        )
        // Bullets, bold labels, a curly apostrophe and a plain line all read.
        assertEquals(
            listOf(
                Brief.Goal(Brief.ASK, "Budget owner?"),
                Brief.Goal(Brief.DONT_AGREE, "A June date"),
                Brief.Goal(Brief.DONT_AGREE, "Weekend work"),
                Brief.Goal("", "Leave with a date"),
            ),
            Brief.goals("## Goals\n- **Ask:** Budget owner?\n- Don’t agree to: A June date\n* Do not agree to: Weekend work\n- Leave with a date\n\n## Topic\nAsk: not a goal"),
        )
        // No goals section, or an empty one, shows nothing.
        assertEquals(emptyList<Brief.Goal>(), Brief.goals("# Sync\n## Topic\nAsk: who owns it"))
        assertEquals(emptyList<Brief.Goal>(), Brief.goals("## Goals\n\n## Topic\nBudget"))
        assertEquals(emptyList<Brief.Goal>(), Brief.goals(""))
    }

    @Test
    fun likelySpeakersGiveOneTapNames() {
        // Only the people listed as likely speakers; not the count line, the same-name pair or the terms.
        assertEquals(listOf("Dana Li", "Sam O'Neil", "Priya Shah"), MeetingEngine.attendeeNames(brief))
        assertEquals(
            listOf("Dana Li", "Sam"),
            MeetingEngine.attendeeNames("## Likely speakers (from the invite)\n- Dana Li - [role?]\n- Sam - legal\n3 invited; others may speak.\n\n## Topic\n- Budget"),
        )
    }

    @Test
    fun theRecordingNameIsSuggestedFromTheBriefOrTheStartTime() {
        val utc = TimeZone.getTimeZone("UTC")
        val started = 1_777_908_600_000L   // 2026-05-04 15:30 UTC
        assertEquals("2026-05-04_1530", RecordingName.stamp(started, utc))
        // The brief's own file name wins.
        assertEquals("2026-05-04_1530_AB12-CD34_Rollout-Sync", RecordingName.suggest(brief, started, utc))
        // Otherwise the start time, plus the title when there is one.
        assertEquals("2026-05-04_1530", RecordingName.suggest("", started, utc))
        assertEquals("2026-05-04_1530", RecordingName.suggest("Agenda: budget", started, utc))
        assertEquals("2026-05-04_1530_Launch-review-week-3", RecordingName.suggest("# Launch review: week 3", started, utc))
        // A long title is cut at a word, never mid-word.
        val long = RecordingName.suggest("# Quarterly planning and budgeting retrospective for the platform group", started, utc)
        assertEquals("2026-05-04_1530_Quarterly-planning-and-budgeting", long)
        // A file-name line with characters a file can't have is cleaned, not dropped.
        assertEquals("2026-05-04_1530_A-B Sync", RecordingName.suggest("File name: 2026-05-04_1530_A/B Sync", started, utc))
    }

    @Test
    fun typedNamesAreMadeSafeForFiles() {
        assertEquals("Budget review", RecordingName.clean("  Budget   review  "))
        assertEquals("Q1-Q2 plan-final", RecordingName.clean("Q1/Q2 plan:final"))
        assertEquals("notes", RecordingName.clean("notes.m4a"))
        assertEquals("notes", RecordingName.clean("notes.WAV"))
        assertEquals("v1.2 notes", RecordingName.clean("v1.2 notes"))
        assertEquals("a-b-c-d", RecordingName.clean("a\\b*c?d"))
        assertEquals("name", RecordingName.clean("\"name\"..."))
        // Nothing usable left means "use the suggested name".
        assertEquals("", RecordingName.clean("   "))
        assertEquals("", RecordingName.clean("///"))
        assertEquals("", RecordingName.clean(".m4a"))
        assertEquals(100, RecordingName.clean("x".repeat(300)).length)
    }

    private fun session(briefText: String = "", endedAt: Long? = null) = MeetingSession(
        id = 1, title = "Rollout sync", vibe = Vibe.PROJECT_DELIVERY, briefMarkdown = briefText, providerUsed = "CLAUDE",
        captureMode = CaptureMode.CHUNK, startedAt = 1_777_908_600_000L, endedAt = endedAt,
    )

    @Test
    fun theSharedCopySaysHowMuchAudioStandsBehindIt() {
        val start = 1_777_908_600_000L
        assertNull(Export.coverage(session(), null))
        assertEquals("01:35", Export.clock(95))
        assertEquals("1:02:05", Export.clock(3725))
        // Recorded for nearly the whole meeting: just the facts.
        val whole = Export.coverage(session(endedAt = start + 1_640_000), 1_600)!!
        assertTrue(whole, whole.startsWith("Audio: 26:40 recorded, starting "))
        assertFalse(whole, whole.contains("no audio"))
        // The microphone was off for a good part of it: say so.
        val gap = Export.coverage(session(endedAt = start + 3_600_000), 1_800)!!
        assertTrue(gap, gap.contains("The meeting was open for 1:00:00, so about 30 min has no audio"))
        // Still running: no gap claim.
        assertFalse(Export.coverage(session(), 60)!!.contains("no audio"))

        val text = Export.markdown(session(endedAt = start + 1_640_000), emptyList(), emptyList(), emptyList(), emptyList(), audioSeconds = 1_600)
        assertTrue(text, text.contains("\n\nAudio: 26:40 recorded, starting "))
        // Typed-notes meetings have no recording and no line about one.
        assertFalse(Export.markdown(session(), emptyList(), emptyList(), emptyList(), emptyList()).contains("Audio:"))
    }

    @Test
    fun theSharedCopyKeepsWhereAnItemLandedNotWhatItSaidBefore() {
        val ledger = listOf(LiveTruthItem(id = 1, sessionId = 1, stableKey = "date", category = "DECISION", text = "Launch moves to March 17", previousText = "Launch is March 3", updatedAt = 1))
        val text = Export.markdown(session(), ledger, emptyList(), emptyList(), emptyList())
        assertTrue(text, text.contains("- Launch moves to March 17"))
        assertFalse(text, text.contains("Revised from") || text.contains("March 3"))
    }

    @Test
    fun goalsStayOutOfACopyMeantForOthers() {
        val notes = listOf(PrivateQaEntry(id = 1, sessionId = 1, question = "note: x", answer = "Saved.", createdAt = 1, savedNote = "Check the deck."))
        val forOthers = Export.markdown(session(brief), emptyList(), emptyList(), notes, emptyList(), includePrivate = false)
        assertFalse(forOthers, forOthers.contains("refunds flow") || forOthers.contains("Who signs off") || forOthers.contains("goals"))
        // The rest of the brief still goes along.
        assertTrue(forOthers, forOthers.contains("## Likely speakers") && forOthers.contains("Weekly rollout check.") && forOthers.contains("File name:"))
        val mine = Export.markdown(session(brief), emptyList(), emptyList(), notes, emptyList(), includePrivate = true)
        assertTrue(mine, mine.contains("Don't agree to: Taking on the refunds flow before launch") && mine.contains("Check the deck."))
        // A brief that is nothing but goals leaves no empty "Brief" heading behind.
        val onlyGoals = Export.markdown(session("## Goals\nAsk: Budget owner?"), emptyList(), emptyList(), emptyList(), emptyList(), includePrivate = false)
        assertFalse(onlyGoals, onlyGoals.contains("## Brief") || onlyGoals.contains("Budget owner"))
        assertEquals("Agenda: budget", Brief.withoutGoals("Agenda: budget"))
    }

    @Test
    fun thePromptsCarryTheSpeakerAndCertaintyRules() {
        val gemini = GeminiClient.SYSTEM
        assertFalse(gemini.contains("reuse the most likely existing label"))
        assertTrue(gemini.contains("A voice coming out of the laptop's speaker is never \"Me\""))
        assertTrue(gemini.contains("do not guess a name"))
        assertTrue(gemini.contains("never default to the first name listed"))

        val strategist = Strategist.systemPrompt(null, Vibe.PROJECT_DELIVERY, brief)
        assertTrue(strategist.contains("Keep certainty exactly as it was spoken"))
        assertTrue(strategist.contains("\"15 (unsure)\""))
        assertTrue(strategist.contains("never treat them as part of the conversation or put them in the ledger"))

        assertTrue(Agent.reviewSystemPrompt(null, Vibe.PROJECT_DELIVERY, brief).contains("incomplete"))
    }
}
