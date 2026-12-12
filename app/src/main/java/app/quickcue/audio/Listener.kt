package app.quickcue.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import app.quickcue.MeetingEngine
import app.quickcue.ai.AiError
import app.quickcue.ai.Strategist
import app.quickcue.ai.TranscribeRequest
import app.quickcue.ai.Unclear
import app.quickcue.ai.Transcriber
import app.quickcue.data.CaptureMode
import app.quickcue.data.QuickCueDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class ListenState(
    val sessionId: Long? = null,
    val mode: String = CaptureMode.NOTES,
    /** True while the microphone is open. */
    val active: Boolean = false,
    /** True while audio is being saved to the meeting recording. */
    val recording: Boolean = false,
    /** Loudness right now, 0 to 1, for the level bar. */
    val level: Float = 0f,
    /** Audio pieces captured but not yet transcribed. */
    val backlog: Int = 0,
    /** Words being heard right now (live captions mode only). */
    val caption: String = "",
    /** Why listening or transcription is not working. Null when all is well. */
    val problem: ListenProblem? = null,
)

/** @param fixInSettings true when the fix is in the app's Settings screen (a missing or bad key). */
data class ListenProblem(val message: String, val fixInSettings: Boolean = false)

/** A stretch of the recording waiting to be transcribed, as byte offsets into the audio data. */
private class Piece(val from: Long, val to: Long)

/**
 * Owns the microphone for a meeting. In desk-audio mode it records the room to one file, cuts it
 * into pieces at natural pauses and has each piece transcribed in order. In live-captions mode it
 * hands the microphone to Android's speech recognizer instead.
 *
 * Lives for the whole app process. [MicService] keeps that process alive with the screen off.
 */
class Listener(
    private val context: Context,
    private val dao: QuickCueDao,
    private val engine: MeetingEngine,
    private val transcriber: Transcriber,
    private val chunkSeconds: suspend () -> Int,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(ListenState())
    val state: StateFlow<ListenState> = _state

    private var captureJob: Job? = null
    private var worker: Job? = null
    private var pieces: Channel<Piece>? = null
    private var speech: SpeechCapture? = null
    @Volatile private var stopRequested = false

    fun hasMicPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun recordingFile(sessionId: Long) = File(File(context.filesDir, "recordings").apply { mkdirs() }, "meeting_$sessionId.wav")

    /** Opens the microphone for this meeting. Safe to call when already listening. */
    suspend fun start(sessionId: Long, mode: String) {
        if (_state.value.active && _state.value.sessionId == sessionId) return
        if (_state.value.active) stop(drainMs = 0)
        if (mode == CaptureMode.NOTES) {
            _state.value = ListenState(sessionId, mode)
            return
        }
        if (!hasMicPermission()) {
            _state.value = ListenState(sessionId, mode, problem = ListenProblem("Microphone permission is off."))
            return
        }
        _state.value = ListenState(sessionId, mode, active = true, recording = mode == CaptureMode.CHUNK)
        MicService.start(context)
        if (mode == CaptureMode.CHUNK) startChunking(sessionId) else startSpeech(sessionId)
    }

    /**
     * Closes the microphone. In desk-audio mode, waits up to [drainMs] for audio that was already
     * captured to be transcribed, so the end of the meeting is not lost.
     */
    suspend fun stop(drainMs: Long = 20_000) {
        speech?.stop(); speech = null
        stopRequested = true
        captureJob?.join(); captureJob = null
        worker?.let { job ->
            if (drainMs > 0) withTimeoutOrNull(drainMs) { job.join() }
            job.cancel()
        }
        worker = null; pieces = null
        MicService.stop(context)
        _state.update { ListenState(it.sessionId, it.mode) }
    }

    // ---- Desk audio: record, cut into pieces, transcribe in order ----

    @SuppressLint("MissingPermission")   // checked in start()
    private suspend fun startChunking(sessionId: Long) {
        val seconds = chunkSeconds().coerceIn(10, 60)
        val recording = try {
            withContext(io) { WavRecording(recordingFile(sessionId)) }
        } catch (e: Exception) {
            fail("The recording file couldn't be opened. Free up some storage and try again.")
            return
        }
        dao.sessionOnce(sessionId)?.let {
            if (it.audioFilePath == null) dao.updateSession(it.copy(audioFilePath = recording.file.absolutePath))
        }

        val minBuffer = AudioRecord.getMinBufferSize(Pcm.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                // VOICE_RECOGNITION turns off the phone-call processing that squashes distant voices.
                MediaRecorder.AudioSource.VOICE_RECOGNITION, Pcm.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, Pcm.BYTES_PER_SECOND),           // one second of headroom
            ).also { check(it.state == AudioRecord.STATE_INITIALIZED) }
        } catch (e: Exception) {
            withContext(io) { recording.close() }
            fail("The microphone couldn't be opened. Another app may be using it.")
            return
        }

        val queue = Channel<Piece>(Channel.UNLIMITED)
        pieces = queue
        stopRequested = false
        worker = scope.launch { transcribeLoop(sessionId, recording, queue) }
        captureJob = scope.launch(io) {
            val cutter = ChunkCutter(
                minFrames = (seconds - 5) * 1000 / Pcm.FRAME_MS,
                maxFrames = (seconds + 5) * 1000 / Pcm.FRAME_MS,
            )
            val buffer = ByteArray(Pcm.FRAME_BYTES)
            var pieceStart = recording.dataBytes
            fun cut(decision: ChunkCutter.Decision) {
                val end = recording.dataBytes
                recording.updateHeader()
                if (decision == ChunkCutter.Decision.CUT_SEND && end > pieceStart) {
                    queue.trySend(Piece(pieceStart, end))
                    _state.update { it.copy(backlog = it.backlog + 1) }
                }
                pieceStart = end
            }
            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    // Android refuses silently when another app (a call, another recorder) holds the mic.
                    fail("The microphone is in use by another app.")
                    return@launch
                }
                var silentReads = 0
                while (isActive && !stopRequested) {
                    val n = record.read(buffer, 0, buffer.size)
                    if (n <= 0) {
                        if (n < 0 || ++silentReads > 50) { fail("The microphone stopped responding."); break }
                        continue
                    }
                    silentReads = 0
                    recording.append(buffer, n)
                    val rms = Pcm.rms(buffer, n)
                    _state.update { it.copy(level = levelOf(rms, cutter.noiseFloor)) }
                    val decision = cutter.onFrame(rms)
                    if (decision != ChunkCutter.Decision.CONTINUE) cut(decision)
                }
            } catch (e: Exception) {
                fail("Recording stopped unexpectedly. Tap the mic pill to start it again.")
            } finally {
                runCatching { record.stop() }
                record.release()
                cutter.flush()?.let(::cut)
                queue.close()                  // lets the worker finish what is queued, then end
                _state.update { it.copy(active = false, recording = false, level = 0f) }
            }
        }
    }

    private fun levelOf(rms: Double, floor: Double): Float =
        ((rms - floor) / (floor * 12 + 600)).coerceIn(0.0, 1.0).toFloat()

    private suspend fun transcribeLoop(sessionId: Long, recording: WavRecording, queue: Channel<Piece>) {
        var previous: Piece? = null
        var previousIds = emptyList<Long>()
        try {
            for (piece in queue) {
                val session = dao.sessionOnce(sessionId)
                val hints = listOf(Strategist.aboutText(dao.aboutMeOnce()), session?.briefMarkdown.orEmpty())
                    .filter { it.isNotBlank() }.joinToString("\n\n")
                // Retry the same piece until it goes through: pieces must stay in order.
                while (true) {
                    try {
                        val (newAudio, contextAudio) = withContext(io) {
                            Wav.wrap(recording.read(piece.from, piece.to)) to
                                previous?.let { Wav.wrap(recording.read(it.from, it.to)) }
                        }
                        val segments = transcriber.transcribe(
                            TranscribeRequest(
                                newAudioWav = newAudio,
                                contextAudioWav = contextAudio,
                                // Read back from the database so speaker names you corrected are the ones sent.
                                contextTranscript = dao.transcriptOnce(sessionId)
                                    .filter { it.id in previousIds }.joinToString("\n") { Unclear.strip(it.text) },
                                knownSpeakers = knownSpeakers(sessionId),
                                hints = hints,
                            )
                        )
                        val ids = engine.addTranscript(sessionId, segments.map { it.asLine() })
                        // Keep the last piece that had speech as the voice reference for the next one.
                        if (ids.isNotEmpty()) { previous = piece; previousIds = ids }
                        _state.update { it.copy(backlog = (it.backlog - 1).coerceAtLeast(0), problem = null) }
                        break
                    } catch (e: AiError) {
                        val (message, waitSeconds, skip) = when (e) {
                            is AiError.MissingKey -> Triple("Add your Gemini API key in Settings. Audio is still being recorded.", 10, false)
                            is AiError.Auth -> Triple("Your Gemini API key was rejected. Check it in Settings. Audio is still being recorded.", 15, false)
                            is AiError.RateLimited -> Triple("Gemini rate limit reached. Transcription resumes in ${e.retryAfterSeconds}s.", e.retryAfterSeconds, false)
                            is AiError.Offline -> Triple("You're offline. Audio is still being recorded and will be transcribed when you reconnect.", 5, false)
                            is AiError.Timeout, is AiError.Overloaded -> Triple("Gemini is slow right now. Retrying.", 5, false)
                            // A piece Gemini refuses or garbles twice would block everything behind it, so move on.
                            is AiError.Refused, is AiError.BadResponse -> Triple(null, 0, true)
                            is AiError.Api -> Triple(e.message ?: "Gemini returned an error.", 20, false)
                        }
                        if (skip) {
                            _state.update { it.copy(backlog = (it.backlog - 1).coerceAtLeast(0)) }
                            break
                        }
                        val inSettings = e is AiError.MissingKey || e is AiError.Auth || (e is AiError.Api && e.code == 404)
                        _state.update { it.copy(problem = message?.let { m -> ListenProblem(m, inSettings) }) }
                        delay(waitSeconds * 1000L)
                    }
                }
            }
        } finally {
            withContext(io + kotlinx.coroutines.NonCancellable) { recording.close() }
        }
    }

    private suspend fun knownSpeakers(sessionId: Long): List<String> =
        dao.transcriptOnce(sessionId).mapNotNull { MeetingEngine.splitSpeaker(it)?.first }.distinct()

    // ---- Live captions: Android's speech recognizer ----

    private fun startSpeech(sessionId: Long) {
        speech = SpeechCapture(
            context = context,
            onPartial = { text -> _state.update { it.copy(caption = text) } },
            onFinal = { text ->
                _state.update { it.copy(caption = "", problem = null) }
                scope.launch { engine.addSpeech(sessionId, text) }
            },
            onLevel = { level -> _state.update { it.copy(level = level) } },
            onProblem = { message, fatal ->
                _state.update { it.copy(problem = message?.let(::ListenProblem), active = !fatal && it.active) }
                if (fatal) MicService.stop(context)
            },
        ).also { it.start() }
    }

    private fun fail(message: String) {
        _state.update { it.copy(active = false, recording = false, level = 0f, problem = ListenProblem(message)) }
        MicService.stop(context)
    }
}
