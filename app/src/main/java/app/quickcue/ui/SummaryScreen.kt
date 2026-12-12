package app.quickcue.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import app.quickcue.MeetingEngine
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import android.net.Uri
import android.content.Intent
import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quickcue.Export
import app.quickcue.QuickCueApp
import app.quickcue.ai.Pricing
import app.quickcue.ai.Unclear
import app.quickcue.data.ApiUsage
import app.quickcue.data.LedgerCategory
import app.quickcue.data.TranscriptSegment
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.SignalType
import app.quickcue.data.Vibe
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The saved record of one finished meeting. The full vault (audio, search, file export) builds on this. */
@Composable
fun SummaryScreen(app: QuickCueApp, sessionId: Long, onBack: () -> Unit) {
    val dao = app.db.dao()
    val context = LocalContext.current
    val session by remember(sessionId) { dao.session(sessionId) }.collectAsStateWithLifecycle(null)
    val ledger by remember(sessionId) { dao.ledger(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val signals by remember(sessionId) { dao.signals(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val transcript by remember(sessionId) { dao.transcript(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val qa by remember(sessionId) { dao.qa(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val usage by remember(sessionId) { dao.usage(sessionId) }.collectAsStateWithLifecycle(emptyList())
    var confirming by remember { mutableStateOf<TranscriptSegment?>(null) }
    var showTranscript by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<LiveTruthItem?>(null) }
    var sending by rememberSaveable { mutableStateOf<String?>(null) }   // "EMAIL" or "SHARE" while choosing what to include
    val autoStopped by app.autoStopped.collectAsStateWithLifecycle()

    fun text(includePrivate: Boolean, includeTranscript: Boolean): String? {
        val s = session ?: return null
        val full = Export.markdown(s, ledger, signals, qa, transcript, includePrivate, includeTranscript)
        // Android can't hand very long text to another app; a multi-hour transcript is left out instead of failing.
        return if (full.length <= MAX_SHARE_CHARS) full
        else Export.markdown(s, ledger, signals, qa, transcript, includePrivate, includeTranscript = false) +
            "\n(Transcript left out: too long to send this way. Use Copy instead.)\n"
    }

    Scaffold(
        topBar = {
            BackTopBar("Meeting saved", onBack) {
                TextButton(enabled = session != null, onClick = { sending = "EMAIL" }) { Text("Email") }
                TextButton(enabled = session != null, onClick = { sending = "SHARE" }) { Text("Share") }
                TextButton(
                    enabled = session != null,
                    onClick = {
                        val s = session ?: return@TextButton
                        val md = Export.markdown(s, ledger, signals, qa, transcript)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("QuickCue meeting", md))
                        Toast.makeText(context, "Copied as Markdown", Toast.LENGTH_SHORT).show()
                    },
                ) { Text("Copy") }
            }
        },
    ) { pad ->
        val s = session ?: return@Scaffold
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Text(
                        SimpleDateFormat("EEEE, MMM d · h:mm a", Locale.getDefault()).format(Date(s.startedAt)),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        "${Vibe.label(s.vibe)} · ${Export.duration(s)}",
                        style = MonoLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val audio = remember(s.audioFilePath) { s.audioFilePath?.let(::File)?.takeIf { it.exists() } }
                    if (audio != null) {
                        Text(
                            "Recording saved on this phone · ${audio.length() / (1024 * 1024)} MB",
                            style = MonoLabel,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                autoStopped?.takeIf { it.first == sessionId }?.let { (_, reason) ->
                    SectionCard(Modifier.fillMaxWidth()) {
                        Text(
                            "QuickCue ended this meeting on its own $reason. You can change that under Smart stop in Settings.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                val notes = qa.filter { it.savedNote.isNotBlank() }
                if (notes.isNotEmpty()) {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Text("My notes", style = MaterialTheme.typography.titleMedium, color = LocalSignals.current.ask)
                        notes.forEach {
                            Spacer(Modifier.height(8.dp))
                            Text(it.savedNote, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }

                // Words the transcriber doubted and nobody confirmed during the meeting, for one pass now.
                val unconfirmed = transcript.filter { it.source != MeetingEngine.SOURCE_CORRECTION && Unclear.has(it.text) }
                if (unconfirmed.isNotEmpty()) {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Text(
                            "To confirm \u00b7 ${unconfirmed.size}",
                            style = MaterialTheme.typography.titleMedium,
                            color = LocalSignals.current.watch,
                        )
                        Text(
                            "Highlighted words were hard to hear. Tap a line to fix it or confirm it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        unconfirmed.forEach { seg ->
                            Text(
                                unclearHighlighted(seg.text, LocalSignals.current.watch),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClickLabel = "Fix or confirm this line") { confirming = seg }
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 8.dp),
                            )
                        }
                    }
                }

                if (ledger.isEmpty()) {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Text(
                            "No decisions or promises were recorded in this meeting.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                LedgerCategory.all.forEach { cat ->
                    val items = ledger.filter { it.category == cat }
                    if (items.isNotEmpty()) {
                        SectionCard(Modifier.fillMaxWidth()) {
                            Text(LedgerCategory.label(cat, session?.vibe.orEmpty()), style = MaterialTheme.typography.titleMedium, color = LocalSignals.current.truth)
                            items.forEach { item ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { editing = item }.heightIn(min = 48.dp).padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (cat != LedgerCategory.DECISION) {
                                        Checkbox(
                                            checked = item.isCompleted,
                                            onCheckedChange = { done ->
                                                app.scope.launch { dao.updateLedger(item.copy(isCompleted = done)) }
                                            },
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.text,
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                textDecoration = if (item.isCompleted) TextDecoration.LineThrough else null
                                            ),
                                        )
                                        item.previousText?.let {
                                            Text(
                                                "Was: $it",
                                                style = MaterialTheme.typography.bodySmall.copy(textDecoration = TextDecoration.LineThrough),
                                                color = LocalSignals.current.muted,
                                            )
                                        }
                                        LedgerMeta(item)
                                    }
                                }
                            }
                        }
                    }
                }

                val alerts = signals.filter { it.type == SignalType.WATCH_OUT }
                if (alerts.isNotEmpty()) {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Text("Watch outs", style = MaterialTheme.typography.titleMedium, color = LocalSignals.current.watch)
                        alerts.forEach {
                            Spacer(Modifier.height(8.dp))
                            Text(it.title, style = MaterialTheme.typography.titleSmall)
                            if (it.detail.isNotBlank()) Text(it.detail, style = MaterialTheme.typography.bodyMedium)
                            if (it.resolvedHow.isNotBlank()) {
                                Text(
                                    "Settled in the meeting: ${it.resolvedHow}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = LocalSignals.current.truth,
                                )
                            }
                        }
                    }
                }

                val asked = qa.filter { it.savedNote.isBlank() }
                if (asked.isNotEmpty()) {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Text("Private Q&A", style = MaterialTheme.typography.titleMedium, color = LocalSignals.current.ask)
                        asked.forEach {
                            Spacer(Modifier.height(10.dp))
                            Text(it.question, style = MaterialTheme.typography.titleSmall)
                            Text(it.answer, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                if (transcript.isNotEmpty()) {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Transcript", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { showTranscript = !showTranscript }) {
                                Text(if (showTranscript) "Hide" else "Show")
                            }
                        }
                        if (showTranscript) {
                            transcript.filter { it.source != MeetingEngine.SOURCE_CORRECTION }.forEach {
                                Spacer(Modifier.height(8.dp))
                                Text(unclearHighlighted(it.text, LocalSignals.current.watch), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (usage.isNotEmpty()) CostCard(usage, s.startedAt)
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    confirming?.let { seg ->
        val parts = MeetingEngine.splitSpeaker(seg)
        EditorDialog {
            LineEditor(
                speaker = parts?.first,
                marked = parts?.second ?: seg.text,
                onSave = { words -> app.scope.launch { app.engine.editLine(seg.id, sessionId, words) }; confirming = null },
                onCancel = { confirming = null },
            )
        }
    }

    sending?.let { how ->
        SendDialog(
            email = how == "EMAIL",
            onDismiss = { sending = null },
            onSend = { includePrivate, includeTranscript ->
                sending = null
                val body = text(includePrivate, includeTranscript) ?: return@SendDialog
                val subject = session?.title ?: "QuickCue meeting"
                val intent = if (how == "EMAIL") {
                    // "mailto:" limits the choice to email apps; the recipient is filled in there.
                    Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                } else {
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                }.putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)
                try {
                    context.startActivity(if (how == "EMAIL") intent else Intent.createChooser(intent, "Share meeting"))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(context, "No email app found. Use Share or Copy instead.", Toast.LENGTH_LONG).show()
                }
            },
        )
    }
    editing?.let { item ->
        EditLedgerDialog(
            item = item,
            onSave = { app.scope.launch { dao.updateLedger(it) }; editing = null },
            onDelete = { app.scope.launch { dao.deleteLedger(item.id) }; editing = null },
            onDismiss = { editing = null },
        )
    }
}

/**
 * What this meeting's AI calls cost, worked out from the token counts the APIs returned. It is an
 * estimate for the user's eyes only: it is never part of an email, share or copy.
 */
@Composable
private fun CostCard(usage: List<ApiUsage>, startedAt: Long) {
    SectionCard(Modifier.fillMaxWidth()) {
        Text("API cost \u00b7 estimate", style = MaterialTheme.typography.titleMedium)
        var total = 0.0
        var unpriced = false
        usage.forEach { u ->
            val cost = Pricing.cost(u, startedAt)
            if (cost == null) unpriced = true else total += cost
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${u.provider} \u00b7 ${u.model}", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${u.calls} ${if (u.calls == 1) "call" else "calls"} \u00b7 ${tokens(u.inputTokens + u.cacheReadTokens + u.cacheWriteTokens)} in \u00b7 ${tokens(u.outputTokens)} out",
                        style = MonoLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(cost?.let(Pricing::dollars) ?: "no price on file", style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (usage.size > 1) {
            Spacer(Modifier.height(8.dp))
            Row {
                Text("Total", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(Pricing.dollars(total) + if (unpriced) " +" else "", style = MaterialTheme.typography.titleSmall)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "From the token counts each API returned, at list prices as of ${Pricing.AS_OF}. A Gemini key on the free tier is not charged. Your real bill is in each provider's console.",
            style = MaterialTheme.typography.bodySmall,
            color = LocalSignals.current.muted,
        )
    }
}

private fun tokens(n: Long): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1_000 -> String.format(Locale.US, "%.0fk", n / 1_000.0)
    else -> n.toString()
}

/** Longest text handed to another app. Android fails the hand-off well before a megabyte. */
private const val MAX_SHARE_CHARS = 200_000

/** Asks what goes into an email or share, because private notes are not always meant for others. */
@Composable
private fun SendDialog(email: Boolean, onDismiss: () -> Unit, onSend: (includePrivate: Boolean, includeTranscript: Boolean) -> Unit) {
    var includeTranscript by rememberSaveable { mutableStateOf(true) }
    // Off until ticked: what was typed privately should never reach other people by accident.
    var includePrivate by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (email) "Email this meeting" else "Share this meeting") },
        text = {
            Column {
                Text("Decisions, promises and watch outs are always included.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().clickable { includeTranscript = !includeTranscript }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = includeTranscript, onCheckedChange = { includeTranscript = it })
                    Text("Full transcript")
                }
                Row(
                    Modifier.fillMaxWidth().clickable { includePrivate = !includePrivate }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = includePrivate, onCheckedChange = { includePrivate = it })
                    Text("My notes and private chat")
                }
            }
        },
        confirmButton = { Button(onClick = { onSend(includePrivate, includeTranscript) }) { Text(if (email) "Open email" else "Share") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
