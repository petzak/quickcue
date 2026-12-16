package app.quickcue

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.quickcue.data.QuickCueDb
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Builds a database exactly as the previous app version (schema 1) left it on a phone, with a
 * meeting in it, then opens it with this version. The meeting must survive the upgrade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aVersion1DatabaseOpensWithItsMeetingsIntact() {
        val name = "migration-test.db"
        context.deleteDatabase(name)
        val schema = Json.parseToJsonElement(File("schemas/app.quickcue.data.QuickCueDb/1.json").readText())
            .jsonObject["database"]!!.jsonObject
        val old = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        schema["entities"]!!.jsonArray.map { it.jsonObject }.forEach { entity ->
            val table = entity["tableName"]!!.jsonPrimitive.content
            old.execSQL(entity["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray?.forEach {
                old.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema["setupQueries"]!!.jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
        old.execSQL("INSERT INTO MeetingSession (id, title, vibe, briefMarkdown, providerUsed, captureMode, startedAt, status) VALUES (7, 'Old meeting', 'PROJECT_DELIVERY', 'brief', 'CLAUDE', 'CHUNK', 1, 'COMPLETED')")
        old.execSQL("INSERT INTO TranscriptSegment (id, sessionId, text, source, createdAt, isSynced) VALUES (1, 7, 'Dana: Hello.', 'AUDIO', 2, 1)")
        old.execSQL("INSERT INTO PrivateQaEntry (id, sessionId, question, answer, createdAt) VALUES (1, 7, 'Q?', 'A.', 3)")
        old.version = 1
        old.close()

        // Room checks the upgraded tables against what this version expects and throws on any mismatch.
        val db = Room.databaseBuilder(context, QuickCueDb::class.java, name)
            .addMigrations(*QuickCueDb.MIGRATIONS).allowMainThreadQueries().build()
        try {
            runBlocking {
                val dao = db.dao()
                assertEquals("Old meeting", dao.sessionOnce(7)!!.title)
                val line = dao.transcriptOnce(7).single()
                assertEquals("Dana: Hello.", line.text)
                assertFalse(line.speakerLocked)
                assertEquals("", dao.qaOnce(7).single().savedNote)
                // And the new columns work on old rows.
                dao.updateSegmentSpeaker(line.id, "Sam: Hello.", locked = true)
                assertEquals(true, dao.transcriptOnce(7).single().speakerLocked)
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun aVersion2DatabaseGainsSettledAlertsAndApiUsage() {
        val name = "migration-test-2.db"
        context.deleteDatabase(name)
        val schema = Json.parseToJsonElement(File("schemas/app.quickcue.data.QuickCueDb/2.json").readText())
            .jsonObject["database"]!!.jsonObject
        val old = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        schema["entities"]!!.jsonArray.map { it.jsonObject }.forEach { entity ->
            val table = entity["tableName"]!!.jsonPrimitive.content
            old.execSQL(entity["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray?.forEach {
                old.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema["setupQueries"]!!.jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
        old.execSQL("INSERT INTO MeetingSession (id, title, vibe, briefMarkdown, providerUsed, captureMode, startedAt, status) VALUES (7, 'Old meeting', 'TEAM', 'brief', 'CLAUDE', 'CHUNK', 1, 'COMPLETED')")
        old.execSQL("INSERT INTO SignalItem (id, sessionId, type, title, detail, suggestedCounter, isDismissed, createdAt) VALUES (3, 7, 'WATCH_OUT', 'Date slipping', 'd', 'c', 0, 2)")
        old.version = 2
        old.close()

        val db = Room.databaseBuilder(context, QuickCueDb::class.java, name)
            .addMigrations(*QuickCueDb.MIGRATIONS).allowMainThreadQueries().build()
        try {
            runBlocking {
                val dao = db.dao()
                // A meeting saved under an old type keeps its row and now reads as Professional.
                assertEquals("Professional", app.quickcue.data.Vibe.label(dao.sessionOnce(7)!!.vibe))
                assertEquals("", dao.signalsOnce(7).single().resolvedHow)
                dao.resolveSignal(3, "Dana confirmed May 30")
                val alert = dao.signalsOnce(7).single()
                assertEquals("Dana confirmed May 30", alert.resolvedHow)
                assertEquals(true, alert.isDismissed)
                assertEquals(emptyList<app.quickcue.data.ApiUsage>(), dao.usageOnce(7))
                dao.saveUsage(app.quickcue.data.ApiUsage(7, "Claude", "claude-opus-5-5", calls = 1, inputTokens = 10, outputTokens = 2))
                dao.saveUsage(app.quickcue.data.ApiUsage(7, "Claude", "claude-opus-5-5", calls = 2, inputTokens = 20, outputTokens = 4))
                assertEquals(2, dao.usageOnce(7).single().calls)
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun aVersion3DatabaseKeepsItsRecordingAndGainsTheNameColumns() {
        val name = "migration-test-3.db"
        context.deleteDatabase(name)
        val schema = Json.parseToJsonElement(File("schemas/app.quickcue.data.QuickCueDb/3.json").readText())
            .jsonObject["database"]!!.jsonObject
        val old = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        schema["entities"]!!.jsonArray.map { it.jsonObject }.forEach { entity ->
            val table = entity["tableName"]!!.jsonPrimitive.content
            old.execSQL(entity["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray?.forEach {
                old.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema["setupQueries"]!!.jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
        // A meeting recorded on 0.3.3, before recordings could be named or copied out.
        old.execSQL("INSERT INTO MeetingSession (id, title, vibe, briefMarkdown, providerUsed, captureMode, startedAt, endedAt, status, audioFilePath) VALUES (7, 'Old meeting', 'PROJECT', 'brief', 'CLAUDE', 'CHUNK', 1, 9, 'COMPLETED', '/data/recordings/meeting_7.wav')")
        old.version = 3
        old.close()

        val db = Room.databaseBuilder(context, QuickCueDb::class.java, name)
            .addMigrations(*QuickCueDb.MIGRATIONS).allowMainThreadQueries().build()
        try {
            runBlocking {
                val dao = db.dao()
                val before = dao.sessionOnce(7)!!
                assertEquals("/data/recordings/meeting_7.wav", before.audioFilePath)
                assertEquals("", before.recordingName)
                assertEquals("", before.recordingSavedAs)
                dao.setRecordingName(7, "2026-05-04_1530_Launch")
                assertEquals("2026-05-04_1530_Launch", dao.sessionOnce(7)!!.recordingName)
                dao.setRecordingSaved(7, "Launch", "Recordings/QuickCue/Launch.m4a")
                val after = dao.sessionOnce(7)!!
                assertEquals("Launch", after.recordingName)
                assertEquals("Recordings/QuickCue/Launch.m4a", after.recordingSavedAs)
                // Nothing else on the row moved.
                assertEquals(before.copy(recordingName = "Launch", recordingSavedAs = "Recordings/QuickCue/Launch.m4a"), after)
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun aVersion4DatabaseGainsThePaceAndItsMeetingsReadAsLive() {
        val name = "migration-test-4.db"
        context.deleteDatabase(name)
        val schema = Json.parseToJsonElement(File("schemas/app.quickcue.data.QuickCueDb/4.json").readText())
            .jsonObject["database"]!!.jsonObject
        val old = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        schema["entities"]!!.jsonArray.map { it.jsonObject }.forEach { entity ->
            val table = entity["tableName"]!!.jsonPrimitive.content
            old.execSQL(entity["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray?.forEach {
                old.execSQL(it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema["setupQueries"]!!.jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
        // A meeting recorded and copied out on 0.4.0, before paces existed.
        old.execSQL("INSERT INTO MeetingSession (id, title, vibe, briefMarkdown, providerUsed, captureMode, startedAt, endedAt, status, audioFilePath, recordingName, recordingSavedAs) VALUES (7, 'Old meeting', 'PROJECT_DELIVERY', 'brief', 'CLAUDE', 'CHUNK', 1, 9, 'COMPLETED', '/data/recordings/meeting_7.wav', 'Launch', 'Recordings/QuickCue/Launch.m4a')")
        old.version = 4
        old.close()

        val db = Room.databaseBuilder(context, QuickCueDb::class.java, name)
            .addMigrations(*QuickCueDb.MIGRATIONS).allowMainThreadQueries().build()
        try {
            runBlocking {
                val dao = db.dao()
                val before = dao.sessionOnce(7)!!
                assertEquals(app.quickcue.data.Pace.LIVE, before.pace)            // every earlier meeting ran Live
                assertEquals("Recordings/QuickCue/Launch.m4a", before.recordingSavedAs)
                dao.setPace(7, app.quickcue.data.Pace.ON_DEMAND)
                // Only the pace moved.
                assertEquals(before.copy(pace = app.quickcue.data.Pace.ON_DEMAND), dao.sessionOnce(7)!!)
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
