package app.quickcue.ai

/** One stretch of speech by one person. */
data class SpokenSegment(val speaker: String, val text: String) {
    fun asLine() = if (speaker.isBlank()) text else "$speaker: $text"
}

/**
 * @param newAudioWav the piece to transcribe, as a complete WAV file.
 * @param contextAudioWav the last stretch of audio before it, already transcribed. Hearing the
 *   same voices again is what lets speaker labels stay the same from one piece to the next.
 * @param contextTranscript the labeled conversation so far, ending where [contextAudioWav] ends.
 *   It carries the user's speaker corrections forward.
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

/**
 * Words the transcriber was not sure it heard are wrapped in double square brackets, like
 * `[[March 17]]`. The markers stay in the saved line until the user confirms or fixes it.
 */
object Unclear {
    private val marked = Regex("\\[\\[(.+?)]]")

    fun has(text: String) = marked.containsMatchIn(text)

    /** The plain words, without markers (also drops any stray half marker). */
    fun strip(text: String) = text.replace("[[", "").replace("]]", "")

    /** The doubted words, in order. */
    fun words(text: String): List<String> = marked.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()

    /** The text cut into (words, isUnclear) runs, for highlighting. */
    fun runs(text: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        var at = 0
        for (m in marked.findAll(text)) {
            if (m.range.first > at) out += text.substring(at, m.range.first) to false
            out += m.groupValues[1] to true
            at = m.range.last + 1
        }
        if (at < text.length) out += text.substring(at) to false
        return out.map { strip(it.first) to it.second }.filter { it.first.isNotEmpty() }
    }

    /** For exported text files, where there is no highlight: `March 17 (?)`. */
    fun forExport(text: String) = strip(marked.replace(text) { "${it.groupValues[1].trim()} (?)" })
}

interface Transcriber {
    suspend fun transcribe(request: TranscribeRequest): List<SpokenSegment>

    /** Checks the saved key and model. Returns a short success label. */
    suspend fun test(): String
}
