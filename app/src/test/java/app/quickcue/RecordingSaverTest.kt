package app.quickcue

import android.app.Application
import app.quickcue.audio.FolderNeeded
import app.quickcue.audio.FolderUnreachable
import app.quickcue.audio.Pcm
import app.quickcue.audio.RecordingFolder
import app.quickcue.audio.RecordingSaver
import app.quickcue.audio.SaveState
import app.quickcue.audio.Wav
import app.quickcue.data.CaptureMode
import app.quickcue.data.MeetingSession
import app.quickcue.data.Settings
import app.quickcue.data.Vibe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Copying a finished meeting's recording to the user's folder, with a stand-in folder and a
 * stand-in encoder. The real ones need a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingSaverTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dao = FakeDao()
    private var settings = Settings()

    private data class Put(val file: File, val name: String, val mime: String, val bytes: Int)
    private val puts = mutableListOf<Put>()
    private var folderError: Exception? = null
    private val folder = RecordingFolder { file, name, mime ->
        folderError?.let { throw it }
        puts += Put(file, name, mime, file.length().toInt())
        "Recordings/QuickCue/$name"
    }

    private var encodes = 0
    private var encoderWorks = true
    private val saver by lazy {
        RecordingSaver(
            dao = dao,
            settings = { settings },
            cacheDir = tmp.newFolder("cache"),
            folder = { folder },
            encode = { wav, out ->
                encodes++
                if (!encoderWorks) throw IOException("no encoder")
                out.writeBytes(ByteArray(64) { 7 })
                assertTrue(wav.exists())
            },
            io = Dispatchers.Unconfined,
        )
    }

    /** A finished meeting with [seconds] of recorded audio. */
    private fun meeting(
        seconds: Int = 10, brief: String = "", name: String = "", mode: String = CaptureMode.CHUNK, withFile: Boolean = true,
    ): Long = runBlocking {
        val id = dao.insertSession(
            MeetingSession(
                title = "Sync", vibe = Vibe.PROFESSIONAL, briefMarkdown = brief, providerUsed = "CLAUDE", captureMode = mode,
                startedAt = 1_777_908_600_000L, endedAt = 1_777_908_700_000L, status = "COMPLETED", recordingName = name,
            )
        )
        if (withFile) {
            val wav = File(tmp.root, "meeting_$id.wav")
            wav.writeBytes(Wav.wrap(ByteArray(seconds * Pcm.BYTES_PER_SECOND)))
            dao.updateSession(dao.sessionOnce(id)!!.copy(audioFilePath = wav.absolutePath))
        }
        id
    }

    private fun row(id: Long) = runBlocking { dao.sessionOnce(id)!! }

    @Test
    fun aFinishedMeetingIsCopiedOnceUnderTheNameTypedAtFinish() = runBlocking {
        val id = meeting(name = "Budget review")
        saver.autoSave(id)
        val put = puts.single()
        assertEquals("Budget review.m4a", put.name)
        assertEquals("audio/mp4", put.mime)
        assertEquals(64, put.bytes)                                    // the compressed file, not the WAV
        assertEquals("Recordings/QuickCue/Budget review.m4a", row(id).recordingSavedAs)
        assertEquals("Budget review", row(id).recordingName)
        assertNull(saver.state.value[id])
        // Ending it a second time (say the app restarts mid-finish) never makes a second copy.
        saver.autoSave(id)
        assertEquals(1, puts.size)
        // QuickCue's own recording is untouched.
        assertEquals(Wav.HEADER_BYTES + 10L * Pcm.BYTES_PER_SECOND, File(row(id).audioFilePath!!).length())
    }

    @Test
    fun withNoNameTypedTheBriefsFileNameOrTheStartTimeIsUsed() = runBlocking {
        val fromBrief = meeting(brief = "# Transcription Brief: Rollout sync\nFile name: 2026-05-04_1530_AB12_Rollout-Sync")
        saver.autoSave(fromBrief)
        assertEquals("2026-05-04_1530_AB12_Rollout-Sync.m4a", puts.last().name)
        // Auto-stop, or Finish tapped straight through: a timestamp name, like a voice memo.
        val plain = meeting()
        saver.autoSave(plain)
        assertTrue(puts.last().name, Regex("\\d{4}-\\d{2}-\\d{2}_\\d{4}\\.m4a").matches(puts.last().name))
        assertEquals(puts.last().name.removeSuffix(".m4a"), row(plain).recordingName)
    }

    @Test
    fun nothingIsCopiedWhenThereIsNothingWorthCopying() = runBlocking {
        saver.autoSave(meeting(seconds = 1))                            // a mis-tap
        saver.autoSave(meeting(mode = CaptureMode.SPEECH))              // live captions keep no recording
        saver.autoSave(meeting(withFile = false))
        saver.autoSave(999)                                             // no such meeting
        settings = settings.copy(autoCopyRecording = false)
        val off = meeting()
        saver.autoSave(off)
        assertEquals(emptyList<Put>(), puts)
        assertEquals(0, encodes)
        // Switched off only stops the automatic copy; the button still works.
        assertTrue(saver.save(off, "By hand"))
        assertEquals("By hand.m4a", puts.single().name)
    }

    @Test
    fun whenThePhoneCantCompressTheFullRecordingGoesInstead() = runBlocking {
        encoderWorks = false
        val id = meeting(name = "Standup")
        assertTrue(saver.save(id, "Standup"))
        val put = puts.single()
        assertEquals("Standup.wav", put.name)
        assertEquals("audio/x-wav", put.mime)
        assertEquals(Wav.HEADER_BYTES + 10 * Pcm.BYTES_PER_SECOND, put.bytes)
        assertEquals("Recordings/QuickCue/Standup.wav", row(id).recordingSavedAs)
        assertTrue(saver.state.value[id] is SaveState.Note)
        saver.clear(id)
        assertNull(saver.state.value[id])
    }

    @Test
    fun theOriginalWavCanBeChosenInSettings() = runBlocking {
        settings = settings.copy(recordingFormat = RecordingSaver.FORMAT_WAV)
        val id = meeting()
        assertTrue(saver.save(id, "Original"))
        assertEquals("Original.wav", puts.single().name)
        assertEquals(0, encodes)
        assertNull(saver.state.value[id])
    }

    @Test
    fun aFolderThatCantBeReachedSaysSoAndCanBeTriedAgain() = runBlocking {
        settings = settings.copy(recordingFolderUri = "content://tree/x", recordingFolderLabel = "SD card/Meetings")
        folderError = FolderUnreachable("SD card/Meetings")
        val id = meeting(name = "Review")
        saver.autoSave(id)
        val failed = saver.state.value[id] as SaveState.Failed
        assertTrue(failed.reason, failed.reason.startsWith("Couldn't reach SD card/Meetings."))
        assertEquals("", row(id).recordingSavedAs)                      // the summary keeps offering "Save to folder"

        folderError = SecurityException("denied")
        assertFalse(saver.save(id, "Review"))
        assertTrue((saver.state.value[id] as SaveState.Failed).reason.contains("no longer allowed to write to SD card/Meetings"))

        folderError = FolderNeeded()
        assertFalse(saver.save(id, "Review"))
        assertEquals("Pick a folder for recordings in Settings first.", (saver.state.value[id] as SaveState.Failed).reason)

        folderError = IOException("disk full")
        assertFalse(saver.save(id, "Review"))
        val other = (saver.state.value[id] as SaveState.Failed).reason
        assertTrue(other, other.contains("disk full") && other.contains("still safe inside QuickCue"))

        folderError = null
        assertTrue(saver.save(id, "Review"))
        assertEquals("Recordings/QuickCue/Review.m4a", row(id).recordingSavedAs)
        assertNull(saver.state.value[id])
        assertEquals(1, encodes)                                        // the compressed copy was made once and reused
    }

    @Test
    fun savingAgainUnderANewNameRenamesTheNextCopy() = runBlocking {
        val id = meeting(name = "First")
        saver.autoSave(id)
        assertTrue(saver.save(id, "Q1/Q2 plan.m4a"))                     // typed with characters a file can't have
        assertEquals(listOf("First.m4a", "Q1-Q2 plan.m4a"), puts.map { it.name })
        assertEquals("Q1-Q2 plan", row(id).recordingName)
        assertEquals("Recordings/QuickCue/Q1-Q2 plan.m4a", row(id).recordingSavedAs)
        // Only the newest export stays in the cache.
        assertEquals(listOf("Q1-Q2 plan.m4a"), puts.last().file.parentFile!!.list()!!.toList())
    }

    @Test
    fun aMeetingWithoutARecordingSaysSo() = runBlocking {
        val id = meeting(withFile = false)
        assertFalse(saver.save(id, "x"))
        assertEquals(SaveState.Failed("This meeting has no recording."), saver.state.value[id])
        assertNull(saver.fileToShare(id))
        assertFalse(saver.save(999, "x"))
    }

    @Test
    fun sharingHandsOverTheCompressedFileAndKeepsOneMeetingInTheCache() = runBlocking {
        val first = meeting(name = "One")
        val second = meeting(name = "Two")
        val a = saver.fileToShare(first)!!
        assertEquals("One.m4a", a.name)
        assertEquals(a, saver.fileToShare(first))
        assertEquals(1, encodes)
        val b = saver.fileToShare(second)!!
        assertEquals("Two.m4a", b.name)
        assertFalse(a.exists())
        assertNull(saver.state.value[second])
        // Sharing never marks the meeting as copied to the folder.
        assertEquals("", row(first).recordingSavedAs)
        // When the phone can't compress, the WAV itself is shared.
        encoderWorks = false
        val third = meeting(name = "Three")
        assertEquals(File(row(third).audioFilePath!!), saver.fileToShare(third))
    }

    @Test
    fun aPickedFolderIsNamedInWords() {
        fun label(uri: String) = app.quickcue.audio.DeviceFolder.labelFor(android.net.Uri.parse(uri))
        val storage = "content://com.android.externalstorage.documents/tree"
        assertEquals("Internal storage/QuickCue", label("$storage/primary%3AQuickCue"))
        assertEquals("Internal storage", label("$storage/primary%3A"))
        assertEquals("Internal storage/Recordings/Meetings", label("$storage/primary%3ARecordings%2FMeetings"))
        assertEquals("SD card/Meetings", label("$storage/1A2B-3C4D%3AMeetings"))
        // A folder from some other app's storage still gets a name, never a blank.
        assertTrue(label("content://com.example.cloud.documents/tree/acct%3A42").isNotBlank())
        assertEquals("Picked folder", label("content://com.example.cloud.documents/nothing"))

        assertEquals("Recordings/QuickCue", RecordingSaver.labelOf(Settings()))
        assertEquals("SD card/Meetings", RecordingSaver.labelOf(Settings(recordingFolderUri = "content://x", recordingFolderLabel = "SD card/Meetings")))
        assertEquals("your folder", RecordingSaver.labelOf(Settings(recordingFolderUri = "content://x")))
    }

    @Test
    @Suppress("DEPRECATION")
    fun theDefaultFolderIsAskedForTheFileUnderRecordingsQuickCue() {
        // The test rig's storage is a stand-in, so this only proves the request made to Android is well formed.
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val wav = File(tmp.root, "a.wav").apply { writeBytes(Wav.wrap(ByteArray(Pcm.BYTES_PER_SECOND))) }
        val where = app.quickcue.audio.DeviceFolder(context, "", "").put(wav, "Budget review.m4a", RecordingSaver.M4A_MIME)
        assertEquals("Recordings/QuickCue/Budget review.m4a", where)
        val asked = org.robolectric.Shadows.shadowOf(context.contentResolver).insertStatements.single()
        assertEquals("Budget review.m4a", asked.contentValues.getAsString(android.provider.MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals("Recordings/QuickCue", asked.contentValues.getAsString(android.provider.MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("audio/mp4", asked.contentValues.getAsString(android.provider.MediaStore.MediaColumns.MIME_TYPE))
        // Marked finished at the end, so nothing sees a half-written file.
        val done = org.robolectric.Shadows.shadowOf(context.contentResolver).updateStatements.single()
        assertEquals(0, done.contentValues.getAsInteger(android.provider.MediaStore.MediaColumns.IS_PENDING))
        // A folder that was picked and has since gone away is reported, not silently swapped for the default.
        try {
            app.quickcue.audio.DeviceFolder(context, "content://com.android.externalstorage.documents/tree/primary%3AGone", "Internal storage/Gone")
                .put(wav, "x.m4a", RecordingSaver.M4A_MIME)
            throw AssertionError("expected the folder to be reported as unreachable")
        } catch (e: FolderUnreachable) {
            assertEquals("Internal storage/Gone", e.label)
        }
    }
}
