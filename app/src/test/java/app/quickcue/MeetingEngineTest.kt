package app.quickcue

import app.quickcue.ai.AiError
import app.quickcue.ai.AskNext
import app.quickcue.ai.LedgerOp
import app.quickcue.ai.StrategistProvider
import app.quickcue.ai.StrategyUpdate
import app.quickcue.ai.WatchOut
import app.quickcue.data.SessionStatus
import app.quickcue.data.SignalType
import app.quickcue.data.Vibe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MeetingEngineTest {

    private class FakeProvider : StrategistProvider {
        val userMessages = mutableListOf<String>()
        val answers = ArrayDeque<Any>()          // StrategyUpdate, Throwable, or a gate to wait on
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun sync(model: String, system: String, user: String): StrategyUpdate {
            userMessages += user
            gate?.await()
            return when (val a = answers.removeFirstOrNull() ?: StrategyUpdate()) {
                is Throwable -> throw a
                else -> a as StrategyUpdate
            }
        }
        override suspend fun ask(model: String, system: String, user: String) = "Say: let's confirm the date."
        override suspend fun test(model: String) = "ok"
    }

    private fun TestScope.engine(dao: FakeDao, provider: FakeProvider) =
        MeetingEngine(dao, provider, model = { "m" }, scope = this, now = { 1000L }, debounceMs = 1500)

    @Test
    fun notesAreBatchedIntoOneSyncAndMarkedSynced() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "brief")
        provider.answers += StrategyUpdate(
            askNext = listOf(AskNext("Who owns the launch date?", "No owner named")),
            ledgerOperations = listOf(LedgerOp("ADD", "launch-date", "DECISION", "Launch is March 3")),
        )
        engine.addNote(id, "We agreed launch is March 3")
        advanceTimeBy(1000)
        engine.addNote(id, "Sam will check with legal")
        advanceUntilIdle()

        assertEquals(1, provider.userMessages.size)
        assertTrue(provider.userMessages[0].contains("launch is March 3"))
        assertTrue(provider.userMessages[0].contains("Sam will check with legal"))
        assertTrue(dao.segments.all { it.isSynced })
        assertEquals("Launch is March 3", dao.ledger.single().text)
        assertEquals("Who owns the launch date?", dao.signals.single().title)
        assertNull(engine.state.value.banner)
    }

    @Test
    fun aNoteDuringASyncIsNotLostAndDoesNotCancelIt() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        provider.gate = CompletableDeferred()
        engine.addNote(id, "first")
        advanceTimeBy(2000)                      // first sync is now waiting on the AI
        assertTrue(engine.state.value.syncing)
        engine.addNote(id, "second")
        advanceTimeBy(2000)
        provider.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, provider.userMessages.size)
        assertTrue(provider.userMessages[1].substringAfter("<new_transcript>").contains("second"))
        assertFalse(provider.userMessages[1].substringAfter("<new_transcript>").contains("first"))
        assertTrue(dao.segments.all { it.isSynced })
        assertFalse(engine.state.value.syncing)
    }

    @Test
    fun rateLimitShowsBannerKeepsNotesAndRetriesByItself() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        provider.answers += AiError.RateLimited(10)
        engine.addNote(id, "note")
        advanceTimeBy(2000)
        assertEquals(BannerKind.RATE_LIMIT, engine.state.value.banner?.kind)
        assertFalse(dao.segments.single().isSynced)

        advanceTimeBy(11_000)
        advanceUntilIdle()
        assertEquals(2, provider.userMessages.size)
        assertTrue(dao.segments.single().isSynced)
        assertNull(engine.state.value.banner)
    }

    @Test
    fun offlineKeepsNotesAndCatchesUpWhenNetworkReturns() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        provider.answers += AiError.Offline()
        engine.addNote(id, "note")
        advanceUntilIdle()
        assertEquals(BannerKind.OFFLINE, engine.state.value.banner?.kind)
        assertFalse(dao.segments.single().isSynced)

        engine.onNetworkAvailable(id)
        advanceUntilIdle()
        assertTrue(dao.segments.single().isSynced)
        assertNull(engine.state.value.banner)
    }

    @Test
    fun askedQuestionsNeverComeBackAndEmptyListKeepsWhatIsOnScreen() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.DYNAMIC_1ON1, "")
        provider.answers += StrategyUpdate(askNext = listOf(AskNext("Q1"), AskNext("Q2")))
        engine.addNote(id, "a"); advanceUntilIdle()
        dao.dismissSignal(dao.signals.first { it.title == "Q1" }.id)

        provider.answers += StrategyUpdate()                                   // empty: keep Q2
        engine.addNote(id, "b"); advanceUntilIdle()
        assertEquals(listOf("Q2"), dao.signals.filter { !it.isDismissed }.map { it.title })

        provider.answers += StrategyUpdate(askNext = listOf(AskNext("q1"), AskNext("Q3")))   // Q1 again, new Q3
        engine.addNote(id, "c"); advanceUntilIdle()
        assertEquals(listOf("Q3"), dao.signals.filter { !it.isDismissed }.map { it.title })
        assertTrue(provider.userMessages.last().contains("<questions_already_asked_or_dismissed>\n- Q1"))
    }

    @Test
    fun watchOutAlertsAreNotDuplicated() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.EXEC_VISIBILITY, "")
        repeat(2) {
            provider.answers += StrategyUpdate(watchOut = listOf(WatchOut("Deadline slipping", "d", "c")))
            engine.addNote(id, "n$it"); advanceUntilIdle()
        }
        assertEquals(1, dao.signals.count { it.type == SignalType.WATCH_OUT })
    }

    @Test
    fun backtrackRevisesTheSameLedgerLineInPlace() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        provider.answers += StrategyUpdate(ledgerOperations = listOf(LedgerOp("ADD", "launch-date", "DECISION", "Launch is March 3")))
        engine.addNote(id, "a"); advanceUntilIdle()
        provider.answers += StrategyUpdate(ledgerOperations = listOf(LedgerOp("REVISE", "Launch-Date", "DECISION", "Launch moves to March 17")))
        engine.addNote(id, "b"); advanceUntilIdle()

        val row = dao.ledger.single()
        assertEquals("Launch moves to March 17", row.text)
        assertEquals("Launch is March 3", row.previousText)
    }

    @Test
    fun finishClosesTheMeetingEvenWhenTheAiFails() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        engine.addNote(id, "note")               // still waiting on its debounce when Finish is tapped
        provider.answers += AiError.Timeout()
        engine.finish(id)
        advanceUntilIdle()

        assertEquals(SessionStatus.COMPLETED, dao.sessions.single().status)
        assertEquals(1, provider.userMessages.size)
        assertTrue(provider.userMessages[0].contains("The meeting has ended"))
    }

    @Test
    fun finishDoesNotHangOnASlowAi() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        engine.addNote(id, "note")
        provider.gate = CompletableDeferred()    // never answers
        engine.finish(id)
        assertEquals(SessionStatus.COMPLETED, dao.sessions.single().status)
        assertFalse(engine.state.value.syncing)
    }

    @Test
    fun transcribedSpeechSyncsRightAwayAndCaptionsAreBatched() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = MeetingEngine(dao, provider, model = { "m" }, scope = this, now = { 1000L }, speechBatchMs = 20_000)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        assertEquals("CHUNK", dao.sessions.single().captureMode)

        engine.addTranscript(id, listOf("Dana: Launch moves to March 17.", " ", "Me: Okay."))
        advanceUntilIdle()
        assertEquals(1, provider.userMessages.size)
        assertTrue(provider.userMessages[0].contains("Dana: Launch moves to March 17.\nMe: Okay."))

        engine.addSpeech(id, "first caption")
        advanceTimeBy(8_000)
        engine.addSpeech(id, "second caption")
        advanceTimeBy(8_000)
        assertEquals(1, provider.userMessages.size)          // still inside the 20 s batch window
        advanceUntilIdle()
        assertEquals(2, provider.userMessages.size)
        assertTrue(provider.userMessages[1].contains("first caption\nsecond caption"))
    }

    @Test
    fun speakerCorrectionsRewriteLinesAndTellTheAi() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = MeetingEngine(dao, provider, model = { "m" }, scope = this, now = { 1000L })
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        val ids = engine.addTranscript(id, listOf("Speaker 1: Hello: all.", "Dana: Hi.", "Speaker 1: Bye."))
        engine.addNote(id, "Speaker 1: a typed note is never relabeled")
        advanceUntilIdle()
        val before = provider.userMessages.size

        engine.renameSpeaker(id, "Speaker 1", " Sam:  Lee ")          // colon and extra spaces are cleaned
        engine.relabelLine(ids[1], id, "Me")
        engine.renameSpeaker(id, "Nobody", "X")                       // unknown speaker: nothing happens
        advanceUntilIdle()

        assertEquals(
            listOf("Sam Lee: Hello: all.", "Me: Hi.", "Sam Lee: Bye.", "Speaker 1: a typed note is never relabeled"),
            dao.segments.take(4).map { it.text },
        )
        assertEquals(5, dao.segments.size)
        assertEquals(MeetingEngine.SOURCE_CORRECTION, dao.segments[4].source)
        assertEquals(before + 1, provider.userMessages.size)
        assertTrue(provider.userMessages.last().contains("the speaker shown as \"Speaker 1\" is Sam Lee"))
    }

    @Test
    fun editingALineConfirmsItAndTellsTheAiOnlyWhenWordsChanged() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = MeetingEngine(dao, provider, model = { "m" }, scope = this, now = { 1000L })
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        val ids = engine.addTranscript(id, listOf("Dana: Launch moves to [[March 17]].", "Sam: Budget is [[fifteen]] thousand."))
        advanceUntilIdle()
        val before = provider.userMessages.size
        assertTrue(provider.userMessages.last().contains("[[March 17]]"))      // the AI sees the doubt

        engine.editLine(ids[0], id, "Launch moves to March 17.")             // confirmed as heard
        advanceUntilIdle()
        assertEquals("Dana: Launch moves to March 17.", dao.segments[0].text)
        assertEquals(2, dao.segments.size)
        assertEquals(before, provider.userMessages.size)

        engine.editLine(ids[1], id, " Budget is fifty\nthousand. ")           // actually misheard
        engine.editLine(ids[1], id, "   ")                                   // blank edits are ignored
        advanceUntilIdle()
        assertEquals("Sam: Budget is fifty thousand.", dao.segments[1].text)
        assertEquals(MeetingEngine.SOURCE_CORRECTION, dao.segments[2].source)
        assertEquals(before + 1, provider.userMessages.size)
        assertTrue(provider.userMessages.last().contains("It now reads: Sam: Budget is fifty thousand."))
    }

    @Test
    fun attendeeNamesAreReadFromTheBrief() {
        assertEquals(
            listOf("Dana Li", "Sam", "Priya"),
            MeetingEngine.attendeeNames("Q1 review\n**Attendees:** Dana Li (PM) - owns launch, Sam and Priya, me\nGoal: decide the date"),
        )
        assertEquals(listOf("Dana", "Sam O'Neil"), MeetingEngine.attendeeNames("## Who's attending:\n- Dana (legal)\n- Sam O'Neil\n\nAgenda\n- Budget"))
        assertEquals(emptyList<String>(), MeetingEngine.attendeeNames("Agenda: budget, timeline and risks"))
    }

    @Test
    fun privateQuestionIsAnsweredAndSaved() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        val answer = engine.askPrivately(id, " What should I say? ").getOrThrow()
        assertEquals("Say: let's confirm the date.", answer)
        assertEquals("What should I say?", dao.qa.single().question)
        assertFalse(engine.state.value.asking)
    }
}
