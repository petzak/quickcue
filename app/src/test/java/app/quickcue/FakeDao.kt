package app.quickcue

import app.quickcue.data.AboutMeProfile
import app.quickcue.data.ApiUsage
import app.quickcue.data.LiveTruthItem
import app.quickcue.data.MeetingSession
import app.quickcue.data.PrivateQaEntry
import app.quickcue.data.QuickCueDao
import app.quickcue.data.SignalItem
import app.quickcue.data.TranscriptSegment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** In-memory stand-in for the database, for engine tests. */
class FakeDao : QuickCueDao {
    var about: AboutMeProfile? = null
    val sessions = mutableListOf<MeetingSession>()
    val ledger = mutableListOf<LiveTruthItem>()
    val signals = mutableListOf<SignalItem>()
    val segments = mutableListOf<TranscriptSegment>()
    val qa = mutableListOf<PrivateQaEntry>()
    private var nextId = 1L

    override fun aboutMe(): Flow<AboutMeProfile?> = emptyFlow()
    override suspend fun aboutMeOnce() = about
    override suspend fun saveAboutMe(profile: AboutMeProfile) { about = profile }

    override suspend fun insertSession(session: MeetingSession): Long {
        val id = nextId++; sessions += session.copy(id = id); return id
    }
    override suspend fun updateSession(session: MeetingSession) {
        sessions.replaceAll { if (it.id == session.id) session else it }
    }
    override fun session(id: Long): Flow<MeetingSession?> = emptyFlow()
    override suspend fun sessionOnce(id: Long) = sessions.find { it.id == id }
    override fun activeSession(): Flow<MeetingSession?> = emptyFlow()
    override fun recentSessions(limit: Int): Flow<List<MeetingSession>> = emptyFlow()
    override fun completedCount(): Flow<Int> = emptyFlow()
    override suspend fun setRecordingName(id: Long, name: String) {
        sessions.replaceAll { if (it.id == id) it.copy(recordingName = name) else it }
    }
    override suspend fun setPace(id: Long, pace: String) {
        sessions.replaceAll { if (it.id == id) it.copy(pace = pace) else it }
    }
    override suspend fun setRecordingSaved(id: Long, name: String, savedAs: String) {
        sessions.replaceAll { if (it.id == id) it.copy(recordingName = name, recordingSavedAs = savedAs) else it }
    }

    override fun ledger(sessionId: Long): Flow<List<LiveTruthItem>> = emptyFlow()
    override suspend fun ledgerOnce(sessionId: Long) = ledger.filter { it.sessionId == sessionId }
    override suspend fun insertLedger(item: LiveTruthItem): Long {
        check(ledger.none { it.sessionId == item.sessionId && it.stableKey == item.stableKey }) { "duplicate key" }
        val id = nextId++; ledger += item.copy(id = id); return id
    }
    override suspend fun updateLedger(item: LiveTruthItem) { ledger.replaceAll { if (it.id == item.id) item else it } }
    override suspend fun deleteLedger(id: Long) { ledger.removeAll { it.id == id } }

    override fun signals(sessionId: Long): Flow<List<SignalItem>> = emptyFlow()
    override suspend fun signalsOnce(sessionId: Long) = signals.filter { it.sessionId == sessionId }
    override suspend fun insertSignal(item: SignalItem): Long {
        val id = nextId++; signals += item.copy(id = id); return id
    }
    override suspend fun dismissSignal(id: Long) {
        signals.replaceAll { if (it.id == id) it.copy(isDismissed = true) else it }
    }
    override suspend fun resolveSignal(id: Long, how: String) {
        signals.replaceAll { if (it.id == id) it.copy(isDismissed = true, resolvedHow = how) else it }
    }
    override suspend fun deleteSignals(ids: List<Long>) { signals.removeAll { it.id in ids } }

    override fun transcript(sessionId: Long): Flow<List<TranscriptSegment>> = emptyFlow()
    override suspend fun transcriptOnce(sessionId: Long) = segments.filter { it.sessionId == sessionId }
    override suspend fun insertSegment(segment: TranscriptSegment): Long {
        val id = nextId++; segments += segment.copy(id = id); return id
    }
    override suspend fun updateSegmentText(id: Long, text: String) {
        segments.replaceAll { if (it.id == id) it.copy(text = text) else it }
    }
    override suspend fun updateSegmentSpeaker(id: Long, text: String, locked: Boolean) {
        segments.replaceAll { if (it.id == id) it.copy(text = text, speakerLocked = locked) else it }
    }
    override suspend fun markSynced(ids: List<Long>) {
        segments.replaceAll { if (it.id in ids) it.copy(isSynced = true) else it }
    }

    override fun qa(sessionId: Long): Flow<List<PrivateQaEntry>> = emptyFlow()
    override suspend fun qaOnce(sessionId: Long) = qa.filter { it.sessionId == sessionId }
    override suspend fun insertQa(entry: PrivateQaEntry): Long {
        val id = nextId++; qa += entry.copy(id = id); return id
    }

    val usage = mutableListOf<ApiUsage>()
    override fun usage(sessionId: Long): Flow<List<ApiUsage>> = emptyFlow()
    override suspend fun usageOnce(sessionId: Long) = usage.filter { it.sessionId == sessionId }
    override suspend fun saveUsage(row: ApiUsage) {
        usage.removeAll { it.sessionId == row.sessionId && it.provider == row.provider && it.model == row.model }
        usage += row
    }
}
