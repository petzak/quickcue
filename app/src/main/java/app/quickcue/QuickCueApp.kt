package app.quickcue

import android.app.Application
import androidx.room.Room
import app.quickcue.ai.ClaudeClient
import app.quickcue.ai.GeminiClient
import app.quickcue.ai.UsageMeter
import app.quickcue.audio.AutoStop
import app.quickcue.audio.Listener
import app.quickcue.audio.MicService
import app.quickcue.data.Prefs
import app.quickcue.data.QuickCueDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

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

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        db = Room.databaseBuilder(this, QuickCueDb::class.java, "quickcue.db")
            .addMigrations(QuickCueDb.MIGRATION_1_2, QuickCueDb.MIGRATION_2_3)
            .build()
        val meter = UsageMeter(db.dao())
        claude = ClaudeClient(keyProvider = { prefs.claudeKey() }, onUsage = meter::record)
        engine = MeetingEngine(
            dao = db.dao(),
            provider = claude,
            model = { prefs.settings.first().claudeModel },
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
        listener.onAutoStop = { sessionId, reason ->
            autoStopped.value = sessionId to reason
            finishMeeting(sessionId)
            MicService.notifyStopped(this, "QuickCue stopped listening $reason. Your meeting is saved.")
        }
    }

    /** The meeting that was ended automatically, and why, so its summary can say so. */
    val autoStopped = MutableStateFlow<Pair<Long, String>?>(null)

    /**
     * Ends a meeting: closes the microphone, waits for the last audio to be transcribed, does the
     * final ledger check and marks the meeting complete. Safe to call from anywhere, once.
     */
    suspend fun finishMeeting(sessionId: Long) {
        if (listener.state.value.sessionId == sessionId) listener.stop()
        engine.finish(sessionId)
    }
}
