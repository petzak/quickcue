package app.quickcue.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.material3.AlertDialog
import app.quickcue.data.CaptureMode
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
import androidx.compose.runtime.remember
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
import app.quickcue.Brief
import app.quickcue.Export
import app.quickcue.QuickCueApp
import app.quickcue.data.ClaudeRouting
import app.quickcue.data.Pace
import app.quickcue.data.Settings
import app.quickcue.data.Vibe
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.first
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
    /** True when the app was opened from its "Record now" shortcut: start right away. */
    recordNow: Boolean = false,
    onRecordNowHandled: () -> Unit = {},
) {
    val dao = app.db.dao()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val signals = LocalSignals.current
    val about by dao.aboutMe().collectAsStateWithLifecycle(initialValue = null)
    val active by dao.activeSession().collectAsStateWithLifecycle(initialValue = null)
    // The start screen stays short: the last few meetings, with the rest one tap away.
    var showAll by rememberSaveable { mutableStateOf(false) }
    val recent by remember(showAll) { dao.recentSessions(if (showAll) ALL_MEETINGS else RECENT_MEETINGS) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val total by remember { dao.completedCount() }.collectAsStateWithLifecycle(initialValue = 0)

    var vibe by rememberSaveable { mutableStateOf(Vibe.AUTO) }
    var brief by rememberSaveable { mutableStateOf("") }
    var starting by rememberSaveable { mutableStateOf(false) }
    var showMicDenied by rememberSaveable { mutableStateOf(false) }
    val mode = settings.captureMode
    // The pace follows the type (a personal note starts on demand) until the user picks one for this start.
    var pacePicked by rememberSaveable { mutableStateOf<String?>(null) }
    val pace = pacePicked ?: Pace.defaultFor(vibe)
    /** Paces are about what happens to recorded audio, so only desk audio has a choice. */
    fun paceFor(captureMode: String) = if (captureMode == CaptureMode.CHUNK) pace else Pace.LIVE
    // Record only sends nothing to Gemini, so it can start without a key.
    val needsGeminiKey = mode == CaptureMode.CHUNK && !settings.hasGeminiKey && pace != Pace.RECORD_ONLY

    // Quick start is the same start as the main button, reachable without scrolling. It always
    // uses the microphone: desk audio, unless live captions is the chosen way of listening.
    val quickMode = if (mode == CaptureMode.SPEECH) CaptureMode.SPEECH else CaptureMode.CHUNK
    /** The way of listening a permission request is waiting to start with. */
    var pendingMode by rememberSaveable { mutableStateOf(mode) }

    fun begin(captureMode: String) {
        if (starting) return
        starting = true
        app.scope.launch {
            val id = app.engine.startSession(vibe, brief, captureMode, paceFor(captureMode))
            app.listener.start(id, captureMode)
            brief = ""
            pacePicked = null
            starting = false
            onLive(id)
        }
    }

    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Notifications are optional; only the microphone decides whether listening can start.
        if (app.listener.hasMicPermission()) begin(pendingMode) else showMicDenied = true
    }

    fun requestThenBegin(captureMode: String = mode) {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        pendingMode = captureMode
        if (wanted.isEmpty()) begin(captureMode) else askPermissions.launch(wanted.toTypedArray())
    }

    /** One tap, no questions. The only stops are things recording cannot work without. */
    fun recordNowTapped(hasGeminiKey: Boolean, captureMode: String) {
        if (captureMode == CaptureMode.CHUNK && !hasGeminiKey && pace != Pace.RECORD_ONLY) {
            Toast.makeText(context, "Add your Gemini API key first. It transcribes the recording.", Toast.LENGTH_LONG).show()
            onSettings()
            return
        }
        requestThenBegin(captureMode)
    }

    // Opened from the app icon's "Record now" shortcut. Reads saved state directly, because the
    // screen's own copies may not have loaded yet in the first moment after launch.
    LaunchedEffect(recordNow) {
        if (!recordNow) return@LaunchedEffect
        val running = dao.activeSession().first()
        val saved = app.prefs.settings.first()
        // Cleared only once everything is read: clearing it restarts this effect, and doing that
        // first could cancel it mid-read, so the shortcut would sometimes do nothing.
        onRecordNowHandled()
        if (running != null) onLive(running.id)
        else recordNowTapped(saved.hasGeminiKey, if (saved.captureMode == CaptureMode.SPEECH) CaptureMode.SPEECH else CaptureMode.CHUNK)
    }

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
                    // A quiet shortcut to the Start button at the bottom: same start, no scrolling.
                    if (active == null) {
                        TextButton(enabled = !starting, onClick = { recordNowTapped(settings.hasGeminiKey, quickMode) }) {
                            Box(Modifier.size(8.dp).background(signals.watch, CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Text("Quick start")
                        }
                    }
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
                if (needsGeminiKey) {
                    ReadinessRow("Add your Gemini API key", "Needed to transcribe desk audio with speaker labels.", signals.watch, onSettings)
                }
                if (about?.isEmpty != false) {
                    ReadinessRow("Fill in About Me", "Sharper cues when QuickCue knows your role and red lines.", signals.ask, onAboutMe)
                }

                SectionCard(Modifier.fillMaxWidth()) {
                    Text("Type", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Vibe.all.forEach { v ->
                            // Tapping the chosen type again clears it, which hands the call back to QuickCue (Auto).
                            FilterChip(selected = vibe == v, onClick = { vibe = if (vibe == v) Vibe.AUTO else v }, label = { Text(Vibe.label(v)) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(Vibe.blurb(vibe), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                    Spacer(Modifier.height(20.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Brief", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (brief.isNotEmpty()) TextButton(onClick = { brief = "" }) { Text("Clear") }
                        TextButton(onClick = { pickBrief.launch(arrayOf("text/*")) }) { Text("Import .md / .txt") }
                    }
                    OutlinedTextField(
                        value = brief,
                        onValueChange = { brief = it },
                        placeholder = {
                            Text(
                                if (vibe == Vibe.PERSONAL) "Optional. What's on your mind, or who you're talking with and what you want out of it."
                                else "Optional. Paste your brief or the agenda, and what you want out of it. A list of attendees or likely speakers gives you their names as one-tap speaker labels."
                            )
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                    )

                    Spacer(Modifier.height(20.dp))
                    InfoRow(
                        "AI",
                        if (settings.claudeRouting == ClaudeRouting.SMART) "Claude · smart picks (a model per job)" else "Claude · ${settings.claudeModel}",
                        onSettings,
                    )
                    InfoRow(
                        "About Me",
                        when {
                            vibe == Vibe.PERSONAL -> "Left out of Personal"
                            about?.isEmpty != false -> "Not filled in"
                            else -> about?.role?.ifBlank { "Filled in" } ?: ""
                        },
                        onAboutMe,
                    )

                    Spacer(Modifier.height(12.dp))
                    Text("Listening", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(CaptureMode.CHUNK, CaptureMode.SPEECH, CaptureMode.NOTES).forEach { m ->
                            FilterChip(
                                selected = mode == m,
                                onClick = { app.scope.launch { app.prefs.setCaptureMode(m) } },
                                label = { Text(CaptureMode.label(m)) },
                            )
                        }
                    }
                    Text(
                        when (mode) {
                            CaptureMode.CHUNK -> "Records the room. Gemini transcribes it with speaker labels, unless the pace is Record only. Best for laptop speakers and several voices."
                            CaptureMode.SPEECH -> "Instant captions from your phone's own speech recognition. No recording and no speaker labels."
                            else -> "No microphone. You type or paste notes on the Transcript page."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (mode == CaptureMode.CHUNK) {
                        Spacer(Modifier.height(12.dp))
                        Text("Pace", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pace.all.forEach { p ->
                                FilterChip(selected = pace == p, onClick = { pacePicked = p }, label = { Text(Pace.label(p)) })
                            }
                        }
                        Text(
                            Pace.blurb(pace) + " You can switch during the meeting.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Spacer(Modifier.height(20.dp))
                    Button(
                        enabled = !starting && active == null,
                        onClick = {
                            when {
                                needsGeminiKey -> onSettings()
                                mode == CaptureMode.NOTES -> begin(mode)
                                else -> requestThenBegin()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) {
                        Text(
                            when {
                                active != null -> "Finish the meeting in progress first"
                                needsGeminiKey -> "Add Gemini key to start"
                                mode == CaptureMode.NOTES -> "Start meeting"
                                mode == CaptureMode.CHUNK && pace == Pace.RECORD_ONLY -> "Start recording"
                                else -> "Start listening"
                            }
                        )
                    }
                }

                if (recent.isNotEmpty()) {
                    Text(
                        if (showAll) "All meetings \u00b7 ${recent.size}" else "Recent meetings",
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
                                    // The meeting's name, when its brief gave one.
                                    remember(s.briefMarkdown) { Brief.title(s.briefMarkdown) }?.let { name ->
                                        Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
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
                    if (!showAll && total > recent.size) {
                        TextButton(onClick = { showAll = true }, modifier = Modifier.fillMaxWidth()) { Text("Show all $total meetings") }
                    } else if (showAll && total > RECENT_MEETINGS) {
                        TextButton(onClick = { showAll = false }, modifier = Modifier.fillMaxWidth()) { Text("Show recent only") }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showMicDenied) {
        AlertDialog(
            onDismissRequest = { showMicDenied = false },
            title = { Text("Microphone is off for QuickCue") },
            text = { Text("Without the microphone QuickCue can't listen. You can turn it on in your phone's settings, or run this meeting on typed notes.") },
            confirmButton = {
                Button(onClick = {
                    showMicDenied = false
                    context.startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("Open settings") }
            },
            dismissButton = {
                TextButton(onClick = { showMicDenied = false; begin(CaptureMode.NOTES) }) { Text("Use typed notes") }
            },
        )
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

private const val RECENT_MEETINGS = 10
/** Far more than anyone keeps; a plain cap so the list query stays bounded. */
private const val ALL_MEETINGS = 2000
