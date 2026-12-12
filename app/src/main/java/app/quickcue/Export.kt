package app.quickcue

import app.quickcue.ai.Unclear
import app.quickcue.data.LedgerCategory
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.MeetingSession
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

    fun markdown(
        session: MeetingSession,
        ledger: List<LiveTruthItem>,
        signals: List<SignalItem>,
        qa: List<PrivateQaEntry>,
        transcript: List<TranscriptSegment>,
        includePrivate: Boolean = true,
        includeTranscript: Boolean = true,
    ): String = buildString {
        val date = SimpleDateFormat("EEE, MMM d yyyy, h:mm a", Locale.getDefault()).format(Date(session.startedAt))
        appendLine("# ${session.title}")
        appendLine()
        appendLine("$date · ${duration(session)} · ${Vibe.label(session.vibe)}")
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
                it.previousText?.let { prev -> appendLine("  - Revised from: ~~$prev~~") }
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
        if (session.briefMarkdown.isNotBlank()) {
            appendLine()
            appendLine("## Brief")
            appendLine()
            appendLine(session.briefMarkdown)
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
