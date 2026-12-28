package com.bitchat.android.aidlink.security

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Android Keystore-backed [OrganizerKeyRepository] using [EncryptedSharedPreferences],
 * matching bitchat's EncryptionService storage pattern.
 *
 * TODO: androidx.security:security-crypto (MasterKey / EncryptedSharedPreferences) is deprecated;
 * migrate this isolated implementation to a Keystore-wrapped AES-GCM key + DataStore or Room
 * without changing [OrganizerKeyRepository].
 */
class SecureOrganizerKeyRepository(context: Context) : OrganizerKeyRepository {

    companion object {
        private const val PREFS_NAME = "aidlink_organizer_keys_secure"
        private const val KEY_TRUSTED_PUB_HEX = "trusted_organizer_pub_hex"
        private const val KEY_TRUSTED_ADDED_AT = "trusted_organizer_added_at"
        private const val KEY_ORG_PRIV_HEX = "organizer_private_key_hex"
        private const val KEY_ORG_PUB_HEX = "organizer_public_key_hex"
    }

    private val prefs: SharedPreferences = createEncryptedPrefs(context.applicationContext)
    private val trustedKeyFlow = MutableStateFlow(loadTrustedKey())

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext, MasterKey.DEFAULT_MASTER_KEY_ALIAS)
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

    private fun loadTrustedKey(): TrustedOrganizerKey? {
        val hex = prefs.getString(KEY_TRUSTED_PUB_HEX, null) ?: return null
        val bytes = OrganizerKeyCrypto.hexToBytesOrNull(hex) ?: return null
        if (bytes.size != OrganizerKeyCrypto.PUBLIC_KEY_BYTES) return null
        val addedAt = prefs.getLong(KEY_TRUSTED_ADDED_AT, 0L)
        return TrustedOrganizerKey(
            publicKeyHex = hex,
            fingerprint = OrganizerKeyCrypto.computeFingerprint(bytes),
            addedAtMs = addedAt
        )
    }

    override fun observeTrustedKey(): Flow<TrustedOrganizerKey?> = trustedKeyFlow.asStateFlow()

    override fun getTrustedKeyOnce(): TrustedOrganizerKey? = trustedKeyFlow.value

    override fun hasOrganizerPrivateKey(): Boolean =
        !prefs.getString(KEY_ORG_PRIV_HEX, null).isNullOrEmpty()

    override fun getOrganizerPublicKey(): TrustedOrganizerKey? {
        val hex = prefs.getString(KEY_ORG_PUB_HEX, null) ?: return null
        val bytes = OrganizerKeyCrypto.hexToBytesOrNull(hex) ?: return null
        if (bytes.size != OrganizerKeyCrypto.PUBLIC_KEY_BYTES) return null
        return TrustedOrganizerKey(
            publicKeyHex = hex,
            fingerprint = OrganizerKeyCrypto.computeFingerprint(bytes),
            addedAtMs = prefs.getLong(KEY_TRUSTED_ADDED_AT, 0L)
        )
    }

    override fun generateOrganizerKeypair(): TrustedOrganizerKey {
        val (priv, pub) = OrganizerKeyCrypto.generateEd25519Keypair()
        val privHex = OrganizerKeyCrypto.bytesToHex(priv)
        val pubHex = OrganizerKeyCrypto.bytesToHex(pub)
        val now = System.currentTimeMillis()
        prefs.edit(commit = true) {
            putString(KEY_ORG_PRIV_HEX, privHex)
            putString(KEY_ORG_PUB_HEX, pubHex)
            putString(KEY_TRUSTED_PUB_HEX, pubHex)
            putLong(KEY_TRUSTED_ADDED_AT, now)
        }
        val trusted = TrustedOrganizerKey(
            publicKeyHex = pubHex,
            fingerprint = OrganizerKeyCrypto.computeFingerprint(pub),
            addedAtMs = now
        )
        trustedKeyFlow.value = trusted
        return trusted
    }

    override fun trustPublicKey(rawInput: String): Result<TrustedOrganizerKey> {
        val parsed = OrganizerKeyCrypto.parsePublicKeyInput(rawInput)
        val bytes = parsed.getOrElse { return Result.failure(it) }
        val hex = OrganizerKeyCrypto.bytesToHex(bytes)
        val now = System.currentTimeMillis()
        prefs.edit(commit = true) {
            putString(KEY_TRUSTED_PUB_HEX, hex)
            putLong(KEY_TRUSTED_ADDED_AT, now)
        }
        val trusted = TrustedOrganizerKey(
            publicKeyHex = hex,
            fingerprint = OrganizerKeyCrypto.computeFingerprint(bytes),
            addedAtMs = now
        )
        trustedKeyFlow.value = trusted
        return Result.success(trusted)
    }

    override fun revokeTrustedKey() {
        prefs.edit(commit = true) {
            remove(KEY_TRUSTED_PUB_HEX)
            remove(KEY_TRUSTED_ADDED_AT)
        }
        trustedKeyFlow.value = null
    }

    override fun signAsOrganizer(payload: ByteArray): ByteArray? {
        val privHex = prefs.getString(KEY_ORG_PRIV_HEX, null) ?: return null
        val privBytes = OrganizerKeyCrypto.hexToBytesOrNull(privHex) ?: return null
        return OrganizerKeyCrypto.signEd25519(privBytes, payload)
    }

    override fun verifyWithTrustedKey(payload: ByteArray, signature: ByteArray): Boolean {
        val trustedHex = trustedKeyFlow.value?.publicKeyHex ?: return false
        val pubBytes = OrganizerKeyCrypto.hexToBytesOrNull(trustedHex) ?: return false
        return OrganizerKeyCrypto.verifyEd25519(pubBytes, payload, signature)
    }

    override fun clearAllOnPanic() {
        prefs.edit(commit = true) { clear() }
        trustedKeyFlow.value = null
    }
}
