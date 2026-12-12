package app.quickcue.ai

/** One stretch of speech by one person. */
data class SpokenSegment(val speaker: String, val text: String) {
    fun asLine() = if (speaker.isBlank()) text else "$speaker: $text"
}

/**
 * @param newAudioWav the piece to transcribe, as a complete WAV file.
 * @param contextAudioWav the piece just before it, already transcribed. Hearing the same voices
 *   again is what lets speaker labels stay the same from one piece to the next.
 * @param contextTranscript the labeled transcript of [contextAudioWav].
 * @param knownSpeakers every label used so far in this meeting.
 * @param hints the meeting brief and the user's background, for names and jargon.
 */
class TranscribeRequest(
    val newAudioWav: ByteArray,
    val contextAudioWav: ByteArray?,
    val contextTranscript: String,
    val knownSpeakers: List<String>,
    val hints: String,
)

interface Transcriber {
    suspend fun transcribe(request: TranscribeRequest): List<SpokenSegment>

    /** Checks the saved key and model. Returns a short success label. */
    suspend fun test(): String
}
