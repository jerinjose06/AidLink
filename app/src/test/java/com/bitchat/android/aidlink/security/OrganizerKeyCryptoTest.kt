package com.bitchat.android.aidlink.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrganizerKeyCryptoTest {

    @Test
    fun parsePublicKeyInput_acceptsVersionedQrPayloadAndRawHex() {
        val (_, pub) = OrganizerKeyCrypto.generateEd25519Keypair()
        val hex = OrganizerKeyCrypto.bytesToHex(pub)
        val qrPayload = OrganizerKeyCrypto.formatQrPayload(hex)

        val fromQr = OrganizerKeyCrypto.parsePublicKeyInput(qrPayload)
        val fromRaw = OrganizerKeyCrypto.parsePublicKeyInput("  ${hex.uppercase()}  ")

        assertTrue(fromQr.isSuccess)
        assertTrue(fromRaw.isSuccess)
        assertArrayEquals(pub, fromQr.getOrThrow())
        assertArrayEquals(pub, fromRaw.getOrThrow())
    }

    @Test
    fun parsePublicKeyInput_rejectsMalformedWrongLengthAndAllZero() {
        assertTrue(OrganizerKeyCrypto.parsePublicKeyInput("").isFailure)
        assertTrue(OrganizerKeyCrypto.parsePublicKeyInput("aidlink-org:v2:abcd").isFailure)
        assertTrue(OrganizerKeyCrypto.parsePublicKeyInput("aidlink-org:v1:abcd").isFailure)
        assertTrue(OrganizerKeyCrypto.parsePublicKeyInput("zzzz".repeat(16)).isFailure)
        assertTrue(OrganizerKeyCrypto.parsePublicKeyInput("00".repeat(32)).isFailure)
    }

    @Test
    fun computeFingerprint_isDeterministicWithFourCharBlocks() {
        val (_, pub) = OrganizerKeyCrypto.generateEd25519Keypair()
        val fp1 = OrganizerKeyCrypto.computeFingerprint(pub)
        val fp2 = OrganizerKeyCrypto.computeFingerprint(pub)
        assertEquals(fp1, fp2)
        // 8 bytes = 16 hex chars -> 4 blocks of 4 separated by 3 spaces = 19 chars
        assertEquals(19, fp1.length)
        assertEquals(4, fp1.split(" ").size)
    }

    @Test
    fun signAndVerify_succeedsForValidAndFailsForTamperedOrWrongKey() {
        val (priv1, pub1) = OrganizerKeyCrypto.generateEd25519Keypair()
        val (_, pub2) = OrganizerKeyCrypto.generateEd25519Keypair()
        val msg = "official-exchange-ack".toByteArray(Charsets.UTF_8)

        val sig = OrganizerKeyCrypto.signEd25519(priv1, msg)
        assertTrue(OrganizerKeyCrypto.verifyEd25519(pub1, msg, sig))
        assertFalse(OrganizerKeyCrypto.verifyEd25519(pub1, "tampered".toByteArray(), sig))
        assertFalse(OrganizerKeyCrypto.verifyEd25519(pub2, msg, sig))
        assertFalse(OrganizerKeyCrypto.verifyEd25519(pub1, msg, ByteArray(10)))
    }

    @Test
    fun multipleKeysAndPanicWipe_verifiesProvisionedKeyAndClearsAllOnPanic() {
        val (privA, pubA) = OrganizerKeyCrypto.generateEd25519Keypair()
        val (privUnprovisioned, _) = OrganizerKeyCrypto.generateEd25519Keypair()
        val msg = "official-exchange".toByteArray(Charsets.UTF_8)
        val sigFromA = OrganizerKeyCrypto.signEd25519(privA, msg)
        val sigFromUnprovisioned = OrganizerKeyCrypto.signEd25519(privUnprovisioned, msg)

        val fakeRepo = object : OrganizerKeyRepository {
            private var trusted: TrustedOrganizerKey? = null
            private var orgPriv: ByteArray? = null
            override fun observeTrustedKey() = kotlinx.coroutines.flow.MutableStateFlow(trusted)
            override fun getTrustedKeyOnce() = trusted
            override fun hasOrganizerPrivateKey() = orgPriv != null
            override fun getOrganizerPublicKey() = trusted
            override fun generateOrganizerKeypair(): TrustedOrganizerKey {
                orgPriv = privA
                return trustPublicKey(OrganizerKeyCrypto.bytesToHex(pubA)).getOrThrow()
            }
            override fun trustPublicKey(rawInput: String): Result<TrustedOrganizerKey> {
                val b = OrganizerKeyCrypto.parsePublicKeyInput(rawInput).getOrElse { return Result.failure(it) }
                val t = TrustedOrganizerKey(OrganizerKeyCrypto.bytesToHex(b), OrganizerKeyCrypto.computeFingerprint(b), 1L)
                trusted = t
                return Result.success(t)
            }
            override fun revokeTrustedKey() { trusted = null }
            override fun signAsOrganizer(payload: ByteArray) = orgPriv?.let { OrganizerKeyCrypto.signEd25519(it, payload) }
            override fun verifyWithTrustedKey(payload: ByteArray, signature: ByteArray): Boolean {
                val hex = trusted?.publicKeyHex ?: return false
                val b = OrganizerKeyCrypto.hexToBytesOrNull(hex) ?: return false
                return OrganizerKeyCrypto.verifyEd25519(b, payload, signature)
            }
            override fun clearAllOnPanic() { trusted = null; orgPriv = null }
        }

        fakeRepo.generateOrganizerKeypair()
        assertTrue(fakeRepo.hasOrganizerPrivateKey())
        assertTrue(fakeRepo.verifyWithTrustedKey(msg, sigFromA))
        assertFalse(fakeRepo.verifyWithTrustedKey("tampered".toByteArray(), sigFromA))
        assertFalse(fakeRepo.verifyWithTrustedKey(msg, sigFromUnprovisioned))

        fakeRepo.clearAllOnPanic()
        assertFalse(fakeRepo.hasOrganizerPrivateKey())
        assertEquals(null, fakeRepo.getTrustedKeyOnce())
        assertFalse(fakeRepo.verifyWithTrustedKey(msg, sigFromA))
    }
}
