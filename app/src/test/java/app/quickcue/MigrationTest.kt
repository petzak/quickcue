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
            .addMigrations(QuickCueDb.MIGRATION_1_2).allowMainThreadQueries().build()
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
}
