package app.quickcue

import app.quickcue.ai.AiError
import app.quickcue.ai.Strategist
import app.quickcue.ai.StrategistProvider
import app.quickcue.ai.StrategyUpdate
import app.quickcue.data.MeetingSession
import app.quickcue.data.PrivateQaEntry
import app.quickcue.data.Provider
import app.quickcue.data.QuickCueDao
import app.quickcue.data.SessionStatus
import app.quickcue.data.SignalItem
import app.quickcue.data.SignalType
import app.quickcue.data.TranscriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BannerKind { MISSING_KEY, AUTH, RATE_LIMIT, OFFLINE, RETRYABLE, OTHER }

data class Banner(val kind: BannerKind, val message: String)

data class EngineState(
    val syncing: Boolean = false,
    val asking: Boolean = false,
    val banner: Banner? = null,
    val lastSyncAt: Long? = null,
)

/**
 * Runs a live meeting: stores what comes in, decides when to call the AI, and applies the answer.
 * It lives for the whole app process, not a screen, so rotation or leaving the live screen never
 * interrupts a sync. Everything it knows is in the database, so it also survives the app being
 * killed: unsynced notes are simply picked up by the next sync.
 */
class MeetingEngine(
    private val dao: QuickCueDao,
    private val provider: StrategistProvider,
    private val model: suspend () -> String,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = 1500,
) {
    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state

    private val syncLock = Mutex()
    private var pending: Job? = null
    private var retry: Job? = null

    suspend fun startSession(vibe: String, brief: String): Long {
        clearBanner()
        val started = now()
        val title = "Meeting · " + SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(started))
        return dao.insertSession(
            MeetingSession(
                title = title, vibe = vibe, briefMarkdown = brief.trim(),
                providerUsed = Provider.CLAUDE, captureMode = "NOTES", startedAt = started,
            )
        )
    }

    /** Saves a typed or pasted note and schedules a sync shortly after, so quick bursts batch up. */
    suspend fun addNote(sessionId: Long, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        dao.insertSegment(TranscriptSegment(sessionId = sessionId, text = clean, createdAt = now()))
        pending?.cancel()
        // The debounce timer is its own job, so a new note resets the timer without ever
        // cancelling a request that is already in flight.
        pending = scope.launch {
            delay(debounceMs)
            scope.launch { sync(sessionId, force = false) }
        }
    }

    /** The Refresh button: sync now, even if nothing new came in. */
    fun refresh(sessionId: Long) {
        pending?.cancel()
        scope.launch { sync(sessionId, force = true) }
    }

    /** Called when the network comes back. Only acts if a sync was waiting on it. */
    fun onNetworkAvailable(sessionId: Long) {
        if (_state.value.banner?.kind == BannerKind.OFFLINE) {
            scope.launch { sync(sessionId, force = false) }
        }
    }

    fun clearBanner() = _state.update { it.copy(banner = null) }

    suspend fun sync(sessionId: Long, force: Boolean, finalPass: Boolean = false) {
        syncLock.withLock {
            retry?.cancel()
            // Loop so notes that arrive while a request is in flight get their own sync right after.
            var first = true
            while (true) {
                val session = dao.sessionOnce(sessionId) ?: return
                val segments = dao.transcriptOnce(sessionId)
                val fresh = segments.filter { !it.isSynced }
                val wanted = fresh.isNotEmpty() || (first && force && segments.isNotEmpty())
                if (!wanted) return
                first = false

                _state.update { it.copy(syncing = true) }
                try {
                    val update = provider.sync(
                        model(),
                        Strategist.systemPrompt(dao.aboutMeOnce(), session.vibe, session.briefMarkdown),
                        Strategist.syncUserMessage(
                            ledger = dao.ledgerOnce(sessionId),
                            signals = dao.signalsOnce(sessionId),
                            synced = segments.filter { it.isSynced },
                            fresh = fresh,
                            isFinalPass = finalPass,
                        ),
                    )
                    apply(sessionId, update)
                    if (fresh.isNotEmpty()) dao.markSynced(fresh.map { it.id })
                    _state.update { it.copy(syncing = false, banner = null, lastSyncAt = now()) }
                } catch (e: AiError) {
                    _state.update { it.copy(syncing = false, banner = bannerFor(e)) }
                    if (e is AiError.RateLimited && !finalPass) scheduleRetry(sessionId, e.retryAfterSeconds)
                    return
                } catch (e: kotlinx.coroutines.CancellationException) {
                    _state.update { it.copy(syncing = false) }
                    throw e
                }
            }
        }
    }

    private fun scheduleRetry(sessionId: Long, seconds: Int) {
        retry?.cancel()
        retry = scope.launch {
            delay(seconds * 1000L)
            scope.launch { sync(sessionId, force = false) }
        }
    }

    private suspend fun apply(sessionId: Long, update: StrategyUpdate) {
        val t = now()
        val signals = dao.signalsOnce(sessionId)

        // Ask This Next: a non-empty list replaces what's on screen; an empty one keeps it.
        val asks = update.askNext
            .map { it.copy(question = it.question.trim()) }
            .filter { it.question.isNotEmpty() }
            .distinctBy { it.question.lowercase() }
        val existingAsks = signals.filter { it.type == SignalType.ASK_NEXT }
        val seenBefore = existingAsks.filter { it.isDismissed }.map { it.title.lowercase() }.toSet()
        val incoming = asks.filter { it.question.lowercase() !in seenBefore }.take(2)
        if (incoming.isNotEmpty()) {
            val keep = incoming.map { it.question.lowercase() }.toSet()
            val onScreen = existingAsks.filter { !it.isDismissed }
            val stale = onScreen.filter { it.title.lowercase() !in keep }
            if (stale.isNotEmpty()) dao.deleteSignals(stale.map { it.id })
            val already = onScreen.map { it.title.lowercase() }.toSet()
            incoming.filter { it.question.lowercase() !in already }.forEach {
                dao.insertSignal(
                    SignalItem(
                        sessionId = sessionId, type = SignalType.ASK_NEXT,
                        title = it.question, detail = it.why.trim(), createdAt = t,
                    )
                )
            }
        }

        // Watch Out: alerts only ever get added; the user dismisses them.
        val raised = signals.filter { it.type == SignalType.WATCH_OUT }.map { it.title.lowercase() }.toMutableSet()
        update.watchOut.forEach {
            val title = it.title.trim()
            if (title.isNotEmpty() && raised.add(title.lowercase())) {
                dao.insertSignal(
                    SignalItem(
                        sessionId = sessionId, type = SignalType.WATCH_OUT, title = title,
                        detail = it.detail.trim(), suggestedCounter = it.counterQuestion.trim(), createdAt = t,
                    )
                )
            }
        }

        Strategist.mergeLedger(dao.ledgerOnce(sessionId), update.ledgerOperations, sessionId, t).forEach {
            if (it.id == 0L) dao.insertLedger(it) else dao.updateLedger(it)
        }
    }

    /** Answers a private question. The answer is saved; a failure comes back as the error text. */
    suspend fun askPrivately(sessionId: Long, question: String): Result<String> {
        val session = dao.sessionOnce(sessionId) ?: return Result.failure(IllegalStateException("No meeting"))
        _state.update { it.copy(asking = true) }
        return try {
            val answer = provider.ask(
                model(),
                Strategist.qaSystemPrompt(dao.aboutMeOnce(), session.vibe, session.briefMarkdown),
                Strategist.qaUserMessage(
                    dao.ledgerOnce(sessionId), dao.signalsOnce(sessionId), dao.transcriptOnce(sessionId), question,
                ),
            )
            dao.insertQa(PrivateQaEntry(sessionId = sessionId, question = question.trim(), answer = answer, createdAt = now()))
            Result.success(answer)
        } catch (e: AiError) {
            Result.failure(e)
        } finally {
            _state.update { it.copy(asking = false) }
        }
    }

    /**
     * Ends the meeting. Tries one last ledger reconciliation, but never lets a slow or failing AI
     * call hold the meeting open: after the time limit the meeting is closed with what it has.
     */
    suspend fun finish(sessionId: Long) {
        pending?.cancel()
        retry?.cancel()
        val hasTranscript = dao.transcriptOnce(sessionId).isNotEmpty()
        if (hasTranscript) {
            withTimeoutOrNull(FINISH_TIMEOUT_MS) { sync(sessionId, force = true, finalPass = true) }
        }
        dao.sessionOnce(sessionId)?.let {
            dao.updateSession(it.copy(status = SessionStatus.COMPLETED, endedAt = now()))
        }
        _state.update { EngineState() }
    }

    private fun bannerFor(e: AiError): Banner = when (e) {
        is AiError.MissingKey -> Banner(BannerKind.MISSING_KEY, "Add your Claude API key in Settings to get live cues. Your notes are being saved.")
        is AiError.Auth -> Banner(BannerKind.AUTH, "Your API key was rejected. Check it in Settings. Your notes are being saved.")
        is AiError.RateLimited -> Banner(BannerKind.RATE_LIMIT, "Rate limit reached. Trying again in ${e.retryAfterSeconds}s.")
        is AiError.Offline -> Banner(BannerKind.OFFLINE, "You're offline. Notes are saved and cues will catch up when you reconnect.")
        is AiError.Timeout -> Banner(BannerKind.RETRYABLE, "The AI took too long. Tap Refresh to try again.")
        is AiError.Overloaded -> Banner(BannerKind.RETRYABLE, "The AI service is busy. Tap Refresh to try again.")
        is AiError.Refused -> Banner(BannerKind.RETRYABLE, "The AI declined that part of the conversation. It will pick up on the next sync.")
        is AiError.BadResponse -> Banner(BannerKind.RETRYABLE, e.message ?: "The AI's answer couldn't be read.")
        is AiError.Api -> Banner(BannerKind.OTHER, e.message ?: "The AI service returned an error.")
    }

    companion object {
        const val FINISH_TIMEOUT_MS = 25_000L
    }
}
