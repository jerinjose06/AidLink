package com.bitchat.android.aidlink.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * Android Keystore-backed [CampKeyRepository] using [EncryptedSharedPreferences].
 * Never logs, backs up, or exposes raw key bytes in [toString].
 */
class SecureCampKeyRepository(
    context: Context,
    private val secureRandom: SecureRandom = SecureRandom(),
    prefsOverride: SharedPreferences? = null
) : CampKeyRepository {

    private val prefs: SharedPreferences = prefsOverride ?: createEncryptedPrefs(context.applicationContext)
    private val lock = Any()

    private val _keyStateFlow = MutableStateFlow(readStateLocked())
    override val keyStateFlow: StateFlow<CampKeyState> = _keyStateFlow.asStateFlow()

    override fun hasKey(): Boolean = synchronized(lock) {
        currentKeyLocked() != null
    }

    override fun keyShortId(): String? = synchronized(lock) {
        currentKeyLocked()?.let { CampKeyShareCodec.computeShortId(it) }
    }

    override fun createNetwork(): String = synchronized(lock) {
        val bytes = ByteArray(CampKeyShareCodec.KEY_BYTES)
        secureRandom.nextBytes(bytes)
        saveKeyLocked(bytes)
        val shortId = CampKeyShareCodec.computeShortId(bytes)
        _keyStateFlow.value = CampKeyState(hasKey = true, shortId = shortId)
        shortId
    }

    override fun importKey(bytes: ByteArray): Boolean = synchronized(lock) {
        if (bytes.size != CampKeyShareCodec.KEY_BYTES) return@synchronized false
        val copy = bytes.copyOf()
        saveKeyLocked(copy)
        val shortId = CampKeyShareCodec.computeShortId(copy)
        _keyStateFlow.value = CampKeyState(hasKey = true, shortId = shortId)
        true
    }

    override fun currentKey(): ByteArray? = synchronized(lock) {
        currentKeyLocked()?.copyOf()
    }

    override fun clear() {
        synchronized(lock) {
            prefs.edit().remove(KEY_CAMP_SECRET).commit()
            _keyStateFlow.value = CampKeyState(hasKey = false, shortId = null)
        }
    }

    override fun toString(): String =
        "SecureCampKeyRepository(hasKey=${hasKey()}, shortId=${keyShortId()})"

    private fun readStateLocked(): CampKeyState {
        val k = currentKeyLocked()
        return if (k != null) {
            CampKeyState(hasKey = true, shortId = CampKeyShareCodec.computeShortId(k))
        } else {
            CampKeyState(hasKey = false, shortId = null)
        }
    }

    private fun saveKeyLocked(bytes: ByteArray) {
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        prefs.edit().putString(KEY_CAMP_SECRET, encoded).commit()
    }

    private fun currentKeyLocked(): ByteArray? {
        val raw = prefs.getString(KEY_CAMP_SECRET, null) ?: return null
        val decoded = try {
            Base64.decode(raw, Base64.NO_WRAP)
        } catch (_: Exception) {
            return null
        }
        return if (decoded.size == CampKeyShareCodec.KEY_BYTES) decoded else null
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    companion object {
        private const val PREFS_NAME = "aidlink_camp_key_prefs"
        private const val KEY_CAMP_SECRET = "camp_network_key_b64"
    }
}
