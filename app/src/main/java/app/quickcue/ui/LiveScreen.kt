package app.quickcue.ui

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.style.TextOverflow
import app.quickcue.audio.ListenProblem
import app.quickcue.audio.ListenState
import app.quickcue.data.CaptureMode
import android.net.ConnectivityManager
import android.net.Network
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import app.quickcue.MeetingEngine
import app.quickcue.ai.Unclear
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quickcue.Banner
import app.quickcue.BannerKind
import app.quickcue.Export
import app.quickcue.QuickCueApp
import app.quickcue.data.LedgerCategory
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.PrivateQaEntry
import app.quickcue.data.SessionStatus
import app.quickcue.data.Settings
import app.quickcue.data.SignalItem
import app.quickcue.data.SignalType
import app.quickcue.data.TranscriptSegment
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Text sizes for the live cards. XL is for reading from two feet away. */
private data class CueText(val question: TextStyle, val body: TextStyle, val small: TextStyle)

private fun cueText(xl: Boolean) = CueText(
    question = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = if (xl) 27.sp else 21.sp, lineHeight = if (xl) 34.sp else 28.sp),
    body = TextStyle(fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = if (xl) 22.sp else 17.sp, lineHeight = if (xl) 29.sp else 24.sp),
    small = TextStyle(fontFamily = Body, fontSize = if (xl) 17.sp else 14.sp, lineHeight = if (xl) 23.sp else 19.sp),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(
    app: QuickCueApp,
    settings: Settings,
    sessionId: Long,
    onSettings: () -> Unit,
    onLeave: () -> Unit,
    onFinished: (Long) -> Unit,
) {
    val dao = app.db.dao()
    val engine = app.engine
    val context = LocalContext.current
    val view = LocalView.current

    // "loading" marker so a missing session can be told apart from one that hasn't loaded yet.
    val sessionState by remember(sessionId) { dao.session(sessionId) }
        .collectAsStateWithLifecycle(initialValue = LOADING)
    val ledger by remember(sessionId) { dao.ledger(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val signals by remember(sessionId) { dao.signals(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val transcript by remember(sessionId) { dao.transcript(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val qa by remember(sessionId) { dao.qa(sessionId) }.collectAsStateWithLifecycle(emptyList())
    val state by engine.state.collectAsStateWithLifecycle()
    val listenAll by app.listener.state.collectAsStateWithLifecycle()
    // The listener is shared by the whole app; only trust its state when it is about this meeting.
    val listen = if (listenAll.sessionId == sessionId) listenAll else ListenState()

    var showTranscript by rememberSaveable { mutableStateOf(false) }
    var showQa by rememberSaveable { mutableStateOf(false) }
    var showFinish by rememberSaveable { mutableStateOf(false) }
    var finishing by rememberSaveable { mutableStateOf(false) }
    var pendingQuestion by rememberSaveable { mutableStateOf<String?>(null) }
    var qaError by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<LiveTruthItem?>(null) }

    val session = sessionState
    LaunchedEffect(session) {
        when {
            session === LOADING -> {}
            session == null -> onLeave()
            session.status == SessionStatus.COMPLETED -> onFinished(sessionId)
        }
    }

    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    // When the connection comes back, catch up on anything that was waiting.
    DisposableEffect(sessionId) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = engine.onNetworkAvailable(sessionId)
        }
        cm.registerDefaultNetworkCallback(callback)
        onDispose { cm.unregisterNetworkCallback(callback) }
    }

    BackHandler { showFinish = true }

    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val mode = session?.captureMode
        if (granted && mode != null) app.scope.launch { app.listener.start(sessionId, mode) }
    }

    var elapsed by remember { mutableStateOf("00:00") }
    LaunchedEffect(session) {
        while (session != null && session !== LOADING) {
            elapsed = Export.duration(session)
            delay(1000)
        }
    }
    val text = remember(settings.xlText) { cueText(settings.xlText) }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            LiveTopBar(
                elapsed = elapsed,
                syncing = state.syncing,
                pill = micPill(session?.captureMode ?: CaptureMode.NOTES, listen),
                onMic = {
                    val mode = session?.captureMode ?: CaptureMode.NOTES
                    when {
                        mode == CaptureMode.NOTES -> {}
                        listen.active -> app.scope.launch { app.listener.stop() }
                        app.listener.hasMicPermission() -> app.scope.launch { app.listener.start(sessionId, mode) }
                        else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                level = if (listen.active) listen.level else 0f,
                xl = settings.xlText,
                onToggleXl = { app.scope.launch { app.prefs.setXlText(!settings.xlText) } },
                onTranscript = { showTranscript = true },
                onFinish = { showFinish = true },
            )
        },
        bottomBar = {
            AskBar(
                busy = state.asking,
                hasHistory = qa.isNotEmpty(),
                onOpenHistory = { showQa = true },
                onAsk = { q ->
                    pendingQuestion = q
                    qaError = null
                    showQa = true
                    app.scope.launch {
                        engine.askPrivately(sessionId, q).onFailure { qaError = it.message ?: "Something went wrong." }
                        pendingQuestion = null
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            listen.problem?.let { ProblemRow(it, onSettings) }
            state.banner?.let {
                BannerRow(it, onSettings = onSettings, onRetry = { engine.refresh(sessionId) }, onDismiss = engine::clearBanner)
            }
            if (listen.caption.isNotBlank()) {
                Text(
                    listen.caption,
                    style = text.small,
                    color = LocalSignals.current.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            val asks = signals.filter { it.type == SignalType.ASK_NEXT && !it.isDismissed }
            val alerts = signals.filter { it.type == SignalType.WATCH_OUT && !it.isDismissed }
            val askCard: @Composable () -> Unit = {
                AskCard(
                    asks = asks, text = text, syncing = state.syncing, hasTranscript = transcript.isNotEmpty(), listening = listen.active,
                    onAsked = { app.scope.launch { dao.dismissSignal(it.id) } },
                    onRefresh = { engine.refresh(sessionId) },
                )
            }
            val watchCard: @Composable () -> Unit = {
                WatchCard(alerts, text) { app.scope.launch { dao.dismissSignal(it.id) } }
            }
            val truthCard: @Composable () -> Unit = { TruthCard(ledger, text) { editing = it } }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                if (maxWidth >= 600.dp) {
                    // Landscape or tablet on a desk stand: cues on the left, ledger on the right.
                    Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            // An active alert goes first so it is never below the fold on a short screen.
                            if (alerts.isNotEmpty()) { watchCard(); askCard() } else { askCard(); watchCard() }
                        }
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) { truthCard() }
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) { askCard(); watchCard(); truthCard() }
                }
            }
        }
    }

    if (showTranscript) {
        TranscriptSheet(
            transcript = transcript,
            onAdd = { app.scope.launch { engine.addNote(sessionId, it) } },
            onRename = { from, to -> app.scope.launch { engine.renameSpeaker(sessionId, from, to) } },
            onRelabel = { id, to -> app.scope.launch { engine.relabelLine(id, sessionId, to) } },
            onEditWords = { id, words -> app.scope.launch { engine.editLine(id, sessionId, words) } },
            attendees = remember(session?.briefMarkdown) { MeetingEngine.attendeeNames(session?.briefMarkdown.orEmpty()) },
            onDismiss = { showTranscript = false },
        )
    }
    if (showQa) {
        QaSheet(qa = qa, pending = pendingQuestion, error = qaError, onDismiss = { showQa = false })
    }
    editing?.let { item ->
        EditLedgerDialog(
            item = item,
            onSave = { app.scope.launch { dao.updateLedger(it) }; editing = null },
            onDelete = { app.scope.launch { dao.deleteLedger(item.id) }; editing = null },
            onDismiss = { editing = null },
        )
    }
    if (finishing) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text("Wrapping up…") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(16.dp))
                    Text("Transcribing the last words and checking your ledger. This can take up to a minute.")
                }
            },
        )
    } else if (showFinish) {
        AlertDialog(
            onDismissRequest = { showFinish = false },
            title = { Text("Finish this meeting?") },
            text = { Text("QuickCue does one last check of your ledger, then saves the meeting.") },
            confirmButton = {
                Button(onClick = {
                    showFinish = false
                    finishing = true
                    // Runs on the app's scope; the screen moves on when the meeting is marked done.
                    app.scope.launch {
                        // Close the mic first so the last words are transcribed before the final check.
                        if (listenAll.sessionId == sessionId) app.listener.stop()
                        engine.finish(sessionId)
                    }
                }) { Text("Finish") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showFinish = false; onLeave() }) { Text("Leave it running") }
                    TextButton(onClick = { showFinish = false }) { Text("Keep going") }
                }
            },
        )
    }
}

/** Stand-in for "not loaded yet"; compared by identity only. */
private val LOADING = app.quickcue.data.MeetingSession(
    id = -1, title = "", vibe = "", briefMarkdown = "", providerUsed = "", captureMode = "", startedAt = 0,
)

private data class MicPill(val label: String, val color: @Composable () -> Color, val tappable: Boolean)

private fun micPill(mode: String, listen: ListenState): MicPill = when {
    mode == CaptureMode.NOTES || mode.isEmpty() -> MicPill("NOTES", { LocalSignals.current.muted }, false)
    !listen.active -> MicPill("MIC OFF", { LocalSignals.current.muted }, true)
    mode == CaptureMode.CHUNK ->
        MicPill(if (listen.backlog > 1) "REC +${listen.backlog}" else "REC", { LocalSignals.current.watch }, true)
    else -> MicPill("LIVE", { LocalSignals.current.truth }, true)
}

@Composable
private fun LiveTopBar(
    elapsed: String,
    syncing: Boolean,
    pill: MicPill,
    onMic: () -> Unit,
    level: Float,
    xl: Boolean,
    onToggleXl: () -> Unit,
    onTranscript: () -> Unit,
    onFinish: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(elapsed, style = MonoLabel.copy(fontSize = 16.sp), color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                if (syncing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalSignals.current.ask)
                else Box(Modifier.size(8.dp).background(LocalSignals.current.truth, CircleShape))
            }
            // The pill doubles as the mic switch: tap to pause listening, tap again to resume.
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .then(if (pill.tappable) Modifier.clickable(onClickLabel = "Pause or resume listening", onClick = onMic) else Modifier)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Pill(pill.label, pill.color()) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onToggleXl, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("XL", style = MonoLabel.copy(fontSize = 14.sp), color = if (xl) LocalSignals.current.ask else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onTranscript, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Transcript") }
            FilledTonalButton(onClick = onFinish, contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Finish") }
        }
        // Audio level: a thin bar that breathes with the room, so a glance confirms the mic is hearing.
        val shown by animateFloatAsState(level, spring(stiffness = Spring.StiffnessLow), label = "level")
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            Box(
                Modifier
                    .fillMaxWidth(shown.coerceIn(0f, 1f))
                    .height(3.dp)
                    .align(Alignment.Center)
                    .background(pill.color().copy(alpha = 0.7f), CircleShape)
            )
        }
    }
}

@Composable
private fun ProblemRow(problem: ListenProblem, onSettings: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = CardShape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(problem.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            if (problem.fixInSettings) TextButton(onClick = onSettings) { Text("Settings") }
        }
    }
}

@Composable
private fun BannerRow(banner: Banner, onSettings: () -> Unit, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = CardShape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(banner.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            when (banner.kind) {
                BannerKind.MISSING_KEY, BannerKind.AUTH -> TextButton(onClick = onSettings) { Text("Settings") }
                BannerKind.RATE_LIMIT -> {}
                else -> TextButton(onClick = onRetry) { Text("Retry") }
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Dismiss") }
        }
    }
}

@Composable
private fun CueCard(border: Color = LocalSignals.current.hairline, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, border),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 16.dp), content = content)
    }
}

@Composable
private fun CardLabel(text: String, color: Color, modifier: Modifier = Modifier) {
    // Same minimum height as the Ask card's header row (which holds a button), so card titles line up.
    Box(modifier.heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = TextStyle(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 1.5.sp), color = color)
    }
}

@Composable
private fun AskCard(
    asks: List<SignalItem>,
    text: CueText,
    syncing: Boolean,
    hasTranscript: Boolean,
    listening: Boolean,
    onAsked: (SignalItem) -> Unit,
    onRefresh: () -> Unit,
) {
    val accent = LocalSignals.current.ask
    CueCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 40.dp)) {
            CardLabel("ASK THIS NEXT", accent, Modifier.weight(1f))
            IconButton(onClick = onRefresh, enabled = !syncing && hasTranscript) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh questions")
            }
        }
        if (asks.isEmpty()) {
            Text(
                when {
                    !hasTranscript && listening -> "Listening. Your first questions appear after the first stretch of conversation."
                    !hasTranscript -> "Open Transcript and add a note about what's being said. Your first questions appear a few seconds later."
                    syncing -> "Thinking…"
                    else -> "Nothing queued. Tap refresh for a fresh question."
                },
                style = text.small,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            asks.forEach { ask ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = "Mark as asked") { onAsked(ask) }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 8.dp),
                ) {
                    Text(ask.title, style = text.question, color = MaterialTheme.colorScheme.onSurface)
                    if (ask.detail.isNotBlank()) {
                        Text(ask.detail, style = text.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text("Tap a question once you've asked it.", style = MonoLabel, color = LocalSignals.current.muted)
        }
    }
}

@Composable
private fun WatchCard(alerts: List<SignalItem>, text: CueText, onDismiss: (SignalItem) -> Unit) {
    val accent = LocalSignals.current.watch
    if (alerts.isEmpty()) {
        CueCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardLabel("WATCH OUT", LocalSignals.current.muted)
                Spacer(Modifier.width(12.dp))
                Text("All clear", style = text.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    // A slow, soft pulse on the border draws the eye without flashing.
    val pulse by rememberInfiniteTransition(label = "watch").animateFloat(
        initialValue = 0.35f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "watchAlpha",
    )
    CueCard(border = accent.copy(alpha = pulse)) {
        CardLabel("WATCH OUT", accent)
        // Newest first, so the alert that just fired is the one at eye level.
        alerts.asReversed().forEach { alert ->
            Spacer(Modifier.height(10.dp))
            Text(alert.title, style = text.question, color = accent)
            if (alert.detail.isNotBlank()) Text(alert.detail, style = text.body, color = MaterialTheme.colorScheme.onSurface)
            if (alert.suggestedCounter.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("Ask: ${alert.suggestedCounter}", style = text.body.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface)
            }
            TextButton(onClick = { onDismiss(alert) }, modifier = Modifier.align(Alignment.End)) { Text("Got it") }
        }
    }
}

@Composable
private fun TruthCard(ledger: List<LiveTruthItem>, text: CueText, onEdit: (LiveTruthItem) -> Unit) {
    val accent = LocalSignals.current.truth
    CueCard {
        CardLabel("LIVE TRUTH", accent)
        if (ledger.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Decisions and promises appear here as they're made, and update if someone changes their mind.",
                style = text.small,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LedgerCategory.all.forEach { cat ->
            val items = ledger.filter { it.category == cat }
            if (items.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text(LedgerCategory.label(cat).uppercase(), style = MonoLabel, color = LocalSignals.current.muted)
                items.forEach { LedgerRow(it, text, onEdit) }
            }
        }
    }
}

@Composable
fun LedgerMeta(item: LiveTruthItem) {
    val meta = listOfNotNull(
        item.owner.takeIf { it.isNotBlank() },
        item.dueDate.takeIf { it.isNotBlank() }?.let { "due $it" },
    ).joinToString(" · ")
    if (meta.isNotEmpty()) Text(meta, style = MonoLabel, color = LocalSignals.current.muted)
}

@Composable
private fun LedgerRow(item: LiveTruthItem, text: CueText, onEdit: (LiveTruthItem) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Edit") { onEdit(item) }
            .heightIn(min = 48.dp)
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            item.text,
            style = text.body.copy(textDecoration = if (item.isCompleted) TextDecoration.LineThrough else null),
            color = if (item.isCompleted) LocalSignals.current.muted else MaterialTheme.colorScheme.onSurface,
        )
        item.previousText?.let { prev ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                Pill("UPDATED", LocalSignals.current.ask)
                Spacer(Modifier.width(8.dp))
                Text(
                    prev,
                    style = text.small.copy(textDecoration = TextDecoration.LineThrough),
                    color = LocalSignals.current.muted,
                )
            }
        }
        LedgerMeta(item)
    }
}

@Composable
private fun AskBar(busy: Boolean, hasHistory: Boolean, onOpenHistory: () -> Unit, onAsk: (String) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    fun submit() {
        val clean = q.trim()
        if (clean.isNotEmpty() && !busy) {
            q = ""
            onAsk(clean)
        }
    }
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = q,
                onValueChange = { q = it },
                placeholder = { Text("Ask privately…") },
                singleLine = true,
                shape = CircleShape,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                modifier = Modifier.weight(1f),
            )
            if (hasHistory && q.isBlank()) {
                TextButton(onClick = onOpenHistory) { Text("Answers") }
            } else {
                IconButton(onClick = ::submit, enabled = q.isNotBlank() && !busy) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Ask")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranscriptSheet(
    transcript: List<TranscriptSegment>,
    onAdd: (String) -> Unit,
    onRename: (from: String, to: String) -> Unit,
    onRelabel: (segmentId: Long, to: String) -> Unit,
    onEditWords: (segmentId: Long, words: String) -> Unit,
    attendees: List<String>,
    onDismiss: () -> Unit,
) {
    var note by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<TranscriptSegment?>(null) }
    var editingWords by remember { mutableStateOf<TranscriptSegment?>(null) }
    val speakers = remember(transcript) { transcript.mapNotNull { MeetingEngine.splitSpeaker(it)?.first }.distinct() }
    val toConfirm = remember(transcript) { transcript.count { it.source != MeetingEngine.SOURCE_CORRECTION && Unclear.has(it.text) } }
    val unclearColor = LocalSignals.current.watch
    val listState = rememberLazyListState()
    val fmt = remember { SimpleDateFormat("h:mm:ss a", Locale.getDefault()) }
    LaunchedEffect(transcript.size) {
        if (transcript.isNotEmpty()) listState.animateScrollToItem(transcript.lastIndex)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val editingSeg = editing
        val editingParts = editingSeg?.let { MeetingEngine.splitSpeaker(it) }
        val wordsSeg = editingWords
        if (wordsSeg != null) {
            val parts = MeetingEngine.splitSpeaker(wordsSeg)
            LineEditor(
                speaker = parts?.first,
                marked = parts?.second ?: wordsSeg.text,
                onSave = { onEditWords(wordsSeg.id, it); editingWords = null },
                onCancel = { editingWords = null },
            )
        } else if (editingSeg != null && editingParts != null) {
            // Shown in place of the list rather than as a dialog on top of the sheet.
            SpeakerEditor(
                current = editingParts.first,
                words = editingParts.second,
                speakers = speakers + attendees,
                onRenameAll = { onRename(editingParts.first, it); editing = null },
                onThisLine = { onRelabel(editingSeg.id, it); editing = null },
                onCancel = { editing = null },
            )
        } else Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Transcript", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (toConfirm > 0) Pill(if (toConfirm == 1) "1 LINE TO CONFIRM" else "$toConfirm LINES TO CONFIRM", unclearColor)
            }
            if (transcript.isNotEmpty()) {
                Text(
                    "Tap a name to fix who spoke. Tap the words to fix or confirm them.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (transcript.isEmpty()) {
                Text(
                    "Nothing yet. Type or paste what's being said below. Each note updates your cards.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(transcript, key = { it.id }) { seg ->
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(
                                fmt.format(Date(seg.createdAt)) + if (seg.isSynced) "" else " · waiting",
                                style = MonoLabel,
                                color = LocalSignals.current.muted,
                            )
                            val spoken = MeetingEngine.splitSpeaker(seg)
                            when {
                                spoken != null -> {
                                    Text(
                                        spoken.first,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = LocalSignals.current.ask,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable(onClickLabel = "Change speaker") { editing = seg }
                                            .heightIn(min = 32.dp)
                                            .padding(end = 12.dp)
                                            .wrapContentHeight(),
                                    )
                                    Text(
                                        unclearHighlighted(spoken.second, unclearColor),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Edit words") { editingWords = seg },
                                    )
                                }
                                seg.source == MeetingEngine.SOURCE_CORRECTION ->
                                    Text(seg.text.trim('[', ']'), style = MaterialTheme.typography.bodySmall, color = LocalSignals.current.muted)
                                else -> Text(
                                    unclearHighlighted(seg.text, unclearColor),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Edit words") { editingWords = seg },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                placeholder = { Text("Type or paste a note") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = note.isNotBlank(),
                onClick = { onAdd(note); note = "" },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Add note") }
        }
    }
}

/** Lets you fix the words of a line. Saving also confirms any words that were flagged as unclear. */
@Composable
private fun LineEditor(speaker: String?, marked: String, onSave: (String) -> Unit, onCancel: () -> Unit) {
    val original = remember(marked) { Unclear.strip(marked).trim() }
    val doubted = remember(marked) { Unclear.words(marked) }
    var words by rememberSaveable(marked) { mutableStateOf(original) }
    val changed = words.trim() != original
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
        Text(if (doubted.isEmpty()) "Edit this line" else "Did I hear this right?", style = MaterialTheme.typography.titleLarge)
        if (speaker != null) {
            Spacer(Modifier.height(4.dp))
            Text(speaker, style = MaterialTheme.typography.labelLarge, color = LocalSignals.current.ask)
        }
        if (doubted.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(unclearHighlighted(marked, LocalSignals.current.watch), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "The highlighted words were hard to hear. Fix them below, or confirm if they're right.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = words,
            onValueChange = { words = it },
            label = { Text("What was said") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Button(
            enabled = words.isNotBlank() && (changed || doubted.isNotEmpty()),
            onClick = { onSave(words) },
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(if (!changed && doubted.isNotEmpty()) "Yes, that's right" else "Save") }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

/** Lets you fix who said a line: for the whole meeting, or for this one line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerEditor(
    current: String,
    words: String,
    speakers: List<String>,
    onRenameAll: (String) -> Unit,
    onThisLine: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var name by rememberSaveable(current) { mutableStateOf(current) }
    val clean = MeetingEngine.cleanSpeaker(name)
    val changed = clean.isNotEmpty() && clean != current
    val choices = (speakers + "Me").distinct().filter { it != current }
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
        Text("Who said this?", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "\u201C$words\u201D",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(MeetingEngine.MAX_SPEAKER_CHARS) },
            label = { Text("Speaker name") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            modifier = Modifier.fillMaxWidth(),
        )
        if (choices.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { FilterChip(selected = clean == it, onClick = { name = it }, label = { Text(it) }) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(enabled = changed, onClick = { onRenameAll(clean) }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Rename \"$current\" everywhere", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(enabled = changed, onClick = { onThisLine(clean) }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Just this line")
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QaSheet(qa: List<PrivateQaEntry>, pending: String?, error: String?, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text("Private answers", style = MaterialTheme.typography.titleLarge)
            if (pending != null) {
                Spacer(Modifier.height(12.dp))
                Text(pending, style = MaterialTheme.typography.titleSmall, color = LocalSignals.current.ask)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Thinking…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (error != null) {
                Spacer(Modifier.height(12.dp))
                Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            if (qa.isEmpty() && pending == null && error == null) {
                Spacer(Modifier.height(8.dp))
                Text("Nothing asked yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            qa.asReversed().forEach {
                Spacer(Modifier.height(16.dp))
                Text(it.question, style = MaterialTheme.typography.titleSmall, color = LocalSignals.current.ask)
                Spacer(Modifier.height(4.dp))
                Text(it.answer, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
fun EditLedgerDialog(
    item: LiveTruthItem,
    onSave: (LiveTruthItem) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(item.id) { mutableStateOf(item.text) }
    var done by remember(item.id) { mutableStateOf(item.isCompleted) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(LedgerCategory.label(item.category)) },
        text = {
            Column {
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth())
                if (item.category != LedgerCategory.DECISION) {
                    Row(
                        Modifier.fillMaxWidth().clickable { done = !done }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = done, onCheckedChange = { done = it })
                        Text("Done")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = text.isNotBlank(),
                onClick = {
                    onSave(item.copy(text = text.trim(), isCompleted = done, updatedAt = System.currentTimeMillis()))
                },
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
