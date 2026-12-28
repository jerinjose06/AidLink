package com.bitchat.android.aidlink.security

import java.security.MessageDigest
import java.util.Base64

/**
 * Encodes, parses, and computes non-reversible short IDs for 32-byte camp-network keys.
 * Wire/QR text format: `aidlink-camp:v1:<base64url key>`
 */
object CampKeyShareCodec {
    const val PREFIX = "aidlink-camp"
    const val VERSION = "v1"
    const val KEY_BYTES = 32
    private val SHORT_ID_DOMAIN = "aidlink-camp-key-id".toByteArray(Charsets.UTF_8)

    sealed class ParseResult {
        class Valid(
            val keyBytes: ByteArray,
            val shortId: String
        ) : ParseResult() {
            override fun toString(): String = "Valid(shortId=$shortId, keyBytes=[REDACTED])"
        }

        data class Invalid(val reason: String) : ParseResult()
    }

    fun computeShortId(key: ByteArray): String {
        require(key.size == KEY_BYTES) { "Camp key must be $KEY_BYTES bytes" }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(SHORT_ID_DOMAIN)
        digest.update(key)
        val hash = digest.digest()
        return "%02X%02X".format(hash[0].toInt() and 0xFF, hash[1].toInt() and 0xFF)
    }

    fun encode(key: ByteArray): String {
        require(key.size == KEY_BYTES) { "Camp key must be $KEY_BYTES bytes" }
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        return "$PREFIX:$VERSION:$b64"
    }

    fun parse(raw: String): ParseResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return ParseResult.Invalid("Please scan a code or paste the camp code text.")
        }
        if (trimmed.length == 4 && trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return ParseResult.Invalid(
                "That is only the 4-character check code. Tap 'Show text code' on the other phone to copy the full 'aidlink-camp:v1:...' text, or scan its QR code."
            )
        }
        val parts = trimmed.split(":")
        if (parts.size != 3 || parts[0] != PREFIX) {
            return ParseResult.Invalid("This does not look like an AidLink camp code.")
        }
        if (parts[1] != VERSION) {
            return ParseResult.Invalid("This camp code uses an unsupported version.")
        }
        val encoded = parts[2]
        if (encoded.isEmpty()) {
            return ParseResult.Invalid("This camp code is incomplete.")
        }
        val decoded = try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return ParseResult.Invalid("This camp code is damaged or incomplete.")
        }
        if (decoded.size != KEY_BYTES) {
            return ParseResult.Invalid("This camp code has the wrong length.")
        }
        return ParseResult.Valid(
            keyBytes = decoded,
            shortId = computeShortId(decoded)
        )
    }
}
