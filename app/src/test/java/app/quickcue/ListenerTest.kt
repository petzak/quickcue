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
import app.quickcue.audio.Listener
import app.quickcue.audio.Pcm
import app.quickcue.audio.Wav
import app.quickcue.data.CaptureMode
import app.quickcue.data.Vibe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
        override suspend fun transcribe(request: TranscribeRequest): List<SpokenSegment> {
            failures.removeFirstOrNull()?.let { throw it }
            requests += request
            return listOf(SpokenSegment(if (requests.size == 1) "Dana" else "Me", "piece ${requests.size}"))
        }
        override suspend fun test() = "ok"
    }

    private val noAi = object : StrategistProvider {
        override suspend fun sync(model: String, system: String, user: String) = StrategyUpdate()
        override suspend fun ask(model: String, system: String, user: String) = ""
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
        // Piece 1 is the 22 s of speech plus the 0.2 s pause that triggered the cut.
        assertEquals(Wav.HEADER_BYTES + 222 * Pcm.FRAME_BYTES, first.newAudioWav.size)
        assertEquals("RIFF", String(first.newAudioWav, 0, 4))
        // Piece 2 hears piece 1 again, with its labels, so voices keep the same names.
        assertNotNull(second.contextAudioWav)
        assertEquals(first.newAudioWav.size, second.contextAudioWav!!.size)
        // The 12 s of silence was dropped: piece 2 is the 20 s of speech plus under 2 s of lead-in.
        assertTrue(second.newAudioWav.size <= Wav.HEADER_BYTES + 222 * Pcm.FRAME_BYTES)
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
