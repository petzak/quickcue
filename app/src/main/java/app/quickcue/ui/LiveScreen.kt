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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.HorizontalPager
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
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
import app.quickcue.Brief
import app.quickcue.audio.RecordingName
import app.quickcue.audio.RecordingSaver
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
import app.quickcue.data.Vibe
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

private const val PAGE_CUES = 0
private const val PAGE_TRANSCRIPT = 1
private const val PAGE_CHAT = 2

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
    val ui = rememberCoroutineScope()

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

    // Cues, Transcript and Chat sit side by side; swipe left or right, or tap a tab.
    val pager = rememberPagerState(pageCount = { 3 })
    var showFinish by rememberSaveable { mutableStateOf(false) }
    var showType by rememberSaveable { mutableStateOf(false) }
    var finishing by rememberSaveable { mutableStateOf(false) }
    // What the user typed as the recording's name in the Finish box. Null until they change the suggestion.
    var recordingName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingQuestion by rememberSaveable { mutableStateOf<String?>(null) }
    var qaError by rememberSaveable { mutableStateOf<String?>(null) }
    // The agent's latest reply, shown under the cues until dismissed, so a note never pulls you off them.
    var replyStrip by rememberSaveable { mutableStateOf<String?>(null) }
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

    // Back returns to the cues first; from the cues it offers to finish.
    BackHandler {
        if (pager.currentPage != PAGE_CUES) ui.launch { pager.animateScrollToPage(PAGE_CUES) } else showFinish = true
    }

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
    val review = remember(transcript) { reviewItems(transcript) }
    val attendees = remember(session?.briefMarkdown) { MeetingEngine.attendeeNames(session?.briefMarkdown.orEmpty()) }
    val goals = remember(session?.briefMarkdown) { Brief.goals(session?.briefMarkdown.orEmpty()) }

    fun send(message: String) {
        pendingQuestion = message
        qaError = null
        replyStrip = null
        app.scope.launch {
            engine.askPrivately(sessionId, message)
                .onSuccess { replyStrip = it }
                .onFailure { qaError = it.message ?: "Something went wrong."; replyStrip = qaError }
            pendingQuestion = null
        }
    }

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
                        mode == CaptureMode.NOTES || listen.draining -> {}
                        listen.active -> app.scope.launch { app.listener.stop() }
                        app.listener.hasMicPermission() -> app.scope.launch { app.listener.start(sessionId, mode) }
                        else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                level = if (listen.active) listen.level else 0f,
                xl = settings.xlText,
                onToggleXl = { app.scope.launch { app.prefs.setXlText(!settings.xlText) } },
                onFinish = { showFinish = true },
                type = session?.vibe.orEmpty(),
                onType = { showType = true },
                page = pager.currentPage,
                reviewCount = review.total,
                onPage = { ui.launch { pager.animateScrollToPage(it) } },
            )
        },
        bottomBar = {
            if (pager.currentPage == PAGE_TRANSCRIPT) {
                InputBar(placeholder = "Type or paste a note", sendLabel = "Add note", busy = false, singleLine = false) {
                    app.scope.launch { engine.addNote(sessionId, it) }
                }
            } else {
                InputBar(placeholder = "Note, question or correction\u2026", sendLabel = "Send", busy = state.asking, singleLine = true, onSend = ::send)
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            listen.problem?.let { ProblemRow(it, onSettings) }
            state.banner?.let {
                BannerRow(it, onSettings = onSettings, onRetry = { engine.refresh(sessionId) }, onDismiss = engine::clearBanner)
            }
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                when (page) {
                    PAGE_CUES -> Column(Modifier.fillMaxSize()) {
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
                            val settled = signals.filter { it.type == SignalType.WATCH_OUT && it.resolvedHow.isNotBlank() }
                            WatchCard(alerts, settled, text) { app.scope.launch { dao.dismissSignal(it.id) } }
                        }
                        val truthCard: @Composable () -> Unit = { TruthCard(ledger, text, session?.vibe.orEmpty()) { editing = it } }
                        // What the brief told QuickCue the user wants, so they can see what the cues are built on.
                        val goalsCard: @Composable () -> Unit = { if (goals.isNotEmpty()) GoalsCard(goals, text) }

                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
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
                                    Column(
                                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp),
                                    ) { goalsCard(); truthCard() }
                                }
                            } else {
                                Column(
                                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                ) { askCard(); watchCard(); goalsCard(); truthCard() }
                            }
                        }
                        val strip = if (pendingQuestion != null) "Thinking\u2026" else replyStrip
                        if (strip != null) {
                            ReplyStrip(
                                text = strip,
                                isError = pendingQuestion == null && qaError != null,
                                onOpen = { ui.launch { pager.animateScrollToPage(PAGE_CHAT) } },
                                onDismiss = { replyStrip = null },
                            )
                        }
                    }
                    PAGE_TRANSCRIPT -> TranscriptPage(
                        transcript = transcript,
                        review = review,
                        listening = listen.active,
                        attendees = attendees,
                        onRename = { from, to -> app.scope.launch { engine.renameSpeaker(sessionId, from, to) } },
                        onRelabel = { id, to -> app.scope.launch { engine.relabelLine(id, sessionId, to) } },
                        onEditWords = { id, words -> app.scope.launch { engine.editLine(id, sessionId, words) } },
                    )
                    else -> ChatPage(qa = qa, pending = pendingQuestion, error = qaError)
                }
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
    if (finishing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Wrapping up\u2026") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(
                        if (listen.draining && listen.backlog > 0) {
                            "Transcribing the last of the audio (${listen.backlog} ${if (listen.backlog == 1) "piece" else "pieces"} to go). Nothing is lost: the full recording is already saved."
                        } else "Doing a last check of your ledger. This can take up to a minute."
                    )
                }
            },
            confirmButton = {
                // Only while audio is still being transcribed; the ledger check has its own short time limit.
                if (listen.draining) TextButton(onClick = { app.listener.finishNow() }) { Text("Finish now") }
            },
        )
    } else if (showType) {
        TypeDialog(
            current = session?.vibe.orEmpty(),
            onPick = { picked -> showType = false; app.scope.launch { engine.setType(sessionId, picked) } },
            onDismiss = { showType = false },
        )
    } else if (showFinish) {
        // A recorded meeting gets its recording copied to the user's folder; this is where they name it.
        val namesRecording = session?.captureMode == CaptureMode.CHUNK && settings.autoCopyRecording && session?.audioFilePath != null
        val suggested = remember(session?.briefMarkdown, session?.startedAt, session?.recordingName) {
            session?.recordingName?.ifBlank { null } ?: RecordingName.suggest(session?.briefMarkdown.orEmpty(), session?.startedAt ?: 0L)
        }
        AlertDialog(
            onDismissRequest = { showFinish = false },
            // Only the version with a name box needs the app-set width; without one it stays as it was.
            modifier = if (namesRecording) FormDialogModifier else Modifier,
            properties = if (namesRecording) FormDialogProperties else DialogProperties(),
            title = { Text("Finish this meeting?") },
            text = {
                Column {
                    Text("QuickCue transcribes the last of the audio, does one last check of your ledger, then saves the meeting.")
                    if (namesRecording) {
                        Spacer(Modifier.height(16.dp))
                        OutlinedTextField(
                            value = recordingName ?: suggested,
                            // Two lines so a long name from the brief shows in full; Enter never adds a line break.
                            onValueChange = { recordingName = it.replace("\n", "") },
                            label = { Text("Recording name") },
                            maxLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "A copy goes to ${RecordingSaver.labelOf(settings)} when the meeting ends.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showFinish = false
                    finishing = true
                    val name = if (namesRecording) RecordingName.clean(recordingName ?: suggested) else ""
                    // Runs on the app's scope; the screen moves on when the meeting is marked done.
                    app.scope.launch {
                        // Stored before the meeting ends, so the copy made at the end already has its name.
                        if (name.isNotEmpty()) dao.setRecordingName(sessionId, name)
                        app.finishMeeting(sessionId)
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

/** What in the transcript is waiting on the user: voices without a name, and lines with words the transcriber doubted. */
private class ReviewItems(val unnamed: List<Pair<String, List<TranscriptSegment>>>, val unclear: List<TranscriptSegment>) {
    val total get() = unnamed.size + unclear.size
}

private fun reviewItems(transcript: List<TranscriptSegment>): ReviewItems {
    val spoken = transcript.mapNotNull { seg -> MeetingEngine.splitSpeaker(seg)?.let { it.first to seg } }
    return ReviewItems(
        unnamed = spoken.filter { MeetingEngine.isUnnamed(it.first) }.groupBy({ it.first }, { it.second }).toList(),
        unclear = transcript.filter { it.source != MeetingEngine.SOURCE_CORRECTION && Unclear.has(it.text) },
    )
}

/** Stand-in for "not loaded yet"; compared by identity only. */
private val LOADING = app.quickcue.data.MeetingSession(
    id = -1, title = "", vibe = "", briefMarkdown = "", providerUsed = "", captureMode = "", startedAt = 0,
)

private data class MicPill(val label: String, val color: @Composable () -> Color, val tappable: Boolean)

private fun micPill(mode: String, listen: ListenState): MicPill = when {
    mode == CaptureMode.NOTES || mode.isEmpty() -> MicPill("NOTES", { LocalSignals.current.muted }, false)
    listen.draining -> MicPill(if (listen.backlog > 0) "SAVING +${listen.backlog}" else "SAVING", { LocalSignals.current.ask }, false)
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
    onFinish: () -> Unit,
    type: String,
    onType: () -> Unit,
    page: Int,
    reviewCount: Int,
    onPage: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().statusBarsPadding()) {
        // On a wide screen the tabs share the top row, which leaves more height for the cards.
        val wide = maxWidth >= 600.dp
        Column {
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
                if (wide) LiveTabs(page, reviewCount, onPage, Modifier.weight(1f).padding(horizontal = 8.dp)) else Spacer(Modifier.weight(1f))
                // The meeting type, as a four-letter code to fit the bar. Tap to switch it mid-meeting.
                if (type.isNotEmpty()) {
                    TextButton(
                        onClick = onType,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.semantics { contentDescription = "Meeting type: ${Vibe.label(type)}. Tap to change." },
                    ) {
                        Text(typeCode(type), style = MonoLabel.copy(fontSize = 14.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                TextButton(onClick = onToggleXl, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("XL", style = MonoLabel.copy(fontSize = 14.sp), color = if (xl) LocalSignals.current.ask else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalButton(onClick = onFinish, contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Finish") }
            }
            if (!wide) LiveTabs(page, reviewCount, onPage, Modifier.fillMaxWidth().padding(horizontal = 8.dp))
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
}

/** The three live pages. The Transcript tab carries the count of things waiting for review. */
@Composable
private fun LiveTabs(page: Int, reviewCount: Int, onPage: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("Cues", "Transcript", "Chat").forEachIndexed { index, label ->
            val selected = page == index
            val color = if (selected) LocalSignals.current.ask else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = "Show $label") { onPage(index) }
                    .heightIn(min = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.labelLarge, color = color)
                    if (index == PAGE_TRANSCRIPT && reviewCount > 0) {
                        Spacer(Modifier.width(6.dp))
                        Pill(reviewCount.toString(), LocalSignals.current.watch)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(32.dp).height(3.dp).background(if (selected) color else Color.Transparent, CircleShape))
            }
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
private fun WatchCard(alerts: List<SignalItem>, settled: List<SignalItem>, text: CueText, onDismiss: (SignalItem) -> Unit) {
    val accent = LocalSignals.current.watch
    if (alerts.isEmpty()) {
        CueCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardLabel("WATCH OUT", LocalSignals.current.muted)
                Spacer(Modifier.width(12.dp))
                Text("All clear", style = text.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettledLine(settled)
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
        // The newest alert starts open; older ones fold down to their title. Tap a title to open or fold it.
        val newest = alerts.last().id
        var toggled by remember { mutableStateOf(setOf<Long>()) }
        alerts.asReversed().forEach { alert ->
            val open = (alert.id == newest) != (alert.id in toggled)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = if (open) "Hide details" else "Show details") {
                        toggled = if (alert.id in toggled) toggled - alert.id else toggled + alert.id
                    }
                    .heightIn(min = 48.dp)
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(alert.title, style = text.question, color = accent, modifier = Modifier.weight(1f))
                Icon(
                    if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = LocalSignals.current.muted,
                )
            }
            if (open) {
                if (alert.detail.isNotBlank()) Text(alert.detail, style = text.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (alert.suggestedCounter.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text("Ask: ${alert.suggestedCounter}", style = text.small.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface)
                }
                TextButton(onClick = { onDismiss(alert) }, modifier = Modifier.align(Alignment.End)) { Text("Got it") }
            }
        }
        SettledLine(settled)
    }
}

/** The last alert QuickCue took down because the meeting settled it, so a wrong call doesn't pass unseen. */
@Composable
private fun SettledLine(settled: List<SignalItem>) {
    val last = settled.lastOrNull() ?: return
    Text(
        "Settled: ${last.title} (${last.resolvedHow})" + if (settled.size > 1) " +${settled.size - 1} more" else "",
        style = MaterialTheme.typography.bodySmall,
        color = LocalSignals.current.muted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 6.dp),
    )
}

internal fun typeCode(vibe: String) = when (Vibe.normalize(vibe)) {
    Vibe.PROJECT_DELIVERY -> "PROJ"
    Vibe.PERSONAL -> "PERS"
    Vibe.AUTO -> "AUTO"
    else -> "PROF"
}

/** Switches the meeting type mid-meeting. Auto is offered too, for handing the call back to QuickCue. */
@Composable
private fun TypeDialog(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val now = Vibe.normalize(current)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Meeting type") },
        text = {
            Column {
                (Vibe.all + Vibe.AUTO).forEach { v ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = v == now, role = Role.RadioButton, onClick = { onPick(v) })
                            .heightIn(min = 56.dp)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = v == now, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(Vibe.label(v), style = MaterialTheme.typography.titleMedium)
                            Text(Vibe.blurb(v), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Changes the coaching from here on. What is already on screen stays.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalSignals.current.muted,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun TruthCard(ledger: List<LiveTruthItem>, text: CueText, vibe: String, onEdit: (LiveTruthItem) -> Unit) {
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
                Text(LedgerCategory.label(cat, vibe).uppercase(), style = MonoLabel, color = LocalSignals.current.muted)
                items.forEach { LedgerRow(it, text, onEdit) }
            }
        }
    }
}

/** The goals section of the brief, as QuickCue was given it. Read-only: it is there to check, not to act on. */
@Composable
private fun GoalsCard(goals: List<Brief.Goal>, text: CueText) {
    CueCard {
        CardLabel("FROM YOUR BRIEF", LocalSignals.current.muted)
        goals.forEach { goal ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                if (goal.kind.isNotEmpty()) {
                    Text(
                        goal.kind.uppercase(),
                        style = MonoLabel,
                        color = if (goal.kind == Brief.DONT_AGREE) LocalSignals.current.watch else LocalSignals.current.ask,
                    )
                }
                Text(goal.text, style = text.small, color = MaterialTheme.colorScheme.onSurface)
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

/** The text box at the bottom: a message to the agent on Cues and Chat, a typed note on Transcript. */
@Composable
private fun InputBar(placeholder: String, sendLabel: String, busy: Boolean, singleLine: Boolean, onSend: (String) -> Unit) {
    var q by rememberSaveable(placeholder) { mutableStateOf("") }
    fun submit() {
        val clean = q.trim()
        if (clean.isNotEmpty() && !busy) {
            q = ""
            onSend(clean)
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
                placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = singleLine,
                maxLines = if (singleLine) 1 else 4,
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = if (singleLine) ImeAction.Send else ImeAction.Default,
                ),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = ::submit, enabled = q.isNotBlank() && !busy) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = sendLabel)
            }
        }
    }
}

/** The agent's latest reply, under the cues. Tap to open the chat. */
@Composable
private fun ReplyStrip(text: String, isError: Boolean, onOpen: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (isError) MaterialTheme.colorScheme.error else LocalSignals.current.ask.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.clickable(onClickLabel = "Open chat", onClick = onOpen).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            )
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Dismiss reply") }
        }
    }
}

/**
 * The full transcript as its own page. Tap a name to fix who spoke; tap the words to fix or confirm
 * them. The review badge narrows the page to what is waiting on the user.
 */
@Composable
private fun TranscriptPage(
    transcript: List<TranscriptSegment>,
    review: ReviewItems,
    listening: Boolean,
    attendees: List<String>,
    onRename: (from: String, to: String) -> Unit,
    onRelabel: (segmentId: Long, to: String) -> Unit,
    onEditWords: (segmentId: Long, words: String) -> Unit,
) {
    var editing by remember { mutableStateOf<TranscriptSegment?>(null) }
    var editingWords by remember { mutableStateOf<TranscriptSegment?>(null) }
    var reviewOnly by rememberSaveable { mutableStateOf(false) }
    val speakers = remember(transcript) {
        transcript.mapNotNull { MeetingEngine.splitSpeaker(it)?.first }.distinct().filterNot(MeetingEngine::isUnnamed)
    }
    val unclearColor = LocalSignals.current.watch
    val listState = rememberLazyListState()
    val fmt = remember { SimpleDateFormat("h:mm:ss a", Locale.getDefault()) }
    // Follow new lines only while the user is already at the bottom, so reading or fixing an
    // earlier line is never yanked away.
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            info.totalItemsCount == 0 || (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 2
        }
    }
    LaunchedEffect(transcript.size) {
        if (!reviewOnly && transcript.isNotEmpty() && atBottom) listState.scrollToItem(transcript.lastIndex)
    }
    // Nothing left to review: go back to the full transcript.
    LaunchedEffect(review.total) { if (review.total == 0) reviewOnly = false }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    reviewOnly -> "Showing only what needs your review."
                    transcript.isEmpty() -> ""
                    else -> "Tap a name to fix who spoke. Tap the words to fix them."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (review.total > 0) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClickLabel = if (reviewOnly) "Show the full transcript" else "Show what needs review") { reviewOnly = !reviewOnly }
                        .heightIn(min = 48.dp)
                        .padding(start = 8.dp),
                    contentAlignment = Alignment.Center,
                ) { Pill(if (reviewOnly) "SHOW ALL" else "${review.total} TO REVIEW", unclearColor) }
            }
        }
        if (transcript.isEmpty()) {
            Text(
                if (listening) "Listening. Lines appear here after the first stretch of conversation."
                else "Nothing yet. Type or paste what's being said below. Each note updates your cards.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (reviewOnly) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (review.unnamed.isNotEmpty()) {
                    item(key = "h-unnamed") { Text("SPEAKERS WITHOUT A NAME", style = MonoLabel, color = LocalSignals.current.muted, modifier = Modifier.padding(top = 8.dp)) }
                    items(review.unnamed, key = { "u-${it.first}" }) { (label, lines) ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable(onClickLabel = "Name this speaker") { editing = lines.last() }
                                .heightIn(min = 48.dp)
                                .padding(vertical = 6.dp),
                        ) {
                            Text(
                                "$label \u00B7 ${lines.size} ${if (lines.size == 1) "line" else "lines"}",
                                style = MaterialTheme.typography.labelLarge,
                                color = LocalSignals.current.ask,
                            )
                            Text(
                                "\u201C${Unclear.strip(MeetingEngine.splitSpeaker(lines.last())?.second.orEmpty())}\u201D",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (review.unclear.isNotEmpty()) {
                    item(key = "h-unclear") { Text("WORDS TO CONFIRM", style = MonoLabel, color = LocalSignals.current.muted, modifier = Modifier.padding(top = 12.dp)) }
                    items(review.unclear, key = { "w-${it.id}" }) { seg ->
                        TranscriptLine(seg, fmt, unclearColor, onSpeaker = { editing = seg }, onWords = { editingWords = seg })
                    }
                }
            }
        } else {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(transcript, key = { it.id }) { seg ->
                    TranscriptLine(seg, fmt, unclearColor, onSpeaker = { editing = seg }, onWords = { editingWords = seg })
                }
            }
        }
    }

    editingWords?.let { seg ->
        val parts = MeetingEngine.splitSpeaker(seg)
        EditorDialog {
            LineEditor(
                speaker = parts?.first,
                marked = parts?.second ?: seg.text,
                onSave = { onEditWords(seg.id, it); editingWords = null },
                onCancel = { editingWords = null },
            )
        }
    }
    editing?.let { seg ->
        val parts = MeetingEngine.splitSpeaker(seg) ?: return@let
        EditorDialog {
            SpeakerEditor(
                current = parts.first,
                words = parts.second,
                speakers = speakers,
                attendees = attendees,
                onRenameAll = { onRename(parts.first, it); editing = null },
                onThisLine = { onRelabel(seg.id, it); editing = null },
                onCancel = { editing = null },
            )
        }
    }
}

@Composable
private fun TranscriptLine(seg: TranscriptSegment, fmt: SimpleDateFormat, unclearColor: Color, onSpeaker: () -> Unit, onWords: () -> Unit) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(
            fmt.format(Date(seg.createdAt)) + if (seg.isSynced) "" else " \u00B7 waiting",
            style = MonoLabel,
            color = LocalSignals.current.muted,
        )
        val spoken = MeetingEngine.splitSpeaker(seg)
        when {
            spoken != null -> {
                Text(
                    spoken.first,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (MeetingEngine.isUnnamed(spoken.first)) unclearColor else LocalSignals.current.ask,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClickLabel = "Change speaker", onClick = onSpeaker)
                        .heightIn(min = 32.dp)
                        .padding(end = 12.dp)
                        .wrapContentHeight(),
                )
                Text(
                    unclearHighlighted(spoken.second, unclearColor),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Edit words", onClick = onWords),
                )
            }
            seg.source == MeetingEngine.SOURCE_CORRECTION ->
                Text(seg.text.trim('[', ']'), style = MaterialTheme.typography.bodySmall, color = LocalSignals.current.muted)
            else -> Text(
                unclearHighlighted(seg.text, unclearColor),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Edit words", onClick = onWords),
            )
        }
    }
}

/** A dialog that only closes through its own buttons, so a stray tap or swipe never loses an edit. */
@Composable
internal fun EditorDialog(content: @Composable () -> Unit) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(
            shape = CardShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, LocalSignals.current.hairline),
            modifier = Modifier.padding(16.dp).widthIn(max = 560.dp).fillMaxWidth().imePadding(),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 20.dp)) { content() }
        }
    }
}

/**
 * The private feed between the user and the meeting agent: questions, notes to self, directions
 * and corrections, each with what the agent did about it.
 */
@Composable
private fun ChatPage(qa: List<PrivateQaEntry>, pending: String?, error: String?) {
    val listState = rememberLazyListState()
    LaunchedEffect(qa.size, pending) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) listState.scrollToItem(count - 1)
    }
    if (qa.isEmpty() && pending == null && error == null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("Your private line to the meeting agent", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            listOf(
                "Ask anything" to "What did Dana commit to?",
                "Save a note to self" to "Note: send Dana the revised deck.",
                "Correct the transcript" to "Speaker 2 is Dana. It's Kestrel, not Castro.",
                "Steer the cues" to "Skip these questions. Focus on the timeline.",
            ).forEach { (what, example) ->
                Spacer(Modifier.height(10.dp))
                Text(what, style = MaterialTheme.typography.labelLarge, color = LocalSignals.current.ask)
                Text("\u201C$example\u201D", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        items(qa, key = { it.id }) { entry ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(entry.question, style = MaterialTheme.typography.titleSmall, color = LocalSignals.current.ask)
                if (entry.savedNote.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Pill("NOTE SAVED", LocalSignals.current.truth)
                        Spacer(Modifier.width(8.dp))
                        Text(entry.savedNote, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(entry.answer, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (pending != null) {
            item(key = "pending") {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text(pending, style = MaterialTheme.typography.titleSmall, color = LocalSignals.current.ask)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Thinking\u2026", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else if (error != null) {
            item(key = "error") {
                Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

/** Lets you fix the words of a line. Saving also confirms any words that were flagged as unclear. */
@Composable
internal fun LineEditor(speaker: String?, marked: String, onSave: (String) -> Unit, onCancel: () -> Unit) {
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
    attendees: List<String>,
    onRenameAll: (String) -> Unit,
    onThisLine: (String) -> Unit,
    onCancel: () -> Unit,
) {
    // A placeholder label such as "Speaker 2" starts blank, so typing a few letters narrows the invite list straight away.
    var name by rememberSaveable(current) { mutableStateOf(if (MeetingEngine.isUnnamed(current)) "" else current) }
    val clean = MeetingEngine.cleanSpeaker(name)
    val changed = clean.isNotEmpty() && clean != current
    // People already named in this meeting first, then the invite list. Typing narrows the list.
    val everyone = (listOf("Me") + speakers + attendees).distinct().filter { it != current }
    val typed = clean.takeIf { it != current && it.isNotEmpty() && it !in everyone }
    val choices = (if (typed == null) everyone else everyone.filter { it.contains(typed, ignoreCase = true) }).take(8)
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
        Text("Who said this?", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "\u201C${Unclear.strip(words)}\u201D",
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
        modifier = FormDialogModifier,
        properties = FormDialogProperties,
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
