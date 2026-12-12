package app.quickcue.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quickcue.Export
import app.quickcue.QuickCueApp
import app.quickcue.data.Settings
import app.quickcue.data.Vibe
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LaunchpadScreen(
    app: QuickCueApp,
    settings: Settings,
    onSettings: () -> Unit,
    onAboutMe: () -> Unit,
    onLive: (Long) -> Unit,
    onSummary: (Long) -> Unit,
) {
    val dao = app.db.dao()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val signals = LocalSignals.current
    val about by dao.aboutMe().collectAsStateWithLifecycle(initialValue = null)
    val active by dao.activeSession().collectAsStateWithLifecycle(initialValue = null)
    val recent by dao.recentSessions(10).collectAsStateWithLifecycle(initialValue = emptyList())

    var vibe by rememberSaveable { mutableStateOf(Vibe.PROJECT_DELIVERY) }
    var brief by rememberSaveable { mutableStateOf("") }
    var starting by rememberSaveable { mutableStateOf(false) }

    val pickBrief = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            when (val r = readTextFile(context, uri)) {
                is ImportResult.Ok -> brief = r.text
                is ImportResult.Failed -> Toast.makeText(context, r.reason, Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("QuickCue", style = MaterialTheme.typography.headlineMedium) },
                actions = {
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .imePadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                active?.let { session ->
                    SectionCard(Modifier.fillMaxWidth().clickable { onLive(session.id) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Pill("MEETING IN PROGRESS", signals.truth)
                                Spacer(Modifier.height(8.dp))
                                Text(session.title, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Tap to return to your live cards.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                        }
                    }
                }

                // Readiness strip: only shows what is still missing.
                if (!settings.hasClaudeKey) {
                    ReadinessRow("Add your Claude API key", "Needed for live cues. Takes a minute.", signals.watch, onSettings)
                }
                if (about?.isEmpty != false) {
                    ReadinessRow("Fill in About Me", "Sharper cues when QuickCue knows your role and red lines.", signals.ask, onAboutMe)
                }

                SectionCard(Modifier.fillMaxWidth()) {
                    Text("Meeting vibe", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Vibe.all.forEach { v ->
                            FilterChip(selected = vibe == v, onClick = { vibe = v }, label = { Text(Vibe.label(v)) })
                        }
                    }

                    Spacer(Modifier.height(20.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Brief", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (brief.isNotEmpty()) TextButton(onClick = { brief = "" }) { Text("Clear") }
                        TextButton(onClick = { pickBrief.launch(arrayOf("text/*")) }) { Text("Import .md / .txt") }
                    }
                    OutlinedTextField(
                        value = brief,
                        onValueChange = { brief = it },
                        placeholder = { Text("Optional. Paste the agenda, who's attending, what you want out of it.") },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                    )

                    Spacer(Modifier.height(20.dp))
                    InfoRow("AI", "Claude · ${settings.claudeModel}", onSettings)
                    InfoRow("About Me", if (about?.isEmpty != false) "Not filled in" else about?.role?.ifBlank { "Filled in" } ?: "", onAboutMe)
                    InfoRow("Listening", "Typed and pasted notes. Microphone arrives in the next build.", null)

                    Spacer(Modifier.height(20.dp))
                    Button(
                        enabled = !starting && active == null,
                        onClick = {
                            starting = true
                            app.scope.launch {
                                val id = app.engine.startSession(vibe, brief)
                                brief = ""
                                starting = false
                                onLive(id)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) { Text(if (active == null) "Start meeting" else "Finish the meeting in progress first") }
                }

                if (recent.isNotEmpty()) {
                    Text(
                        "Recent meetings",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    )
                    val fmt = SimpleDateFormat("EEE, MMM d · h:mm a", Locale.getDefault())
                    recent.forEach { s ->
                        SectionCard(
                            Modifier.fillMaxWidth().clickable { onSummary(s.id) },
                            padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(fmt.format(Date(s.startedAt)), style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "${Vibe.label(s.vibe)} · ${Export.duration(s)}",
                                        style = MonoLabel,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ReadinessRow(title: String, subtitle: String, accent: Color, onClick: () -> Unit) {
    SectionCard(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = accent)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = accent)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, onClick: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 48.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label.uppercase(), style = MonoLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 92.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}
