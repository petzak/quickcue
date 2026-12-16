package app.quickcue

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.quickcue.ai.AiError
import app.quickcue.ai.SpokenSegment
import app.quickcue.ai.StrategistProvider
import app.quickcue.ai.StrategyUpdate
import app.quickcue.ai.TranscribeRequest
import app.quickcue.ai.Transcriber
import app.quickcue.audio.AutoStop
import app.quickcue.audio.Listener
import app.quickcue.audio.Pcm
import app.quickcue.audio.Wav
import app.quickcue.data.CaptureMode
import app.quickcue.data.Pace
import app.quickcue.data.Vibe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.sin

/**
 * Runs the real recording and transcription pipeline against a simulated microphone:
 * 22 s of "speech", 12 s of silence, then 20 s of "speech".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListenerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dao = FakeDao()

    private class FakeTranscriber : Transcriber {
        val requests = CopyOnWriteArrayList<TranscribeRequest>()
        val failures = ArrayDeque<AiError>()
        /** When set, every request waits here before it is answered, like a slow connection. */
        @Volatile var gate: CompletableDeferred<Unit>? = null
        override suspend fun transcribe(request: TranscribeRequest): List<SpokenSegment> {
            failures.removeFirstOrNull()?.let { throw it }
            requests += request
            gate?.await()
            return listOf(SpokenSegment(if (requests.size == 1) "Dana" else "Me", "piece ${requests.size}"))
        }
        override suspend fun test() = "ok"
    }

    private val noAi = object : StrategistProvider {
        override suspend fun sync(model: String, system: String, user: String) = StrategyUpdate()
        override suspend fun ask(model: String, system: String, user: String) = ""
        override suspend fun structured(model: String, system: String, user: String, schema: JsonObject, maxTokens: Int) = "{}"
        override suspend fun test(model: String) = ""
    }

    /** A microphone that plays a script of (seconds, loud?) and then goes quiet forever. */
    private fun simulateMic(script: List<Pair<Int, Boolean>>) {
        val plan = script.flatMap { (seconds, loud) -> List(seconds * 10) { loud } }.iterator()
        var phase = 0.0
        ShadowAudioRecord.setSource(
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, blocking: Boolean): Int {
                    if (!plan.hasNext()) Thread.sleep(5)          // script over: trickle silence
                    val loud = plan.hasNext() && plan.next()
                    val out = ByteBuffer.wrap(audioData, offsetInBytes, sizeInBytes).order(ByteOrder.LITTLE_ENDIAN)
                    repeat(sizeInBytes / 2) {
                        phase += 0.2
                        out.putShort(((if (loud) 6000 else 40) * sin(phase)).toInt().toShort())
                    }
                    return sizeInBytes
                }
            }
        )
    }

    private var stateForDebug: () -> String = { "" }

    @After fun tearDown() { scope.cancel(); ShadowAudioRecord.clearSource() }

    private fun waitUntil(what: String, condition: () -> Boolean) = runBlocking {
        try { withTimeout(15_000) { while (!condition()) delay(20) } }
        catch (e: Exception) { throw AssertionError("Timed out waiting for: $what. State: ${stateForDebug()}") }
    }

    @Test
    fun recordsCutsAtPausesSkipsSilenceAndTranscribesInOrderWithContext() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        simulateMic(listOf(22 to true, 12 to false, 20 to true))
        val transcriber = FakeTranscriber().apply { failures += AiError.Offline() }   // first attempt fails
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, transcriber, chunkSeconds = { 25 }, scope = scope)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "Attendees: Dana", CaptureMode.CHUNK)

        stateForDebug = { "${listener.state.value} file=${listener.recordingFile(id).length()}" }
        listener.start(id, CaptureMode.CHUNK)
        assertTrue(listener.state.value.recording)
        // Piece 1: speech then the pause, cut at the first quiet moment after 20 s.
        // Piece 2: the last 20 s of speech, cut at the first quiet moment once the script ends.
        waitUntil("both pieces transcribed") { transcriber.requests.size >= 2 && listener.state.value.backlog == 0 }
        listener.stop()

        assertEquals(2, transcriber.requests.size)
        val (first, second) = transcriber.requests
        assertNull(first.contextAudioWav)
        // Piece 1 is the 22 s of speech plus the 0.4 s sentence pause that triggered the cut.
        assertEquals(Wav.HEADER_BYTES + 224 * Pcm.FRAME_BYTES, first.newAudioWav.size)
        assertEquals("RIFF", String(first.newAudioWav, 0, 4))
        // Piece 2 hears piece 1 again (it is under 30 s, so all of it), with its labels, so voices keep the same names.
        assertNotNull(second.contextAudioWav)
        assertEquals(first.newAudioWav.size, second.contextAudioWav!!.size)
        // The 12 s of silence was dropped: piece 2 is the 20 s of speech plus under 2 s of lead-in.
        assertTrue(second.newAudioWav.size <= Wav.HEADER_BYTES + 224 * Pcm.FRAME_BYTES)
        assertEquals("Dana: piece 1", second.contextTranscript)
        assertEquals(listOf("Dana"), second.knownSpeakers)
        assertTrue(second.hints.contains("Attendees: Dana"))

        assertEquals(listOf("Dana: piece 1", "Me: piece 2"), dao.segments.map { it.text })
        assertTrue(dao.segments.all { it.source == MeetingEngine.SOURCE_AUDIO })

        // The whole meeting, silence included, is in one playable file.
        val file = listener.recordingFile(id)
        assertEquals(file.absolutePath, dao.sessions.single().audioFilePath)
        val seconds = (file.length() - Wav.HEADER_BYTES) / Pcm.BYTES_PER_SECOND
        assertTrue("recorded $seconds s", seconds >= 54)
        val header = ByteBuffer.wrap(file.readBytes(), 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals((file.length() - Wav.HEADER_BYTES).toInt(), header.getInt(40))

        val end = listener.state.value
        assertFalse(end.active); assertFalse(end.recording); assertEquals(0, end.backlog); assertNull(end.problem)
    }

    /** 90 s of talking with a breath every half minute is three pieces. The transcriber is slow, so they pile up. */
    private suspend fun slowMeeting(transcriber: FakeTranscriber, listener: Listener, engine: MeetingEngine): Long {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        simulateMic(List(3) { listOf(29 to true, 1 to false) }.flatten())
        transcriber.gate = CompletableDeferred()
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", CaptureMode.CHUNK)
        stateForDebug = { "${listener.state.value} requests=${transcriber.requests.size}" }
        listener.start(id, CaptureMode.CHUNK)
        waitUntil("three pieces waiting") { listener.state.value.backlog == 3 && transcriber.requests.size == 1 }
        return id
    }

    @Test
    fun whenTranscriptionFallsBehindWaitingPiecesGoOutTogether() = runBlocking {
        val transcriber = FakeTranscriber()
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, transcriber, chunkSeconds = { 25 }, scope = scope)
        slowMeeting(transcriber, listener, engine)

        transcriber.gate!!.complete(Unit)
        waitUntil("caught up") { listener.state.value.backlog == 0 }
        listener.stop()

        // Two requests, not three: pieces 2 and 3 were sent as one 60 s stretch.
        assertEquals(2, transcriber.requests.size)
        assertEquals(Wav.HEADER_BYTES + 292 * Pcm.FRAME_BYTES, transcriber.requests[0].newAudioWav.size)
        assertEquals(Wav.HEADER_BYTES + 600 * Pcm.FRAME_BYTES, transcriber.requests[1].newAudioWav.size)
        assertEquals(Wav.HEADER_BYTES + 292 * Pcm.FRAME_BYTES, transcriber.requests[1].contextAudioWav!!.size)
        assertEquals(listOf("Dana: piece 1", "Me: piece 2"), dao.segments.map { it.text })
    }

    @Test
    fun finishWaitsForTheLastAudioToBeTranscribed() = runBlocking {
        val transcriber = FakeTranscriber()
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, transcriber, chunkSeconds = { 25 }, scope = scope)
        slowMeeting(transcriber, listener, engine)

        val stopping = scope.launch { listener.stop() }
        waitUntil("draining") { listener.state.value.draining }
        assertFalse(listener.state.value.active)
        assertEquals(3, listener.state.value.backlog)          // still shown while it catches up
        assertTrue(stopping.isActive)

        transcriber.gate!!.complete(Unit)
        waitUntil("stop returned") { stopping.isCompleted }
        assertEquals(listOf("Dana: piece 1", "Me: piece 2"), dao.segments.map { it.text })
        val end = listener.state.value
        assertFalse(end.draining); assertEquals(0, end.backlog); assertNull(end.problem)
    }

    @Test
    fun finishNowStopsWaitingButKeepsTheRecording() = runBlocking {
        val transcriber = FakeTranscriber()
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, transcriber, chunkSeconds = { 25 }, scope = scope)
        val id = slowMeeting(transcriber, listener, engine)

        val stopping = scope.launch { listener.stop() }
        waitUntil("draining") { listener.state.value.draining }
        listener.finishNow()
        waitUntil("stop returned") { stopping.isCompleted }

        assertTrue(dao.segments.isEmpty())
        assertFalse(listener.state.value.draining)
        val seconds = (listener.recordingFile(id).length() - Wav.HEADER_BYTES) / Pcm.BYTES_PER_SECOND
        assertTrue("recorded $seconds s", seconds >= 90)
        // A later tap with nothing to skip is harmless.
        listener.finishNow()
    }

    @Test
    fun aMeetingLeftRunningStopsItselfAfterLongSilenceAndNotBefore() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        simulateMic(listOf(22 to true))
        var limits = AutoStop(silenceMs = 3_600_000, maxMs = 3_600_000)
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(
            context, dao, engine, FakeTranscriber(), chunkSeconds = { 25 }, scope = scope,
            autoStop = { limits }, clock = System::currentTimeMillis, watchdogMs = 40,
        )
        val stopped = CompletableDeferred<Pair<Long, String>>()
        listener.onAutoStop = { session, reason ->
            listener.stop()                                    // what the app does: finish the meeting
            stopped.complete(session to reason)
        }
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", CaptureMode.CHUNK)
        listener.start(id, CaptureMode.CHUNK)

        // Well inside the limits: several checks pass and nothing happens.
        delay(400)
        assertFalse(stopped.isCompleted)
        assertTrue(listener.state.value.active)

        // The limit is read fresh on every check, so a change in Settings applies to a running meeting.
        limits = AutoStop(silenceMs = 200)
        val (session, reason) = withTimeout(15_000) { stopped.await() }
        assertEquals(id, session)
        assertTrue(reason, reason.contains("with no speech"))
        assertFalse(listener.state.value.active)
    }

    @Test
    fun autoStopCanBeTurnedOffAndTheTimeLimitWorksAlone() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        simulateMic(listOf(5 to true))
        var limits = AutoStop()                                // both limits off
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(
            context, dao, engine, FakeTranscriber(), chunkSeconds = { 25 }, scope = scope,
            autoStop = { limits }, clock = System::currentTimeMillis, watchdogMs = 40,
        )
        val stopped = CompletableDeferred<String>()
        listener.onAutoStop = { _, reason -> stopped.complete(reason) }
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", CaptureMode.CHUNK)
        listener.start(id, CaptureMode.CHUNK)
        delay(400)
        assertFalse(stopped.isCompleted)

        limits = AutoStop(maxMs = 7_200_000)
        delay(200)
        assertFalse(stopped.isCompleted)
        limits = AutoStop(maxMs = 300)
        assertTrue(withTimeout(15_000) { stopped.await() }.contains("limit"))
        listener.stop(drainMs = 0)
    }

    /**
     * A microphone someone keeps talking into, with a short breath every 3 seconds, running
     * [frameSleepMs] ms per 100 ms of audio (so 5 is twenty times faster than real time).
     */
    private fun talkingMic(frameSleepMs: Long) {
        var phase = 0.0
        var frame = 0
        ShadowAudioRecord.setSource(
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, blocking: Boolean): Int {
                    Thread.sleep(frameSleepMs)
                    val loud = frame++ % 30 != 29
                    val out = ByteBuffer.wrap(audioData, offsetInBytes, sizeInBytes).order(ByteOrder.LITTLE_ENDIAN)
                    repeat(sizeInBytes / 2) {
                        phase += 0.2
                        out.putShort(((if (loud) 6000 else 40) * sin(phase)).toInt().toShort())
                    }
                    return sizeInBytes
                }
            }
        )
    }

    private fun recordedSeconds(id: Long, listener: Listener) =
        (listener.recordingFile(id).length() - Wav.HEADER_BYTES) / Pcm.BYTES_PER_SECOND

    @Test
    fun recordOnlyKeepsTheWholeRecordingSendsNothingAndCanBeSwitchedToLive() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        talkingMic(frameSleepMs = 2)
        val transcriber = FakeTranscriber()
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, transcriber, chunkSeconds = { 25 }, scope = scope)
        val id = engine.startSession(Vibe.AUTO, "", CaptureMode.CHUNK, Pace.RECORD_ONLY)
        stateForDebug = { "${listener.state.value} recorded=${recordedSeconds(id, listener)} requests=${transcriber.requests.size}" }
        listener.start(id, CaptureMode.CHUNK)
        assertTrue(listener.state.value.recording)

        // 70 s of talk: at the Live pace two pieces would have gone out by now.
        waitUntil("70 s recorded") { recordedSeconds(id, listener) >= 70 }
        assertTrue(transcriber.requests.isEmpty())
        assertEquals(0, listener.state.value.backlog)
        assertTrue(dao.segments.isEmpty())
        // The file's header is kept current while recording, so it plays to within seconds of now even if the app is killed.
        val header = ByteBuffer.wrap(listener.recordingFile(id).readBytes(), 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue("header says ${header.getInt(40) / Pcm.BYTES_PER_SECOND} s", header.getInt(40) >= 60 * Pcm.BYTES_PER_SECOND)

        // Switching the pace never stops the recording. Transcription starts with the piece being recorded now.
        engine.setPace(id, Pace.LIVE)
        listener.setPace(id, Pace.LIVE)
        waitUntil("the first piece after the switch") { dao.segments.isNotEmpty() }
        assertTrue(listener.state.value.recording)
        // One Live piece (nobody paused, so the 30 s maximum), not the 70 s recorded before the switch.
        assertEquals(Wav.HEADER_BYTES + 300 * Pcm.FRAME_BYTES, transcriber.requests.first().newAudioWav.size)
        listener.stop(drainMs = 0)
        assertTrue("recorded ${recordedSeconds(id, listener)} s", recordedSeconds(id, listener) >= 70)
    }

    @Test
    fun onDemandSendsLongPiecesAndCatchUpFetchesTheLastAudioAtOnce() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        talkingMic(frameSleepMs = 5)
        val transcriber = FakeTranscriber()
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, transcriber, chunkSeconds = { 25 }, scope = scope)
        val id = engine.startSession(Vibe.PERSONAL, "", CaptureMode.CHUNK, Pace.ON_DEMAND)
        stateForDebug = { "${listener.state.value} recorded=${recordedSeconds(id, listener)} requests=${transcriber.requests.size}" }
        listener.start(id, CaptureMode.CHUNK)

        // The user asks something 20 s in. The audio so far goes out at once, not when the long piece fills.
        waitUntil("20 s recorded") { recordedSeconds(id, listener) >= 20 }
        assertTrue(listener.catchUp(id))
        assertEquals(0, listener.state.value.backlog)
        assertEquals(listOf("Dana: piece 1"), dao.segments.map { it.text })      // in the transcript before the AI is asked
        val first = transcriber.requests.single().newAudioWav.size
        assertTrue("first piece was $first bytes", first >= Wav.HEADER_BYTES + 200 * Pcm.FRAME_BYTES && first < Wav.HEADER_BYTES + 850 * Pcm.FRAME_BYTES)

        // Left alone, the next piece is a long one: nobody pauses, so it ends at the 95 s maximum.
        waitUntil("a full on-demand piece") { transcriber.requests.size >= 2 }
        assertEquals(Wav.HEADER_BYTES + 950 * Pcm.FRAME_BYTES, transcriber.requests[1].newAudioWav.size)
        assertTrue(listener.state.value.recording)
        listener.stop(drainMs = 0)
    }

    @Test
    fun catchUpDoesNotWaitWhenThereIsNothingToWaitFor() = runBlocking {
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, FakeTranscriber(), chunkSeconds = { 25 }, scope = scope)
        // Typed notes, or a meeting the recorder is not on: nothing to transcribe, so the question goes straight out.
        val id = engine.startSession(Vibe.PROFESSIONAL, "", CaptureMode.NOTES)
        listener.start(id, CaptureMode.NOTES)
        assertTrue(listener.catchUp(id, timeoutMs = 50))
        assertTrue(listener.catchUp(id + 1, timeoutMs = 50))
    }

    @Test
    fun withoutMicPermissionItExplainsInsteadOfCrashing() = runBlocking {
        val engine = MeetingEngine(dao, noAi, { "m" }, scope)
        val listener = Listener(context, dao, engine, FakeTranscriber(), chunkSeconds = { 25 }, scope = scope)
        val id = engine.startSession(Vibe.PROJECT_DELIVERY, "", CaptureMode.CHUNK)
        listener.start(id, CaptureMode.CHUNK)
        assertFalse(listener.state.value.active)
        assertEquals("Microphone permission is off.", listener.state.value.problem?.message)
    }
}
