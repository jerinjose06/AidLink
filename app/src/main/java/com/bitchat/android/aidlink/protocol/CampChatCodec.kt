package com.bitchat.android.aidlink.protocol

import com.bitchat.android.protocol.MessageType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wire codec and AEAD cryptography for AidLink `CAMP_CHAT` (`0x34`).
 *
 * Outer payload layout (big-endian):
 * - `version` (1 B): `0x01`
 * - `wireKeyId` (2 B): `HKDF-SHA256(key, "aidlink-camp-chat-keyid-v1", 2)`
 * - `nonce` (12 B): random 96-bit GCM nonce
 * - `ciphertextAndTag` (`paddedPlaintextLen + 16` B): AES-256-GCM ciphertext + 128-bit tag
 *
 * Associated Data (12 B):
 * `0x34 (1 B) || version (1 B) || wireKeyId (2 B) || senderIdBytes (8 B)`
 *
 * Plaintext inside AEAD (padded to 128 B or 288 B):
 * - `messageId` (8 B): random 64-bit ID
 * - `campId` (8 B): sender's 8-byte camp ID (verified == authenticated senderID)
 * - `sentAtSec` (4 B): uint32 epoch seconds
 * - `textByteLen` (2 B): uint16 UTF-8 byte length (`1..240`)
 * - `textBytes` (`textByteLen` B): UTF-8 message text
 * - `zeroPadding`: `0x00` bytes up to bucket size (128 or 288)
 */
object CampChatCodec {
    const val FORMAT_VERSION: Byte = 0x01
    const val MAX_TEXT_BYTES = 240
    const val HEADER_BYTES = 1 + 2 + 12 // 15 B
    const val GCM_TAG_BYTES = 16
    const val NONCE_BYTES = 12
    const val WIRE_KEY_ID_BYTES = 2
    const val MESSAGE_ID_BYTES = 8
    const val CAMP_ID_BYTES = 8
    const val PLAINTEXT_HEADER_BYTES = 8 + 8 + 4 + 2 // 22 B
    const val BUCKET_SMALL = 128
    const val BUCKET_LARGE = 288

    private val INFO_SUBKEY = "aidlink-camp-chat-v1".toByteArray(Charsets.UTF_8)
    private val INFO_KEY_ID = "aidlink-camp-chat-keyid-v1".toByteArray(Charsets.UTF_8)

    data class OuterHeader(
        val version: Byte,
        val wireKeyId: ByteArray,
        val nonce: ByteArray,
        val ciphertextAndTag: ByteArray
    ) {
        val wireKeyIdHex: String
            get() = "%02X%02X".format(wireKeyId[0].toInt() and 0xFF, wireKeyId[1].toInt() and 0xFF)
    }

    data class DecryptedMessage(
        val messageIdHex: String,
        val campIdHex: String,
        val sentAtMs: Long,
        val text: String,
        val wireKeyIdHex: String
    ) {
        override fun toString(): String =
            "DecryptedMessage(messageId=$messageIdHex, campId=$campIdHex, textLen=${text.length})"
    }

    fun utf8ByteLength(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    fun deriveChatSubkey(campNetworkKey: ByteArray): ByteArray {
        require(campNetworkKey.size == 32) { "Camp network key must be 32 bytes" }
        return hkdfSha256(ikm = campNetworkKey, info = INFO_SUBKEY, length = 32)
    }

    fun deriveWireKeyId(campNetworkKey: ByteArray): ByteArray {
        require(campNetworkKey.size == 32) { "Camp network key must be 32 bytes" }
        return hkdfSha256(ikm = campNetworkKey, info = INFO_KEY_ID, length = WIRE_KEY_ID_BYTES)
    }

    fun wireKeyIdHex(campNetworkKey: ByteArray): String {
        val id = deriveWireKeyId(campNetworkKey)
        return "%02X%02X".format(id[0].toInt() and 0xFF, id[1].toInt() and 0xFF)
    }

    fun buildAad(version: Byte, wireKeyId: ByteArray, senderIdBytes: ByteArray): ByteArray {
        require(wireKeyId.size == WIRE_KEY_ID_BYTES)
        require(senderIdBytes.size == CAMP_ID_BYTES)
        return ByteBuffer.allocate(1 + 1 + WIRE_KEY_ID_BYTES + CAMP_ID_BYTES)
            .put(MessageType.CAMP_CHAT.value.toByte())
            .put(version)
            .put(wireKeyId)
            .put(senderIdBytes)
            .array()
    }

    fun encrypt(
        campNetworkKey: ByteArray,
        senderCampIdHex: String,
        text: String,
        sentAtMs: Long,
        random: SecureRandom = SecureRandom(),
        messageIdOverride: ByteArray? = null,
        nonceOverride: ByteArray? = null
    ): Pair<ByteArray, String>? {
        if (campNetworkKey.size != 32) return null
        val senderIdBytes = hexToBytes8(senderCampIdHex) ?: return null
        val textBytes = text.toByteArray(Charsets.UTF_8)
        if (textBytes.isEmpty() || textBytes.size > MAX_TEXT_BYTES) return null

        val messageId = messageIdOverride?.also { require(it.size == MESSAGE_ID_BYTES) }
            ?: ByteArray(MESSAGE_ID_BYTES).apply { random.nextBytes(this) }
        val nonce = nonceOverride?.also { require(it.size == NONCE_BYTES) }
            ?: ByteArray(NONCE_BYTES).apply { random.nextBytes(this) }

        val unpaddedLen = PLAINTEXT_HEADER_BYTES + textBytes.size
        val bucketLen = if (unpaddedLen <= BUCKET_SMALL) BUCKET_SMALL else BUCKET_LARGE

        val plaintext = ByteBuffer.allocate(bucketLen).order(ByteOrder.BIG_ENDIAN).apply {
            put(messageId)
            put(senderIdBytes)
            putInt((sentAtMs / 1000L).toInt())
            putShort(textBytes.size.toShort())
            put(textBytes)
        }.array()

        val wireKeyId = deriveWireKeyId(campNetworkKey)
        val subkey = deriveChatSubkey(campNetworkKey)
        val aad = buildAad(FORMAT_VERSION, wireKeyId, senderIdBytes)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(subkey, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)

        val payload = ByteBuffer.allocate(HEADER_BYTES + ciphertext.size)
            .put(FORMAT_VERSION)
            .put(wireKeyId)
            .put(nonce)
            .put(ciphertext)
            .array()

        val msgIdHex = messageId.joinToString("") { "%02x".format(it) }
        return payload to msgIdHex
    }

    fun parseHeader(payload: ByteArray): OuterHeader? {
        val validSmall = HEADER_BYTES + BUCKET_SMALL + GCM_TAG_BYTES
        val validLarge = HEADER_BYTES + BUCKET_LARGE + GCM_TAG_BYTES
        if (payload.size != validSmall && payload.size != validLarge) return null
        if (payload[0] != FORMAT_VERSION) return null
        val wireKeyId = payload.copyOfRange(1, 3)
        val nonce = payload.copyOfRange(3, 15)
        val ciphertext = payload.copyOfRange(15, payload.size)
        return OuterHeader(FORMAT_VERSION, wireKeyId, nonce, ciphertext)
    }

    fun decrypt(
        payload: ByteArray,
        campNetworkKey: ByteArray,
        authenticatedSenderIdHex: String
    ): DecryptedMessage? {
        if (campNetworkKey.size != 32) return null
        val header = parseHeader(payload) ?: return null
        val expectedKeyId = deriveWireKeyId(campNetworkKey)
        if (!MessageDigest.isEqual(header.wireKeyId, expectedKeyId)) return null
        val senderBytes = hexToBytes8(authenticatedSenderIdHex) ?: return null

        val subkey = deriveChatSubkey(campNetworkKey)
        val aad = buildAad(header.version, header.wireKeyId, senderBytes)

        val plaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(subkey, "AES"), GCMParameterSpec(128, header.nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(header.ciphertextAndTag)
        } catch (_: Exception) {
            return null
        }

        if (plaintext.size != BUCKET_SMALL && plaintext.size != BUCKET_LARGE) return null
        val buf = ByteBuffer.wrap(plaintext).order(ByteOrder.BIG_ENDIAN)
        val messageId = ByteArray(MESSAGE_ID_BYTES).also { buf.get(it) }
        val innerCampId = ByteArray(CAMP_ID_BYTES).also { buf.get(it) }
        if (!MessageDigest.isEqual(innerCampId, senderBytes)) return null

        val sentAtSec = buf.int.toLong() and 0xFFFFFFFFL
        val textLen = buf.short.toInt() and 0xFFFF
        if (textLen < 1 || textLen > MAX_TEXT_BYTES) return null
        if (PLAINTEXT_HEADER_BYTES + textLen > plaintext.size) return null

        val textBytes = ByteArray(textLen).also { buf.get(it) }
        // Verify zero padding integrity
        while (buf.hasRemaining()) {
            if (buf.get() != 0.toByte()) return null
        }

        val text = String(textBytes, Charsets.UTF_8)
        return DecryptedMessage(
            messageIdHex = messageId.joinToString("") { "%02x".format(it) },
            campIdHex = innerCampId.joinToString("") { "%02x".format(it) },
            sentAtMs = sentAtSec * 1000L,
            text = text,
            wireKeyIdHex = header.wireKeyIdHex
        )
    }

    private fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // Extract with zero salt (32 bytes of 0x00 per RFC 5869)
        mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        // Expand (length <= 32, single block T(1))
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update(info)
        mac.update(0x01.toByte())
        val okm = mac.doFinal()
        return okm.copyOf(length)
    }

    private fun hexToBytes8(hex: String): ByteArray? {
        val clean = hex.trim().lowercase()
        if (clean.length != 16) return null
        val out = ByteArray(8)
        for (i in 0 until 8) {
            val b = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            out[i] = b.toByte()
        }
        return out
    }
}
