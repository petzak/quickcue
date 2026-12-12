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
    const val EXEC_VISIBILITY = "EXEC_VISIBILITY"
    const val PROJECT_DELIVERY = "PROJECT_DELIVERY"
    const val DYNAMIC_1ON1 = "DYNAMIC_1ON1"
    /** Not a work meeting: a casual conversation, or the user thinking out loud alone. */
    const val PERSONAL = "PERSONAL"
    /** Status, department and touch-base meetings: how the team works, not one project. */
    const val TEAM = "TEAM"
    /** A training, all-hands or other large session where the user mostly listens. */
    const val GROUP = "GROUP"
    /** No type picked, which is the default and what Quick start uses: the AI works it out from what is said. */
    const val AUTO = "AUTO"

    /** The types offered when starting. EXEC_VISIBILITY is kept only so older meetings still read correctly. */
    val all = listOf(AUTO, PROJECT_DELIVERY, TEAM, GROUP, DYNAMIC_1ON1, PERSONAL)
    fun label(v: String) = when (v) {
        EXEC_VISIBILITY -> "Exec Visibility"
        PROJECT_DELIVERY -> "Project"
        TEAM -> "Team"
        GROUP -> "Group"
        PERSONAL -> "Personal"
        AUTO -> "Auto"
        else -> "1:1"
    }
    /** One line under the chips saying what the type is for. */
    fun blurb(v: String) = when (v) {
        AUTO -> "No need to choose. QuickCue works out what kind of conversation it is as it goes."
        PROJECT_DELIVERY -> "Work on a specific project: scope, owners, dates and what is blocked."
        TEAM -> "Status, department and touch-base meetings: how the team works, not one project."
        GROUP -> "Trainings, all-hands and large sessions where you mostly listen. Keeps takeaways and your to-dos."
        PERSONAL -> "A note to self, thinking out loud, or a conversation outside work. Keeps where you landed and your to-dos."
        else -> "You and one other person: what they really think and what they expect of you."
    }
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
        DECISION -> when (vibe) { Vibe.PERSONAL -> "Where I Landed"; Vibe.GROUP -> "Key Takeaways"; else -> "Decisions Made" }
        MY_PROMISE -> if (vibe == Vibe.PERSONAL || vibe == Vibe.GROUP) "My To-Dos" else "What I Promised"
        else -> when (vibe) { Vibe.PERSONAL -> "What Others Will Do"; Vibe.GROUP -> "What They Will Provide"; else -> "What Others Promised Me" }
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
}

@Database(
    entities = [
        AboutMeProfile::class, MeetingSession::class, LiveTruthItem::class,
        SignalItem::class, TranscriptSegment::class, PrivateQaEntry::class,
    ],
    version = 2,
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
    }
}
