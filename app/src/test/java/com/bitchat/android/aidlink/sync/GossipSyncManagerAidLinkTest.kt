package com.bitchat.android.aidlink.sync

import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.protocol.AidLinkCodec
import com.bitchat.android.aidlink.security.OrganizerKeyCrypto
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.GossipSyncManager
import com.bitchat.android.sync.PacketIdUtil
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GossipSyncManagerAidLinkTest {

    private var nowMs = 1_764_000_000_000L
    private val campA = "a1b2c3d4e5f60708"

    private fun createSyncManager(maxRecords: Int = 500): GossipSyncManager {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        return GossipSyncManager(
            myPeerID = "1122334455667788",
            scope = scope,
            configProvider = object : GossipSyncManager.ConfigProvider {
                override fun seenCapacity(): Int = 100
                override fun gcsMaxBytes(): Int = 1024
                override fun gcsTargetFpr(): Double = 0.01
            },
            aidLinkRetentionMs = 72L * 3600L * 1000L,
            aidLinkMaxRecords = maxRecords,
            clockMs = { nowMs }
        )
    }

    private fun makeInventoryPacket(itemId: Int, version: Long, tsMs: Long): BitchatPacket {
        val payload = AidLinkCodec.encodeInventoryUpdate(
            AidLinkCodec.InventoryUpdatePayload(
                campIdHex = campA,
                campVersion = version,
                lat = 10.0,
                lon = 76.0,
                lastUpdatedMs = tsMs,
                campName = "Camp Alpha",
                items = listOf(
                    AidLinkCodec.EncodedItem(
                        itemId = itemId,
                        type = ItemType.SHORTAGE,
                        urgency = Urgency.CRITICAL,
                        status = ItemStatus.OPEN,
                        category = ItemCategory.WATER,
                        quantity = 50L,
                        unit = UnitType.BOTTLE,
                        itemName = "Water",
                        itemVersion = version,
                        expiresAtMs = null
                    )
                )
            )
        )!!
        return BitchatPacket(
            version = 1u,
            type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes(campA),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = tsMs.toULong(),
            payload = payload,
            signature = ByteArray(64) { 1 },
            ttl = 7u
        )
    }

    private fun makeTombstonePacket(itemId: Int, version: Long, tsMs: Long): BitchatPacket {
        val payload = AidLinkCodec.encodeTombstone(
            AidLinkCodec.InventoryTombstonePayload(
                campIdHex = campA,
                itemId = itemId,
                finalStatus = ItemStatus.RETRACTED,
                itemVersion = version,
                timestampMs = tsMs
            )
        )!!
        return BitchatPacket(
            version = 1u,
            type = MessageType.INVENTORY_TOMBSTONE.value,
            senderID = hexTo8Bytes(campA),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = tsMs.toULong(),
            payload = payload,
            signature = ByteArray(64) { 2 },
            ttl = 7u
        )
    }

    @Test
    fun newerVersion_evictsOlderFromCacheAndSyncFilter() {
        val mgr = createSyncManager()
        val p1 = makeInventoryPacket(itemId = 1, version = 1L, tsMs = nowMs)
        val id1 = PacketIdUtil.computeIdHex(p1)
        val p2 = makeInventoryPacket(itemId = 1, version = 2L, tsMs = nowMs + 1_000L)
        val id2 = PacketIdUtil.computeIdHex(p2)

        mgr.onPublicPacketSeen(p1)
        assertTrue(mgr.getSyncCandidatePacketIdsForTest().contains(id1))

        mgr.onPublicPacketSeen(p2)
        val idsAfter = mgr.getSyncCandidatePacketIdsForTest()
        assertFalse(idsAfter.contains(id1))
        assertTrue(idsAfter.contains(id2))
        assertEquals(1, mgr.getAidLinkCacheSnapshot().size)
        assertEquals(2L, mgr.getAidLinkCacheSnapshot().first().version)
    }

    @Test
    fun staleOrEqualVersion_isIgnored() {
        val mgr = createSyncManager()
        val p2 = makeInventoryPacket(itemId = 1, version = 2L, tsMs = nowMs)
        val p1 = makeInventoryPacket(itemId = 1, version = 1L, tsMs = nowMs + 9_000L)

        mgr.onPublicPacketSeen(p2)
        mgr.onPublicPacketSeen(p1)

        assertEquals(1, mgr.getAidLinkCacheSnapshot().size)
        assertEquals(2L, mgr.getAidLinkCacheSnapshot().first().version)
    }

    @Test
    fun tombstoneReplacesItem_andExpiresAfter72Hours() {
        val mgr = createSyncManager()
        val p1 = makeInventoryPacket(itemId = 5, version = 1L, tsMs = nowMs)
        val tomb = makeTombstonePacket(itemId = 5, version = 2L, tsMs = nowMs + 5_000L)

        mgr.onPublicPacketSeen(p1)
        mgr.onPublicPacketSeen(tomb)
        assertEquals(1, mgr.getAidLinkCacheSnapshot().size)
        assertEquals(MessageType.INVENTORY_TOMBSTONE.value, mgr.getAidLinkCacheSnapshot().first().packet.type)

        // Still present at 71h
        assertEquals(0, mgr.pruneExpiredAidLinkPackets(nowMs + 71L * 3600L * 1000L))
        assertEquals(1, mgr.getAidLinkCacheSnapshot().size)

        // Expired after 72h
        assertEquals(1, mgr.pruneExpiredAidLinkPackets(nowMs + 72L * 3600L * 1000L + 10_000L))
        assertEquals(0, mgr.getAidLinkCacheSnapshot().size)
    }

    @Test
    fun chatSixHourWindowAndAnnouncePruning_remainUnchanged() {
        val mgr = createSyncManager()
        val announce = BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = hexTo8Bytes(campA),
            recipientID = null,
            timestamp = nowMs.toULong(),
            payload = byteArrayOf(1, 2, 3),
            signature = ByteArray(64),
            ttl = 7u
        )
        val chatMsg = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = hexTo8Bytes(campA),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = nowMs.toULong(),
            payload = "hello".toByteArray(),
            signature = ByteArray(64),
            ttl = 7u
        )
        val aidPkt = makeInventoryPacket(itemId = 1, version = 1L, tsMs = nowMs)

        mgr.onPublicPacketSeen(announce)
        mgr.onPublicPacketSeen(chatMsg)
        mgr.onPublicPacketSeen(aidPkt)

        // After STALE_PEER_TIMEOUT_MS (3 min), chat announce is removed but 72h AidLink record survives
        nowMs += AppConstants.Mesh.STALE_PEER_TIMEOUT_MS + 1_000L
        mgr.removeAnnouncementForPeer(campA)
        assertEquals(1, mgr.getAidLinkCacheSnapshot().size)
        assertFalse(mgr.getSyncCandidatePacketIdsForTest().contains(PacketIdUtil.computeIdHex(chatMsg)))
        assertTrue(mgr.getSyncCandidatePacketIdsForTest().contains(PacketIdUtil.computeIdHex(aidPkt)))
    }

    @Test
    fun cacheBound_evictsTombstonesAndLowUrgencyBeforeCriticalShortages() {
        val mgr = createSyncManager(maxRecords = 2)
        val criticalPkt = makeInventoryPacket(itemId = 1, version = 1L, tsMs = nowMs) // CRITICAL
        val lowPayload = AidLinkCodec.encodeInventoryUpdate(
            AidLinkCodec.InventoryUpdatePayload(
                campIdHex = campA,
                campVersion = 1L,
                lat = 10.0,
                lon = 76.0,
                lastUpdatedMs = nowMs + 1_000L,
                campName = "Camp Alpha",
                items = listOf(
                    AidLinkCodec.EncodedItem(
                        itemId = 2,
                        type = ItemType.SURPLUS,
                        urgency = Urgency.LOW,
                        status = ItemStatus.OPEN,
                        category = ItemCategory.WATER,
                        quantity = 10L,
                        unit = UnitType.BOTTLE,
                        itemName = "Water",
                        itemVersion = 1L,
                        expiresAtMs = null
                    )
                )
            )
        )!!
        val lowPkt = BitchatPacket(
            version = 1u,
            type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes(campA),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (nowMs + 1_000L).toULong(),
            payload = lowPayload,
            signature = ByteArray(64) { 1 },
            ttl = 7u
        )
        val tombPkt = makeTombstonePacket(itemId = 3, version = 1L, tsMs = nowMs + 2_000L)

        mgr.onPublicPacketSeen(criticalPkt)
        mgr.onPublicPacketSeen(tombPkt)
        // Adding LOW urgency exceeds cap 2 -> tombstone (itemId 3) is evicted first
        mgr.onPublicPacketSeen(lowPkt)

        val remainingIds = mgr.getAidLinkCacheSnapshot()
            .map { AidLinkCodec.decodeInventoryUpdate(it.packet.payload)!!.items.first().itemId }
            .toSet()
        assertEquals(setOf(1, 2), remainingIds)
    }

    @Test
    fun syncResponse_returnsOriginalSignedPacketIntactAndRespects500RecordFilterBudget() = runBlocking {
        val mgr = createSyncManager(maxRecords = 500)
        val sentToPeer = mutableListOf<BitchatPacket>()
        mgr.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) = Unit
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
                sentToPeer.add(packet)
            }
            override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket = packet
        }

        val (priv, pub) = OrganizerKeyCrypto.generateEd25519Keypair()
        val pkt = makeInventoryPacket(itemId = 1, version = 1L, tsMs = nowMs)
        pkt.signature = OrganizerKeyCrypto.signEd25519(priv, pkt.toBinaryDataForSigning()!!)
        mgr.onPublicPacketSeen(pkt)

        // Empty filter request -> responder must return original signed packet with TTL=0
        mgr.handleRequestSync("peer-b", RequestSyncPacket(p = 7, m = 128L, data = ByteArray(0)))
        delay(50L)
        assertEquals(1, sentToPeer.size)
        val returned = sentToPeer.first()
        assertEquals(0.toUByte(), returned.ttl)
        assertArrayEquals(pkt.signature, returned.signature)
        assertTrue(OrganizerKeyCrypto.verifyEd25519(pub, returned.toBinaryDataForSigning()!!, returned.signature!!))

        // Fill up to 500 records and verify snapshot respects maxBytes (1024 B)
        for (i in 2..500) {
            mgr.onPublicPacketSeen(makeInventoryPacket(itemId = i, version = 1L, tsMs = nowMs + i))
        }
        assertEquals(500, mgr.getAidLinkCacheSnapshot().size)
        assertTrue(mgr.getSyncCandidatePacketIdsForTest().size <= 100)
    }

    private fun hexTo8Bytes(hex: String): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
