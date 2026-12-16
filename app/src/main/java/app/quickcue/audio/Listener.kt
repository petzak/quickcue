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
import app.quickcue.ai.metered
import app.quickcue.ai.TranscribeRequest
import app.quickcue.ai.Unclear
import app.quickcue.ai.Transcriber
import app.quickcue.data.CaptureMode
import app.quickcue.data.Pace
import app.quickcue.data.QuickCueDao
import app.quickcue.data.Vibe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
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
    /** True after the microphone has closed while the last captured audio is still being transcribed. */
    val draining: Boolean = false,
)

/** When to end a forgotten meeting on its own. Zero turns a limit off. */
data class AutoStop(val silenceMs: Long = 0, val maxMs: Long = 0)

/** @param fixInSettings true when the fix is in the app's Settings screen (a missing or bad key). */
data class ListenProblem(val message: String, val fixInSettings: Boolean = false)

/** A stretch of the recording waiting to be transcribed, as byte offsets into the audio data. */
private class Piece(val from: Long, val to: Long)

/**
 * Owns the microphone for a meeting. In desk-audio mode it records the room to one file, cuts it
 * into pieces at natural pauses and has each piece transcribed in order. In live-captions mode it
 * hands the microphone to Android's speech recognizer instead.
 *
 * The meeting's [Pace] decides what happens to the pieces: Live sends short ones as they end, On
 * demand sends longer ones (fewer requests, and each repeats less context), and Record only sends
 * none. The recording is the same at every pace.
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
    private val autoStop: suspend () -> AutoStop = { AutoStop() },
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val watchdogMs: Long = 15_000,
) {
    /** Called when a meeting hits an [AutoStop] limit, with a few words saying which. The app finishes the meeting. */
    var onAutoStop: (suspend (sessionId: Long, reason: String) -> Unit)? = null

    private val _state = MutableStateFlow(ListenState())
    val state: StateFlow<ListenState> = _state

    private var captureJob: Job? = null
    private var worker: Job? = null
    private var pieces: Channel<Piece>? = null
    private var speech: SpeechCapture? = null
    @Volatile private var stopRequested = false
    private var watchdog: Job? = null
    private var skipDrain: CompletableDeferred<Unit>? = null
    /** When speech was last heard, on [clock]. */
    @Volatile private var lastSoundAt = 0L
    /** The pace of the meeting being recorded. Read by the recording loop on every piece. */
    @Volatile private var pace = Pace.LIVE
    /** Target piece length for that pace, in seconds. */
    @Volatile private var pieceSeconds = 25
    /** Set by [catchUp] to end the current piece at once. */
    @Volatile private var cutNow = false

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
        pace = Pace.normalize(dao.sessionOnce(sessionId)?.pace.orEmpty())
        pieceSeconds = secondsFor(pace)
        cutNow = false
        MicService.start(context)
        lastSoundAt = clock()
        if (mode == CaptureMode.CHUNK) startChunking(sessionId) else startSpeech(sessionId)
        if (_state.value.active) startWatchdog(sessionId)
    }

    /**
     * Ends a meeting nobody is in any more: after a long stretch with no speech, or at a total
     * time limit. Deliberately slow to act, because recording too long costs little and stopping
     * early loses the meeting.
     */
    private fun startWatchdog(sessionId: Long) {
        watchdog?.cancel()
        val startedAt = clock()
        watchdog = scope.launch {
            while (isActive) {
                delay(watchdogMs)
                val limits = autoStop()
                val now = clock()
                val reason = when {
                    limits.silenceMs > 0 && now - lastSoundAt >= limits.silenceMs -> "after ${span(limits.silenceMs)} with no speech"
                    limits.maxMs > 0 && now - startedAt >= limits.maxMs -> "at the ${span(limits.maxMs)} limit"
                    else -> null
                } ?: continue
                // Its own job: finishing the meeting stops the listener, which cancels this watchdog.
                scope.launch { onAutoStop?.invoke(sessionId, reason) }
                break
            }
        }
    }

    private fun span(ms: Long): String {
        val minutes = ms / 60_000
        return when {
            minutes < 1 -> "${ms / 1000} seconds"
            minutes % 60 == 0L -> if (minutes == 60L) "1 hour" else "${minutes / 60} hours"
            else -> "$minutes minutes"
        }
    }

    /**
     * Closes the microphone. In desk-audio mode, then waits for audio that was already captured to
     * be transcribed, so the end of the meeting is not lost: up to [drainMs], or until [finishNow].
     */
    suspend fun stop(drainMs: Long = DRAIN_MS) {
        watchdog?.cancel(); watchdog = null
        speech?.stop(); speech = null
        stopRequested = true
        captureJob?.join(); captureJob = null
        worker?.let { job ->
            if (drainMs > 0 && job.isActive) {
                val skip = CompletableDeferred<Unit>().also { skipDrain = it }
                _state.update { it.copy(draining = true) }
                withTimeoutOrNull(drainMs) {
                    select<Unit> {
                        job.onJoin {}
                        skip.onAwait {}
                    }
                }
                skipDrain = null
            }
            job.cancel()
        }
        worker = null; pieces = null
        MicService.stop(context)
        _state.update { ListenState(it.sessionId, it.mode) }
    }

    /** Gives up waiting for the last audio to be transcribed. The recording itself is already saved. */
    fun finishNow() { skipDrain?.complete(Unit) }

    private suspend fun secondsFor(pace: String) =
        if (pace == Pace.ON_DEMAND) ON_DEMAND_SECONDS else chunkSeconds().coerceIn(10, 60)

    /**
     * Applies a change of pace to the meeting being recorded. Recording never stops for it. Audio
     * recorded while the pace was Record only stays untranscribed; transcription starts from the
     * piece being recorded when the pace changes.
     */
    suspend fun setPace(sessionId: Long, newPace: String) {
        if (_state.value.sessionId != sessionId) return
        val p = Pace.normalize(newPace)
        pieceSeconds = secondsFor(p)
        pace = p
    }

    /**
     * For an on-demand meeting, before the AI is asked something: ends the piece being recorded
     * now and waits until everything recorded so far is in the transcript, so the answer covers
     * the last minute too. Returns false when transcription could not catch up in [timeoutMs]
     * (offline, or Gemini is slow); the caller then goes ahead with what there is.
     */
    suspend fun catchUp(sessionId: Long, timeoutMs: Long = CATCH_UP_MS): Boolean {
        val now = _state.value
        if (now.sessionId != sessionId || now.mode != CaptureMode.CHUNK || pace == Pace.RECORD_ONLY) return true
        // Transcription is already stuck (offline, a key problem): waiting would only delay the answer.
        if (now.problem != null) return false
        return withTimeoutOrNull(timeoutMs) {
            if (_state.value.recording) {
                cutNow = true
                // The recording loop reads the flag within one frame (100 ms) and queues the piece before clearing it.
                while (cutNow && _state.value.recording) delay(20)
                cutNow = false
            }
            state.first { it.backlog == 0 || it.sessionId != sessionId }
            true
        } ?: false
    }

    // ---- Desk audio: record, cut into pieces, transcribe in order ----

    @SuppressLint("MissingPermission")   // checked in start()
    private suspend fun startChunking(sessionId: Long) {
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
            var seconds = pieceSeconds
            fun minFrames(s: Int) = (s - 5) * 1000 / Pcm.FRAME_MS
            fun maxFrames(s: Int) = (s + 5) * 1000 / Pcm.FRAME_MS
            // A long piece is not ended by a breath: in an on-demand meeting only a real lull sends it early.
            fun longPause(s: Int) = if (s >= ON_DEMAND_SECONDS) ON_DEMAND_LULL_FRAMES else ChunkCutter.LONG_PAUSE_FRAMES
            val cutter = ChunkCutter(minFrames(seconds), maxFrames(seconds), longPauseFrames = longPause(seconds))
            val buffer = ByteArray(Pcm.FRAME_BYTES)
            var pieceStart = recording.dataBytes
            var framesSinceHeader = 0
            fun cut(decision: ChunkCutter.Decision) {
                val end = recording.dataBytes
                recording.updateHeader()
                framesSinceHeader = 0
                // Record only keeps the audio and sends nothing.
                if (decision == ChunkCutter.Decision.CUT_SEND && end > pieceStart && pace != Pace.RECORD_ONLY) {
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
                    // A change of pace changes the piece length without stopping the recording.
                    if (seconds != pieceSeconds) { seconds = pieceSeconds; cutter.resize(minFrames(seconds), maxFrames(seconds), longPause(seconds)) }
                    val decision = cutter.onFrame(rms)
                    if (cutter.isSpeech(rms)) lastSoundAt = clock()
                    if (decision != ChunkCutter.Decision.CONTINUE) cut(decision)
                    if (cutNow) {
                        // Asked to send what there is now. Cleared only after the piece is queued, so the asker can wait on it.
                        if (decision == ChunkCutter.Decision.CONTINUE) cutter.flush()?.let(::cut)
                        cutNow = false
                    }
                    // Long pieces must not leave the file's header stale: keep it no more than a few seconds behind,
                    // so the recording is playable to the end even if the app is killed mid-piece.
                    if (++framesSinceHeader >= HEADER_EVERY_FRAMES) { recording.updateHeader(); framesSinceHeader = 0 }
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
        val waiting = ArrayDeque<Piece>()
        try {
            while (true) {
                var piece = waiting.removeFirstOrNull() ?: queue.receiveCatching().getOrNull() ?: break
                // Catching up: when pieces have piled up, neighbours go out together in one request,
                // which is much faster than one request each.
                var count = 1
                while (true) {
                    val next = waiting.firstOrNull() ?: queue.tryReceive().getOrNull()?.also(waiting::addLast) ?: break
                    if (next.from - piece.to > MAX_GAP_BYTES || next.to - piece.from > MAX_BATCH_BYTES) break
                    waiting.removeFirst()
                    piece = Piece(piece.from, next.to)
                    count++
                }
                val session = dao.sessionOnce(sessionId)
                // Retry the same piece until it goes through: pieces must stay in order.
                while (true) {
                    try {
                        val before = dao.transcriptOnce(sessionId)
                        val corrections = before.filter { it.source == MeetingEngine.SOURCE_CORRECTION }
                            .takeLast(MAX_CORRECTIONS).joinToString("\n") { it.text.trim('[', ']') }
                        val hints = listOf(
                            // Names and jargon from the work profile; a Personal session leaves it out.
                            Strategist.aboutText(Strategist.aboutFor(dao.aboutMeOnce(), session?.vibe.orEmpty())),
                            session?.briefMarkdown.orEmpty(),
                            if (corrections.isBlank()) "" else "Corrections from the user so far:\n$corrections",
                            when (session?.vibe) {
                                Vibe.PERSONAL -> "This is a personal session, not a work meeting. The user may be alone, thinking out loud: a lone voice is the user, labeled Me."
                                Vibe.AUTO -> "The user started recording without any setup. It may be a meeting, a conversation, or the user alone thinking out loud: a lone voice is the user, labeled Me."
                                else -> ""
                            },
                        ).filter { it.isNotBlank() }.joinToString("\n\n")
                        val voices = previous?.let { Piece(maxOf(it.from, it.to - CONTEXT_BYTES), it.to) }
                        val (newAudio, contextAudio) = withContext(io) {
                            Wav.wrap(recording.read(piece.from, piece.to)) to voices?.let { Wav.wrap(recording.read(it.from, it.to)) }
                        }
                        val spoken = before.filter { it.source == MeetingEngine.SOURCE_AUDIO }
                        val request = TranscribeRequest(
                            newAudioWav = newAudio,
                            contextAudioWav = contextAudio,
                            // Read back from the database so speaker names you corrected are the ones sent.
                            contextTranscript = spoken.takeLast(CONTEXT_LINES).joinToString("\n") { Unclear.strip(it.text) },
                            knownSpeakers = spoken.mapNotNull { MeetingEngine.splitSpeaker(it)?.first }.distinct(),
                            hints = hints,
                        )
                        val segments = metered(sessionId) { transcriber.transcribe(request) }
                        val ids = engine.addTranscript(sessionId, segments.map { it.asLine() })
                        // Keep the last piece that had speech as the voice reference for the next one.
                        if (ids.isNotEmpty()) previous = piece
                        _state.update { it.copy(backlog = (it.backlog - count).coerceAtLeast(0), problem = null) }
                        break
                    } catch (e: AiError) {
                        val (message, waitSeconds, skip) = when (e) {
                            is AiError.MissingKey -> Triple("Add your Gemini API key in Settings. Audio is still being recorded.", 10, false)
                            is AiError.Auth -> Triple("Your Gemini API key was rejected. Check it in Settings. Audio is still being recorded.", 15, false)
                            is AiError.RateLimited -> Triple("Gemini rate limit reached. Transcription resumes in ${e.retryAfterSeconds}s.", e.retryAfterSeconds, false)
                            is AiError.Offline -> Triple("You're offline. Audio is still being recorded and will be transcribed when you reconnect.", 5, false)
                            is AiError.Timeout, is AiError.Overloaded -> Triple("Gemini is slow right now. Retrying.", 5, false)
                            // A piece Gemini refuses or garbles would block everything behind it, so move on.
                            is AiError.Refused, is AiError.BadResponse -> Triple(null, 0, true)
                            is AiError.Api -> Triple(e.message ?: "Gemini returned an error.", 20, false)
                        }
                        if (skip) {
                            _state.update { it.copy(backlog = (it.backlog - count).coerceAtLeast(0)) }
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

    // ---- Live captions: Android's speech recognizer ----

    private fun startSpeech(sessionId: Long) {
        speech = SpeechCapture(
            context = context,
            onPartial = { text -> lastSoundAt = clock(); _state.update { it.copy(caption = text) } },
            onFinal = { text ->
                lastSoundAt = clock()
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

    companion object {
        /** How long Finish waits for the last audio to be transcribed before giving up. */
        const val DRAIN_MS = 180_000L
        /** Piece length for an on-demand meeting. Longer pieces mean fewer requests, each repeating less context. */
        const val ON_DEMAND_SECONDS = 90
        /** How long an on-demand question waits for the transcript to catch up before going ahead without the last audio. */
        const val CATCH_UP_MS = 20_000L
        /** In an on-demand meeting, this much quiet after speech sends the piece early: 10 seconds. */
        const val ON_DEMAND_LULL_FRAMES = 100
        /** The recording's header is rewritten at least this often (in 100 ms frames): every 5 seconds. */
        const val HEADER_EVERY_FRAMES = 50
        /** Earlier audio replayed with each request so voices can be matched: at most 30 seconds. */
        const val CONTEXT_BYTES = 30L * Pcm.BYTES_PER_SECOND
        /** Pieces closer together than this are sent as one when catching up. */
        const val MAX_GAP_BYTES = 5L * Pcm.BYTES_PER_SECOND
        /** The most audio sent in one catch-up request: 100 seconds. */
        const val MAX_BATCH_BYTES = 100L * Pcm.BYTES_PER_SECOND
        const val CONTEXT_LINES = 14
        const val MAX_CORRECTIONS = 12
    }

    private fun fail(message: String) {
        watchdog?.cancel(); watchdog = null
        _state.update { it.copy(active = false, recording = false, level = 0f, problem = ListenProblem(message)) }
        MicService.stop(context)
    }
}
