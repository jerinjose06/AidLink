package com.bitchat.android.aidlink.mesh

import android.util.Log
import com.bitchat.android.aidlink.data.local.entity.DeviceLocationEntity
import com.bitchat.android.aidlink.data.repository.LocationRepository
import com.bitchat.android.aidlink.protocol.LocationBeaconCodec
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Receives LOCATION_BEACON (0x35) packets from the mesh layer and stores them in
 * [LocationRepository].
 *
 * Guards:
 * 1. Signature already verified upstream by SecurityManager / BluetoothMeshService.
 * 2. Camp-ID binding: beacon.senderIdBytes must match packet.senderID.
 * 3. Rate limit: at most 1 beacon per sender per [RATE_LIMIT_SEC] seconds.
 * 4. Deduplication: (senderID, sentAtSec) pair.
 * 5. Codec-level guards: timestamp range, coordinate range, accuracy range.
 *
 * No plaintext position, key bytes, or key IDs are logged.
 */
class LocationBeaconBridge(
    private val locationRepository: LocationRepository,
    private val scope: CoroutineScope,
    private val clockSec: () -> Long = { System.currentTimeMillis() / 1000L }
) {

    companion object {
        private const val TAG = "LocationBeaconBridge"
        const val RATE_LIMIT_SEC = 60L
    }

    // key = senderHex; value = last accepted sentAtSec (used for rate-limit window)
    private val lastAcceptedSec = ConcurrentHashMap<String, Long>()
    // Dedup set: "senderHex:sentAtSec"
    private val seenKeys = ConcurrentHashMap<String, Boolean>()

    /**
     * Handle an inbound LOCATION_BEACON routed packet.
     * Returns true if the beacon was accepted and stored.
     */
    fun onInboundPacket(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val senderHex = packet.senderID.toHexString().lowercase()
        val nowSec = clockSec()

        // 1. Codec decode (also validates coordinates, accuracy, timestamp range)
        val beacon = LocationBeaconCodec.decode(packet.payload, nowSec) ?: run {
            Log.d(TAG, "LOCATION_BEACON from sender dropped: codec validation failed")
            return false
        }

        // 2. Camp-ID binding: senderIdBytes in payload must match packet.senderID
        if (!beacon.senderIdBytes.contentEquals(packet.senderID)) {
            Log.d(TAG, "LOCATION_BEACON dropped: sender-ID binding mismatch")
            return false
        }

        // 3. Deduplication
        val dedupKey = "$senderHex:${beacon.sentAtSec}"
        if (seenKeys.putIfAbsent(dedupKey, true) != null) {
            return false // already processed
        }
        // Bounded set: evict entries older than 2× the rate limit window
        if (seenKeys.size > 500) {
            val cutoffVal = nowSec - RATE_LIMIT_SEC * 2
            seenKeys.keys.filter { k ->
                k.substringAfterLast(':').toLongOrNull()?.let { it < cutoffVal } ?: false
            }.forEach { seenKeys.remove(it) }
        }

        // 4. Rate limit: reject if the last accepted beacon for this sender was < RATE_LIMIT_SEC ago
        val lastSec = lastAcceptedSec[senderHex]
        if (lastSec != null && nowSec - lastSec < RATE_LIMIT_SEC) {
            return false
        }
        lastAcceptedSec[senderHex] = nowSec

        // 5. Store
        val entity = DeviceLocationEntity(
            deviceId = senderHex,
            campId = senderHex.take(16),
            lat = beacon.latitudeDeg,
            lon = beacon.longitudeDeg,
            accuracyMetres = beacon.accuracyMetres.toFloat(),
            sentAt = beacon.sentAtSec,
            receivedAt = nowSec * 1000L,
            isPrecise = beacon.isPrecise
        )
        scope.launch {
            runCatching { locationRepository.upsertLocation(entity) }
                .onFailure { Log.e(TAG, "Failed to store location: ${it.message}") }
        }
        return true
    }

    /** Reset rate-limit and dedup state (for testing). */
    internal fun reset() {
        lastAcceptedSec.clear()
        seenKeys.clear()
    }
}
