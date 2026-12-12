package app.quickcue.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.booleanPreferencesKey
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

const val DEFAULT_CLAUDE_MODEL = "claude-opus-5-5"

data class Settings(
    val claudeModel: String = DEFAULT_CLAUDE_MODEL,
    val hasClaudeKey: Boolean = false,
    /** "SYSTEM", "DARK" or "LIGHT". */
    val themeMode: String = "SYSTEM",
    val xlText: Boolean = false,
    val keepScreenOn: Boolean = true,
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
    private val themeMode = stringPreferencesKey("theme_mode")
    private val xlText = booleanPreferencesKey("xl_text")
    private val keepScreenOn = booleanPreferencesKey("keep_screen_on")

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            claudeModel = p[claudeModel]?.takeIf { it.isNotBlank() } ?: DEFAULT_CLAUDE_MODEL,
            hasClaudeKey = !p[claudeKeyEnc].isNullOrEmpty(),
            themeMode = p[themeMode] ?: "SYSTEM",
            xlText = p[xlText] ?: false,
            keepScreenOn = p[keepScreenOn] ?: true,
        )
    }

    /** The decrypted key, or null when none is saved or it can no longer be decrypted. */
    suspend fun claudeKey(): String? {
        val stored = context.dataStore.data.first()[claudeKeyEnc] ?: return null
        val plain = vault.decrypt(stored)
        if (plain == null) context.dataStore.edit { it.remove(claudeKeyEnc) }
        return plain
    }

    suspend fun setClaudeKey(key: String) {
        val trimmed = key.trim()
        context.dataStore.edit {
            if (trimmed.isEmpty()) it.remove(claudeKeyEnc) else it[claudeKeyEnc] = vault.encrypt(trimmed)
        }
    }

    suspend fun setClaudeModel(model: String) = context.dataStore.edit { it[claudeModel] = model.trim() }
    suspend fun setThemeMode(mode: String) = context.dataStore.edit { it[themeMode] = mode }
    suspend fun setXlText(on: Boolean) = context.dataStore.edit { it[xlText] = on }
    suspend fun setKeepScreenOn(on: Boolean) = context.dataStore.edit { it[keepScreenOn] = on }
}
