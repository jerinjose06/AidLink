package com.bitchat.android.aidlink.security

import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Pure Kotlin Ed25519 key generation, QR payload parsing, fingerprint formatting,
 * and signature verification for the AidLink Organizer role.
 */
object OrganizerKeyCrypto {
    const val QR_PREFIX = "aidlink-org:v1:"
    const val PUBLIC_KEY_BYTES = 32
    const val PRIVATE_KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    fun formatQrPayload(publicKeyHex: String): String {
        return QR_PREFIX + publicKeyHex.trim().lowercase(Locale.US)
    }

    /**
     * Parses either `"aidlink-org:v1:<64-hex>"` or raw `<64-hex>` into a 32-byte Ed25519 public key.
     */
    fun parsePublicKeyInput(rawInput: String): Result<ByteArray> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Public key input is empty"))
        }

        val hexPart = if (trimmed.contains(":")) {
            if (!trimmed.startsWith(QR_PREFIX)) {
                return Result.failure(
                    IllegalArgumentException("Unsupported organizer key format (expected $QR_PREFIX)")
                )
            }
            trimmed.removePrefix(QR_PREFIX).trim()
        } else {
            trimmed
        }

        if (hexPart.length != PUBLIC_KEY_BYTES * 2) {
            return Result.failure(
                IllegalArgumentException(
                    "Invalid Ed25519 public key length: expected ${PUBLIC_KEY_BYTES * 2} hex chars, got ${hexPart.length}"
                )
            )
        }

        val bytes = hexToBytesOrNull(hexPart)
            ?: return Result.failure(IllegalArgumentException("Invalid hexadecimal characters in public key"))

        if (bytes.all { it == 0.toByte() }) {
            return Result.failure(IllegalArgumentException("All-zero public key is invalid"))
        }
        return Result.success(bytes)
    }

    /**
     * First 8 bytes of SHA-256(publicKey) formatted in uppercase 4-char blocks for visual comparison.
     */
    fun computeFingerprint(publicKeyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
        val hex = digest.take(8).joinToString("") { "%02X".format(Locale.US, it) }
        return hex.chunked(4).joinToString(" ")
    }

    fun generateEd25519Keypair(random: SecureRandom = SecureRandom()): Pair<ByteArray, ByteArray> {
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(random))
        val pair = gen.generateKeyPair()
        val priv = (pair.private as Ed25519PrivateKeyParameters).encoded
        val pub = (pair.public as Ed25519PublicKeyParameters).encoded
        return priv to pub
    }

    fun signEd25519(privateKeyBytes: ByteArray, message: ByteArray): ByteArray {
        require(privateKeyBytes.size == PRIVATE_KEY_BYTES) { "Invalid Ed25519 private key length" }
        val params = Ed25519PrivateKeyParameters(privateKeyBytes, 0)
        val signer = Ed25519Signer()
        signer.init(true, params)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verifyEd25519(
        publicKeyBytes: ByteArray,
        message: ByteArray,
        signature: ByteArray
    ): Boolean {
        if (publicKeyBytes.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) {
            return false
        }
        return try {
            val params = Ed25519PublicKeyParameters(publicKeyBytes, 0)
            val verifier = Ed25519Signer()
            verifier.init(false, params)
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: Exception) {
            false
        }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(Locale.US, it) }

    fun hexToBytesOrNull(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val byteVal = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            out[i] = byteVal.toByte()
        }
        return out
    }
}
