package app.quickcue.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

// Enum-like values are stored as plain strings so a later app version can add values
// without a schema migration.

object Vibe {
    /** Work on one project: the user's own deliverables, scope, owners and dates. */
    const val PROJECT_DELIVERY = "PROJECT_DELIVERY"
    /** Any other work conversation: team and status meetings, one-on-ones, trainings, all-hands. */
    const val PROFESSIONAL = "PROFESSIONAL"
    /** Not a work meeting: a casual conversation, or the user thinking out loud alone. */
    const val PERSONAL = "PERSONAL"
    /** No type picked, which is the default and what Quick start uses: the AI works it out from what is said. */
    const val AUTO = "AUTO"

    // Types from earlier versions. Meetings saved with them now read as Professional.
    const val EXEC_VISIBILITY = "EXEC_VISIBILITY"
    const val DYNAMIC_1ON1 = "DYNAMIC_1ON1"
    const val TEAM = "TEAM"
    const val GROUP = "GROUP"

    /** The types the user can pick, before or during a meeting. Picking none means AUTO. */
    val all = listOf(PROJECT_DELIVERY, PROFESSIONAL, PERSONAL)

    /** Folds the types of earlier versions into today's three (or AUTO). */
    fun normalize(v: String) = when (v) {
        PROJECT_DELIVERY, PERSONAL, AUTO -> v
        else -> PROFESSIONAL
    }
    fun label(v: String) = when (normalize(v)) {
        PROJECT_DELIVERY -> "Project"
        PERSONAL -> "Personal"
        AUTO -> "Auto"
        else -> "Professional"
    }
    /** One line under the chips saying what the type is for. */
    fun blurb(v: String) = when (normalize(v)) {
        AUTO -> "Nothing picked: QuickCue works out what kind of conversation it is as it goes. You can switch during the meeting."
        PROJECT_DELIVERY -> "Work on a specific project: your deliverables, scope, owners, dates and what is blocked."
        PERSONAL -> "A note to self, thinking out loud, or a conversation outside work. Leaves your About Me out."
        else -> "Any other work conversation: team and status meetings, 1:1s, trainings. Follows your brief and talking points."
    }
}

/**
 * How much of the AI runs while a meeting is recorded. Stored on the session as pace, and
 * switchable while the meeting runs. The recording itself is the same at every pace.
 */
object Pace {
    /** Transcribes as it goes, and Claude updates the cues after every piece of audio. */
    const val LIVE = "LIVE"
    /** Transcribes in longer pieces. Claude runs only when the user asks, and once at the end. */
    const val ON_DEMAND = "ON_DEMAND"
    /** Only the recording. Nothing is sent to Gemini or Claude. */
    const val RECORD_ONLY = "RECORD_ONLY"

    val all = listOf(LIVE, ON_DEMAND, RECORD_ONLY)

    fun normalize(p: String) = if (p in all) p else LIVE
    fun label(p: String) = when (normalize(p)) {
        ON_DEMAND -> "On demand"
        RECORD_ONLY -> "Record only"
        else -> "Live"
    }
    /** For the narrow bar at the top of a running meeting. */
    fun code(p: String) = when (normalize(p)) {
        ON_DEMAND -> "ON DEMAND"
        RECORD_ONLY -> "REC ONLY"
        else -> "LIVE"
    }
    fun blurb(p: String) = when (normalize(p)) {
        ON_DEMAND -> "Records and transcribes in longer pieces. Claude runs only when you tap refresh or ask in Chat, and once to wrap up at Finish. A fraction of the cost of Live."
        RECORD_ONLY -> "Just the recording and its copy in your folder. Nothing is sent to Gemini or Claude, so there is no transcript and no cost."
        else -> "Cues update after every piece of audio. The most help and the most Claude requests."
    }
    /** A note to self rarely needs live cues; a meeting usually does. The user can change it before or after starting. */
    fun defaultFor(vibe: String) = if (Vibe.normalize(vibe) == Vibe.PERSONAL) ON_DEMAND else LIVE
}

object SessionStatus {
    const val ACTIVE = "ACTIVE"
    const val COMPLETED = "COMPLETED"
}

object LedgerCategory {
    const val DECISION = "DECISION"
    const val MY_PROMISE = "MY_PROMISE"
    const val OTHERS_PROMISE = "OTHERS_PROMISE"
    val all = listOf(DECISION, MY_PROMISE, OTHERS_PROMISE)
    /** Section titles. A personal session has no meeting-room promises, so it gets plainer ones. */
    fun label(c: String, vibe: String = "") = when (c) {
        DECISION -> if (vibe == Vibe.PERSONAL) "Where I Landed" else "Decisions Made"
        MY_PROMISE -> if (vibe == Vibe.PERSONAL) "My To-Dos" else "What I Promised"
        else -> if (vibe == Vibe.PERSONAL) "What Others Will Do" else "What Others Promised Me"
    }
}

object SignalType {
    const val ASK_NEXT = "ASK_NEXT"
    const val WATCH_OUT = "WATCH_OUT"
}

@Entity
data class AboutMeProfile(
    @PrimaryKey val id: Int = 1,
    val role: String = "",
    val activeProjects: String = "",
    val managerAndStakeholders: String = "",
    val personalGoals: String = "",
    val redLines: String = "",
    val rawMarkdown: String = "",
    val updatedAt: Long = 0,
) {
    val isEmpty: Boolean
        get() = listOf(role, activeProjects, managerAndStakeholders, personalGoals, redLines, rawMarkdown)
            .all { it.isBlank() }
}

@Entity
data class MeetingSession(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val vibe: String,
    val briefMarkdown: String,
    val providerUsed: String,
    val captureMode: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val audioFilePath: String? = null,
    val status: String = SessionStatus.ACTIVE,
    /** The name the user gave the recording, without an extension. Empty until they name it. */
    @ColumnInfo(defaultValue = "") val recordingName: String = "",
    /** Where the copy for the user went, such as "Recordings/QuickCue/2026-05-04_1530.m4a". Empty when not copied yet. */
    @ColumnInfo(defaultValue = "") val recordingSavedAs: String = "",
    /** One of [Pace]. Meetings from before paces existed read as Live, which is how they ran. */
    @ColumnInfo(defaultValue = "LIVE") val pace: String = Pace.LIVE,
)

@Entity(indices = [Index("sessionId"), Index(value = ["sessionId", "stableKey"], unique = true)])
data class LiveTruthItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val stableKey: String,
    val category: String,
    val text: String,
    val previousText: String? = null,
    val owner: String = "",
    val dueDate: String = "",
    val isCompleted: Boolean = false,
    val updatedAt: Long,
)

@Entity(indices = [Index("sessionId")])
data class SignalItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val type: String,
    val title: String,
    val detail: String = "",
    val suggestedCounter: String = "",
    val isDismissed: Boolean = false,
    val createdAt: Long,
    /** For a Watch Out the AI took off the screen because the meeting settled it: how, in a few words. */
    @ColumnInfo(defaultValue = "") val resolvedHow: String = "",
)

/** Tokens one model used for one meeting, added up from the counts each API response reports. */
@Entity(primaryKeys = ["sessionId", "provider", "model"])
data class ApiUsage(
    val sessionId: Long,
    val provider: String,
    val model: String,
    val calls: Int = 0,
    /** Input billed at the normal rate (for Claude this excludes cached input). */
    val inputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    /** Everything billed as output, including thinking. */
    val outputTokens: Long = 0,
)

@Entity(indices = [Index("sessionId")])
data class TranscriptSegment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val text: String,
    val source: String = "NOTE",
    val createdAt: Long,
    /** False until an AI sync that included this segment has succeeded. */
    val isSynced: Boolean = false,
    /** True once the user has set this line's speaker by hand; automatic fixes then leave it alone. */
    @ColumnInfo(defaultValue = "0") val speakerLocked: Boolean = false,
)

@Entity(indices = [Index("sessionId")])
data class PrivateQaEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val question: String,
    val answer: String,
    val createdAt: Long,
    /** A note to self the user asked to keep, in their words. Empty for ordinary questions. */
    @ColumnInfo(defaultValue = "") val savedNote: String = "",
)

@Dao
interface QuickCueDao {
    // About me
    @Query("SELECT * FROM AboutMeProfile WHERE id = 1")
    fun aboutMe(): Flow<AboutMeProfile?>

    @Query("SELECT * FROM AboutMeProfile WHERE id = 1")
    suspend fun aboutMeOnce(): AboutMeProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAboutMe(profile: AboutMeProfile)

    // Sessions
    @Insert
    suspend fun insertSession(session: MeetingSession): Long

    @Update
    suspend fun updateSession(session: MeetingSession)

    @Query("SELECT * FROM MeetingSession WHERE id = :id")
    fun session(id: Long): Flow<MeetingSession?>

    @Query("SELECT * FROM MeetingSession WHERE id = :id")
    suspend fun sessionOnce(id: Long): MeetingSession?

    @Query("SELECT * FROM MeetingSession WHERE status = 'ACTIVE' ORDER BY startedAt DESC LIMIT 1")
    fun activeSession(): Flow<MeetingSession?>

    @Query("SELECT * FROM MeetingSession WHERE status = 'COMPLETED' ORDER BY startedAt DESC LIMIT :limit")
    fun recentSessions(limit: Int): Flow<List<MeetingSession>>

    @Query("SELECT COUNT(*) FROM MeetingSession WHERE status = 'COMPLETED'")
    fun completedCount(): Flow<Int>

    // Single-column updates, so they can never undo a change made to the rest of the row meanwhile.
    @Query("UPDATE MeetingSession SET recordingName = :name WHERE id = :id")
    suspend fun setRecordingName(id: Long, name: String)

    @Query("UPDATE MeetingSession SET recordingName = :name, recordingSavedAs = :savedAs WHERE id = :id")
    suspend fun setRecordingSaved(id: Long, name: String, savedAs: String)

    @Query("UPDATE MeetingSession SET pace = :pace WHERE id = :id")
    suspend fun setPace(id: Long, pace: String)

    // Ledger
    @Query("SELECT * FROM LiveTruthItem WHERE sessionId = :sessionId ORDER BY id")
    fun ledger(sessionId: Long): Flow<List<LiveTruthItem>>

    @Query("SELECT * FROM LiveTruthItem WHERE sessionId = :sessionId ORDER BY id")
    suspend fun ledgerOnce(sessionId: Long): List<LiveTruthItem>

    @Insert
    suspend fun insertLedger(item: LiveTruthItem): Long

    @Update
    suspend fun updateLedger(item: LiveTruthItem)

    @Query("DELETE FROM LiveTruthItem WHERE id = :id")
    suspend fun deleteLedger(id: Long)

    // Signals
    @Query("SELECT * FROM SignalItem WHERE sessionId = :sessionId ORDER BY id")
    fun signals(sessionId: Long): Flow<List<SignalItem>>

    @Query("SELECT * FROM SignalItem WHERE sessionId = :sessionId ORDER BY id")
    suspend fun signalsOnce(sessionId: Long): List<SignalItem>

    @Insert
    suspend fun insertSignal(item: SignalItem): Long

    @Query("UPDATE SignalItem SET isDismissed = 1 WHERE id = :id")
    suspend fun dismissSignal(id: Long)

    @Query("UPDATE SignalItem SET isDismissed = 1, resolvedHow = :how WHERE id = :id")
    suspend fun resolveSignal(id: Long, how: String)

    @Query("DELETE FROM SignalItem WHERE id IN (:ids)")
    suspend fun deleteSignals(ids: List<Long>)

    // Transcript
    @Query("SELECT * FROM TranscriptSegment WHERE sessionId = :sessionId ORDER BY id")
    fun transcript(sessionId: Long): Flow<List<TranscriptSegment>>

    @Query("SELECT * FROM TranscriptSegment WHERE sessionId = :sessionId ORDER BY id")
    suspend fun transcriptOnce(sessionId: Long): List<TranscriptSegment>

    @Insert
    suspend fun insertSegment(segment: TranscriptSegment): Long

    @Query("UPDATE TranscriptSegment SET text = :text WHERE id = :id")
    suspend fun updateSegmentText(id: Long, text: String)

    @Query("UPDATE TranscriptSegment SET text = :text, speakerLocked = :locked WHERE id = :id")
    suspend fun updateSegmentSpeaker(id: Long, text: String, locked: Boolean)

    @Query("UPDATE TranscriptSegment SET isSynced = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<Long>)

    // Private Q&A
    @Query("SELECT * FROM PrivateQaEntry WHERE sessionId = :sessionId ORDER BY id")
    fun qa(sessionId: Long): Flow<List<PrivateQaEntry>>

    @Query("SELECT * FROM PrivateQaEntry WHERE sessionId = :sessionId ORDER BY id")
    suspend fun qaOnce(sessionId: Long): List<PrivateQaEntry>

    @Insert
    suspend fun insertQa(entry: PrivateQaEntry): Long

    // API usage
    @Query("SELECT * FROM ApiUsage WHERE sessionId = :sessionId ORDER BY provider, model")
    fun usage(sessionId: Long): Flow<List<ApiUsage>>

    @Query("SELECT * FROM ApiUsage WHERE sessionId = :sessionId ORDER BY provider, model")
    suspend fun usageOnce(sessionId: Long): List<ApiUsage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveUsage(row: ApiUsage)
}

@Database(
    entities = [
        AboutMeProfile::class, MeetingSession::class, LiveTruthItem::class,
        SignalItem::class, TranscriptSegment::class, PrivateQaEntry::class, ApiUsage::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class QuickCueDb : RoomDatabase() {
    abstract fun dao(): QuickCueDao

    companion object {
        /** Adds the speaker lock and saved notes without touching existing meetings. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE TranscriptSegment ADD COLUMN speakerLocked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE PrivateQaEntry ADD COLUMN savedNote TEXT NOT NULL DEFAULT ''")
            }
        }

        /** Adds how a Watch Out was settled and the per-meeting API usage table. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE SignalItem ADD COLUMN resolvedHow TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS ApiUsage (sessionId INTEGER NOT NULL, provider TEXT NOT NULL, model TEXT NOT NULL, " +
                        "calls INTEGER NOT NULL, inputTokens INTEGER NOT NULL, cacheReadTokens INTEGER NOT NULL, " +
                        "cacheWriteTokens INTEGER NOT NULL, outputTokens INTEGER NOT NULL, PRIMARY KEY(sessionId, provider, model))"
                )
            }
        }

        /** Adds the recording's name and where its copy was saved. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE MeetingSession ADD COLUMN recordingName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE MeetingSession ADD COLUMN recordingSavedAs TEXT NOT NULL DEFAULT ''")
            }
        }

        /** Adds the pace. Every earlier meeting ran Live. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE MeetingSession ADD COLUMN pace TEXT NOT NULL DEFAULT 'LIVE'")
            }
        }

        val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
    }
}
