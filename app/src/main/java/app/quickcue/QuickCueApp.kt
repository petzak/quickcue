package app.quickcue

import android.app.Application
import androidx.room.Room
import app.quickcue.ai.ClaudeClient
import app.quickcue.ai.GeminiClient
import app.quickcue.ai.UsageMeter
import app.quickcue.audio.AutoStop
import app.quickcue.audio.DeviceFolder
import app.quickcue.audio.Listener
import app.quickcue.audio.MicService
import app.quickcue.audio.RecordingSaver
import app.quickcue.data.Pace
import app.quickcue.data.Prefs
import app.quickcue.data.QuickCueDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class QuickCueApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var prefs: Prefs
        private set
    lateinit var db: QuickCueDb
        private set
    lateinit var claude: ClaudeClient
        private set
    lateinit var engine: MeetingEngine
        private set
    lateinit var gemini: GeminiClient
        private set
    lateinit var listener: Listener
        private set
    lateinit var recordings: RecordingSaver
        internal set   // tests swap in a stand-in folder; a phone's shared storage can't be faked faithfully

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        db = Room.databaseBuilder(this, QuickCueDb::class.java, "quickcue.db")
            .addMigrations(*QuickCueDb.MIGRATIONS)
            .build()
        val meter = UsageMeter(db.dao())
        claude = ClaudeClient(keyProvider = { prefs.claudeKey() }, onUsage = meter::record)
        engine = MeetingEngine(
            dao = db.dao(),
            provider = claude,
            model = { job -> prefs.settings.first().claudeModelFor(job) },
            scope = scope,
            smartSpeakers = { prefs.settings.first().smartSpeakers },
        )
        gemini = GeminiClient(
            keyProvider = { prefs.geminiKey() },
            model = { prefs.settings.first().geminiModel },
            thinkingLevel = { prefs.settings.first().geminiThinking },
            onUsage = meter::record,
        )
        listener = Listener(
            context = this,
            dao = db.dao(),
            engine = engine,
            transcriber = gemini,
            chunkSeconds = { prefs.settings.first().chunkSeconds },
            scope = scope,
            autoStop = {
                val s = prefs.settings.first()
                AutoStop(silenceMs = s.autoStopSilenceMin * 60_000L, maxMs = s.autoStopMaxMin * 60_000L)
            },
        )
        recordings = RecordingSaver(
            dao = db.dao(),
            settings = { prefs.settings.first() },
            cacheDir = cacheDir,
            folder = { s -> DeviceFolder(this, s.recordingFolderUri, s.recordingFolderLabel) },
        )
        listener.onAutoStop = { sessionId, reason ->
            autoStopped.value = sessionId to reason
            finishMeeting(sessionId)
            MicService.notifyStopped(this, "QuickCue stopped listening $reason. Your meeting is saved.")
        }
    }

    /**
     * Changes a running meeting's pace: what the AI does from here on, and how the recorder cuts
     * the audio. The recording itself carries on untouched.
     */
    suspend fun setPace(sessionId: Long, pace: String) {
        engine.setPace(sessionId, pace)
        listener.setPace(sessionId, pace)
    }

    /**
     * Before the AI is asked something in an on-demand meeting, the audio recorded so far is
     * transcribed, so the answer covers the last minute as well. A Live meeting is already current
     * to within one piece and is not held up.
     */
    suspend fun catchUp(sessionId: Long) {
        val pace = Pace.normalize(db.dao().sessionOnce(sessionId)?.pace.orEmpty())
        if (pace == Pace.ON_DEMAND) listener.catchUp(sessionId)
    }

    /** The meeting that was ended automatically, and why, so its summary can say so. */
    val autoStopped = MutableStateFlow<Pair<Long, String>?>(null)

    /**
     * Ends a meeting: closes the microphone, waits for the last audio to be transcribed, does the
     * final ledger check and marks the meeting complete. Then the recording is copied to the user's
     * folder, on its own so a long copy never holds up the summary. Safe to call from anywhere, once.
     */
    suspend fun finishMeeting(sessionId: Long) {
        if (listener.state.value.sessionId == sessionId) listener.stop()
        engine.finish(sessionId)
        scope.launch { recordings.autoSave(sessionId) }
    }
}
