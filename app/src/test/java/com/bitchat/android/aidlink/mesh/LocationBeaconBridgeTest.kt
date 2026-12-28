package com.bitchat.android.aidlink.mesh

import com.bitchat.android.aidlink.data.local.entity.DeviceLocationEntity
import com.bitchat.android.aidlink.data.repository.LocationRepository
import com.bitchat.android.aidlink.protocol.LocationBeaconCodec
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocationBeaconBridgeTest {

    private class FakeLocationRepository : LocationRepository {
        val items = linkedMapOf<String, DeviceLocationEntity>()
        private val flow = MutableStateFlow<List<DeviceLocationEntity>>(emptyList())

        override suspend fun upsertLocation(entity: DeviceLocationEntity) {
            items[entity.deviceId] = entity
            flow.value = items.values.toList()
        }

        override fun locations(): Flow<List<DeviceLocationEntity>> = flow

        override suspend fun clearAll() {
            items.clear()
            flow.value = emptyList()
        }
    }

    private fun makePacket(
        senderId: ByteArray,
        payloadSenderId: ByteArray = senderId,
        sentAtSec: Long,
        lat: Double = 10.0,
        lon: Double = 20.0
    ): RoutedPacket {
        val payload = LocationBeaconCodec.encode(
            LocationBeaconCodec.LocationBeacon(
                formatVersion = 1,
                senderIdBytes = payloadSenderId,
                latitudeDeg = lat,
                longitudeDeg = lon,
                accuracyMetres = 15,
                sentAtSec = sentAtSec,
                isPrecise = true
            )
        )
        val pkt = BitchatPacket(
            version = 1u,
            type = MessageType.LOCATION_BEACON.value,
            senderID = senderId,
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (sentAtSec * 1000L).toULong(),
            payload = payload,
            signature = ByteArray(64),
            ttl = 7u
        )
        return RoutedPacket(pkt)
    }

    @Test
    fun `rejects beacon when payload senderId does not match packet senderID`() {
        var nowSec = 1_700_000_000L
        val repo = FakeLocationRepository()
        val bridge = LocationBeaconBridge(repo, TestScope(UnconfinedTestDispatcher()), clockSec = { nowSec })

        val idA = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val idB = byteArrayOf(9, 9, 9, 9, 9, 9, 9, 9)
        val accepted = bridge.onInboundPacket(makePacket(senderId = idA, payloadSenderId = idB, sentAtSec = nowSec))
        assertFalse(accepted)
        assertTrue(repo.items.isEmpty())
    }

    @Test
    fun `rate limits second beacon within 60 seconds and accepts after 60 seconds`() {
        var nowSec = 1_700_000_000L
        val repo = FakeLocationRepository()
        val bridge = LocationBeaconBridge(repo, TestScope(UnconfinedTestDispatcher()), clockSec = { nowSec })

        val idA = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        assertTrue(bridge.onInboundPacket(makePacket(senderId = idA, sentAtSec = nowSec, lat = 10.0)))
        assertEquals(1, repo.items.size)

        // 30s later -> rate limited
        nowSec += 30
        assertFalse(bridge.onInboundPacket(makePacket(senderId = idA, sentAtSec = nowSec, lat = 11.0)))
        assertEquals(10.0, repo.items.values.first().lat, 1e-6)

        // 60s total elapsed -> accepted and overwrites latest position
        nowSec += 30
        assertTrue(bridge.onInboundPacket(makePacket(senderId = idA, sentAtSec = nowSec, lat = 12.0)))
        assertEquals(12.0, repo.items.values.first().lat, 1e-6)
    }

    @Test
    fun `deduplicates identical senderId and sentAtSec`() {
        var nowSec = 1_700_000_000L
        val repo = FakeLocationRepository()
        val bridge = LocationBeaconBridge(repo, TestScope(UnconfinedTestDispatcher()), clockSec = { nowSec })

        val idA = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val pkt = makePacket(senderId = idA, sentAtSec = nowSec)
        assertTrue(bridge.onInboundPacket(pkt))

        nowSec += 120 // past rate limit, but same sentAtSec
        assertFalse(bridge.onInboundPacket(pkt))
    }
}
