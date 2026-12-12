package app.quickcue.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import app.quickcue.data.LedgerCategory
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
    var showTranscript by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<LiveTruthItem?>(null) }

    Scaffold(
        topBar = {
            BackTopBar("Meeting saved", onBack) {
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
                            Text(LedgerCategory.label(cat), style = MaterialTheme.typography.titleMedium, color = LocalSignals.current.truth)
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
                        }
                    }
                }

                if (qa.isNotEmpty()) {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Text("Private Q&A", style = MaterialTheme.typography.titleMedium, color = LocalSignals.current.ask)
                        qa.forEach {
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
                            transcript.forEach {
                                Spacer(Modifier.height(8.dp))
                                Text(unclearHighlighted(it.text, LocalSignals.current.watch), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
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
