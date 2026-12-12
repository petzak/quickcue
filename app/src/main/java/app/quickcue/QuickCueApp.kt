package app.quickcue

import android.app.Application
import androidx.room.Room
import app.quickcue.ai.ClaudeClient
import app.quickcue.data.Prefs
import app.quickcue.data.QuickCueDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        db = Room.databaseBuilder(this, QuickCueDb::class.java, "quickcue.db").build()
        claude = ClaudeClient(keyProvider = { prefs.claudeKey() })
        engine = MeetingEngine(
            dao = db.dao(),
            provider = claude,
            model = { prefs.settings.first().claudeModel },
            scope = scope,
        )
    }
}
