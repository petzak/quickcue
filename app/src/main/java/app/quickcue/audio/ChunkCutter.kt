package app.quickcue.audio

import kotlin.math.max
import kotlin.math.min

/**
 * Decides where to cut the recording into pieces for transcription, one loudness reading at a time.
 *
 * A piece ends at the first quiet moment after [minFrames], so words are not cut in half, at
 * [maxFrames] if nobody pauses, or early when speech is followed by a long quiet (three seconds by
 * default). A piece with almost no speech is marked silent so it is never sent
 * (quiet stretches would cost money and invite made-up text).
 *
 * "Quiet" and "speech" are judged against a noise floor that follows the room, because a fixed
 * threshold that suits a silent office fails next to a fan.
 */
class ChunkCutter(
    minFrames: Int,
    maxFrames: Int,
    private val minSpeechFrames: Int = 5,
    /** This much quiet after speech ends the piece early, before [minFrames]. */
    longPauseFrames: Int = LONG_PAUSE_FRAMES,
) {
    var minFrames = minFrames
        private set
    var maxFrames = maxFrames
        private set
    var longPauseFrames = longPauseFrames
        private set

    /**
     * Changes the piece length while recording, for a switch of pace mid-meeting. The piece being
     * recorded simply ends by the new rule: a shorter window may end it at the next pause.
     */
    fun resize(minFrames: Int, maxFrames: Int, longPauseFrames: Int = LONG_PAUSE_FRAMES) {
        this.minFrames = minFrames
        this.maxFrames = maxFrames
        this.longPauseFrames = longPauseFrames
    }

    enum class Decision { CONTINUE, CUT_SEND, CUT_SILENT }

    private var floor = INITIAL_FLOOR
    private var frames = 0
    private var speechFrames = 0
    private var quietRun = 0

    val noiseFloor: Double get() = floor

    fun isSpeech(rms: Double) = rms > max(floor * SPEECH_RATIO, MIN_SPEECH_RMS)

    /** Feed the loudness (RMS of 16-bit samples) of the next frame. */
    fun onFrame(rms: Double): Decision {
        // The floor drops quickly to any quieter reading and creeps up slowly otherwise: slowly enough
        // that half a minute of non-stop talking is not mistaken for a louder room.
        floor = if (rms < floor) rms * 0.5 + floor * 0.5 else min(floor * 1.002 + 0.3, MAX_FLOOR)
        frames++
        val speech = isSpeech(rms)
        if (speech) speechFrames++
        quietRun = if (speech) 0 else quietRun + 1

        // Nothing but silence so far: drop it now, so the next piece starts close to the first word.
        if (speechFrames == 0 && frames >= SILENCE_RESET_FRAMES) {
            frames = 0; quietRun = 0
            return Decision.CUT_SILENT
        }
        // Early in the window wait for a sentence-sized pause; later settle for a gap between words.
        val pauseNeeded = if (frames < (minFrames + maxFrames) / 2) SENTENCE_PAUSE_FRAMES else PAUSE_FRAMES
        val atPause = frames >= minFrames && quietRun >= pauseNeeded
        // Someone spoke and the room then went quiet: send now rather than wait for the minimum length.
        val wentQuiet = speechFrames >= minSpeechFrames && quietRun >= longPauseFrames
        if (!atPause && !wentQuiet && frames < maxFrames) return Decision.CONTINUE
        val decision = if (speechFrames >= minSpeechFrames) Decision.CUT_SEND else Decision.CUT_SILENT
        frames = 0; speechFrames = 0; quietRun = 0
        return decision
    }

    /** Ends the current piece early, e.g. when the meeting is finished. Null if nothing was recorded. */
    fun flush(): Decision? {
        if (frames == 0) return null
        val decision = if (speechFrames >= minSpeechFrames) Decision.CUT_SEND else Decision.CUT_SILENT
        frames = 0; speechFrames = 0; quietRun = 0
        return decision
    }

    companion object {
        const val INITIAL_FLOOR = 200.0
        const val MAX_FLOOR = 2500.0
        const val SPEECH_RATIO = 2.5
        const val MIN_SPEECH_RMS = 90.0
        /** Two quiet frames in a row (200 ms): a gap between words. */
        const val PAUSE_FRAMES = 2
        /** Four quiet frames (400 ms): more likely the end of a sentence, so lines are not split mid-thought. */
        const val SENTENCE_PAUSE_FRAMES = 4
        /** Three seconds of quiet after speech ends the piece early. */
        const val LONG_PAUSE_FRAMES = 30
        /** Two seconds of pure silence are discarded at a time. */
        const val SILENCE_RESET_FRAMES = 20
    }
}
