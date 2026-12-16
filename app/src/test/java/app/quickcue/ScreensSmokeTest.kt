package app.quickcue

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import app.quickcue.audio.Pcm
import app.quickcue.audio.RecordingFolder
import app.quickcue.audio.RecordingSaver
import app.quickcue.audio.Wav
import app.quickcue.data.AboutMeProfile
import app.quickcue.data.ApiUsage
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.PrivateQaEntry
import app.quickcue.data.SignalItem
import app.quickcue.data.Vibe
import app.quickcue.data.TranscriptSegment
import app.quickcue.data.CaptureMode
import app.quickcue.data.ClaudeRouting
import app.quickcue.data.ModelJob
import app.quickcue.data.Pace
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Drives the real screens end to end without a phone and saves a screenshot of each to
 * app/build/outputs/roborazzi. Fails if any screen crashes or an expected element is missing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreensSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = rule.activity.application as QuickCueApp

    // With a sheet or dialog open there are two roots; the last one is the one on top.
    private fun shot(name: String) = rule.onAllNodes(androidx.compose.ui.test.isRoot()).onLast()
        .captureRoboImage("build/outputs/roborazzi/$name.png")

    private fun waitFor(text: String) = rule.waitUntil(5000) {
        rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun seedLiveMeeting(): Long = runBlocking {
        val dao = app.db.dao()
        dao.saveAboutMe(AboutMeProfile(role = "Product lead, Payments", redLines = "No new scope before March", updatedAt = 1))
        val id = app.engine.startSession(Vibe.PROJECT_DELIVERY, "Q1 launch readiness review")
        dao.insertSignal(SignalItem(sessionId = id, type = "ASK_NEXT", title = "Who owns the final go/no-go call on March 17?", detail = "No owner was named", createdAt = 1))
        dao.insertSignal(SignalItem(sessionId = id, type = "ASK_NEXT", title = "What has to be true for legal to sign off this week?", detail = "Sign-off is the critical path", createdAt = 1))
        dao.insertSignal(SignalItem(sessionId = id, type = "WATCH_OUT", title = "Legal sign-off has no date", detail = "Sam said legal is reviewing but gave no day.", suggestedCounter = "Which day this week will legal confirm?", createdAt = 1))
        dao.insertSignal(SignalItem(sessionId = id, type = "WATCH_OUT", title = "Scope creeping onto you", detail = "Dana suggested your team also takes the refunds flow before launch.", suggestedCounter = "What would we drop to fit refunds in before March 17?", createdAt = 1))
        dao.insertLedger(LiveTruthItem(sessionId = id, stableKey = "launch-date", category = "DECISION", text = "Launch moves to March 17", previousText = "Launch is March 3", updatedAt = 1))
        dao.insertLedger(LiveTruthItem(sessionId = id, stableKey = "deck", category = "MY_PROMISE", text = "Send the revised rollout deck", owner = "Me", dueDate = "Friday", updatedAt = 1))
        dao.insertLedger(LiveTruthItem(sessionId = id, stableKey = "legal", category = "OTHERS_PROMISE", text = "Sam gets legal sign-off on the new terms", owner = "Sam", dueDate = "Wednesday", isCompleted = true, updatedAt = 1))
        dao.insertQa(PrivateQaEntry(sessionId = id, question = "note: check the rollout deck numbers after this", answer = "Saved.", createdAt = 1, savedNote = "Check the rollout deck numbers after this call."))
        dao.insertQa(PrivateQaEntry(sessionId = id, question = "What did Sam commit to?", answer = "Sam committed to getting legal sign-off on the new terms by Wednesday. Say: \"Sam, is Wednesday still solid?\"", createdAt = 2))
        id
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun fullFlowDarkPortrait() {
        waitFor("Add your Claude API key")
        rule.onNodeWithText("Fill in About Me").assertExists()
        shot("01-launchpad-first-run")

        rule.onNodeWithContentDescription("Settings").performClick()
        waitFor("Test Claude")
        shot("02-settings")
        rule.onNodeWithText("Test Gemini").performScrollTo().assertExists()
        rule.onNodeWithText("High").assertExists()
        shot("02b-settings-gemini")
        rule.onNodeWithText("Smart speaker names").performScrollTo().assertExists()
        rule.onNodeWithText("Longest meeting").performScrollTo().assertExists()
        rule.onNodeWithText("Smart stop").assertExists()
        shot("02d-settings-smart-stop")
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

        // Desk audio is the default and needs a Gemini key, so the button says what is missing.
        waitFor("Add your Gemini API key")
        rule.onNodeWithText("Add Gemini key to start").performScrollTo().assertExists()
        shot("02c-launchpad-listening-modes")
        rule.onNodeWithText("Live captions").performScrollTo().performClick()
        waitFor("Start listening")
        rule.onNodeWithText("Typed notes").performScrollTo().performClick()
        waitFor("Start meeting")
        // Personal mode: for casual conversations or thinking out loud. No consent prompt anywhere on the way in.
        rule.onNodeWithText("Personal").performScrollTo().performClick()
        waitFor("A note to self, thinking out loud")
        // Three types only; the older names are gone. Personal leaves the work profile out, and says so.
        rule.onNodeWithText("Project").assertExists()
        rule.onNodeWithText("Professional").assertExists()
        listOf("Auto", "Team", "Group", "1:1", "Exec Visibility").forEach { rule.onAllNodesWithText(it).assertCountEquals(0) }
        rule.onNodeWithText("Left out of Personal").assertExists()
        shot("02e-launchpad-personal")
        rule.onNodeWithText("Start meeting").performScrollTo().performClick()
        waitFor("ASK THIS NEXT")
        rule.onNodeWithText("All clear").assertExists()
        shot("03-live-empty")

        // The type can be switched mid-meeting from the top bar, and switched back.
        rule.onNodeWithText("PERS").performClick()
        waitFor("Meeting type")
        waitFor("Changes the coaching from here on")
        shot("03b-type-dialog")
        rule.onNodeWithText("Professional").performClick()
        waitFor("PROF")
        assert(runBlocking { app.db.dao().sessionOnce(1) }!!.let { it.vibe == Vibe.PROFESSIONAL && it.title.startsWith("Meeting") })
        rule.onNodeWithText("PROF").performClick()
        waitFor("Meeting type")
        rule.onNodeWithText("Personal").performClick()
        waitFor("PERS")

        // Transcript is a full page now, reached by its tab or a swipe.
        rule.onNodeWithText("Transcript").performClick()
        waitFor("Type or paste a note")
        waitFor("Nothing yet. Type or paste")
        // Add a note with no API key: the note must be kept and a clear banner shown.
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Type or paste a note")).performTextInput("Dana says launch moves to March 17")
        rule.onNodeWithContentDescription("Add note").performClick()
        waitFor("Dana says launch moves to March 17")
        shot("04-transcript-page")
        // Let the engine's 1.5s batching timer run (Robolectric's clock only moves when told to).
        // Repeated because the work hops between the main thread and database/disk threads.
        repeat(20) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
        waitFor("Add your Claude API key in Settings")
        shot("05-live-missing-key-banner")
        assert(runBlocking { app.db.dao().sessionOnce(1) }!!.let { it.vibe == Vibe.PERSONAL && it.title.startsWith("Personal") })

        // The chat page explains itself when empty, and a message with no key fails without losing anything.
        rule.onNodeWithText("Chat").performClick()
        waitFor("Your private line to the meeting agent")
        shot("05b-chat-empty")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Note, question or correction", substring = true)).performTextInput("note: ask Dana for the deck")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Add your Claude API key in Settings.").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Cues").performClick()
        waitFor("ASK THIS NEXT")
        runBlocking { app.prefs.setCaptureMode(CaptureMode.CHUNK) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun speakerNamesCanBeCorrectedLive() {
        val id = runBlocking {
            val id = app.engine.startSession(Vibe.PROJECT_DELIVERY, "Attendees: Dana, Sam (legal)", CaptureMode.CHUNK)
            listOf(
                "Speaker 1: Legal still hasn't signed off on the new terms.",
                "Me: What has to be true for sign-off this week?",
                "Speaker 2: I can chase them today.",
                "Speaker 1: Then [[March 17]] holds.",
            ).forEach {
                app.db.dao().insertSegment(TranscriptSegment(sessionId = id, text = it, source = MeetingEngine.SOURCE_AUDIO, createdAt = 1, isSynced = true))
            }
            id
        }
        waitFor("MEETING IN PROGRESS")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("MIC OFF")
        rule.onNodeWithText("Transcript").performClick()
        // Two voices without a name plus one line with a doubted word.
        waitFor("3 TO REVIEW")
        shot("11-transcript-speakers")

        // The badge brings forward only what needs the user.
        rule.onNodeWithText("3 TO REVIEW").performClick()
        waitFor("SPEAKERS WITHOUT A NAME")
        rule.onNodeWithText("WORDS TO CONFIRM").assertExists()
        rule.onNodeWithText("Speaker 1 \u00B7 2 lines").assertExists()
        rule.onAllNodesWithText("Me: What has to be true", substring = true).assertCountEquals(0)
        shot("11b-review-list")

        rule.onNodeWithText("Speaker 1 \u00B7 2 lines").performClick()
        waitFor("Who said this?")
        rule.onNodeWithText("Sam").assertExists()                      // attendee from the brief
        rule.onNodeWithText("Dana").performClick()                     // one tap instead of typing
        shot("12-speaker-dialog")
        rule.onNodeWithText("Rename \"Speaker 1\" everywhere").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Speaker 1", substring = true).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("Speaker 2 \u00B7 1 line").assertExists()
        rule.onNodeWithText("SHOW ALL").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Dana").fetchSemanticsNodes().size == 2 }
        waitFor("2 TO REVIEW")

        // One line only: Speaker 2's line was really the user.
        rule.onNodeWithText("Speaker 2").performClick()
        waitFor("Who said this?")
        rule.onAllNodesWithText("Me").onLast().performClick()          // the suggestion chip
        rule.onNodeWithText("Just this line").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Speaker 2").fetchSemanticsNodes().isEmpty() }
        shot("13-transcript-corrected")

        // The flagged line: open it, fix the words, and the flag is gone.
        rule.onNodeWithText("Then March 17 holds.").performClick()
        waitFor("Did I hear this right?")
        rule.onNodeWithText("Yes, that's right").assertExists()
        shot("14-confirm-unclear-words")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Then March 17 holds.")).performTextReplacement("Then March 27 holds.")
        rule.onNodeWithText("Save").performClick()
        waitFor("Then March 27 holds.")
        rule.onAllNodesWithText("TO REVIEW", substring = true).assertCountEquals(0)

        val lines = runBlocking { app.db.dao().transcriptOnce(id) }.map { it.text }
        assert(lines.take(4) == listOf(
            "Dana: Legal still hasn't signed off on the new terms.",
            "Me: What has to be true for sign-off this week?",
            "Me: I can chase them today.",
            "Dana: Then March 27 holds.",
        )) { lines }
        assert(lines[4].contains("\"Speaker 1\" is Dana")) { lines }
        // Setting one line by hand locks it against automatic changes; a rename does not.
        val locked = runBlocking { app.db.dao().transcriptOnce(id) }.take(4).map { it.speakerLocked }
        assert(locked == listOf(false, false, true, false)) { locked }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun liveCardsDarkPortrait() {
        val id = seedLiveMeeting()
        runBlocking {
            val dao = app.db.dao()
            // A word nobody confirmed, an alert the AI retired, and what the calls used.
            dao.insertSegment(TranscriptSegment(sessionId = id, text = "Sam: Legal confirms on [[Thursday]].", source = "AUDIO", createdAt = 1, isSynced = true))
            dao.insertSignal(SignalItem(sessionId = id, type = "WATCH_OUT", title = "Budget owner unclear", detail = "Nobody took the budget line.", isDismissed = true, resolvedHow = "Priya took it", createdAt = 1))
            dao.saveUsage(ApiUsage(id, "Claude", "claude-opus-5-5", calls = 42, inputTokens = 180_000, cacheReadTokens = 900_000, cacheWriteTokens = 30_000, outputTokens = 21_000))
            dao.saveUsage(ApiUsage(id, "Gemini", "gemini-3.8-flash", calls = 60, inputTokens = 260_000, outputTokens = 30_000))
        }
        waitFor("MEETING IN PROGRESS")
        shot("06-launchpad-meeting-in-progress")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("Who owns the final go/no-go")
        rule.onNodeWithText("UPDATED").assertExists()
        // Watch outs: the newest is open, the older one is folded to its title until tapped.
        rule.onNodeWithText("Scope creeping onto you").assertExists()
        rule.onNodeWithText("Ask: What would we drop to fit refunds in before March 17?").assertExists()
        rule.onAllNodesWithText("Sam said legal is reviewing", substring = true).assertCountEquals(0)
        // An alert the AI took down is still named, so a wrong call can't pass unseen.
        rule.onNodeWithText("Settled: Budget owner unclear (Priya took it)").assertExists()
        rule.onNodeWithText("PROJ").assertExists()
        shot("07-live-cards-dark")
        rule.onNodeWithText("Legal sign-off has no date").performScrollTo().performClick()
        waitFor("Sam said legal is reviewing")
        rule.onNodeWithText("Legal sign-off has no date").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Sam said legal is reviewing", substring = true).fetchSemanticsNodes().isEmpty() }

        // The chat keeps notes to self apart from answers.
        rule.onNodeWithText("Chat").performClick()
        waitFor("NOTE SAVED")
        rule.onNodeWithText("Check the rollout deck numbers after this call.").assertExists()
        shot("07b-chat")
        rule.onNodeWithText("Cues").performClick()
        waitFor("ASK THIS NEXT")

        // Marking a question as asked removes it.
        rule.onNodeWithText("Who owns the final go/no-go call on March 17?").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Who owns the final go/no-go", substring = true).fetchSemanticsNodes().isEmpty() }

        // Finish goes to the saved summary, even with no key and nothing to sync.
        rule.onNodeWithText("Finish").performClick()
        waitFor("Finish this meeting?")
        rule.onAllNodesWithText("Finish")[1].performClick()
        waitFor("Meeting saved")
        waitFor("Launch moves to March 17")
        shot("08-summary")

        // The summary names how an alert was settled and what the meeting cost. Cost never goes into an email.
        rule.onNodeWithText("Settled in the meeting: Priya took it").assertExists()
        rule.onNodeWithText("API cost \u00b7 estimate").performScrollTo().assertExists()
        rule.onNodeWithText("Claude \u00b7 claude-opus-5-5").assertExists()
        rule.onNodeWithText("$1.47").assertExists()                      // 180k in, 900k cached, 30k cache writes, 21k out on Opus 5.5
        rule.onNodeWithText("42 calls \u00b7 1.1M in \u00b7 21k out").assertExists()
        rule.onNode(androidx.compose.ui.test.hasText("From the token counts each API returned", substring = true)).performScrollTo()
        shot("08c-summary-cost")

        // Words nobody confirmed during the meeting are listed for one pass, and confirming clears the list.
        rule.onNodeWithText("To confirm \u00b7 1").performScrollTo().assertExists()
        shot("08d-summary-to-confirm")
        rule.onNodeWithText("Sam: Legal confirms on Thursday.").performScrollTo().performClick()
        waitFor("Did I hear this right?")
        rule.onNodeWithText("Yes, that's right").performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("To confirm", substring = true).fetchSemanticsNodes().isEmpty() }
        assert(runBlocking { app.db.dao().transcriptOnce(id) }.none { it.text.contains("[[") })

        // Email: private notes stay out unless ticked, and the meeting goes to an email app.
        rule.onNodeWithText("Email").performClick()
        waitFor("Email this meeting")
        shot("08b-email-dialog")
        rule.onNodeWithText("Open email").performClick()
        val sent = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        assert(sent.action == android.content.Intent.ACTION_SENDTO && sent.data.toString() == "mailto:") { sent }
        val body = sent.getStringExtra(android.content.Intent.EXTRA_TEXT).orEmpty()
        assert(body.contains("Launch moves to March 17")) { body }
        assert(!body.contains("rollout deck numbers") && !body.contains("What did Sam commit to?")) { body }
        assert(body.contains("(Settled in the meeting: Priya took it)") && !body.contains("API cost") && !body.contains("$1.47")) { body }
        assert(!sent.getStringExtra(android.content.Intent.EXTRA_SUBJECT).isNullOrBlank())

        rule.onNodeWithText("Share").performClick()
        waitFor("Share this meeting")
        rule.onNodeWithText("My notes, private chat and goals").performClick()
        rule.onAllNodesWithText("Share").onLast().performClick()
        val chooser = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        @Suppress("DEPRECATION")
        val shared = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assert(shared.getStringExtra(android.content.Intent.EXTRA_TEXT).orEmpty().contains("Check the rollout deck numbers after this call.")) { shared }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-xxhdpi")
    fun liveCardsLightXl() {
        runBlocking { app.prefs.setXlText(true) }
        seedLiveMeeting()
        waitFor("MEETING IN PROGRESS")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("Who owns the final go/no-go")
        shot("09-live-cards-light-xl")
        runBlocking { app.prefs.setXlText(false) }
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-night-xxhdpi")
    fun liveCardsLandscape() {
        seedLiveMeeting()
        waitFor("MEETING IN PROGRESS")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("Who owns the final go/no-go")
        rule.onNodeWithText("Chat").assertExists()                     // tabs share the top row when wide
        shot("10-live-cards-landscape")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun quickStartBeginsWithoutAnyQuestions() {
        // Live captions needs no Gemini key, so the whole one-tap path can run here.
        runBlocking { app.prefs.setCaptureMode(CaptureMode.SPEECH) }
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS)
        waitFor("Quick start")
        rule.onAllNodesWithText("Record now").assertCountEquals(0)      // one start, not two competing buttons
        shot("15-launchpad-quick-start")
        rule.onNodeWithText("Quick start").performClick()
        waitFor("ASK THIS NEXT")
        val session = runBlocking { app.db.dao().activeSession().first() }!!
        assert(session.vibe == Vibe.AUTO && session.title.startsWith("Meeting") && session.briefMarkdown.isEmpty()) { session }
        assert(session.captureMode == CaptureMode.SPEECH) { session }
        runBlocking { app.finishMeeting(session.id); app.prefs.setCaptureMode(CaptureMode.CHUNK) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun quickStartWithoutAGeminiKeyGoesStraightToSettings() {
        runBlocking { app.prefs.setCaptureMode(CaptureMode.CHUNK) }
        waitFor("Quick start")
        rule.onNodeWithText("Quick start").performClick()
        waitFor("Test Gemini")
        assert(runBlocking { app.db.dao().activeSession().first() } == null)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun theQuickStartShortcutOpensTheMeetingAlreadyRunning() {
        val id = seedLiveMeeting()
        rule.activityRule.scenario.onActivity {
            it.onNewIntent(android.content.Intent(MainActivity.ACTION_RECORD_NOW))
        }
        // No second meeting is started; the running one comes to the front.
        waitFor("Who owns the final go/no-go")
        assert(runBlocking { app.db.dao().activeSession().first() }!!.id == id)
    }

    // ---- Recordings, the brief's goals and the full meeting list ----

    private val newBrief = """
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
        12 invited; others may speak.

        ## Topic
        Weekly rollout check.
    """.trimIndent()

    private data class Copied(val name: String, val mime: String)
    private val copied = java.util.concurrent.CopyOnWriteArrayList<Copied>()

    /** Swaps the phone's shared storage and audio encoder for stand-ins that record what they were asked to do. */
    private fun useStandInFolder() {
        app.recordings = RecordingSaver(
            dao = app.db.dao(),
            settings = { app.prefs.settings.first() },
            cacheDir = app.cacheDir,
            folder = { _ -> RecordingFolder { _, name, mime -> copied += Copied(name, mime); "Recordings/QuickCue/$name" } },
            encode = { _, out -> out.writeBytes(ByteArray(2048) { 1 }) },
        )
    }

    /** Puts [seconds] of recorded audio where a meeting's recording lives and points the meeting at it. */
    private fun giveRecording(id: Long, seconds: Int = 95) = runBlocking {
        val file = java.io.File(app.filesDir, "recordings/meeting_$id.wav").apply { parentFile!!.mkdirs() }
        file.writeBytes(Wav.wrap(ByteArray(seconds * Pcm.BYTES_PER_SECOND)))
        val dao = app.db.dao()
        dao.updateSession(dao.sessionOnce(id)!!.copy(audioFilePath = file.absolutePath))
        file
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun aRecordedMeetingIsNamedAtFinishAndCanBePlayedSavedAndShared() {
        useStandInFolder()
        val id = runBlocking { app.engine.startSession(Vibe.PROJECT_DELIVERY, newBrief, CaptureMode.CHUNK) }
        val wav = giveRecording(id)
        waitFor("MEETING IN PROGRESS")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("MIC OFF")

        // The brief's goals are on the Cues page exactly as QuickCue was given them.
        waitFor("FROM YOUR BRIEF")
        rule.onNodeWithText("Who signs off the pilot sites?").performScrollTo().assertExists()
        rule.onNodeWithText("DON'T AGREE TO").assertExists()
        rule.onNodeWithText("Taking on the refunds flow before launch").assertExists()
        shot("16-live-goals-from-brief")

        // Likely speakers from the brief are one-tap names.
        assert(MeetingEngine.attendeeNames(newBrief) == listOf("Dana Li", "Sam O'Neil"))

        // Finish asks what to call the recording, prefilled from the brief's file-name line.
        rule.onNodeWithText("Finish").performClick()
        waitFor("Finish this meeting?")
        rule.onNodeWithText("A copy goes to Recordings/QuickCue when the meeting ends.").assertExists()
        rule.onNodeWithText("2026-05-04_1530_AB12-CD34_Rollout-Sync").assertExists()
        shot("17-finish-recording-name")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("2026-05-04_1530_AB12-CD34_Rollout-Sync"))
            .performTextReplacement("Rollout sync: May 4")
        rule.onAllNodesWithText("Finish")[1].performClick()
        waitFor("Meeting saved")
        // The summary is headed by the meeting's name and the copy was made under the typed name, cleaned for a file.
        waitFor("Copied to Recordings/QuickCue/Rollout sync- May 4.m4a")
        rule.onNodeWithText("Rollout sync").assertExists()
        assert(copied.toList() == listOf(Copied("Rollout sync- May 4.m4a", "audio/mp4"))) { copied }
        rule.onNodeWithText("Recording").performScrollTo().assertExists()
        rule.onNodeWithText("01:35 \u00b7 2 MB kept inside QuickCue").assertExists()
        rule.onNodeWithText("Share recording").performScrollTo().assertExists()
        shot("18-summary-recording")

        // Play and pause.
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(wav.absolutePath),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(95_000, 0),
        )
        rule.onNodeWithText("Play").performClick()
        waitFor("Pause")
        rule.onNodeWithText("Pause").performClick()
        waitFor("Play")

        // Save again under another name.
        rule.onNodeWithText("Save again").performClick()
        waitFor("Save the recording")
        rule.onNodeWithText("A copy goes to Recordings/QuickCue. QuickCue keeps its own.").assertExists()
        shot("19-save-recording-dialog")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Rollout sync- May 4")).performTextReplacement("Rollout week 3")
        rule.onNodeWithText("Save").performClick()
        waitFor("Copied to Recordings/QuickCue/Rollout week 3.m4a")
        assert(copied.last() == Copied("Rollout week 3.m4a", "audio/mp4")) { copied }

        // Share hands the compressed file to another app, readable by it.
        rule.onNodeWithText("Share recording").performClick()
        rule.waitUntil(5000) { org.robolectric.Shadows.shadowOf(app).peekNextStartedActivity() != null }
        val chooser = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION")
        val stream = send.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)!!
        assert(send.action == android.content.Intent.ACTION_SEND && send.type == "audio/mp4") { send }
        assert(stream.authority == "app.quickcue.files" && stream.lastPathSegment == "Rollout week 3.m4a") { stream }
        assert(send.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && send.clipData != null) { send }
        // The name handed over keeps its ending, so the app receiving it (Drive, for one) stores a file that opens as audio.
        assert(send.getStringExtra(android.content.Intent.EXTRA_SUBJECT) == "Rollout week 3.m4a") { send.extras.toString() }
        assert(send.getStringExtra(android.content.Intent.EXTRA_TITLE) == "Rollout week 3.m4a") { send.extras.toString() }

        // The email keeps the goals out unless private notes are ticked, and says how much audio there is.
        rule.onNodeWithText("Email").performClick()
        waitFor("Email this meeting")
        rule.onNodeWithText("Open email").performClick()
        val body = org.robolectric.Shadows.shadowOf(app).nextStartedActivity.getStringExtra(android.content.Intent.EXTRA_TEXT).orEmpty()
        assert(body.contains("Audio: 01:35 recorded, starting ")) { body }
        assert(!body.contains("refunds flow") && !body.contains("Who signs off") && body.contains("## Likely speakers")) { body }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun aMeetingRecordedBeforeThisVersionCanStillBeSaved() {
        useStandInFolder()
        // What 0.3.3 left behind: a finished meeting with its recording, never named and never copied.
        val id = runBlocking {
            val id = app.engine.startSession(Vibe.PROFESSIONAL, "", CaptureMode.CHUNK)
            app.engine.finish(id)
            id
        }
        giveRecording(id, seconds = 30)
        // Enough older meetings that the home screen folds them away.
        runBlocking { repeat(11) { app.engine.finish(app.engine.startSession(Vibe.PERSONAL, "# Catch-up ${it + 1}")) } }

        waitFor("Recent meetings")
        rule.onNodeWithText("Show all 12 meetings").performScrollTo().assertExists()
        shot("20-launchpad-recent")
        rule.onNodeWithText("Show all 12 meetings").performClick()
        waitFor("All meetings \u00b7 12")
        rule.onNodeWithText("Show recent only").performScrollTo().assertExists()
        rule.onNodeWithText("Catch-up 1").performScrollTo().assertExists()   // a meeting's name comes from its brief
        shot("21-launchpad-all-meetings")

        // The oldest one is the recorded meeting; nothing was copied on its own.
        rule.onAllNodesWithText("Professional", substring = true).onLast().performScrollTo().performClick()
        waitFor("Meeting saved")
        waitFor("Not copied to Recordings/QuickCue yet.")
        assert(copied.isEmpty()) { copied }
        rule.onNodeWithText("Play").assertExists()
        rule.onNodeWithText("Save to folder").performScrollTo().performClick()
        waitFor("Save the recording")
        rule.onNodeWithText("Save").performClick()
        waitFor("Copied to Recordings/QuickCue/")
        assert(copied.single().let { Regex("\\d{4}-\\d{2}-\\d{2}_\\d{4}\\.m4a").matches(it.name) }) { copied }
        rule.onNodeWithText("Save again").assertExists()
        shot("22-summary-old-meeting-saved")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun settingsSayWhereRecordingsGo() {
        waitFor("Quick start")
        rule.onNodeWithContentDescription("Settings").performClick()
        waitFor("Test Claude")
        rule.onNodeWithText("Recordings").performScrollTo().assertExists()
        rule.onNodeWithText("Recordings/QuickCue").assertExists()
        rule.onNodeWithText("Choose folder").performScrollTo().assertExists()
        rule.onAllNodesWithText("Use default").assertCountEquals(0)
        rule.onNodeWithText("Copy after each meeting").performScrollTo().assertExists()
        shot("23-settings-recordings")
        // A picked folder is named in words and can be dropped again.
        runBlocking { app.prefs.setRecordingFolder("content://com.android.externalstorage.documents/tree/primary%3AQuickCue", "Internal storage/QuickCue") }
        waitFor("Internal storage/QuickCue")
        rule.onNodeWithText("Use default").performScrollTo().performClick()
        waitFor("Recordings/QuickCue")
        rule.onNodeWithText("WAV \u00b7 original").performScrollTo().performClick()
        waitFor("The recording exactly as captured")
        rule.onNodeWithText("M4A \u00b7 small").performClick()
        waitFor("Compressed like a voice memo")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun aLedgerLineCanBeEditedByHand() {
        val id = seedLiveMeeting()
        waitFor("MEETING IN PROGRESS")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("Send the revised rollout deck")
        rule.onNodeWithText("Send the revised rollout deck").performScrollTo().performClick()
        waitFor("Done")
        shot("24-edit-ledger-dialog")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Send the revised rollout deck"))
            .performTextReplacement("Send the revised rollout deck and the budget")
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText("Save").performClick()
        waitFor("Send the revised rollout deck and the budget")
        val row = runBlocking { app.db.dao().ledgerOnce(id) }.single { it.stableKey == "deck" }
        assert(row.text == "Send the revised rollout deck and the budget" && row.isCompleted) { row }
    }

    // ---- Paces and model picks ----

    /** A microphone in a silent room, running a few times faster than real time. */
    @Suppress("DEPRECATION")
    private fun silentMic() = org.robolectric.shadows.ShadowAudioRecord.setSource(
        object : org.robolectric.shadows.ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, blocking: Boolean): Int {
                Thread.sleep(20)
                java.util.Arrays.fill(audioData, offsetInBytes, offsetInBytes + sizeInBytes, 0)
                return sizeInBytes
            }
        }
    )

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun recordOnlyStartsWithoutAGeminiKeyAndThePaceIsSwitchedLive() {
        useStandInFolder()
        silentMic()
        runBlocking { app.prefs.setCaptureMode(CaptureMode.CHUNK) }
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS)
        waitFor("Quick start")
        rule.onNodeWithText("Claude \u00b7 smart picks (a model per job)").performScrollTo().assertExists()

        // Desk audio offers a pace. A work meeting starts Live; a personal note starts On demand.
        rule.onNodeWithText("Pace").performScrollTo().assertExists()
        rule.onNodeWithText("Cues update after every piece of audio", substring = true).assertExists()
        rule.onNodeWithText("Add Gemini key to start").performScrollTo().assertExists()
        rule.onNodeWithText("Personal").performScrollTo().performClick()
        waitFor("Records and transcribes in longer pieces")
        shot("25-launchpad-pace-on-demand")

        // Record only sends nothing to Gemini, so it starts without a key. A pace picked by hand stays when the type changes.
        rule.onNodeWithText("Record only").performScrollTo().performClick()
        waitFor("Just the recording and its copy in your folder")
        rule.onNodeWithText("Project").performScrollTo().performClick()
        waitFor("Work on a specific project")
        rule.onNodeWithText("Start recording").performScrollTo().assertExists()
        shot("26-launchpad-record-only")
        rule.onNodeWithText("Start recording").performClick()

        waitFor("REC ONLY")
        val dao = app.db.dao()
        val session = runBlocking { dao.activeSession().first() }!!
        assert(session.pace == Pace.RECORD_ONLY && session.captureMode == CaptureMode.CHUNK && session.vibe == Vibe.PROJECT_DELIVERY) { session }
        rule.onNodeWithText("Record only: the recording is being saved", substring = true).assertExists()
        rule.onNodeWithText("Nothing is written here in Record only.").performScrollTo().assertExists()
        shot("27-live-record-only")
        // The recording is running and nothing is waiting to be sent anywhere.
        val wav = app.listener.recordingFile(session.id)
        rule.waitUntil(5000) { wav.length() > Wav.HEADER_BYTES + 5 * Pcm.BYTES_PER_SECOND }
        assert(app.listener.state.value.let { it.recording && it.backlog == 0 && it.problem == null }) { app.listener.state.value }

        // Typing in Chat keeps the text as a note and says so, on the page the user is on.
        rule.onNodeWithText("Chat").performClick()
        waitFor("Claude is off in Record only")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Note to self (Claude is off)")).performTextInput("ask Dana about the pilot sites")
        rule.onNodeWithContentDescription("Send").performClick()
        waitFor("Saved as a note on the Transcript page.")
        rule.waitUntil(5000) { runBlocking { dao.transcriptOnce(session.id) }.any { it.text == "ask Dana about the pilot sites" } }
        assert(runBlocking { dao.qaOnce(session.id) }.isEmpty())
        shot("28-chat-record-only")
        rule.onNodeWithText("Transcript").performClick()
        waitFor("ask Dana about the pilot sites")

        // The pace is switched from the same place as the type, and the recording carries on.
        rule.onNodeWithText("Cues").performClick()
        waitFor("REC ONLY")
        rule.onNodeWithText("REC ONLY").performClick()
        waitFor("Type and pace")
        rule.onNodeWithText("On demand").performScrollTo().assertExists()
        shot("29-type-and-pace-dialog")
        rule.onNodeWithText("On demand").performClick()
        waitFor("ON DEMAND")
        rule.waitUntil(5000) { runBlocking { dao.sessionOnce(session.id) }!!.pace == Pace.ON_DEMAND }
        waitFor("On demand: Claude waits until you ask")
        rule.onNodeWithText("Checked when you refresh").performScrollTo().assertExists()
        rule.onNodeWithText("Decisions and promises are written here when you refresh", substring = true).performScrollTo().assertExists()
        shot("30-live-on-demand")
        assert(app.listener.state.value.recording) { app.listener.state.value }

        // Finish says what an on-demand meeting does at the end. With no Claude key the wrap-up cannot be
        // written, so the meeting is saved anyway and the summary offers to run it.
        rule.onNodeWithText("Finish").performClick()
        waitFor("has Claude write the wrap-up from what it has not read yet")
        shot("31-finish-on-demand")
        rule.onAllNodesWithText("Finish")[1].performClick()
        waitFor("Meeting saved")
        waitFor("Project \u00b7")
        rule.onNodeWithText("\u00b7 On demand", substring = true).assertExists()
        waitFor("Claude has not read 1 line of this meeting, which ran on demand")
        rule.onNodeWithText("Run wrap-up").performScrollTo().assertExists()
        shot("32-summary-wrap-up-offer")
        rule.onNodeWithText("Run wrap-up").performClick()
        waitFor("Add your Claude API key in Settings")
        rule.onNodeWithText("Run wrap-up").assertExists()               // still there to try again
        // The whole recording was kept across both paces and copied out under the default name.
        rule.waitUntil(5000) { copied.isNotEmpty() }
        assert(copied.single().mime == "audio/mp4") { copied }
        assert(!app.listener.state.value.recording)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-night-xxhdpi")
    fun thePaceFitsTheTopBarOnANarrowPhone() {
        val id = runBlocking {
            val id = app.engine.startSession(Vibe.PROFESSIONAL, newBrief, CaptureMode.CHUNK, Pace.ON_DEMAND)
            app.engine.addTranscript(id, listOf("Dana: The pilot sites are confirmed.", "Sam: Budget is signed."))
            id
        }
        waitFor("MEETING IN PROGRESS")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("ON DEMAND")
        rule.onNodeWithText("PROF").assertExists()
        /** The bar's widest state must leave Finish whole: one line of text, not a column of letters. */
        fun finishIsWhole() = rule.onNodeWithText("Finish").fetchSemanticsNode().boundsInRoot.let { it.width > it.height * 1.5f }
        assert(finishIsWhole()) { rule.onNodeWithText("Finish").fetchSemanticsNode().boundsInRoot }
        rule.onNodeWithText("MIC OFF").assertExists()
        shot("33-live-on-demand-narrow")
        // A long session: past the hour a narrow screen shows hours and minutes, so the bar keeps its width.
        runBlocking { app.db.dao().let { dao -> dao.updateSession(dao.sessionOnce(id)!!.copy(startedAt = System.currentTimeMillis() - 5_025_000)) } }
        rule.waitUntil(5000) { rule.onAllNodesWithText("1h23").fetchSemanticsNodes().isNotEmpty() }
        assert(finishIsWhole()) { rule.onNodeWithText("Finish").fetchSemanticsNode().boundsInRoot }
        rule.onNodeWithText("ON DEMAND").assertExists()
        shot("33b-live-on-demand-narrow-long")
        // Nothing was sent to Claude for the two lines: they wait until the user asks.
        assert(runBlocking { app.db.dao().transcriptOnce(id) }.none { it.isSynced })
        assert(app.engine.state.value.banner == null) { app.engine.state.value }
        runBlocking { app.finishMeeting(id) }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun settingsOfferSmartModelPicksAndLongerMeetings() {
        waitFor("Quick start")
        rule.onNodeWithContentDescription("Settings").performClick()
        waitFor("Test Claude")
        // Smart picks are the default, and there is no model to choose while they are on.
        rule.onNodeWithText("Model picks").performScrollTo().assertExists()
        rule.onNodeWithText("Speaker names run on Haiku 5.5", substring = true).assertExists()
        rule.onAllNodesWithText("Claude model ID").assertCountEquals(0)
        shot("34-settings-smart-picks")
        rule.onNodeWithText("One model").performClick()
        waitFor("Claude model ID")
        assert(runBlocking { app.prefs.settings.first() }.let { it.claudeRouting == ClaudeRouting.SINGLE && it.claudeModelFor(ModelJob.NAMES) == it.claudeModel })
        rule.onNodeWithText("Smart \u00b7 a model per job").performScrollTo().performClick()
        waitFor("Speaker names run on Haiku 5.5")
        assert(runBlocking { app.prefs.settings.first() }.claudeModelFor(ModelJob.NAMES) == "claude-haiku-5-5")

        // A long in-person session can run past four hours.
        rule.onNodeWithText("8 h").performScrollTo().performClick()
        waitFor("A long recording takes space while it runs")
        assert(runBlocking { app.prefs.settings.first() }.autoStopMaxMin == 480)
        shot("35-settings-longest-meeting")
        rule.onNodeWithText("4 h").performScrollTo().performClick()
        rule.waitUntil(5000) { runBlocking { app.prefs.settings.first() }.autoStopMaxMin == 240 }
    }
}
