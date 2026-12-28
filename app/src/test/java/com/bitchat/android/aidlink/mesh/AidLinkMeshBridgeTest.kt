package com.bitchat.android.aidlink.mesh

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.aidlink.data.local.AidLinkDatabase
import com.bitchat.android.aidlink.data.local.repository.RoomCampRepository
import com.bitchat.android.aidlink.data.local.repository.RoomExchangeRepository
import com.bitchat.android.aidlink.data.local.repository.RoomInventoryRepository
import com.bitchat.android.aidlink.data.local.repository.RoomSyncStateRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.protocol.AidLinkCodec
import com.bitchat.android.aidlink.security.OrganizerKeyCrypto
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.bitchat.android.aidlink.security.TrustedOrganizerKey
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * Workaround: targetSdk 37 is not supported by Robolectric 4.15, so pin sdk = 35 here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AidLinkMeshBridgeTest {

    private lateinit var db: AidLinkDatabase
    private lateinit var campRepo: RoomCampRepository
    private lateinit var inventoryRepo: RoomInventoryRepository
    private lateinit var exchangeRepo: RoomExchangeRepository
    private lateinit var syncStateRepo: RoomSyncStateRepository
    private lateinit var orgRepo: FakeOrganizerKeyRepo
    private lateinit var fakeTransport: FakeMeshTransport
    private lateinit var bridge: AidLinkMeshBridge
    private var nowMs = 1_764_000_000_000L

    private class FakeOrganizerKeyRepo : OrganizerKeyRepository {
        private val flow = MutableStateFlow<TrustedOrganizerKey?>(null)
        private var priv: ByteArray? = null
        override fun observeTrustedKey(): Flow<TrustedOrganizerKey?> = flow
        override fun getTrustedKeyOnce(): TrustedOrganizerKey? = flow.value
        override fun hasOrganizerPrivateKey(): Boolean = priv != null
        override fun getOrganizerPublicKey(): TrustedOrganizerKey? = flow.value
        override fun generateOrganizerKeypair(): TrustedOrganizerKey {
            val (pr, pu) = OrganizerKeyCrypto.generateEd25519Keypair()
            priv = pr
            val t = TrustedOrganizerKey(OrganizerKeyCrypto.bytesToHex(pu), OrganizerKeyCrypto.computeFingerprint(pu), 1L)
            flow.value = t
            return t
        }
        override fun trustPublicKey(rawInput: String): Result<TrustedOrganizerKey> = Result.failure(UnsupportedOperationException())
        override fun revokeTrustedKey() { flow.value = null }
        override fun signAsOrganizer(payload: ByteArray): ByteArray? = priv?.let { OrganizerKeyCrypto.signEd25519(it, payload) }
        override fun verifyWithTrustedKey(payload: ByteArray, signature: ByteArray): Boolean {
            val hex = flow.value?.publicKeyHex ?: return false
            val bytes = OrganizerKeyCrypto.hexToBytesOrNull(hex) ?: return false
            return OrganizerKeyCrypto.verifyEd25519(bytes, payload, signature)
        }
        override fun clearAllOnPanic() { priv = null; flow.value = null }
    }

    private class FakeMeshTransport(override val localCampId: String) : AidLinkMeshTransport {
        var announceCount = 0
        val broadcasts = mutableListOf<Pair<MessageType, ByteArray>>()
        val seededGossip = mutableListOf<BitchatPacket>()
        override fun sendBroadcastAnnounce() { announceCount++ }
        override fun broadcastAidLinkPacket(type: MessageType, payload: ByteArray) {
            broadcasts.add(type to payload)
        }
        override fun seedGossipPacket(packet: BitchatPacket) {
            seededGossip.add(packet)
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AidLinkDatabase::class.java).allowMainThreadQueries().build()
        campRepo = RoomCampRepository(db.campDao())
        inventoryRepo = RoomInventoryRepository(db.inventoryItemDao(), db.purgedItemMarkerDao())
        exchangeRepo = RoomExchangeRepository(db.exchangeDao())
        syncStateRepo = RoomSyncStateRepository(db.syncStateDao(), db.peerDao())
        orgRepo = FakeOrganizerKeyRepo()
        fakeTransport = FakeMeshTransport("a1b2c3d4e5f60708")
        bridge = AidLinkMeshBridge(
            transport = fakeTransport,
            campRepository = campRepo,
            inventoryRepository = inventoryRepo,
            exchangeRepository = exchangeRepo,
            syncStateRepository = syncStateRepo,
            organizerKeyRepository = orgRepo,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { nowMs }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun campIdBinding_rejectsSenderClaimingAnotherCamp() = runBlocking {
        val payload = AidLinkCodec.encodeInventoryUpdate(
            AidLinkCodec.InventoryUpdatePayload(
                campIdHex = "1122334455667788", // Camp B
                campVersion = 1L,
                lat = 10.0,
                lon = 76.0,
                lastUpdatedMs = nowMs,
                campName = "Camp B",
                items = listOf(
                    AidLinkCodec.EncodedItem(
                        itemId = 1, type = ItemType.SHORTAGE, urgency = Urgency.HIGH,
                        status = ItemStatus.OPEN, category = ItemCategory.WATER,
                        quantity = 10L, unit = UnitType.BOTTLE, itemName = "Water",
                        itemVersion = 1L, expiresAtMs = null
                    )
                )
            )
        )!!
        val spoofedPkt = BitchatPacket(
            version = 1u, type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes("deadbeefcafebabe"), // Different sender
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = nowMs.toULong(), payload = payload, signature = ByteArray(64) { 1 }, ttl = 7u
        )

        assertFalse(bridge.onInboundPacket(RoutedPacket(spoofedPkt, peerID = "deadbeefcafebabe")))
        assertEquals(1L, bridge.droppedByBinding.get())
        assertTrue(inventoryRepo.observeAllItems().first().isEmpty())
    }

    @Test
    fun officialExchangeAck_requiresTrustedOrganizerSignature() = runBlocking {
        orgRepo.generateOrganizerKeypair()
        val exPayload = AidLinkCodec.encodeExchange(
            AidLinkCodec.ExchangePayload(
                exchangeIdHex = "9988776655443322",
                fromCampIdHex = "1122334455667788",
                toCampIdHex = "a1b2c3d4e5f60708",
                category = ItemCategory.WATER,
                quantity = 50L,
                status = ExchangeStatus.ACCEPTED,
                version = 1L,
                timestampMs = nowMs,
                itemName = "Water"
            )
        )!!

        // Forged / non-organizer signature -> stored as unofficial (isOfficial = false)
        val forgedPkt = BitchatPacket(
            version = 1u, type = MessageType.EXCHANGE_ACK.value,
            senderID = hexTo8Bytes("1122334455667788"),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = nowMs.toULong(), payload = exPayload,
            signature = ByteArray(64) { 0x55 }, ttl = 7u
        )
        assertTrue(bridge.onInboundPacket(RoutedPacket(forgedPkt, peerID = "1122334455667788")))
        assertFalse(exchangeRepo.getExchangeOnce("9988776655443322")!!.isOfficial)

        // Organizer-signed higher version -> becomes official (isOfficial = true)
        val v2Payload = AidLinkCodec.encodeExchange(
            AidLinkCodec.ExchangePayload(
                exchangeIdHex = "9988776655443322",
                fromCampIdHex = "1122334455667788",
                toCampIdHex = "a1b2c3d4e5f60708",
                category = ItemCategory.WATER,
                quantity = 50L,
                status = ExchangeStatus.ACCEPTED,
                version = 2L,
                timestampMs = nowMs + 1_000L,
                itemName = "Water"
            )
        )!!
        val officialPkt = BitchatPacket(
            version = 1u, type = MessageType.EXCHANGE_ACK.value,
            senderID = hexTo8Bytes("1122334455667788"),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (nowMs + 1_000L).toULong(), payload = v2Payload,
            signature = null, ttl = 7u
        )
        officialPkt.signature = orgRepo.signAsOrganizer(officialPkt.toBinaryDataForSigning()!!)
        assertTrue(bridge.onInboundPacket(RoutedPacket(officialPkt, peerID = "1122334455667788")))
        assertTrue(exchangeRepo.getExchangeOnce("9988776655443322")!!.isOfficial)
    }

    @Test
    fun rateLimit_allows50ItemCatchUpBurst_andBounds1000PacketFlood() = runBlocking {
        val sender = "1122334455667788"
        // 50-item catch-up burst must converge completely without dropping
        for (i in 1..50) {
            val pkt = makeInboundUpdatePacket(sender, itemId = i, version = 1L, ts = nowMs)
            assertTrue("Item $i should be admitted", bridge.onInboundPacket(RoutedPacket(pkt, peerID = sender)))
        }
        assertEquals(0L, bridge.droppedByRateLimit.get())
        assertEquals(50, inventoryRepo.observeAllItems().first().size)

        // Flood of 1,000 packets from one sender is bounded by token bucket (60 burst, 10/min refill)
        val floodSender = "2233445566778899"
        var accepted = 0
        for (i in 1..1000) {
            val pkt = makeInboundUpdatePacket(floodSender, itemId = i, version = 1L, ts = nowMs)
            if (bridge.onInboundPacket(RoutedPacket(pkt, peerID = floodSender))) {
                accepted++
            }
        }
        // 60 burst capacity, 50 camp cap -> at most 50 stored, and 940+ dropped by rate limit
        assertTrue("Expected <= 60 accepted, got $accepted", accepted <= 60)
        assertEquals(940L, bridge.droppedByRateLimit.get())

        // Advance clock > 60s -> token bucket refills 10 tokens
        nowMs += 61_000L
        val recoveryPkt = makeInboundUpdatePacket(sender, itemId = 1, version = 2L, ts = nowMs)
        assertTrue(bridge.onInboundPacket(RoutedPacket(recoveryPkt, peerID = sender)))

        // A packet dropped by the rate limiter from floodSender is accepted when resent after refill
        val droppedItem = makeInboundUpdatePacket(floodSender, itemId = 1, version = 2L, ts = nowMs)
        assertTrue(bridge.onInboundPacket(RoutedPacket(droppedItem, peerID = floodSender)))
    }

    @Test
    fun coalescedEditsInsideCooldown_sendSingleLatestVersionAfterCooldown_whileNewItemSendsImmediately() = runBlocking {
        val baseItem = InventoryItem(
            itemId = "1", campId = "a1b2c3d4e5f60708", type = ItemType.SURPLUS,
            category = ItemCategory.WATER, itemName = "Water", quantity = 10,
            unit = UnitType.BOTTLE, urgency = Urgency.MEDIUM, expiresAt = null,
            status = ItemStatus.OPEN, version = 1L, lastUpdated = nowMs
        )
        // First broadcast goes immediately
        assertTrue(bridge.broadcastItem(baseItem))
        assertEquals(1, fakeTransport.broadcasts.size)

        // Rapid edits inside 5-min cooldown are coalesced into 1 delayed broadcast with v4
        assertFalse(bridge.broadcastItem(baseItem.copy(version = 2L, quantity = 20)))
        assertFalse(bridge.broadcastItem(baseItem.copy(version = 3L, quantity = 30)))
        assertFalse(bridge.broadcastItem(baseItem.copy(version = 4L, quantity = 40)))
        assertEquals(1, fakeTransport.broadcasts.size)

        // New item (itemId = "2") broadcasts immediately without waiting for item "1"'s cooldown
        assertTrue(bridge.broadcastItem(baseItem.copy(itemId = "2", version = 1L)))
        assertEquals(2, fakeTransport.broadcasts.size)
    }

    @Test
    fun criticalShortage_bypassesFiveMinuteCooldown() = runBlocking {
        val critical = InventoryItem(
            itemId = "9", campId = "a1b2c3d4e5f60708", type = ItemType.SHORTAGE,
            category = ItemCategory.MEDICAL, itemName = "Insulin", quantity = 5,
            unit = UnitType.KIT, urgency = Urgency.CRITICAL, expiresAt = null,
            status = ItemStatus.OPEN, version = 1L, lastUpdated = nowMs
        )
        assertTrue(bridge.broadcastItem(critical))
        assertFalse(bridge.broadcastItem(critical.copy(version = 2L)))

        // After only 6 seconds (<< 5 minutes), CRITICAL shortage is allowed to rebroadcast
        nowMs += 6_000L
        assertTrue(bridge.broadcastItem(critical.copy(version = 3L)))
        assertEquals(2, fakeTransport.broadcasts.size)
    }

    @Test
    fun orderingIndependence_shuffledPacketsYieldIdenticalFinalDatabaseState() = runBlocking {
        val sender = "1122334455667788"
        val packets = listOf(
            makeInboundUpdatePacket(sender, itemId = 1, version = 1L, ts = nowMs),
            makeInboundUpdatePacket(sender, itemId = 1, version = 3L, ts = nowMs + 3_000L),
            makeInboundUpdatePacket(sender, itemId = 1, version = 2L, ts = nowMs + 2_000L),
            makeInboundUpdatePacket(sender, itemId = 2, version = 1L, ts = nowMs + 1_000L)
        )

        val snapshots = mutableListOf<List<Pair<String, Long>>>()
        val rng = Random(42)
        repeat(4) {
            inventoryRepo.clearAll()
            campRepo.clearAll()
            nowMs += 120_000L // avoid rate limit across runs
            packets.shuffled(rng).forEach { pkt ->
                bridge.onInboundPacket(RoutedPacket(pkt, peerID = sender))
            }
            val state = inventoryRepo.observeAllItems().first()
                .sortedBy { it.itemId }
                .map { it.itemId to it.version }
            snapshots.add(state)
        }
        assertTrue(snapshots.all { it == listOf("1" to 3L, "2" to 1L) })
    }

    @Test
    fun restartSeedingAndOutboundRebroadcast_respectCooldownAndSeedRecentTombstones() = runBlocking {
        campRepo.upsertIfNewer(Camp("a1b2c3d4e5f60708", "Camp Alpha", 10.0, 76.0, nowMs, 1L))
        val openItem = InventoryItem(
            itemId = "1", campId = "a1b2c3d4e5f60708", type = ItemType.SHORTAGE,
            category = ItemCategory.WATER, itemName = "Water", quantity = 30,
            unit = UnitType.BOTTLE, urgency = Urgency.CRITICAL, expiresAt = null,
            status = ItemStatus.OPEN, version = 1L, lastUpdated = nowMs
        )
        inventoryRepo.upsertIfNewer(openItem, nowMs)
        inventoryRepo.retractItem("a1b2c3d4e5f60708", "1", nowMs + 1_000L) // v2 RETRACTED

        val seeded = bridge.seedGossipFromDatabase { it }
        assertEquals(1, seeded)
        assertEquals(MessageType.INVENTORY_TOMBSTONE.value, fakeTransport.seededGossip.first().type)

        // Outbound broadcast sends ANNOUNCE before first item, and throttles periodic rebroadcast < 5 min
        assertTrue(bridge.broadcastItem(openItem, bypassCooldown = true))
        assertEquals(1, fakeTransport.announceCount)
        assertEquals(1, fakeTransport.broadcasts.size)
        assertFalse(bridge.broadcastItem(openItem, bypassCooldown = false))
        nowMs += AidLinkMeshBridge.CRITICAL_REBROADCAST_COOLDOWN_MS + 1L
        assertTrue(bridge.broadcastItem(openItem, bypassCooldown = false))
        assertEquals(2, fakeTransport.broadcasts.size)
    }

    private fun makeInboundUpdatePacket(senderHex: String, itemId: Int, version: Long, ts: Long): BitchatPacket {
        val payload = AidLinkCodec.encodeInventoryUpdate(
            AidLinkCodec.InventoryUpdatePayload(
                campIdHex = senderHex,
                campVersion = version,
                lat = 10.0,
                lon = 76.0,
                lastUpdatedMs = ts,
                campName = "Camp",
                items = listOf(
                    AidLinkCodec.EncodedItem(
                        itemId = itemId, type = ItemType.SURPLUS, urgency = Urgency.MEDIUM,
                        status = ItemStatus.OPEN, category = ItemCategory.FOOD,
                        quantity = 20L, unit = UnitType.PACKET, itemName = "Rice",
                        itemVersion = version, expiresAtMs = null
                    )
                )
            )
        )!!
        return BitchatPacket(
            version = 1u, type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes(senderHex), recipientID = SpecialRecipients.BROADCAST,
            timestamp = ts.toULong(), payload = payload, signature = ByteArray(64) { 1 }, ttl = 7u
        )
    }

    private fun hexTo8Bytes(hex: String): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
