package app.quickcue

import app.quickcue.ai.Agent
import app.quickcue.ai.AiError
import app.quickcue.ai.LineSpeaker
import app.quickcue.ai.Strategist
import app.quickcue.ai.Unclear
import app.quickcue.ai.metered
import app.quickcue.ai.StrategistProvider
import app.quickcue.ai.StrategyUpdate
import app.quickcue.data.MeetingSession
import app.quickcue.data.ModelJob
import app.quickcue.data.Pace
import app.quickcue.data.PrivateQaEntry
import app.quickcue.data.Provider
import app.quickcue.data.QuickCueDao
import app.quickcue.data.SessionStatus
import app.quickcue.data.SignalItem
import app.quickcue.data.SignalType
import app.quickcue.data.TranscriptSegment
import app.quickcue.data.Vibe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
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
    /** While a long stretch is read in parts: which part is with the AI now, such as "part 2 of 4". */
    val catchUp: String? = null,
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
    /** The model for each kind of work, read per request so a change in Settings applies mid-meeting. */
    private val model: suspend (ModelJob) -> String,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = 1500,
    private val speechBatchMs: Long = 20_000,
    /** Whether the agent may quietly correct speaker names from the flow of the conversation. */
    private val smartSpeakers: suspend () -> Boolean = { false },
    private val reviewIntervalMs: Long = 60_000,
) {
    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state

    private val syncLock = Mutex()
    private var pending: Job? = null
    private var retry: Job? = null
    private var speechBatch: Job? = null

    private val reviewLock = Mutex()
    private var reviewJob: Job? = null
    private var reviewAgain = false
    private var lastReviewAt = 0L
    /** Speaker names the user replaced this meeting, so a check that started earlier can't bring one back. */
    private val renamed = mutableMapOf<String, String>()
    /** Completed by [finishNow] to stop waiting for the wrap-up at Finish. */
    private var skipWrapUp: CompletableDeferred<Unit>? = null

    suspend fun startSession(vibe: String, brief: String, captureMode: String = "NOTES", pace: String = Pace.LIVE): Long {
        clearBanner()
        val started = now()
        val title = titlePrefix(vibe) + SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(started))
        return dao.insertSession(
            MeetingSession(
                title = title, vibe = vibe, briefMarkdown = brief.trim(),
                providerUsed = Provider.CLAUDE, captureMode = captureMode, startedAt = started,
                pace = Pace.normalize(pace),
            )
        )
    }

    /**
     * Changes the meeting type while it runs (or back to AUTO). What is on screen stays; in a Live
     * meeting a sync starts right away so the next cues follow the new type. Switching to Personal
     * also stops sending About Me.
     */
    suspend fun setType(sessionId: Long, vibe: String) {
        val session = dao.sessionOnce(sessionId) ?: return
        if (session.vibe == vibe) return
        dao.updateSession(session.copy(vibe = vibe, title = retitle(session.title, vibe)))
        if (session.status == SessionStatus.ACTIVE && Pace.normalize(session.pace) == Pace.LIVE) {
            pending?.cancel()
            scope.launch { sync(sessionId, force = true) }
        }
    }

    /**
     * Changes the pace while the meeting runs. Going back to Live catches the cues up on whatever
     * was said meanwhile; the other two paces simply stop the automatic requests from here on.
     */
    suspend fun setPace(sessionId: Long, pace: String) {
        val new = Pace.normalize(pace)
        val session = dao.sessionOnce(sessionId) ?: return
        if (Pace.normalize(session.pace) == new) return
        dao.setPace(sessionId, new)
        if (new == Pace.LIVE && session.status == SessionStatus.ACTIVE) {
            scope.launch { sync(sessionId, force = false) }
        } else {
            pending?.cancel(); retry?.cancel(); speechBatch?.cancel()
        }
    }

    private suspend fun isLive(sessionId: Long) = Pace.normalize(dao.sessionOnce(sessionId)?.pace.orEmpty()) == Pace.LIVE

    /** Saves a typed or pasted note and, in a Live meeting, schedules a sync shortly after, so quick bursts batch up. */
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

    /**
     * Saves transcribed speech (one line per speaker turn). In a Live meeting the cues sync right
     * away; at the other paces the lines wait until the user asks. Returns the saved rows' ids.
     */
    suspend fun addTranscript(sessionId: Long, lines: List<String>): List<Long> {
        val clean = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return emptyList()
        val t = now()
        val ids = clean.map { dao.insertSegment(TranscriptSegment(sessionId = sessionId, text = it, source = SOURCE_AUDIO, createdAt = t)) }
        if (!isLive(sessionId)) return ids
        scope.launch { sync(sessionId, force = false) }
        if (t - lastReviewAt >= reviewIntervalMs) {
            lastReviewAt = t
            scope.launch { reviewSpeakers(sessionId, wide = false) }
        }
        return ids
    }

    /**
     * Corrects a speaker name on every transcribed line of the meeting. Renaming to a name that is
     * already in use merges the two. A correction note is added so the AI fixes names it has
     * already written into the cards and the ledger.
     */
    suspend fun renameSpeaker(sessionId: Long, from: String, to: String): Int {
        val old = from.trim(); val new = cleanSpeaker(to)
        if (old.isEmpty() || new.isEmpty() || old == new) return 0
        var changed = 0
        dao.transcriptOnce(sessionId).forEach { seg ->
            val parts = splitSpeaker(seg) ?: return@forEach
            if (parts.first.equals(old, ignoreCase = true)) { dao.updateSegmentText(seg.id, "$new: ${parts.second}"); changed++ }
        }
        if (changed == 0) return 0
        renamed[old.lowercase()] = new
        dao.insertSegment(
            TranscriptSegment(
                sessionId = sessionId, source = SOURCE_CORRECTION, createdAt = now(),
                text = "[Correction: the speaker shown as \"$old\" is $new. Use $new from now on, including in existing items.]",
            )
        )
        scheduleSync(sessionId)
        scheduleReview(sessionId)
        return changed
    }

    /** Syncs shortly after the latest change, so a burst of edits goes out as one request. */
    private fun scheduleSync(sessionId: Long) {
        pending?.cancel()
        // The timer is its own job, so a new change resets it without cancelling a request in flight.
        pending = scope.launch {
            delay(debounceMs)
            scope.launch { sync(sessionId, force = false) }
        }
    }

    /**
     * Saves the user's version of a line's words. Saving also confirms the line, so any
     * unclear-word markers are removed. If the words changed after the AI already read the line,
     * a correction note tells it what the line really said.
     */
    suspend fun editLine(segmentId: Long, sessionId: Long, words: String) {
        val seg = dao.transcriptOnce(sessionId).find { it.id == segmentId } ?: return
        if (seg.source == SOURCE_CORRECTION) return
        val parts = splitSpeaker(seg)
        val clean = Unclear.strip(words).let { if (parts != null) it.replace(Regex("\\s+"), " ") else it }.trim()
        if (clean.isEmpty()) return
        val before = Unclear.strip(parts?.second ?: seg.text).trim()
        val line = if (parts != null) "${parts.first}: $clean" else clean
        if (line == seg.text) return
        dao.updateSegmentText(seg.id, line)
        // After the meeting has ended an edit only fixes the saved transcript; it does not wake the AI again.
        val live = dao.sessionOnce(sessionId)?.status == SessionStatus.ACTIVE
        if (clean != before && seg.isSynced && live) {
            dao.insertSegment(
                TranscriptSegment(
                    sessionId = sessionId, source = SOURCE_CORRECTION, createdAt = now(),
                    text = "[Correction: an earlier line was misheard. It now reads: $line]",
                )
            )
            scheduleSync(sessionId)
        }
    }

    /** Corrects the speaker of one transcribed line only. */
    suspend fun relabelLine(segmentId: Long, sessionId: Long, to: String) {
        val new = cleanSpeaker(to)
        val seg = dao.transcriptOnce(sessionId).find { it.id == segmentId } ?: return
        val parts = splitSpeaker(seg) ?: return
        if (new.isEmpty()) return
        // Locked even when the name is unchanged: tapping it and keeping it is the user confirming it.
        dao.updateSegmentSpeaker(seg.id, "$new: ${parts.second}", locked = true)
        if (parts.first != new) scheduleReview(sessionId)
    }

    /**
     * Sets the speaker on specific lines. [byUser] lines are locked; automatic fixes never touch a
     * locked line. Returns how many lines changed.
     */
    suspend fun applyLineSpeakers(sessionId: Long, fixes: List<LineSpeaker>, byUser: Boolean): Int {
        if (fixes.isEmpty()) return 0
        val byId = dao.transcriptOnce(sessionId).associateBy { it.id }
        var changed = 0
        for (fix in fixes.distinctBy { it.line }) {
            val seg = byId[fix.line] ?: continue
            val parts = splitSpeaker(seg) ?: continue
            if (seg.speakerLocked && !byUser) continue
            var new = cleanSpeaker(fix.speaker)
            if (!byUser) new = renamed[new.lowercase()] ?: new
            if (new.isEmpty() || (parts.first == new && !byUser)) continue
            dao.updateSegmentSpeaker(seg.id, "$new: ${parts.second}", locked = byUser || seg.speakerLocked)
            if (parts.first != new) changed++
        }
        return changed
    }

    /** Replaces a misheard word or name everywhere in the transcript and tells the AI. Returns how many lines changed. */
    suspend fun fixWord(sessionId: Long, wrong: String, right: String): Int {
        val old = wrong.trim(); val new = Unclear.strip(right).trim()
        if (old.length < 2 || new.isEmpty() || old == new) return 0
        // Whole words only, so fixing "Cas" never touches "Castro".
        val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(old) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        var changed = 0
        dao.transcriptOnce(sessionId).forEach { seg ->
            if (seg.source == SOURCE_CORRECTION) return@forEach
            val fixed = pattern.replace(seg.text) { new }
            if (fixed != seg.text) { dao.updateSegmentText(seg.id, fixed); changed++ }
        }
        dao.insertSegment(
            TranscriptSegment(
                sessionId = sessionId, source = SOURCE_CORRECTION, createdAt = now(),
                text = "[Correction: \"$old\" was misheard and should read \"$new\". Use \"$new\" from now on, including in existing items.]",
            )
        )
        scheduleSync(sessionId)
        return changed
    }

    private fun scheduleReview(sessionId: Long) {
        reviewJob?.cancel()
        reviewJob = scope.launch {
            delay(debounceMs)
            scope.launch { reviewSpeakers(sessionId, wide = true) }
        }
    }

    /**
     * Asks the agent to re-read who said what, using the flow of the conversation and the user's
     * corrections, and applies the speaker fixes it is confident about. Runs after each correction
     * (over the whole meeting, at any pace) and, in a Live meeting, about once a minute while new
     * speech arrives (over recent lines).
     * Failures are silent: the labels simply stay as they are.
     */
    suspend fun reviewSpeakers(sessionId: Long, wide: Boolean) {
        if (!smartSpeakers()) return
        if (!reviewLock.tryLock()) { reviewAgain = true; return }
        try {
            var everything = wide
            while (true) {
                reviewAgain = false
                val session = dao.sessionOnce(sessionId) ?: return
                val all = dao.transcriptOnce(sessionId)
                val spoken = all.filter { it.source == SOURCE_AUDIO }
                if (spoken.size < 2) return
                val window = spoken.takeLast(if (everything) REVIEW_WIDE_LINES else REVIEW_RECENT_LINES)
                val corrections = all.filter { it.source == SOURCE_CORRECTION }.map { it.text.trim('[', ']') }
                lastReviewAt = now()
                val review = Agent.parseReview(
                    metered(sessionId) {
                        provider.structured(
                            model(ModelJob.NAMES),
                            Agent.reviewSystemPrompt(dao.aboutMeOnce(), session.vibe, session.briefMarkdown),
                            Agent.reviewUserMessage(corrections, window, omitted = window.size < spoken.size),
                            Agent.reviewSchema,
                            maxTokens = 8000,
                        )
                    }
                )
                val allowed = window.map { it.id }.toSet()
                applyLineSpeakers(sessionId, review.fixes.filter { it.line in allowed }, byUser = false)
                if (!reviewAgain) return
                everything = true
            }
        } catch (e: AiError) {
            // Not worth a banner: cues and transcription are unaffected.
        } finally {
            reviewLock.unlock()
        }
    }

    /**
     * Saves a live caption. Captions arrive every few seconds, so instead of syncing on each one
     * they are batched: the first caption starts a timer and everything heard until it fires goes
     * out together.
     */
    suspend fun addSpeech(sessionId: Long, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        dao.insertSegment(TranscriptSegment(sessionId = sessionId, text = clean, source = SOURCE_SPEECH, createdAt = now()))
        if (speechBatch?.isActive != true) {
            speechBatch = scope.launch {
                delay(speechBatchMs)
                scope.launch { sync(sessionId, force = false) }
            }
        }
    }

    /** The Refresh button: sync now, even if nothing new came in. Works at any pace. */
    fun refresh(sessionId: Long) {
        pending?.cancel()
        scope.launch { sync(sessionId, force = true) }
    }

    /** Called when the network comes back. Only acts if a sync was waiting on it. */
    fun onNetworkAvailable(sessionId: Long) {
        if (_state.value.banner?.kind == BannerKind.OFFLINE) {
            // A sync only fails offline after it was wanted, so this one is wanted at any pace.
            scope.launch { sync(sessionId, force = false, asked = true) }
        }
    }

    fun clearBanner() = _state.update { it.copy(banner = null) }

    /**
     * Sends what the AI has not read yet and applies its answer. Returns the error when it failed.
     *
     * [asked] is true when the user wanted this one (Refresh, Finish, a retry of either). Automatic
     * syncs run only in a Live meeting; an asked one runs at any pace and covers the lines that
     * were waiting when it started. A long stretch, such as an hour of an on-demand meeting, goes
     * in parts of at most [MAX_SYNC_CHARS], so no single request is slow or oversized.
     */
    suspend fun sync(sessionId: Long, force: Boolean, finalPass: Boolean = false, asked: Boolean = force || finalPass): AiError? {
        syncLock.withLock {
            retry?.cancel()
            // Loop so notes that arrive while a request is in flight get their own sync right after.
            var first = true
            var target: Set<Long>? = null
            var part = 0
            var parts = 0
            while (true) {
                val session = dao.sessionOnce(sessionId) ?: return null
                val live = Pace.normalize(session.pace) == Pace.LIVE
                val segments = dao.transcriptOnce(sessionId)
                var fresh = segments.filter { !it.isSynced }
                if (!live) {
                    if (!asked) return null
                    // Only what was waiting when the user asked; later lines wait for the next ask.
                    val ids = target ?: fresh.map { it.id }.toSet().also { target = it }
                    fresh = fresh.filter { it.id in ids }
                }
                val wanted = fresh.isNotEmpty() || (first && force && segments.isNotEmpty())
                if (!wanted) return null
                if (first) parts = partsOf(fresh)
                first = false
                part++

                val batch = firstPart(fresh)
                val moreFollows = batch.size < fresh.size
                _state.update { it.copy(syncing = true, catchUp = if (parts > 1) "part ${part.coerceAtMost(parts)} of $parts" else null) }
                try {
                    val update = metered(sessionId) {
                        provider.sync(
                            // The frequent automatic cue update can run on a lighter model than something the user asked for.
                            model(if (finalPass || !live) ModelJob.ASKED else ModelJob.CUES),
                            Strategist.systemPrompt(dao.aboutMeOnce(), session.vibe, session.briefMarkdown),
                            Strategist.syncUserMessage(
                                ledger = dao.ledgerOnce(sessionId),
                                signals = dao.signalsOnce(sessionId),
                                synced = segments.filter { it.isSynced },
                                fresh = batch,
                                isFinalPass = finalPass,
                                notes = notes(sessionId),
                                moreFollows = moreFollows,
                                onRequest = !live,
                            ),
                        )
                    }
                    apply(sessionId, update)
                    if (batch.isNotEmpty()) dao.markSynced(batch.map { it.id })
                    _state.update { it.copy(syncing = false, banner = null, lastSyncAt = now(), catchUp = null) }
                } catch (e: AiError) {
                    _state.update { it.copy(syncing = false, banner = bannerFor(e), catchUp = null) }
                    if (e is AiError.RateLimited && !finalPass) scheduleRetry(sessionId, e.retryAfterSeconds)
                    return e
                } catch (e: kotlinx.coroutines.CancellationException) {
                    _state.update { it.copy(syncing = false, catchUp = null) }
                    throw e
                }
            }
        }
    }

    /**
     * After a meeting has ended: has the AI read whatever it has not read yet and brings the
     * ledger up to date. For an on-demand meeting whose wrap-up was skipped or cut short, and for
     * any meeting whose last check failed. The error comes back to the caller instead of a banner.
     */
    suspend fun wrapUp(sessionId: Long): Result<Unit> {
        val error = sync(sessionId, force = false, finalPass = true, asked = true) ?: return Result.success(Unit)
        clearBanner()
        return Result.failure(error)
    }

    private fun scheduleRetry(sessionId: Long, seconds: Int) {
        retry?.cancel()
        retry = scope.launch {
            delay(seconds * 1000L)
            // The sync that hit the limit was wanted, so its retry is too, at any pace.
            scope.launch { sync(sessionId, force = false, asked = true) }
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

        // Watch Out: the AI adds alerts, and takes one off the screen only when the meeting settled it.
        // How it was settled is kept, so the summary can show it and a wrong call is easy to spot.
        val open = signals.filter { it.type == SignalType.WATCH_OUT && !it.isDismissed }.associateBy { it.id }
        update.resolvedAlerts.distinctBy { it.number }.forEach { settled ->
            open[settled.number]?.let { dao.resolveSignal(it.id, settled.how.trim().ifEmpty { SETTLED }) }
        }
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

    private suspend fun notes(sessionId: Long) = dao.qaOnce(sessionId).map { it.savedNote }.filter { it.isNotBlank() }

    /**
     * Handles one private message to the meeting agent: a question, a note to self, a direction, a
     * transcript correction or a request to skip questions. What the agent decided is applied here
     * and the exchange is saved. A failure comes back as the error text and nothing is saved.
     */
    suspend fun askPrivately(sessionId: Long, question: String): Result<String> {
        val session = dao.sessionOnce(sessionId) ?: return Result.failure(IllegalStateException("No meeting"))
        _state.update { it.copy(asking = true) }
        return try {
            val signals = dao.signalsOnce(sessionId)
            val reply = Agent.parseReply(
                metered(sessionId) {
                    provider.structured(
                        model(ModelJob.ASKED),
                        Agent.chatSystemPrompt(dao.aboutMeOnce(), session.vibe, session.briefMarkdown),
                        Agent.chatUserMessage(dao.ledgerOnce(sessionId), signals, notes(sessionId), dao.transcriptOnce(sessionId), question),
                        Agent.replySchema,
                    )
                }
            )
            val done = mutableListOf<String>()
            reply.renameSpeakers.forEach {
                val n = renameSpeaker(sessionId, it.from, it.to)
                if (n > 0) done += "Renamed ${it.from.trim()} to ${cleanSpeaker(it.to)} on $n ${lines(n)}."
            }
            applyLineSpeakers(sessionId, reply.lineSpeakers, byUser = true).let { n ->
                if (n > 0) { done += "Changed the speaker on $n ${lines(n)}."; scheduleReview(sessionId) }
            }
            reply.fixWords.forEach {
                val n = fixWord(sessionId, it.wrong, it.right)
                if (n > 0) done += "Changed \"${it.wrong.trim()}\" to \"${it.right.trim()}\" on $n ${lines(n)}."
            }
            val onScreen = Agent.onScreenQuestions(signals)
            val skipped = reply.skipQuestions.distinct().mapNotNull { onScreen.getOrNull(it - 1) }
            skipped.forEach { dao.dismissSignal(it.id) }
            if (skipped.isNotEmpty()) done += "Skipped ${skipped.size} ${if (skipped.size == 1) "question" else "questions"}."
            val note = reply.note.trim()
            val answer = (listOf(reply.reply.trim()) + done).filter { it.isNotEmpty() }.joinToString("\n")
                .ifEmpty { if (note.isNotEmpty()) "Saved." else "Done." }
            dao.insertQa(
                PrivateQaEntry(sessionId = sessionId, question = question.trim(), answer = answer, createdAt = now(), savedNote = note)
            )
            Result.success(answer)
        } catch (e: AiError) {
            Result.failure(e)
        } finally {
            _state.update { it.copy(asking = false) }
        }
    }

    private fun lines(n: Int) = if (n == 1) "line" else "lines"

    /**
     * Ends the meeting. Tries one last ledger reconciliation, but never lets a slow or failing AI
     * call hold the meeting open: after the time limit, or [finishNow], the meeting is closed with
     * what it has, and its summary offers to finish the wrap-up. An on-demand meeting gets longer,
     * because its wrap-up reads everything since the user last asked. Record only asks nothing.
     */
    suspend fun finish(sessionId: Long) {
        pending?.cancel()
        retry?.cancel()
        speechBatch?.cancel()
        reviewJob?.cancel()
        val pace = Pace.normalize(dao.sessionOnce(sessionId)?.pace.orEmpty())
        val hasTranscript = dao.transcriptOnce(sessionId).isNotEmpty()
        if (hasTranscript && pace != Pace.RECORD_ONLY) {
            val skip = CompletableDeferred<Unit>().also { skipWrapUp = it }
            withTimeoutOrNull(if (pace == Pace.LIVE) FINISH_TIMEOUT_MS else WRAP_UP_TIMEOUT_MS) {
                coroutineScope {
                    val job = launch { sync(sessionId, force = true, finalPass = true) }
                    select<Unit> {
                        job.onJoin {}
                        skip.onAwait { job.cancel() }
                    }
                }
            }
            skipWrapUp = null
        }
        dao.sessionOnce(sessionId)?.let {
            dao.updateSession(it.copy(status = SessionStatus.COMPLETED, endedAt = now()))
        }
        renamed.clear()
        _state.update { EngineState() }
    }

    /** Stops waiting for the wrap-up at Finish. What it has written so far is kept. */
    fun finishNow() { skipWrapUp?.complete(Unit) }

    private fun bannerFor(e: AiError): Banner = when (e) {
        is AiError.MissingKey -> Banner(BannerKind.MISSING_KEY, "Add your ${e.provider} API key in Settings to get live cues. Your notes are being saved.")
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
        /** Shown when the AI retired a Watch Out without saying how. */
        const val SETTLED = "Settled in the meeting"

        private const val MEETING = "Meeting \u00b7 "
        private const val PERSONAL = "Personal \u00b7 "
        fun titlePrefix(vibe: String) = if (vibe == Vibe.PERSONAL) PERSONAL else MEETING

        /** Keeps an automatic title in step with the type; a title the user would not recognise is left alone. */
        fun retitle(title: String, vibe: String): String {
            val rest = when {
                title.startsWith(MEETING) -> title.removePrefix(MEETING)
                title.startsWith(PERSONAL) -> title.removePrefix(PERSONAL)
                else -> return title
            }
            return titlePrefix(vibe) + rest
        }

        const val FINISH_TIMEOUT_MS = 25_000L
        /** How long Finish waits for the wrap-up of a meeting that was not Live. The user can skip the wait. */
        const val WRAP_UP_TIMEOUT_MS = 180_000L
        /** The most new transcript sent in one request: about half an hour of talk. */
        const val MAX_SYNC_CHARS = 30_000

        /** The first lines of [fresh] that fit in one request. Always at least one line when there is any. */
        fun firstPart(fresh: List<TranscriptSegment>, maxChars: Int = MAX_SYNC_CHARS): List<TranscriptSegment> {
            var chars = 0
            val out = ArrayList<TranscriptSegment>()
            for (seg in fresh) {
                if (out.isNotEmpty() && chars + seg.text.length > maxChars) break
                out += seg
                chars += seg.text.length + 1
            }
            return out
        }

        /** How many requests [fresh] takes. */
        fun partsOf(fresh: List<TranscriptSegment>, maxChars: Int = MAX_SYNC_CHARS): Int {
            var rest = fresh
            var n = 0
            while (rest.isNotEmpty()) { rest = rest.drop(firstPart(rest, maxChars).size); n++ }
            return n.coerceAtLeast(1)
        }
        const val SOURCE_AUDIO = "AUDIO"
        const val SOURCE_SPEECH = "SPEECH"
        const val SOURCE_CORRECTION = "CORRECTION"
        const val MAX_SPEAKER_CHARS = 40
        const val REVIEW_RECENT_LINES = 80
        const val REVIEW_WIDE_LINES = 250

        /** Labels the transcriber gives a voice it could not name: "Speaker 3", "Unknown", "Speaker". */
        private val unnamed = Regex("^(speaker|unknown|unidentified|person|voice)(\\s*\\d+)?(\\s+speaker)?$", RegexOption.IGNORE_CASE)
        fun isUnnamed(speaker: String) = unnamed.matches(speaker.trim())

        /** Splits a transcribed line into (speaker, words). Null for notes, captions and corrections. */
        fun splitSpeaker(segment: TranscriptSegment): Pair<String, String>? {
            if (segment.source != SOURCE_AUDIO) return null
            val label = segment.text.substringBefore(": ", "")
            if (label.isBlank() || label.length > MAX_SPEAKER_CHARS) return null
            return label to segment.text.substring(label.length + 2)
        }

        private val attendeeHeading = Regex(
            "^[\\s>#*\\-•]*(attendees|attending|participants|invitees|(?:likely |expected |probable )?speakers|who(?:'|’)?s (?:attending|here|on the call|in the room))\\b([^:]{0,40})(?::\\s*(.*))?$",
            RegexOption.IGNORE_CASE,
        )
        private val attendeeInline = Regex("^[\\s>#*\\-•]*(with|people|present)\\**\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
        private val bullet = Regex("^\\s*[-*•]\\s+(.+)$")
        private val groupLabel = Regex("^[^:]{1,40}:\\s*$")
        private val itemLabel = Regex("^[A-Za-z ]{1,20}:\\s*(.+)$")

        /**
         * People named in the brief's attendee list, offered as one-tap choices when fixing a
         * speaker. Reads a line such as "Attendees: Dana (PM), Sam and Priya", and also a heading
         * such as "## Attendees & Roles" or "## Likely speakers (from the last 2 instances)" followed
         * by bullets like "- Dana Li - organizer - owns the date", with group labels ("Vendor:") and
         * several names on one bullet.
         */
        fun attendeeNames(brief: String): List<String> {
            val lines = brief.lines()
            val oneLine = mutableListOf<String>()      // "Attendees: Dana (PM) - owns launch, Sam and Priya"
            val bullets = mutableListOf<String>()      // "- Dana Li - organizer, owns the date; Sam Roe - legal"
            var i = 0
            while (i < lines.size) {
                val line = lines[i++]
                val inline = attendeeInline.find(line)
                if (inline != null) { oneLine += inline.groupValues[2]; continue }
                val heading = attendeeHeading.find(line) ?: continue
                val rest = heading.groupValues[3].replace("*", "").trim()
                if (rest.isNotEmpty()) { oneLine += rest; continue }
                // A list follows: bullets, with optional group labels and single blank lines between.
                var blanks = 0
                while (i < lines.size) {
                    val next = lines[i]
                    val item = bullet.find(next)?.groupValues?.get(1)
                    if (item != null) { bullets += item; blanks = 0 }
                    else if (next.isBlank()) { if (++blanks > 1) break }
                    else if (groupLabel.matches(next.trim()) && !next.trimStart().startsWith("#")) blanks = 0
                    else break
                    i++
                }
            }
            val dash = Regex("\\s[-–—]\\s")
            val listSeparator = Regex("[,/&]|\\band\\b", RegexOption.IGNORE_CASE)
            // On one line people are separated by commas, each with an optional "- role".
            val fromLine = oneLine.flatMap { it.split(';').flatMap { part -> part.split(listSeparator) } }.map { it.split(dash).first() }
            // In a bullet everything after the dash is the role, commas included; a semicolon starts the next person.
            val fromBullets = bullets.flatMap { item ->
                // "Possible: Ana Ruiz (declined), Bo Chen" loses its label.
                val body = itemLabel.find(item.replace("*", ""))?.groupValues?.get(1) ?: item
                body.split(';').flatMap { part -> part.split(dash).first().split(listSeparator) }
            }
            return (fromLine + fromBullets)
                .map { cleanSpeaker(it.replace(Regex("\\(.*?\\)|\\[.*?]"), "").replace(Regex("[*_`]"), "")) }
                .filter(::looksLikeName).distinct().take(MAX_ATTENDEES)
        }

        private fun looksLikeName(text: String): Boolean {
            val words = text.split(' ').filter { it.isNotEmpty() }
            return words.size in 1..4 && text.none { it.isDigit() } && !text.equals("me", true) &&
                words.first().first().isUpperCase() && words.last().first().isUpperCase()
        }

        const val MAX_ATTENDEES = 80

        /** A name is one short line with no colon, so it can never be confused with the words after it. */
        fun cleanSpeaker(name: String) =
            name.replace(':', ' ').replace(Regex("\\s+"), " ").trim().take(MAX_SPEAKER_CHARS)
    }
}
