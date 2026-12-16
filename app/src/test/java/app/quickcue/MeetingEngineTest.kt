package app.quickcue

import app.quickcue.ai.Agent
import app.quickcue.ai.AiError
import app.quickcue.ai.AskNext
import app.quickcue.ai.LedgerOp
import app.quickcue.ai.ResolvedAlert
import app.quickcue.ai.StrategistProvider
import app.quickcue.ai.StrategyUpdate
import app.quickcue.ai.WatchOut
import app.quickcue.data.Pace
import app.quickcue.data.SessionStatus
import app.quickcue.data.SignalType
import app.quickcue.data.Vibe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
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

        val systems = mutableListOf<String>()
        /** The model each request asked for, in order: syncs, chat and speaker checks alike. */
        val models = mutableListOf<String>()
        override suspend fun sync(model: String, system: String, user: String): StrategyUpdate {
            models += model
            systems += system
            userMessages += user
            gate?.await()
            return when (val a = answers.removeFirstOrNull() ?: StrategyUpdate()) {
                is Throwable -> throw a
                else -> a as StrategyUpdate
            }
        }
        override suspend fun ask(model: String, system: String, user: String) = "Say: let's confirm the date."

        /** Chat and speaker-review requests, each as (is it a speaker review?, user message). */
        val structuredCalls = mutableListOf<Pair<Boolean, String>>()
        val chatAnswers = ArrayDeque<Any>()      // JSON text or a Throwable
        val reviewAnswers = ArrayDeque<Any>()
        override suspend fun structured(model: String, system: String, user: String, schema: JsonObject, maxTokens: Int): String {
            val review = schema == Agent.reviewSchema
            models += model
            structuredCalls += review to user
            val a = (if (review) reviewAnswers else chatAnswers).removeFirstOrNull()
                ?: if (review) """{"fixes":[]}""" else """{"reply":"Say: let's confirm the date."}"""
            if (a is Throwable) throw a
            return a as String
        }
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
    fun attendeeNamesAreReadFromAHeadingWithGroupsAndRoles() {
        val brief = """
            # Rollout sync

            ## Attendees & Roles (invite)
            Acme:
            - **Dana Li** - organizer, owns the launch date
            - Sam O'Neil - finance; Priya Shah - support (joining late)
            - Possible: Ana Ruiz, Bo Chen (declined)

            Vendor:
            - Lee Wong – account lead
            - me

            ## Key terms
            - Pilot - first ten sites
            - Go Live - end of May
        """.trimIndent()
        assertEquals(
            listOf("Dana Li", "Sam O'Neil", "Priya Shah", "Ana Ruiz", "Bo Chen", "Lee Wong"),
            MeetingEngine.attendeeNames(brief),
        )
    }

    @Test
    fun voicesWithoutANameAreRecognized() {
        listOf("Speaker 1", "speaker2", "Speaker", "Unknown", "Unknown speaker", "Unidentified", "Voice 3").forEach {
            assertTrue(it, MeetingEngine.isUnnamed(it))
        }
        listOf("Dana", "Me", "Speaker Jones", "Dana Li").forEach { assertFalse(it, MeetingEngine.isUnnamed(it)) }
    }

    @Test
    fun privateQuestionIsAnsweredAndSaved() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        val answer = engine.askPrivately(id, " What should I say? ").getOrThrow()
        assertEquals("Say: let's confirm the date.", answer)
        assertEquals("What should I say?", dao.qa.single().question)
        assertEquals("", dao.qa.single().savedNote)
        assertTrue(provider.structuredCalls.single().second.contains("<message>\nWhat should I say?\n</message>"))
        assertFalse(engine.state.value.asking)
    }

    @Test
    fun aNoteToSelfIsSavedNotAnsweredAndShownToTheStrategistFromThenOn() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        provider.chatAnswers += """{"reply":"","note":"Send Dana the revised deck after this call."}"""
        assertEquals("Saved.", engine.askPrivately(id, "note to self: send dana revised deck after").getOrThrow())
        assertEquals("Send Dana the revised deck after this call.", dao.qa.single().savedNote)

        engine.addNote(id, "Dana: next topic")
        advanceUntilIdle()
        assertTrue(provider.userMessages.last().contains("<user_notes>\n- Send Dana the revised deck after this call.\n</user_notes>"))
        // The next chat message sees it too.
        engine.askPrivately(id, "what did I note?")
        assertTrue(provider.structuredCalls.last().second.contains("<my_notes>\n- Send Dana the revised deck after this call.\n</my_notes>"))
    }

    @Test
    fun chatCorrectionsFixSpeakersWordsAndSkipQuestions() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = MeetingEngine(dao, provider, model = { "m" }, scope = this, now = { 1000L })
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        provider.answers += StrategyUpdate(askNext = listOf(AskNext("Who owns the budget?"), AskNext("When is the Castro date?")))
        val ids = engine.addTranscript(id, listOf("Speaker 2: The Castro date moved.", "Dana: Thanks, castro noted. Castros are common.", "Speaker 2: Sure."))
        advanceUntilIdle()

        provider.chatAnswers += """{"reply":"Fixed.","note":"",
            "renameSpeakers":[{"from":"speaker 2","to":"Sam"}],
            "lineSpeakers":[{"line":${ids[1]},"speaker":"Me"},{"line":9999,"speaker":"Nobody"}],
            "fixWords":[{"wrong":"Castro","right":"Kestrel"}],
            "skipQuestions":[2,2,7]}"""
        val chat = engine.askPrivately(id, "Speaker 2 is Sam, the second line was me, it's Kestrel not Castro, skip question 2").getOrThrow()
        advanceUntilIdle()

        // The agent was shown numbered lines and numbered questions to point at.
        val sent = provider.structuredCalls.first { !it.first }.second
        assertTrue(sent.contains("[${ids[0]}] Speaker 2: The Castro date moved."))
        assertTrue(sent.contains("<questions_on_screen>\n1. Who owns the budget?\n2. When is the Castro date?"))

        val spoken = dao.segments.filter { it.source == MeetingEngine.SOURCE_AUDIO }
        assertEquals(listOf("Sam: The Kestrel date moved.", "Me: Thanks, Kestrel noted. Castros are common.", "Sam: Sure."), spoken.map { it.text })
        assertEquals(listOf(false, true, false), spoken.map { it.speakerLocked })       // only the line the user pointed at is locked
        assertEquals(listOf("Who owns the budget?"), dao.signals.filter { !it.isDismissed }.map { it.title })
        assertEquals(
            "Fixed.\nRenamed speaker 2 to Sam on 2 lines.\nChanged the speaker on 1 line.\nChanged \"Castro\" to \"Kestrel\" on 2 lines.\nSkipped 1 question.",
            chat,
        )
        assertEquals(chat, dao.qa.single().answer)
        // The strategist is told, so cards and ledger follow.
        assertTrue(provider.userMessages.last().contains("\"Castro\" was misheard and should read \"Kestrel\""))
        assertTrue(provider.userMessages.last().contains("the speaker shown as \"speaker 2\" is Sam"))
    }

    @Test
    fun aFailedChatMessageSavesNothing() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        provider.chatAnswers += AiError.Offline()
        assertTrue(engine.askPrivately(id, "note: x").isFailure)
        provider.chatAnswers += "not json"
        assertTrue(engine.askPrivately(id, "note: x").exceptionOrNull() is AiError.BadResponse)
        assertTrue(dao.qa.isEmpty())
        assertFalse(engine.state.value.asking)
    }

    private fun TestScope.smartEngine(dao: FakeDao, provider: FakeProvider, clock: () -> Long = { 1000L }) =
        MeetingEngine(dao, provider, model = { "m" }, scope = this, now = clock, smartSpeakers = { true }, reviewIntervalMs = 60_000)

    @Test
    fun afterANameIsCorrectedTheWholeConversationIsRechecked() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = smartEngine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "Attendees: Dana, Sam", "CHUNK")
        val ids = engine.addTranscript(
            id,
            listOf("Dana: Sam, do you have the timing?", "Dana: Yes, end of May.", "Speaker 1: Great.", "Dana: I will send the plan.", "Speaker 3: Okay."),
        )
        advanceUntilIdle()
        provider.structuredCalls.clear()

        engine.relabelLine(ids[3], id, "Me")                  // the user fixes one line by hand
        provider.reviewAnswers += """{"fixes":[
            {"line":${ids[1]},"speaker":"Sam"},
            {"line":${ids[2]},"speaker":"Me"},
            {"line":${ids[3]},"speaker":"Dana"},
            {"line":${ids[4]},"speaker":" "},
            {"line":424242,"speaker":"Sam"}]}"""
        advanceUntilIdle()

        val (isReview, sent) = provider.structuredCalls.single()
        assertTrue(isReview)
        assertTrue(sent.contains("[${ids[3]}]\u2713 Me: I will send the plan."))      // marked as set by the user
        assertTrue(sent.contains("[${ids[0]}] Dana: Sam, do you have the timing?"))
        assertEquals(
            listOf("Dana: Sam, do you have the timing?", "Sam: Yes, end of May.", "Me: Great.", "Me: I will send the plan.", "Speaker 3: Okay."),
            dao.segments.map { it.text },
        )
        // The line the user set stays locked and unchanged; automatic fixes lock nothing.
        assertEquals(listOf(false, false, false, true, false), dao.segments.map { it.speakerLocked })
    }

    @Test
    fun aRenameIsRememberedSoTheReviewNeverBringsTheOldLabelBack() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = smartEngine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        val ids = engine.addTranscript(id, listOf("Speaker 1: Hello.", "Dana: Hi.", "Dana: I agree with myself."))
        advanceUntilIdle()
        provider.structuredCalls.clear()

        engine.renameSpeaker(id, "Speaker 1", "Sam")
        provider.reviewAnswers += """{"fixes":[{"line":${ids[2]},"speaker":"Speaker 1"}]}"""
        advanceUntilIdle()

        assertEquals(listOf("Sam: Hello.", "Dana: Hi.", "Sam: I agree with myself."), dao.segments.take(3).map { it.text })
        val sent = provider.structuredCalls.single { it.first }.second
        assertTrue(sent.contains("<user_corrections>\n- Correction: the speaker shown as \"Speaker 1\" is Sam."))
    }

    @Test
    fun newSpeechIsRecheckedAboutOnceAMinuteAndFailuresAreSilent() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        var t = 100_000L
        val engine = smartEngine(dao, provider) { t }
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")

        engine.addTranscript(id, listOf("Dana: One.", "Sam: Two."))
        advanceUntilIdle()
        assertEquals(1, provider.structuredCalls.count { it.first })
        t += 30_000
        engine.addTranscript(id, listOf("Dana: Three."))
        advanceUntilIdle()
        assertEquals(1, provider.structuredCalls.count { it.first })          // too soon
        t += 31_000
        provider.reviewAnswers += AiError.Timeout()
        engine.addTranscript(id, listOf("Dana: Four."))
        advanceUntilIdle()
        assertEquals(2, provider.structuredCalls.count { it.first })
        assertNull(engine.state.value.banner)
        assertEquals(4, dao.segments.size)
    }

    @Test
    fun smartSpeakerNamesCanBeTurnedOff() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = MeetingEngine(dao, provider, model = { "m" }, scope = this, now = { 1000L }, smartSpeakers = { false })
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        engine.addTranscript(id, listOf("Speaker 1: Hello.", "Dana: Hi."))
        engine.renameSpeaker(id, "Speaker 1", "Sam")
        advanceUntilIdle()
        assertTrue(provider.structuredCalls.isEmpty())
    }

    @Test
    fun theAiCanRetireAWatchOutTheMeetingSettled() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "")
        provider.answers += StrategyUpdate(watchOut = listOf(WatchOut("Date slipping", "No date was confirmed.", "Can we lock a date?"), WatchOut("Scope creep", "d", "c")))
        engine.addNote(id, "a"); advanceUntilIdle()
        val (date, scope) = dao.signals.filter { it.type == SignalType.WATCH_OUT }
        engine.addNote(id, "b"); advanceUntilIdle()
        // The model is shown what is on screen by number.
        assertTrue(provider.userMessages.last().contains("[${date.id}] Date slipping: No date was confirmed."))

        // It retires one, names a number that is not on screen, and repeats itself: only the real one goes.
        provider.answers += StrategyUpdate(resolvedAlerts = listOf(ResolvedAlert(date.id, " Dana confirmed May 30 "), ResolvedAlert(999, "x"), ResolvedAlert(date.id, "again")))
        engine.addNote(id, "c"); advanceUntilIdle()
        val after = dao.signals.filter { it.type == SignalType.WATCH_OUT }.associateBy { it.id }
        assertTrue(after.getValue(date.id).isDismissed)
        assertEquals("Dana confirmed May 30", after.getValue(date.id).resolvedHow)
        assertFalse(after.getValue(scope.id).isDismissed)
        assertEquals("", after.getValue(scope.id).resolvedHow)

        // One the user already cleared with Got it is not relabelled, and a retired one is never raised again.
        dao.dismissSignal(scope.id)
        provider.answers += StrategyUpdate(resolvedAlerts = listOf(ResolvedAlert(scope.id, "")), watchOut = listOf(WatchOut("date slipping", "d", "c")))
        engine.addNote(id, "d"); advanceUntilIdle()
        assertEquals("", dao.signals.first { it.id == scope.id }.resolvedHow)
        assertEquals(2, dao.signals.count { it.type == SignalType.WATCH_OUT })
        assertTrue(provider.userMessages.last().contains("<alerts_cleared>\n- Date slipping\n- Scope creep"))
    }

    @Test
    fun aRetiredAlertWithNoReasonStillSaysItWasSettled() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.AUTO, "")
        provider.answers += StrategyUpdate(watchOut = listOf(WatchOut("Owner unclear", "d", "c")))
        engine.addNote(id, "a"); advanceUntilIdle()
        provider.answers += StrategyUpdate(resolvedAlerts = listOf(ResolvedAlert(dao.signals.single().id)))
        engine.addNote(id, "b"); advanceUntilIdle()
        assertEquals(MeetingEngine.SETTLED, dao.signals.single().resolvedHow)
    }

    @Test
    fun switchingTheTypeMidMeetingChangesTheCoachingFromThenOn() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        dao.about = app.quickcue.data.AboutMeProfile(role = "Director of Widgets")
        val engine = engine(dao, provider)
        val id = engine.startSession(Vibe.AUTO, "")
        assertTrue(dao.sessions.single().title.startsWith("Meeting \u00b7 "))
        engine.addNote(id, "a"); advanceUntilIdle()
        assertTrue(provider.systems.last().contains("Meeting vibe: Auto."))
        assertTrue(provider.systems.last().contains("Director of Widgets"))

        engine.setType(id, Vibe.PERSONAL)                 // syncs right away, with nothing new said
        advanceUntilIdle()
        assertEquals(2, provider.systems.size)
        assertTrue(provider.systems.last().contains("Meeting vibe: Personal."))
        assertFalse(provider.systems.last().contains("Director of Widgets"))     // About Me stops being sent
        assertEquals(Vibe.PERSONAL, dao.sessions.single().vibe)
        assertTrue(dao.sessions.single().title.startsWith("Personal \u00b7 "))

        engine.setType(id, Vibe.PERSONAL); advanceUntilIdle()                    // same type again: nothing happens
        assertEquals(2, provider.systems.size)

        engine.setType(id, Vibe.PROFESSIONAL); advanceUntilIdle()
        assertTrue(provider.systems.last().contains("Meeting vibe: Professional."))
        assertTrue(provider.systems.last().contains("Director of Widgets"))
        assertTrue(dao.sessions.single().title.startsWith("Meeting \u00b7 "))

        // A title the app did not write is left alone, and a finished meeting is not synced again.
        assertEquals("Budget review", MeetingEngine.retitle("Budget review", Vibe.PERSONAL))
        engine.finish(id); advanceUntilIdle()
        val calls = provider.systems.size
        engine.setType(id, Vibe.PROJECT_DELIVERY); advanceUntilIdle()
        assertEquals(calls, provider.systems.size)
        assertEquals(Vibe.PROJECT_DELIVERY, dao.sessions.single().vibe)
    }

    @Test
    fun fixingWordsAfterTheMeetingEndedDoesNotWakeTheAi() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = MeetingEngine(dao, provider, model = { "m" }, scope = this, now = { 1000L })
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        val ids = engine.addTranscript(id, listOf("Dana: Budget is [[fifteen]] thousand."))
        advanceUntilIdle()
        engine.finish(id); advanceUntilIdle()
        val calls = provider.userMessages.size

        engine.editLine(ids[0], id, "Budget is fifty thousand.")
        advanceUntilIdle()
        assertEquals("Dana: Budget is fifty thousand.", dao.segments.single().text)   // fixed, and no correction line added
        assertEquals(calls, provider.userMessages.size)
    }

    @Test
    fun tokenCountsLandOnTheMeetingThatMadeTheCall() = runTest {
        val dao = FakeDao()
        val meter = app.quickcue.ai.UsageMeter(dao)
        val count = app.quickcue.ai.TokenCount("Claude", "claude-opus-5-5", input = 100, output = 20, cacheRead = 3000, cacheWrite = 900)
        app.quickcue.ai.metered(5) { meter.record(count); meter.record(count) }
        app.quickcue.ai.metered(5) { meter.record(count.copy(provider = "Gemini", model = "gemini-3.8-flash")) }
        app.quickcue.ai.metered(6) { meter.record(count) }
        meter.record(count)                                // outside a meeting (a key test): not counted

        val five = dao.usageOnce(5)
        assertEquals(2, five.size)
        val claude = five.first { it.provider == "Claude" }
        assertEquals(2, claude.calls)
        assertEquals(200L, claude.inputTokens); assertEquals(40L, claude.outputTokens)
        assertEquals(6000L, claude.cacheReadTokens); assertEquals(1800L, claude.cacheWriteTokens)
        assertEquals(1, dao.usageOnce(6).single().calls)
        assertEquals(3, dao.usage.size)
    }

    // ---- Paces: Live, On demand, Record only ----

    /** An engine whose model is the name of the job, so a test can see which kind of model each request used. */
    private fun TestScope.pacedEngine(dao: FakeDao, provider: FakeProvider, smartSpeakers: Boolean = false) =
        MeetingEngine(
            dao, provider, model = { it.name }, scope = this, now = { 100_000L }, smartSpeakers = { smartSpeakers },
            reviewIntervalMs = 60_000,
        )

    @Test
    fun onDemandAsksNothingUntilTheUserDoesThenCoversEverythingSoFar() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider, smartSpeakers = true)
        val id = engine.startSession(Vibe.PERSONAL, "", "CHUNK", Pace.ON_DEMAND)
        assertEquals(Pace.ON_DEMAND, dao.sessions.single().pace)

        engine.addTranscript(id, listOf("Me: First thought."))
        advanceTimeBy(120_000)                      // well past the once-a-minute speaker check of a Live meeting
        engine.addTranscript(id, listOf("Me: Second thought."))
        engine.addNote(id, "typed while it runs")
        advanceUntilIdle()
        assertTrue("nothing may be sent on its own: ${provider.models}", provider.models.isEmpty())
        assertTrue(dao.segments.none { it.isSynced })

        provider.answers += StrategyUpdate(
            askNext = listOf(AskNext("What is the next concrete step?")),
            ledgerOperations = listOf(LedgerOp("ADD", "plan", "DECISION", "Start with the second idea")),
        )
        engine.refresh(id)
        advanceUntilIdle()
        // One request, on the model for things the user asked for, covering all three lines.
        assertEquals(listOf("ASKED"), provider.models)
        val sent = provider.userMessages.single()
        assertTrue(sent.contains("Me: First thought.\nMe: Second thought.\ntyped while it runs"))
        assertTrue(sent, sent.contains("The user asked for an update now"))
        assertTrue(dao.segments.all { it.isSynced })
        assertEquals("What is the next concrete step?", dao.signals.single().title)
        assertEquals("Start with the second idea", dao.ledger.single().text)

        // Back to waiting: a new line does not trigger anything.
        engine.addTranscript(id, listOf("Me: Third thought."))
        advanceUntilIdle()
        assertEquals(1, provider.models.size)
    }

    @Test
    fun aLineThatArrivesDuringAnOnDemandRequestWaitsForTheNextAsk() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider)
        val id = engine.startSession(Vibe.PROFESSIONAL, "", "CHUNK", Pace.ON_DEMAND)
        engine.addTranscript(id, listOf("Dana: The date holds."))
        provider.gate = CompletableDeferred()
        engine.refresh(id)
        advanceTimeBy(100)
        assertTrue(engine.state.value.syncing)
        engine.addTranscript(id, listOf("Sam: I will confirm with legal."))
        provider.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, provider.userMessages.size)
        assertEquals(listOf(true, false), dao.segments.map { it.isSynced })
    }

    @Test
    fun recordOnlyAsksNothingEvenAtFinish() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider, smartSpeakers = true)
        val id = engine.startSession(Vibe.AUTO, "", "CHUNK", Pace.RECORD_ONLY)
        engine.addNote(id, "a note typed during the recording")
        advanceUntilIdle()
        engine.finish(id)
        advanceUntilIdle()

        assertTrue(provider.models.isEmpty())
        assertEquals(SessionStatus.COMPLETED, dao.sessions.single().status)
        assertEquals("a note typed during the recording", dao.segments.single().text)   // kept, just never sent
    }

    @Test
    fun eachKindOfWorkGoesToItsOwnModel() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider, smartSpeakers = true)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK")
        assertEquals(Pace.LIVE, dao.sessions.single().pace)

        // A Live piece of audio: the cue update, and the first speaker check.
        engine.addTranscript(id, listOf("Speaker 1: Legal has not signed.", "Me: When will they?"))
        advanceUntilIdle()
        assertEquals(setOf("CUES", "NAMES"), provider.models.toSet())
        assertEquals(2, provider.models.size)

        // The Refresh button in a Live meeting is still a cue update.
        engine.refresh(id); advanceUntilIdle()
        assertEquals("CUES", provider.models.last())

        // A question, and the last check at Finish, are things the user asked for.
        engine.askPrivately(id, "What did they commit to?")
        assertEquals("ASKED", provider.models.last())
        engine.finish(id); advanceUntilIdle()
        assertEquals("ASKED", provider.models.last())
        assertTrue(provider.userMessages.last().contains("The meeting has ended"))
    }

    @Test
    fun theModelPicksFollowTheSetting() {
        val smart = app.quickcue.data.Settings()
        assertEquals(app.quickcue.data.ClaudeRouting.SMART, smart.claudeRouting)
        assertEquals("claude-haiku-5-5", smart.claudeModelFor(app.quickcue.data.ModelJob.NAMES))
        assertEquals("claude-sonnet-5-5", smart.claudeModelFor(app.quickcue.data.ModelJob.CUES))
        assertEquals("claude-opus-5-5", smart.claudeModelFor(app.quickcue.data.ModelJob.ASKED))
        // One model for everything, whichever the user picked.
        val single = smart.copy(claudeRouting = app.quickcue.data.ClaudeRouting.SINGLE, claudeModel = "claude-haiku-5-5")
        app.quickcue.data.ModelJob.entries.forEach { assertEquals("claude-haiku-5-5", single.claudeModelFor(it)) }
    }

    @Test
    fun aLongStretchIsReadInPartsAndQuestionsComeWithTheLastPart() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider)
        val id = engine.startSession(Vibe.PROFESSIONAL, "", "CHUNK", Pace.ON_DEMAND)
        // Five stretches of 12,000 characters: two fit in a request, so three requests.
        val stretch = "Dana: " + "word ".repeat(2400)
        repeat(5) { engine.addTranscript(id, listOf(stretch.trim() + " end$it.")) }
        advanceUntilIdle()
        assertTrue(provider.models.isEmpty())
        assertEquals(3, MeetingEngine.partsOf(dao.segments))

        provider.answers += StrategyUpdate(ledgerOperations = listOf(LedgerOp("ADD", "a", "DECISION", "From part one")))
        provider.answers += StrategyUpdate(ledgerOperations = listOf(LedgerOp("ADD", "b", "DECISION", "From part two")))
        provider.answers += StrategyUpdate(askNext = listOf(AskNext("Where does this leave the date?")))
        engine.refresh(id)
        advanceUntilIdle()

        assertEquals(3, provider.userMessages.size)
        fun fresh(i: Int) = provider.userMessages[i].substringAfter("<new_transcript>")
        assertTrue(fresh(0).contains("end0.") && fresh(0).contains("end1.") && !fresh(0).contains("end2."))
        assertTrue(fresh(1).contains("end2.") && fresh(1).contains("end3.") && !fresh(1).contains("end4."))
        assertTrue(fresh(2).contains("end4.") && !fresh(2).contains("end3."))
        // The parts before the last are told more follows; only the last one is asked for questions.
        assertTrue(fresh(0).contains("one part of a longer stretch") && fresh(1).contains("one part of a longer stretch"))
        assertTrue(fresh(2).contains("The user asked for an update now") && !fresh(2).contains("one part of a longer stretch"))
        // By the last part, what the earlier parts wrote is in the ledger it is shown.
        assertTrue(provider.userMessages[2].substringBefore("<earlier_transcript>").contains("From part two"))
        assertTrue(dao.segments.all { it.isSynced })
        assertEquals(listOf("From part one", "From part two"), dao.ledger.map { it.text })
        assertEquals("Where does this leave the date?", dao.signals.single().title)
        assertNull(engine.state.value.catchUp)
        assertFalse(engine.state.value.syncing)
    }

    @Test
    fun aSingleVeryLongLineStillGoesOut() {
        val long = app.quickcue.data.TranscriptSegment(id = 1, sessionId = 1, text = "x".repeat(MeetingEngine.MAX_SYNC_CHARS * 2), createdAt = 1)
        val short = long.copy(id = 2, text = "short")
        assertEquals(listOf(long), MeetingEngine.firstPart(listOf(long, short)))
        assertEquals(2, MeetingEngine.partsOf(listOf(long, short)))
        assertEquals(1, MeetingEngine.partsOf(emptyList()))
    }

    @Test
    fun switchingBackToLiveCatchesUpAndCarriesOnByItself() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", "CHUNK", Pace.ON_DEMAND)
        engine.addTranscript(id, listOf("Dana: We slip a week."))
        advanceUntilIdle()
        assertTrue(provider.models.isEmpty())

        engine.setPace(id, Pace.LIVE)
        advanceUntilIdle()
        assertEquals(Pace.LIVE, dao.sessions.single().pace)
        assertEquals(listOf("CUES"), provider.models)
        assertTrue(provider.userMessages.single().contains("Dana: We slip a week."))

        engine.addTranscript(id, listOf("Sam: Fine by me."))
        advanceUntilIdle()
        assertEquals(2, provider.userMessages.size)

        // And the other way: from Live to Record only, nothing more goes out.
        engine.setPace(id, Pace.RECORD_ONLY)
        engine.addTranscript(id, listOf("Dana: One more thing."))
        engine.setType(id, Vibe.PERSONAL)             // a type change syncs right away only in a Live meeting
        advanceUntilIdle()
        assertEquals(2, provider.userMessages.size)
        assertEquals(Vibe.PERSONAL, dao.sessions.single().vibe)
        // A value from a newer or broken build reads as Live rather than crashing.
        assertEquals(Pace.LIVE, Pace.normalize("SOMETHING_ELSE"))
    }

    @Test
    fun finishWritesTheOnDemandWrapUpAndFinishNowSkipsTheWait() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider)
        val id = engine.startSession(Vibe.PROFESSIONAL, "", "CHUNK", Pace.ON_DEMAND)
        engine.addTranscript(id, listOf("Dana: Launch is March 17.", "Me: I will send the deck Friday."))

        // A wrap-up that never answers: Finish waits, well past the short limit a Live meeting gets.
        provider.gate = CompletableDeferred()
        val finishing = launch { engine.finish(id) }
        advanceTimeBy(MeetingEngine.FINISH_TIMEOUT_MS + 5_000)
        assertTrue(finishing.isActive)
        assertEquals(SessionStatus.ACTIVE, dao.sessions.single().status)
        assertTrue(provider.userMessages.single().contains("The meeting has ended"))
        assertEquals(listOf("ASKED"), provider.models)

        engine.finishNow()
        advanceUntilIdle()
        assertFalse(finishing.isActive)
        assertEquals(SessionStatus.COMPLETED, dao.sessions.single().status)
        assertTrue(dao.segments.none { it.isSynced })            // nothing was read, and nothing is lost

        // From the summary: the wrap-up can be run after the meeting, and a failure comes back as its message.
        provider.gate = null
        provider.answers += AiError.Overloaded()
        val failed = engine.wrapUp(id)
        assertTrue(failed.exceptionOrNull() is AiError.Overloaded)
        assertNull(engine.state.value.banner)
        assertTrue(dao.segments.none { it.isSynced })

        provider.answers += StrategyUpdate(ledgerOperations = listOf(LedgerOp("ADD", "launch", "DECISION", "Launch is March 17")))
        assertTrue(engine.wrapUp(id).isSuccess)
        assertTrue(dao.segments.all { it.isSynced })
        assertEquals("Launch is March 17", dao.ledger.single().text)
        // Nothing left to read: running it again asks nothing.
        val calls = provider.userMessages.size
        assertTrue(engine.wrapUp(id).isSuccess)
        assertEquals(calls, provider.userMessages.size)
    }

    @Test
    fun aSpeakerCorrectionIsStillRecheckedOnDemand() = runTest {
        val dao = FakeDao(); val provider = FakeProvider()
        val engine = pacedEngine(dao, provider, smartSpeakers = true)
        val id = engine.startSession(Vibe.PROFESSIONAL, "", "CHUNK", Pace.ON_DEMAND)
        engine.addTranscript(id, listOf("Speaker 1: Hello.", "Speaker 2: Hi.", "Speaker 1: Shall we start?"))
        advanceUntilIdle()
        assertTrue(provider.models.isEmpty())

        // The user fixing a name is a request, so the re-read of who said what runs, on the light model. The cues still wait.
        engine.renameSpeaker(id, "Speaker 1", "Dana")
        advanceUntilIdle()
        assertEquals(listOf("NAMES"), provider.models)
        assertTrue(provider.userMessages.isEmpty())
    }
}
