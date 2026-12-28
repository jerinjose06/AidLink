package com.bitchat.android.aidlink.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Codec for the LOCATION_BEACON (0x35) wire format.
 *
 * Wire layout (24 bytes, big-endian):
 * ```
 * Offset  Bytes  Field
 *  0       1     formatVersion (= 1)
 *  1       8     senderCampId  (8 raw bytes of the sender's peer ID, same bytes in BitchatPacket.senderID)
 *  9       4     latitudeMicro  (Int32, degrees × 1_000_000, range ±90_000_000)
 * 13       4     longitudeMicro (Int32, degrees × 1_000_000, range ±180_000_000)
 * 17       2     accuracyMetres (UInt16, 0–10 000)
 * 19       4     sentAtSec      (UInt32, Unix epoch seconds)
 * 23       1     flags          (bit 0 = isPrecise)
 * Total   24
 * ```
 *
 * Rate limit: one beacon per sender per 60 seconds.
 * Deduplication key: (senderID bytes, sentAtSec).
 * Timestamps older than 7 days or more than 1 day in the future are rejected as an extra
 * guard (not the main replay protection, which is the tombstone-based message-ID window).
 * No encryption: position is shared openly with nearby peers.
 * Display names come from CampRepository / PeerManager; never from this payload.
 */
object LocationBeaconCodec {

    const val FORMAT_VERSION: Byte = 1
    const val PAYLOAD_SIZE = 24
    private const val FLAG_IS_PRECISE: Int = 0x01

    // Generous clock-skew tolerances: wrong phone clocks are common in the field.
    private const val MAX_FUTURE_SEC = 24 * 3600L         // 1 day ahead
    private const val MAX_PAST_SEC = 7 * 24 * 3600L       // 7 days old

    data class LocationBeacon(
        val formatVersion: Int,
        /** Raw 8-byte sender peer ID, copied from BitchatPacket.senderID. */
        val senderIdBytes: ByteArray,
        /** Latitude in degrees (range ±90). */
        val latitudeDeg: Double,
        /** Longitude in degrees (range ±180). */
        val longitudeDeg: Double,
        /** Accuracy radius in metres (0–10 000). */
        val accuracyMetres: Int,
        /** Unix epoch seconds when the beacon was sent. */
        val sentAtSec: Long,
        /** True when ACCESS_FINE_LOCATION was used (accuracy < ~100 m). */
        val isPrecise: Boolean
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is LocationBeacon) return false
            return formatVersion == other.formatVersion &&
                senderIdBytes.contentEquals(other.senderIdBytes) &&
                latitudeDeg == other.latitudeDeg &&
                longitudeDeg == other.longitudeDeg &&
                accuracyMetres == other.accuracyMetres &&
                sentAtSec == other.sentAtSec &&
                isPrecise == other.isPrecise
        }

        override fun hashCode(): Int {
            var r = formatVersion
            r = 31 * r + senderIdBytes.contentHashCode()
            r = 31 * r + latitudeDeg.hashCode()
            r = 31 * r + longitudeDeg.hashCode()
            r = 31 * r + accuracyMetres
            r = 31 * r + sentAtSec.hashCode()
            r = 31 * r + isPrecise.hashCode()
            return r
        }
    }

    /** Encode a [LocationBeacon] to the 24-byte wire payload. */
    fun encode(beacon: LocationBeacon): ByteArray {
        val buf = ByteBuffer.allocate(PAYLOAD_SIZE).order(ByteOrder.BIG_ENDIAN)
        buf.put(FORMAT_VERSION)
        // senderIdBytes: exactly 8 bytes
        val idBytes = beacon.senderIdBytes.copyOf(8)
        buf.put(idBytes)
        buf.putInt((beacon.latitudeDeg * 1_000_000.0).toInt())
        buf.putInt((beacon.longitudeDeg * 1_000_000.0).toInt())
        // UInt16 clamped to [0, 10000]
        val acc = beacon.accuracyMetres.coerceIn(0, 10_000)
        buf.putShort(acc.toShort())
        // UInt32: store as Int32 (same bit pattern for values ≤ Int.MAX_VALUE)
        buf.putInt(beacon.sentAtSec.toInt())
        buf.put(if (beacon.isPrecise) FLAG_IS_PRECISE.toByte() else 0)
        return buf.array()
    }

    /**
     * Decode a 24-byte wire payload.
     *
     * Returns null when:
     * - payload is not exactly [PAYLOAD_SIZE] bytes
     * - formatVersion is not 1
     * - latitude out of ±90° or longitude out of ±180°
     * - accuracy out of [0, 10 000]
     * - sentAtSec is more than [MAX_FUTURE_SEC] in the future or more than [MAX_PAST_SEC] in the past
     */
    fun decode(bytes: ByteArray, nowSec: Long = System.currentTimeMillis() / 1000): LocationBeacon? {
        if (bytes.size < PAYLOAD_SIZE) return null
        val buf = ByteBuffer.wrap(bytes, 0, PAYLOAD_SIZE).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get().toInt() and 0xFF
        if (version != 1) return null

        val idBytes = ByteArray(8).also { buf.get(it) }
        val latMicro = buf.getInt()
        val lonMicro = buf.getInt()
        val accRaw = buf.getShort().toInt() and 0xFFFF
        val sentAtSec = buf.getInt().toLong() and 0xFFFFFFFFL
        val flags = buf.get().toInt() and 0xFF

        val latDeg = latMicro / 1_000_000.0
        val lonDeg = lonMicro / 1_000_000.0

        if (latDeg < -90.0 || latDeg > 90.0) return null
        if (lonDeg < -180.0 || lonDeg > 180.0) return null
        if (accRaw > 10_000) return null

        // Extra clock guard — generous enough for wrong phone clocks
        if (sentAtSec > nowSec + MAX_FUTURE_SEC) return null
        if (sentAtSec < nowSec - MAX_PAST_SEC) return null

        return LocationBeacon(
            formatVersion = version,
            senderIdBytes = idBytes,
            latitudeDeg = latDeg,
            longitudeDeg = lonDeg,
            accuracyMetres = accRaw,
            sentAtSec = sentAtSec,
            isPrecise = (flags and FLAG_IS_PRECISE) != 0
        )
    }
}
