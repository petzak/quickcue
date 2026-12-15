package app.quickcue.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore("quickcue_prefs")

object Provider {
    const val CLAUDE = "CLAUDE"
}

/** How a meeting is captured. Stored on the session as captureMode. */
object CaptureMode {
    /** Records the room and sends 20 to 30 second pieces to Gemini for a speaker-labeled transcript. */
    const val CHUNK = "CHUNK"
    /** Android's own speech recognizer: instant captions, no recording, no speaker labels. */
    const val SPEECH = "SPEECH"
    /** No microphone. The user types or pastes notes. */
    const val NOTES = "NOTES"
    fun label(mode: String) = when (mode) {
        CHUNK -> "Desk audio"
        SPEECH -> "Live captions"
        else -> "Typed notes"
    }
}

const val DEFAULT_CLAUDE_MODEL = "claude-opus-5-5"
const val DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"

data class Settings(
    val claudeModel: String = DEFAULT_CLAUDE_MODEL,
    val hasClaudeKey: Boolean = false,
    val geminiModel: String = DEFAULT_GEMINI_MODEL,
    val hasGeminiKey: Boolean = false,
    /** "low", "medium" or "high". */
    val geminiThinking: String = "medium",
    val captureMode: String = CaptureMode.CHUNK,
    /** Target length of each audio piece sent for transcription. */
    val chunkSeconds: Int = 25,
    /** "SYSTEM", "DARK" or "LIGHT". */
    val themeMode: String = "SYSTEM",
    val xlText: Boolean = false,
    val keepScreenOn: Boolean = true,
    /** Let the agent correct speaker names from the conversation flow (extra AI requests). */
    val smartSpeakers: Boolean = true,
    /** Finish the meeting after this many minutes with no speech. 0 turns it off. */
    val autoStopSilenceMin: Int = 20,
    /** Finish the meeting after this many minutes in total. 0 turns it off. */
    val autoStopMaxMin: Int = 240,
    /** The folder the user picked for recordings, as a tree URI. Empty means the default folder. */
    val recordingFolderUri: String = "",
    /** That folder in words, such as "Internal storage/QuickCue". */
    val recordingFolderLabel: String = "",
    /** "M4A" (compressed, small) or "WAV" (the original, about 115 MB an hour). */
    val recordingFormat: String = "M4A",
    /** Copy each recording to the folder when its meeting ends. */
    val autoCopyRecording: Boolean = true,
)

/** Encrypts small secrets with an AES-256-GCM key that never leaves the Android Keystore. */
class KeyVault {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** Returns null when the stored value can't be read, e.g. the Keystore key was lost. */
    fun decrypt(stored: String): String? = try {
        val raw = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, IV_LEN))
        String(cipher.doFinal(raw, IV_LEN, raw.size - IV_LEN), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val ALIAS = "quickcue_api_keys"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_LEN = 12
    }
}

class Prefs(private val context: Context, private val vault: KeyVault = KeyVault()) {
    private val claudeKeyEnc = stringPreferencesKey("claude_key_enc")
    private val claudeModel = stringPreferencesKey("claude_model")
    private val geminiKeyEnc = stringPreferencesKey("gemini_key_enc")
    private val geminiModel = stringPreferencesKey("gemini_model")
    private val geminiThinking = stringPreferencesKey("gemini_thinking")
    private val captureMode = stringPreferencesKey("capture_mode")
    private val chunkSeconds = intPreferencesKey("chunk_seconds")
    private val themeMode = stringPreferencesKey("theme_mode")
    private val xlText = booleanPreferencesKey("xl_text")
    private val keepScreenOn = booleanPreferencesKey("keep_screen_on")
    private val smartSpeakers = booleanPreferencesKey("smart_speakers")
    private val autoStopSilence = intPreferencesKey("auto_stop_silence_min")
    private val autoStopMax = intPreferencesKey("auto_stop_max_min")
    private val recordingFolderUri = stringPreferencesKey("recording_folder_uri")
    private val recordingFolderLabel = stringPreferencesKey("recording_folder_label")
    private val recordingFormat = stringPreferencesKey("recording_format")
    private val autoCopyRecording = booleanPreferencesKey("auto_copy_recording")

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            claudeModel = p[claudeModel]?.takeIf { it.isNotBlank() } ?: DEFAULT_CLAUDE_MODEL,
            hasClaudeKey = !p[claudeKeyEnc].isNullOrEmpty(),
            geminiModel = p[geminiModel]?.takeIf { it.isNotBlank() } ?: DEFAULT_GEMINI_MODEL,
            hasGeminiKey = !p[geminiKeyEnc].isNullOrEmpty(),
            geminiThinking = p[geminiThinking] ?: "medium",
            captureMode = p[captureMode] ?: CaptureMode.CHUNK,
            chunkSeconds = p[chunkSeconds] ?: 25,
            themeMode = p[themeMode] ?: "SYSTEM",
            xlText = p[xlText] ?: false,
            keepScreenOn = p[keepScreenOn] ?: true,
            smartSpeakers = p[smartSpeakers] ?: true,
            autoStopSilenceMin = p[autoStopSilence] ?: 20,
            autoStopMaxMin = p[autoStopMax] ?: 240,
            recordingFolderUri = p[recordingFolderUri].orEmpty(),
            recordingFolderLabel = p[recordingFolderLabel].orEmpty(),
            recordingFormat = p[recordingFormat] ?: "M4A",
            autoCopyRecording = p[autoCopyRecording] ?: true,
        )
    }

    /** The decrypted key, or null when none is saved or it can no longer be decrypted. */
    private suspend fun readKey(pref: Preferences.Key<String>): String? {
        val stored = context.dataStore.data.first()[pref] ?: return null
        val plain = vault.decrypt(stored)
        if (plain == null) context.dataStore.edit { it.remove(pref) }
        return plain
    }

    private suspend fun writeKey(pref: Preferences.Key<String>, key: String) {
        val trimmed = key.trim()
        context.dataStore.edit {
            if (trimmed.isEmpty()) it.remove(pref) else it[pref] = vault.encrypt(trimmed)
        }
    }

    suspend fun claudeKey(): String? = readKey(claudeKeyEnc)
    suspend fun setClaudeKey(key: String) = writeKey(claudeKeyEnc, key)
    suspend fun geminiKey(): String? = readKey(geminiKeyEnc)
    suspend fun setGeminiKey(key: String) = writeKey(geminiKeyEnc, key)

    suspend fun setGeminiModel(model: String) = context.dataStore.edit { it[geminiModel] = model.trim() }
    suspend fun setGeminiThinking(level: String) = context.dataStore.edit { it[geminiThinking] = level }
    suspend fun setCaptureMode(mode: String) = context.dataStore.edit { it[captureMode] = mode }
    suspend fun setChunkSeconds(seconds: Int) = context.dataStore.edit { it[chunkSeconds] = seconds }
    suspend fun setClaudeModel(model: String) = context.dataStore.edit { it[claudeModel] = model.trim() }
    suspend fun setThemeMode(mode: String) = context.dataStore.edit { it[themeMode] = mode }
    suspend fun setXlText(on: Boolean) = context.dataStore.edit { it[xlText] = on }
    suspend fun setKeepScreenOn(on: Boolean) = context.dataStore.edit { it[keepScreenOn] = on }
    suspend fun setSmartSpeakers(on: Boolean) = context.dataStore.edit { it[smartSpeakers] = on }
    suspend fun setAutoStopSilence(minutes: Int) = context.dataStore.edit { it[autoStopSilence] = minutes }
    suspend fun setAutoStopMax(minutes: Int) = context.dataStore.edit { it[autoStopMax] = minutes }
    /** An empty [uri] goes back to the default folder. */
    suspend fun setRecordingFolder(uri: String, label: String) = context.dataStore.edit {
        it[recordingFolderUri] = uri
        it[recordingFolderLabel] = label
    }
    suspend fun setRecordingFormat(format: String) = context.dataStore.edit { it[recordingFormat] = format }
    suspend fun setAutoCopyRecording(on: Boolean) = context.dataStore.edit { it[autoCopyRecording] = on }
}
