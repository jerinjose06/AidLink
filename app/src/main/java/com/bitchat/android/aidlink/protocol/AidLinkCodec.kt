package com.bitchat.android.aidlink.protocol

import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin, big-endian binary codec for AidLink protocol payloads carried inside
 * [com.bitchat.android.protocol.BitchatPacket].
 *
 * Envelope overhead for a signed v1 broadcast BitchatPacket is 93 bytes
 * (13 B header + 8 B senderID + 8 B recipientID + 64 B Ed25519 signature).
 * Capping AidLink payloads at [MAX_PACKET_BYTES] (400 B) keeps the full on-air packet
 * <= 493 B, strictly below [FragmentManager]'s 512 B threshold so AidLink packets
 * never fragment.
 *
 * Unknown enum ordinals and invalid UTF-8 are rejected (returning null), and trailing
 * non-TLV bytes are rejected.
 */
object AidLinkCodec {
    const val PAYLOAD_FORMAT_VERSION: Int = 1
    const val CAMP_ID_BYTES: Int = 8
    const val EXCHANGE_ID_BYTES: Int = 8
    const val MAX_CAMP_NAME_UTF8_BYTES: Int = 32
    const val MAX_ITEM_NAME_UTF8_BYTES: Int = 24
    const val MAX_PACKET_BYTES: Int = 400
    const val MAX_ITEMS_PER_PACKET: Int = 20

    data class TlvExtension(
        val tag: Int,
        val value: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is TlvExtension) return false
            return tag == other.tag && value.contentEquals(other.value)
        }

        override fun hashCode(): Int = 31 * tag + value.contentHashCode()
    }

    data class EncodedItem(
        val itemId: Int, // uint16 (0..65535)
        val type: ItemType,
        val urgency: Urgency,
        val status: ItemStatus,
        val category: ItemCategory,
        val quantity: Long, // uint32
        val unit: UnitType,
        val itemName: String,
        val itemVersion: Long, // uint32
        val expiresAtMs: Long? // null -> 0 epoch seconds on wire
    )

    data class InventoryUpdatePayload(
        val campIdHex: String,
        val campVersion: Long, // uint32
        val lat: Double,
        val lon: Double,
        val lastUpdatedMs: Long,
        val campName: String,
        val items: List<EncodedItem>,
        val tlvs: List<TlvExtension> = emptyList()
    )

    data class InventoryTombstonePayload(
        val campIdHex: String,
        val itemId: Int, // uint16
        val finalStatus: ItemStatus, // FULFILLED or RETRACTED
        val itemVersion: Long, // uint32
        val timestampMs: Long,
        val tlvs: List<TlvExtension> = emptyList()
    )

    data class ExchangePayload(
        val exchangeIdHex: String,
        val fromCampIdHex: String,
        val toCampIdHex: String,
        val category: ItemCategory,
        val quantity: Long, // uint32
        val status: ExchangeStatus,
        val version: Long, // uint32
        val timestampMs: Long,
        val itemName: String,
        val tlvs: List<TlvExtension> = emptyList()
    )

    // --- INVENTORY_UPDATE (0x30) ---

    fun encodeInventoryUpdate(payload: InventoryUpdatePayload): ByteArray? {
        val campId = parseFixedHex(payload.campIdHex, CAMP_ID_BYTES) ?: return null
        val campNameBytes = payload.campName.trim().toByteArray(Charsets.UTF_8)
        if (campNameBytes.size > MAX_CAMP_NAME_UTF8_BYTES) return null
        if (payload.items.size > MAX_ITEMS_PER_PACKET) return null
        if (payload.campVersion !in 1L..0xFFFF_FFFFL) return null
        if (!payload.lat.isFinite() || !payload.lon.isFinite() ||
            payload.lat !in -90.0..90.0 || payload.lon !in -180.0..180.0
        ) return null

        val itemChunks = ArrayList<ByteArray>(payload.items.size)
        var totalSize = 1 + CAMP_ID_BYTES + 4 + 4 + 4 + 4 + 1 + campNameBytes.size + 1

        for (item in payload.items) {
            if (item.itemId !in 0..0xFFFF) return null
            if (item.quantity !in 1L..0xFFFF_FFFFL) return null
            if (item.itemVersion !in 1L..0xFFFF_FFFFL) return null
            val nameBytes = item.itemName.trim().toByteArray(Charsets.UTF_8)
            if (nameBytes.isEmpty() || nameBytes.size > MAX_ITEM_NAME_UTF8_BYTES) return null

            val itemSize = 2 + 1 + 1 + 4 + 1 + 1 + nameBytes.size + 4 + 4
            val buf = ByteBuffer.allocate(itemSize).order(ByteOrder.BIG_ENDIAN)
            buf.putShort(item.itemId.toShort())
            buf.put(packFlags(item.type, item.urgency, item.status).toByte())
            buf.put(item.category.ordinal.toByte())
            buf.putInt(item.quantity.toInt())
            buf.put(item.unit.ordinal.toByte())
            buf.put(nameBytes.size.toByte())
            buf.put(nameBytes)
            buf.putInt(item.itemVersion.toInt())
            buf.putInt(msToEpochSeconds(item.expiresAtMs ?: 0L).toInt())
            val bytes = buf.array()
            itemChunks.add(bytes)
            totalSize += bytes.size
        }

        val tlvBytes = encodeTlvs(payload.tlvs) ?: return null
        totalSize += tlvBytes.size
        if (totalSize > MAX_PACKET_BYTES) return null

        val out = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        out.put(PAYLOAD_FORMAT_VERSION.toByte())
        out.put(campId)
        out.putInt(payload.campVersion.toInt())
        out.putInt(toMicrodegrees(payload.lat))
        out.putInt(toMicrodegrees(payload.lon))
        out.putInt(msToEpochSeconds(payload.lastUpdatedMs).toInt())
        out.put(campNameBytes.size.toByte())
        out.put(campNameBytes)
        out.put(payload.items.size.toByte())
        for (chunk in itemChunks) {
            out.put(chunk)
        }
        out.put(tlvBytes)
        return out.array()
    }

    fun decodeInventoryUpdate(data: ByteArray): InventoryUpdatePayload? {
        if (data.size > MAX_PACKET_BYTES) return null
        return runCatching {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            if (buf.remaining() < 1) return null
            val version = buf.get().toInt() and 0xFF
            if (version != PAYLOAD_FORMAT_VERSION) return null

            if (buf.remaining() < CAMP_ID_BYTES + 16 + 1) return null
            val campIdBytes = ByteArray(CAMP_ID_BYTES)
            buf.get(campIdBytes)
            val campVersion = buf.getInt().toLong() and 0xFFFF_FFFFL
            if (campVersion == 0L) return null
            val lat = fromMicrodegrees(buf.getInt())
            val lon = fromMicrodegrees(buf.getInt())
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            val lastUpdatedMs = epochSecondsToMs(buf.getInt().toLong() and 0xFFFF_FFFFL)
            val campNameLen = buf.get().toInt() and 0xFF
            if (campNameLen > MAX_CAMP_NAME_UTF8_BYTES || buf.remaining() < campNameLen + 1) return null
            val campNameBytes = ByteArray(campNameLen)
            buf.get(campNameBytes)
            val campName = decodeStrictUtf8(campNameBytes) ?: return null

            val itemCount = buf.get().toInt() and 0xFF
            if (itemCount > MAX_ITEMS_PER_PACKET) return null

            val items = ArrayList<EncodedItem>(itemCount)
            for (i in 0 until itemCount) {
                if (buf.remaining() < 2 + 1 + 1 + 4 + 1 + 1) return null
                val itemId = buf.getShort().toInt() and 0xFFFF
                val packed = buf.get().toInt() and 0xFF
                val (type, urgency, status) = unpackFlags(packed) ?: return null
                val categoryIdx = buf.get().toInt() and 0xFF
                val category = ItemCategory.entries.getOrNull(categoryIdx) ?: return null
                val quantity = buf.getInt().toLong() and 0xFFFF_FFFFL
                if (quantity == 0L) return null
                val unitIdx = buf.get().toInt() and 0xFF
                val unit = UnitType.entries.getOrNull(unitIdx) ?: return null
                val itemNameLen = buf.get().toInt() and 0xFF
                if (itemNameLen == 0 || itemNameLen > MAX_ITEM_NAME_UTF8_BYTES || buf.remaining() < itemNameLen + 8) {
                    return null
                }
                val itemNameBytes = ByteArray(itemNameLen)
                buf.get(itemNameBytes)
                val itemName = decodeStrictUtf8(itemNameBytes) ?: return null
                val itemVersion = buf.getInt().toLong() and 0xFFFF_FFFFL
                if (itemVersion == 0L) return null
                val expiresSec = buf.getInt().toLong() and 0xFFFF_FFFFL
                val expiresAtMs = if (expiresSec == 0L) null else epochSecondsToMs(expiresSec)

                items.add(
                    EncodedItem(
                        itemId = itemId,
                        type = type,
                        urgency = urgency,
                        status = status,
                        category = category,
                        quantity = quantity,
                        unit = unit,
                        itemName = itemName,
                        itemVersion = itemVersion,
                        expiresAtMs = expiresAtMs
                    )
                )
            }

            val tlvs = decodeTlvs(buf) ?: return null
            InventoryUpdatePayload(
                campIdHex = bytesToHex(campIdBytes),
                campVersion = campVersion,
                lat = lat,
                lon = lon,
                lastUpdatedMs = lastUpdatedMs,
                campName = campName,
                items = items,
                tlvs = tlvs
            )
        }.getOrNull()
    }

    // --- INVENTORY_TOMBSTONE (0x31) ---

    fun encodeTombstone(payload: InventoryTombstonePayload): ByteArray? {
        val campId = parseFixedHex(payload.campIdHex, CAMP_ID_BYTES) ?: return null
        if (payload.itemId !in 0..0xFFFF) return null
        if (payload.finalStatus != ItemStatus.FULFILLED && payload.finalStatus != ItemStatus.RETRACTED) return null
        if (payload.itemVersion !in 1L..0xFFFF_FFFFL) return null
        val tlvBytes = encodeTlvs(payload.tlvs) ?: return null

        val total = 1 + CAMP_ID_BYTES + 2 + 1 + 4 + 4 + tlvBytes.size
        if (total > MAX_PACKET_BYTES) return null

        val out = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        out.put(PAYLOAD_FORMAT_VERSION.toByte())
        out.put(campId)
        out.putShort(payload.itemId.toShort())
        out.put(payload.finalStatus.ordinal.toByte())
        out.putInt(payload.itemVersion.toInt())
        out.putInt(msToEpochSeconds(payload.timestampMs).toInt())
        out.put(tlvBytes)
        return out.array()
    }

    fun decodeTombstone(data: ByteArray): InventoryTombstonePayload? {
        if (data.size > MAX_PACKET_BYTES) return null
        return runCatching {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            if (buf.remaining() < 1 + CAMP_ID_BYTES + 2 + 1 + 4 + 4) return null
            val version = buf.get().toInt() and 0xFF
            if (version != PAYLOAD_FORMAT_VERSION) return null

            val campIdBytes = ByteArray(CAMP_ID_BYTES)
            buf.get(campIdBytes)
            val itemId = buf.getShort().toInt() and 0xFFFF
            val statusIdx = buf.get().toInt() and 0xFF
            val status = ItemStatus.entries.getOrNull(statusIdx) ?: return null
            if (status != ItemStatus.FULFILLED && status != ItemStatus.RETRACTED) return null
            val itemVersion = buf.getInt().toLong() and 0xFFFF_FFFFL
            if (itemVersion == 0L) return null
            val timestampMs = epochSecondsToMs(buf.getInt().toLong() and 0xFFFF_FFFFL)
            val tlvs = decodeTlvs(buf) ?: return null

            InventoryTombstonePayload(
                campIdHex = bytesToHex(campIdBytes),
                itemId = itemId,
                finalStatus = status,
                itemVersion = itemVersion,
                timestampMs = timestampMs,
                tlvs = tlvs
            )
        }.getOrNull()
    }

    // --- EXCHANGE_PROPOSAL (0x32) & EXCHANGE_ACK (0x33) ---

    fun encodeExchange(payload: ExchangePayload): ByteArray? {
        val exId = parseFixedHex(payload.exchangeIdHex, EXCHANGE_ID_BYTES) ?: return null
        val fromCamp = parseFixedHex(payload.fromCampIdHex, CAMP_ID_BYTES) ?: return null
        val toCamp = parseFixedHex(payload.toCampIdHex, CAMP_ID_BYTES) ?: return null
        if (payload.quantity !in 1L..0xFFFF_FFFFL) return null
        if (payload.version !in 1L..0xFFFF_FFFFL) return null
        val nameBytes = payload.itemName.trim().toByteArray(Charsets.UTF_8)
        if (nameBytes.isEmpty() || nameBytes.size > MAX_ITEM_NAME_UTF8_BYTES) return null
        val tlvBytes = encodeTlvs(payload.tlvs) ?: return null

        val total = 1 + EXCHANGE_ID_BYTES + CAMP_ID_BYTES + CAMP_ID_BYTES + 1 + 4 + 1 + 4 + 4 + 1 + nameBytes.size + tlvBytes.size
        if (total > MAX_PACKET_BYTES) return null

        val out = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        out.put(PAYLOAD_FORMAT_VERSION.toByte())
        out.put(exId)
        out.put(fromCamp)
        out.put(toCamp)
        out.put(payload.category.ordinal.toByte())
        out.putInt(payload.quantity.toInt())
        out.put(payload.status.ordinal.toByte())
        out.putInt(payload.version.toInt())
        out.putInt(msToEpochSeconds(payload.timestampMs).toInt())
        out.put(nameBytes.size.toByte())
        out.put(nameBytes)
        out.put(tlvBytes)
        return out.array()
    }

    fun decodeExchange(data: ByteArray): ExchangePayload? {
        if (data.size > MAX_PACKET_BYTES) return null
        return runCatching {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            val minSize = 1 + EXCHANGE_ID_BYTES + CAMP_ID_BYTES + CAMP_ID_BYTES + 1 + 4 + 1 + 4 + 4 + 1
            if (buf.remaining() < minSize) return null
            val formatVersion = buf.get().toInt() and 0xFF
            if (formatVersion != PAYLOAD_FORMAT_VERSION) return null

            val exIdBytes = ByteArray(EXCHANGE_ID_BYTES).also { buf.get(it) }
            val fromCampBytes = ByteArray(CAMP_ID_BYTES).also { buf.get(it) }
            val toCampBytes = ByteArray(CAMP_ID_BYTES).also { buf.get(it) }
            val category = ItemCategory.entries.getOrNull(buf.get().toInt() and 0xFF) ?: return null
            val quantity = buf.getInt().toLong() and 0xFFFF_FFFFL
            if (quantity == 0L) return null
            val status = ExchangeStatus.entries.getOrNull(buf.get().toInt() and 0xFF) ?: return null
            val version = buf.getInt().toLong() and 0xFFFF_FFFFL
            if (version == 0L) return null
            val timestampMs = epochSecondsToMs(buf.getInt().toLong() and 0xFFFF_FFFFL)
            val nameLen = buf.get().toInt() and 0xFF
            if (nameLen == 0 || nameLen > MAX_ITEM_NAME_UTF8_BYTES || buf.remaining() < nameLen) return null
            val nameBytes = ByteArray(nameLen).also { buf.get(it) }
            val itemName = decodeStrictUtf8(nameBytes) ?: return null
            val tlvs = decodeTlvs(buf) ?: return null

            ExchangePayload(
                exchangeIdHex = bytesToHex(exIdBytes),
                fromCampIdHex = bytesToHex(fromCampBytes),
                toCampIdHex = bytesToHex(toCampBytes),
                category = category,
                quantity = quantity,
                status = status,
                version = version,
                timestampMs = timestampMs,
                itemName = itemName,
                tlvs = tlvs
            )
        }.getOrNull()
    }

    // --- Helpers ---

    private fun packFlags(type: ItemType, urgency: Urgency, status: ItemStatus): Int {
        val typeBits = (type.ordinal and 0x03) shl 6
        val urgencyBits = (urgency.ordinal and 0x03) shl 4
        val statusBits = status.ordinal and 0x0F
        return typeBits or urgencyBits or statusBits
    }

    private fun unpackFlags(packed: Int): Triple<ItemType, Urgency, ItemStatus>? {
        val typeIdx = (packed ushr 6) and 0x03
        val urgencyIdx = (packed ushr 4) and 0x03
        val statusIdx = packed and 0x0F
        val type = ItemType.entries.getOrNull(typeIdx) ?: return null
        val urgency = Urgency.entries.getOrNull(urgencyIdx) ?: return null
        val status = ItemStatus.entries.getOrNull(statusIdx) ?: return null
        return Triple(type, urgency, status)
    }

    private fun encodeTlvs(tlvs: List<TlvExtension>): ByteArray? {
        if (tlvs.isEmpty()) return ByteArray(0)
        var total = 0
        for (tlv in tlvs) {
            if (tlv.tag !in 0..255 || tlv.value.size > 255) return null
            total += 2 + tlv.value.size
        }
        val buf = ByteBuffer.allocate(total)
        for (tlv in tlvs) {
            buf.put(tlv.tag.toByte())
            buf.put(tlv.value.size.toByte())
            buf.put(tlv.value)
        }
        return buf.array()
    }

    private fun decodeTlvs(buf: ByteBuffer): List<TlvExtension>? {
        if (!buf.hasRemaining()) return emptyList()
        val list = mutableListOf<TlvExtension>()
        while (buf.hasRemaining()) {
            if (buf.remaining() < 2) return null
            val tag = buf.get().toInt() and 0xFF
            val len = buf.get().toInt() and 0xFF
            if (buf.remaining() < len) return null
            val value = ByteArray(len)
            buf.get(value)
            list.add(TlvExtension(tag, value))
        }
        return list
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            null
        }
    }

    fun msToEpochSeconds(ms: Long): Long = (ms.coerceAtLeast(0L) / 1000L).coerceAtMost(0xFFFF_FFFFL)
    fun epochSecondsToMs(sec: Long): Long = sec * 1000L

    private fun toMicrodegrees(deg: Double): Int = (deg * 1_000_000.0).roundToInt()
    private fun fromMicrodegrees(micro: Int): Double = micro.toDouble() / 1_000_000.0

    private fun parseFixedHex(hex: String, expectedBytes: Int): ByteArray? {
        val clean = hex.trim()
        if (clean.length != expectedBytes * 2) return null
        val out = ByteArray(expectedBytes)
        for (i in 0 until expectedBytes) {
            val v = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            out[i] = v.toByte()
        }
        return out
    }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(Locale.US, it) }
}
