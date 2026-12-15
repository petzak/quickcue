package app.quickcue.audio

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import app.quickcue.Brief
import app.quickcue.data.CaptureMode
import app.quickcue.data.QuickCueDao
import app.quickcue.data.Settings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Works out what to call a recording. Names never carry an extension; that is added when the file is written. */
object RecordingName {
    private val extension = Regex("\\.(m4a|wav|mp3|mp4|aac)$", RegexOption.IGNORE_CASE)
    private val forbidden = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    /** "2026-05-04_1530": the start time, in the same shape as a voice memo's name. */
    fun stamp(startedAt: Long, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).apply { timeZone = zone }.format(Date(startedAt))

    /**
     * The name offered before the user types one: the brief's "File name:" line when it has one,
     * otherwise the start time, followed by the brief's title when it has one.
     */
    fun suggest(brief: String, startedAt: Long, zone: TimeZone = TimeZone.getDefault()): String {
        Brief.fileName(brief)?.let(::clean)?.takeIf { it.isNotEmpty() }?.let { return it }
        val title = Brief.title(brief)?.let(::slug).orEmpty()
        return stamp(startedAt, zone) + if (title.isEmpty()) "" else "_$title"
    }

    /** Makes typed text safe as a file name on Android, Windows and Drive. Empty when nothing usable is left. */
    fun clean(raw: String): String =
        raw.trim().replace(extension, "").replace(forbidden, "-").replace(Regex("\\s+"), " ")
            .trim(' ', '.', '-').take(MAX_CHARS).trim(' ', '.', '-')

    /** "Launch review: week 3" becomes "Launch-review-week-3", cut at a word. */
    private fun slug(title: String): String {
        val out = StringBuilder()
        for (word in title.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }) {
            if (out.length + word.length + 1 > MAX_SLUG) break
            if (out.isNotEmpty()) out.append('-')
            out.append(word)
        }
        return out.toString()
    }

    private const val MAX_CHARS = 100
    private const val MAX_SLUG = 40
}

/** Where copies of recordings go: a folder the user can reach from their file manager. */
fun interface RecordingFolder {
    /** Copies [file] in as [displayName] and returns where it ended up, in words ("Recordings/QuickCue/a.m4a"). */
    fun put(file: File, displayName: String, mime: String): String
}

/** The folder can't be written to: it was deleted, moved, or the permission was taken away. */
class FolderUnreachable(val label: String) : IOException("Folder unreachable: $label")

/** This Android version has no default folder an app may write to; the user has to pick one. */
class FolderNeeded : IOException("No folder picked")

/**
 * The real folder. With no folder picked it is "Recordings/QuickCue" in shared storage (visible in
 * My Files, no permission needed). Otherwise it is the folder the user picked in Settings.
 */
class DeviceFolder(private val context: Context, private val treeUri: String, private val label: String) : RecordingFolder {

    override fun put(file: File, displayName: String, mime: String): String {
        val type = typeFor(displayName, mime)
        return if (treeUri.isBlank()) putDefault(file, displayName, type) else putPicked(file, displayName, type)
    }

    /**
     * The audio type this phone itself links to the file's extension. Android keeps a file's name
     * as given only when name and type agree by its own table, and adds a second extension when
     * they don't, so the phone's own answer is used when it has one.
     */
    private fun typeFor(displayName: String, fallback: String): String =
        runCatching {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(displayName.substringAfterLast('.', "").lowercase(Locale.ROOT))
        }.getOrNull()?.takeIf { it.startsWith("audio/") } ?: fallback

    private fun putDefault(file: File, displayName: String, mime: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw FolderNeeded()
        val resolver = context.contentResolver
        val dir = defaultLabel()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            // Hidden from other apps (and from sync apps) until the whole file is written.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("The phone's storage refused the file.")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("The file couldn't be opened for writing.")).use { out ->
                file.inputStream().use { it.copyTo(out, COPY_BUFFER) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        // Android adds " (1)" when the name is taken, so read back what it was actually called.
        return "$dir/${nameOf(uri, MediaStore.MediaColumns.DISPLAY_NAME) ?: displayName}"
    }

    private fun putPicked(file: File, displayName: String, mime: String): String {
        val resolver = context.contentResolver
        val doc = try {
            val tree = Uri.parse(treeUri)
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            DocumentsContract.createDocument(resolver, parent, mime, displayName)
        } catch (e: Exception) {
            null
        } ?: throw FolderUnreachable(label)
        try {
            (resolver.openOutputStream(doc) ?: throw IOException("The file couldn't be opened for writing.")).use { out ->
                file.inputStream().use { it.copyTo(out, COPY_BUFFER) }
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, doc) }
            throw e
        }
        return "$label/${nameOf(doc, DocumentsContract.Document.COLUMN_DISPLAY_NAME) ?: displayName}"
    }

    private fun nameOf(uri: Uri, column: String): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    companion object {
        private const val COPY_BUFFER = 1 shl 16

        /** The default folder, as My Files shows it under Internal storage. */
        fun defaultLabel(): String =
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Environment.DIRECTORY_RECORDINGS else Environment.DIRECTORY_MUSIC) + "/QuickCue"

        /** A picked folder in words: "Internal storage/QuickCue", "SD card/Meetings". */
        fun labelFor(treeUri: Uri): String {
            val id = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
            if (treeUri.authority != "com.android.externalstorage.documents" || ':' !in id) {
                return id.substringAfterLast('/').substringAfterLast(':').ifBlank { "Picked folder" }
            }
            val volume = when (val v = id.substringBefore(':')) {
                "primary" -> "Internal storage"
                "home" -> "Documents"
                else -> if (Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}").matches(v)) "SD card" else v
            }
            val path = id.substringAfter(':').trim('/')
            return if (path.isEmpty()) volume else "$volume/$path"
        }
    }
}

/** What is happening to a meeting's recording copy right now. Absent from the map means nothing is. */
sealed interface SaveState {
    data object Working : SaveState
    data class Failed(val reason: String) : SaveState
    /** Saved, with something the user should know, e.g. that it had to be a WAV. */
    data class Note(val text: String) : SaveState
}

/**
 * Copies a finished meeting's recording to the user's folder under the name they chose, and
 * prepares a file for sharing. QuickCue's own WAV always stays where it is, so a failed copy can
 * be tried again.
 */
class RecordingSaver(
    private val dao: QuickCueDao,
    private val settings: suspend () -> Settings,
    private val cacheDir: File,
    private val folder: (Settings) -> RecordingFolder,
    private val encode: (wav: File, out: File) -> Unit = { wav, out -> M4a.encode(wav, out) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow<Map<Long, SaveState>>(emptyMap())
    val state: StateFlow<Map<Long, SaveState>> = _state
    private val lock = Mutex()

    private class Prepared(val file: File, val extension: String, val mime: String, val note: String)

    /** The meeting's own recording, if it has one with audio in it. */
    private fun wavOf(path: String?): File? = path?.let(::File)?.takeIf { it.exists() && it.length() > Wav.HEADER_BYTES }

    /**
     * Called when a meeting ends, however it ends. Copies the recording once, under the name typed
     * at Finish or the suggested one. Does nothing when copying is switched off, there is next to
     * no audio, or the copy was already made.
     */
    suspend fun autoSave(sessionId: Long) {
        if (!settings().autoCopyRecording) return
        val session = dao.sessionOnce(sessionId) ?: return
        if (session.captureMode != CaptureMode.CHUNK || session.recordingSavedAs.isNotBlank()) return
        val wav = wavOf(session.audioFilePath) ?: return
        if (wav.length() - Wav.HEADER_BYTES < MIN_AUTO_BYTES) return
        save(sessionId, session.recordingName)
    }

    /**
     * Copies the recording to the folder as [rawName] (the suggested name when that is blank).
     * Returns true when the copy was made.
     */
    suspend fun save(sessionId: Long, rawName: String): Boolean = lock.withLock {
        val session = dao.sessionOnce(sessionId) ?: return false
        val wav = wavOf(session.audioFilePath)
        if (wav == null) {
            set(sessionId, SaveState.Failed("This meeting has no recording."))
            return false
        }
        val name = RecordingName.clean(rawName).ifEmpty { RecordingName.suggest(session.briefMarkdown, session.startedAt) }
        set(sessionId, SaveState.Working)
        val current = settings()
        try {
            val (savedAs, note) = withContext(io) {
                val prepared = prepare(sessionId, wav, name, current.recordingFormat)
                folder(current).put(prepared.file, "$name.${prepared.extension}", prepared.mime) to prepared.note
            }
            dao.setRecordingSaved(sessionId, name, savedAs)
            set(sessionId, if (note.isEmpty()) null else SaveState.Note(note))
            true
        } catch (e: Exception) {
            set(sessionId, SaveState.Failed(reasonFor(e, current)))
            false
        }
    }

    /**
     * A file to hand to another app: the compressed copy when it can be made, else the WAV itself.
     * Null when the meeting has no recording.
     */
    suspend fun fileToShare(sessionId: Long): File? = lock.withLock {
        val session = dao.sessionOnce(sessionId) ?: return null
        val wav = wavOf(session.audioFilePath) ?: return null
        val name = RecordingName.clean(session.recordingName).ifEmpty { RecordingName.suggest(session.briefMarkdown, session.startedAt) }
        set(sessionId, SaveState.Working)
        try {
            withContext(io) { prepare(sessionId, wav, name, FORMAT_M4A).file }
        } finally {
            set(sessionId, null)
        }
    }

    fun clear(sessionId: Long) = set(sessionId, null)

    /**
     * The file to copy: the WAV as it is, or a compressed version made in the cache. If the phone
     * can't make the compressed version, the WAV goes instead and the note says so.
     */
    private fun prepare(sessionId: Long, wav: File, name: String, format: String): Prepared {
        if (format == FORMAT_WAV) return Prepared(wav, "wav", WAV_MIME, "")
        val exports = File(cacheDir, "export")
        val dir = File(exports, sessionId.toString())
        // Only one meeting's export is ever kept in the cache.
        exports.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
        dir.mkdirs()
        val out = File(dir, "$name.m4a")
        dir.listFiles()?.filter { it != out }?.forEach { it.delete() }
        if (out.exists() && out.length() > 0 && out.lastModified() >= wav.lastModified()) return Prepared(out, "m4a", M4A_MIME, "")
        return try {
            encode(wav, out)
            if (!out.exists() || out.length() == 0L) throw IOException("empty")
            Prepared(out, "m4a", M4A_MIME, "")
        } catch (e: Exception) {
            out.delete()
            Prepared(wav, "wav", WAV_MIME, "Saved as a full-size WAV, because this phone couldn't make the compressed copy.")
        }
    }

    private fun reasonFor(e: Exception, current: Settings): String = when (e) {
        is FolderUnreachable -> "Couldn't reach ${e.label}. Pick the folder again in Settings, or go back to the default folder."
        is FolderNeeded -> "Pick a folder for recordings in Settings first."
        is SecurityException -> "QuickCue is no longer allowed to write to ${labelOf(current)}. Pick the folder again in Settings."
        else -> "The copy didn't finish" + (e.message?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") + ". The recording is still safe inside QuickCue."
    }

    private fun set(sessionId: Long, state: SaveState?) =
        _state.update { if (state == null) it - sessionId else it + (sessionId to state) }

    companion object {
        const val FORMAT_M4A = "M4A"
        const val FORMAT_WAV = "WAV"
        const val M4A_MIME = "audio/mp4"
        const val WAV_MIME = "audio/x-wav"
        /** Two seconds of audio: less than that is a mis-tap, not a meeting. */
        const val MIN_AUTO_BYTES = 2L * Pcm.BYTES_PER_SECOND

        fun labelOf(settings: Settings): String =
            if (settings.recordingFolderUri.isBlank()) DeviceFolder.defaultLabel() else settings.recordingFolderLabel.ifBlank { "your folder" }
    }
}
