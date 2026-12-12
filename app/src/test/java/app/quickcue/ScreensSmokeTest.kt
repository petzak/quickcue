package app.quickcue

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import app.quickcue.data.AboutMeProfile
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.SignalItem
import app.quickcue.data.Vibe
import com.github.takahirom.roborazzi.captureRoboImage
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
        dao.insertSignal(SignalItem(sessionId = id, type = "WATCH_OUT", title = "Scope creeping onto you", detail = "Dana suggested your team also takes the refunds flow before launch.", suggestedCounter = "What would we drop to fit refunds in before March 17?", createdAt = 1))
        dao.insertLedger(LiveTruthItem(sessionId = id, stableKey = "launch-date", category = "DECISION", text = "Launch moves to March 17", previousText = "Launch is March 3", updatedAt = 1))
        dao.insertLedger(LiveTruthItem(sessionId = id, stableKey = "deck", category = "MY_PROMISE", text = "Send the revised rollout deck", owner = "Me", dueDate = "Friday", updatedAt = 1))
        dao.insertLedger(LiveTruthItem(sessionId = id, stableKey = "legal", category = "OTHERS_PROMISE", text = "Sam gets legal sign-off on the new terms", owner = "Sam", dueDate = "Wednesday", isCompleted = true, updatedAt = 1))
        id
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun fullFlowDarkPortrait() {
        waitFor("Add your Claude API key")
        rule.onNodeWithText("Fill in About Me").assertExists()
        shot("01-launchpad-first-run")

        rule.onNodeWithContentDescription("Settings").performClick()
        waitFor("Test connection")
        shot("02-settings")
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

        rule.onNodeWithText("Start meeting").performClick()
        waitFor("ASK THIS NEXT")
        rule.onNodeWithText("All clear").assertExists()
        shot("03-live-empty")

        // Add a note with no API key: the note must be kept and a clear banner shown.
        rule.onNodeWithText("Transcript").performClick()
        waitFor("Type or paste a note")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Type or paste a note")).performTextInput("Dana says launch moves to March 17")
        shot("04-transcript-sheet")
        rule.onNodeWithText("Add note").performClick()
        // Let the engine's 1.5s batching timer run (Robolectric's clock only moves when told to).
        // Repeated because the work hops between the main thread and database/disk threads.
        repeat(20) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
        waitFor("Add your Claude API key in Settings")
        shot("05-live-missing-key-banner")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun liveCardsDarkPortrait() {
        seedLiveMeeting()
        waitFor("MEETING IN PROGRESS")
        shot("06-launchpad-meeting-in-progress")
        rule.onNodeWithText("MEETING IN PROGRESS").performScrollTo().performClick()
        waitFor("Who owns the final go/no-go")
        rule.onNodeWithText("UPDATED").assertExists()
        rule.onNodeWithText("Scope creeping onto you").assertExists()
        shot("07-live-cards-dark")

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
        rule.waitForIdle()
        shot("10-live-cards-landscape")
        waitFor("Who owns the final go/no-go")
    }
}
