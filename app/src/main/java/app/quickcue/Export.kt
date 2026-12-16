package app.quickcue

import app.quickcue.ai.Unclear
import app.quickcue.data.LedgerCategory
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.MeetingSession
import app.quickcue.data.Pace
import app.quickcue.data.PrivateQaEntry
import app.quickcue.data.SignalItem
import app.quickcue.data.SignalType
import app.quickcue.data.TranscriptSegment
import app.quickcue.data.Vibe
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Export {
    fun duration(session: MeetingSession, now: Long = System.currentTimeMillis()): String {
        val secs = (((session.endedAt ?: now) - session.startedAt) / 1000).coerceAtLeast(0)
        val h = secs / 3600
        val m = (secs % 3600) / 60
        val s = secs % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    /** " · On demand" for a meeting that did not run Live, so a short ledger or a missing transcript explains itself. */
    fun paceNote(session: MeetingSession) =
        if (Pace.normalize(session.pace) == Pace.LIVE) "" else " \u00b7 ${Pace.label(session.pace)}"

    /** 3725 seconds as "1:02:05", 95 as "01:35". */
    fun clock(seconds: Long): String {
        val t = seconds.coerceAtLeast(0)
        val h = t / 3600
        val m = (t % 3600) / 60
        val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    /**
     * One line on how much audio stands behind the notes, for whoever reads them later. Null when
     * the meeting was not recorded. It only states what is known: how long the recording is, when
     * it began, and whether the meeting was open noticeably longer than that.
     */
    fun coverage(session: MeetingSession, audioSeconds: Long?): String? {
        if (audioSeconds == null) return null
        val began = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(session.startedAt))
        val line = "Audio: ${clock(audioSeconds)} recorded, starting $began."
        val open = ((session.endedAt ?: return line) - session.startedAt) / 1000
        val missing = open - audioSeconds
        // Wrapping up always adds a little time with the microphone closed, so small gaps mean nothing.
        return if (missing > maxOf(120, open / 20)) {
            "$line The meeting was open for ${clock(open)}, so about ${maxOf(1, missing / 60)} min has no audio (microphone paused, or time spent wrapping up)."
        } else line
    }

    fun markdown(
        session: MeetingSession,
        ledger: List<LiveTruthItem>,
        signals: List<SignalItem>,
        qa: List<PrivateQaEntry>,
        transcript: List<TranscriptSegment>,
        includePrivate: Boolean = true,
        includeTranscript: Boolean = true,
        /** Length of the recording, when there is one. */
        audioSeconds: Long? = null,
    ): String = buildString {
        val date = SimpleDateFormat("EEE, MMM d yyyy, h:mm a", Locale.getDefault()).format(Date(session.startedAt))
        appendLine("# ${session.title}")
        appendLine()
        appendLine("$date · ${duration(session)} · ${Vibe.label(session.vibe)}${paceNote(session)}")
        coverage(session, audioSeconds)?.let { appendLine(); appendLine(it) }
        for (cat in LedgerCategory.all) {
            val items = ledger.filter { it.category == cat }
            if (items.isEmpty()) continue
            appendLine()
            appendLine("## ${LedgerCategory.label(cat, session.vibe)}")
            appendLine()
            items.forEach {
                append(if (cat == LedgerCategory.DECISION) "- " else if (it.isCompleted) "- [x] " else "- [ ] ")
                append(it.text)
                val meta = listOfNotNull(
                    it.owner.takeIf(String::isNotBlank),
                    it.dueDate.takeIf(String::isNotBlank)?.let { d -> "due $d" },
                )
                if (meta.isNotEmpty()) append(" (${meta.joinToString(", ")})")
                appendLine()
                // What an item said before it was revised helps during the meeting; the record keeps only where it landed.
            }
        }
        val alerts = signals.filter { it.type == SignalType.WATCH_OUT }
        if (alerts.isNotEmpty()) {
            appendLine()
            appendLine("## Watch Outs")
            appendLine()
            alerts.forEach {
                appendLine("- **${it.title}**: ${it.detail}" + if (it.resolvedHow.isBlank()) "" else " (Settled in the meeting: ${it.resolvedHow})")
            }
        }
        val notes = if (includePrivate) qa.filter { it.savedNote.isNotBlank() } else emptyList()
        if (notes.isNotEmpty()) {
            appendLine()
            appendLine("## My Notes")
            appendLine()
            notes.forEach { appendLine("- ${it.savedNote}") }
        }
        val asked = if (includePrivate) qa.filter { it.savedNote.isBlank() } else emptyList()
        if (asked.isNotEmpty()) {
            appendLine()
            appendLine("## Private Q&A")
            appendLine()
            asked.forEach {
                appendLine("**Q:** ${it.question}")
                appendLine()
                appendLine("**A:** ${it.answer}")
                appendLine()
            }
        }
        // The brief's goals section is private, like the notes: it only goes out when they do.
        val brief = if (includePrivate) session.briefMarkdown else Brief.withoutGoals(session.briefMarkdown)
        if (brief.isNotBlank()) {
            appendLine()
            appendLine("## Brief")
            appendLine()
            appendLine(brief)
        }
        // Correction notes are instructions to the AI, not part of what was said.
        val said = transcript.filter { it.source != MeetingEngine.SOURCE_CORRECTION }
        if (includeTranscript && said.isNotEmpty()) {
            appendLine()
            appendLine("## Transcript")
            appendLine()
            said.forEach { appendLine(Unclear.forExport(it.text)); appendLine() }
        }
    }.trimEnd() + "\n"
}
