package com.bitchat.android.aidlink.security

import kotlinx.coroutines.flow.Flow

data class TrustedOrganizerKey(
    val publicKeyHex: String,
    val fingerprint: String,
    val addedAtMs: Long
)

/**
 * Domain-level repository for provisioning and verifying the pre-shared Organizer Ed25519 key.
 * Contains no Android framework types.
 */
interface OrganizerKeyRepository {
    fun observeTrustedKey(): Flow<TrustedOrganizerKey?>
    fun getTrustedKeyOnce(): TrustedOrganizerKey?
    fun hasOrganizerPrivateKey(): Boolean
    fun getOrganizerPublicKey(): TrustedOrganizerKey?

    /**
     * Generates an Ed25519 keypair on the organizer's device, stores the private key securely
     * (never exported or displayed), and trusts the generated public key locally.
     */
    fun generateOrganizerKeypair(): TrustedOrganizerKey

    /**
     * Validates and saves a volunteer's trusted organizer public key from QR payload or hex.
     */
    fun trustPublicKey(rawInput: String): Result<TrustedOrganizerKey>

    /**
     * Revokes the currently trusted organizer public key.
     */
    fun revokeTrustedKey()

    /**
     * Signs [payload] using the local organizer private key, or returns null if not an organizer.
     */
    fun signAsOrganizer(payload: ByteArray): ByteArray?

    /**
     * Verifies [signature] over [payload] against the currently trusted organizer public key.
     * Exposed for Phase 2 mesh packet verification (not wired into mesh path yet).
     */
    fun verifyWithTrustedKey(payload: ByteArray, signature: ByteArray): Boolean

    /**
     * Clears both trusted organizer public keys and any local organizer private key.
     */
    fun clearAllOnPanic()
}
