package com.bitchat.android.aidlink.mesh

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.bitchat.android.aidlink.data.local.AidLinkDatabase
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.data.repository.RoomChatRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.ChatScope
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.protocol.AidLinkCodec
import com.bitchat.android.aidlink.protocol.CampChatCodec
import com.bitchat.android.aidlink.security.OrganizerKeyCrypto
import com.bitchat.android.aidlink.security.SecureCampKeyRepository
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.PeerManager
import com.bitchat.android.mesh.SecurityManager
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CampChatCodecAndBridgeTest {

    private lateinit var db: AidLinkDatabase
    private lateinit var chatRepo: RoomChatRepository

    private class FakeCampRepo : CampRepository {
        val camps = MutableStateFlow<Map<String, Camp>>(emptyMap())
        override fun observeAllCamps(): Flow<List<Camp>> = camps.map { it.values.toList() }
        override fun observeCamp(campId: String): Flow<Camp?> = camps.map { it[campId] }
        override suspend fun getCampOnce(campId: String): Camp? = camps.value[campId]
        override suspend fun upsertIfNewer(camp: Camp): Boolean {
            camps.value = camps.value + (camp.campId to camp)
            return true
        }
        override suspend fun clearAll() { camps.value = emptyMap() }
    }

    @Before
    fun setup() {
        val ctx = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(ctx, AidLinkDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        chatRepo = RoomChatRepository(db.chatMessageDao(), db.chatTombstoneDao())
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun newKeyRepo(key: ByteArray? = null): SecureCampKeyRepository {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("camp_chat_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        return SecureCampKeyRepository(ctx, prefsOverride = prefs).apply {
            if (key != null) importKey(key)
        }
    }

    private fun hexTo8(hex: String): ByteArray = ByteArray(8) { i ->
        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }

    @Test
    fun codec_goldenVector_malayalamHindiByteLimit_andMaxPacketUnder493Bytes() {
        val key = ByteArray(32) { (it + 0x10).toByte() }
        val sender = "a1b2c3d4e5f60708"
        val fixedNonce = ByteArray(12) { (it + 1).toByte() }
        val fixedMsgId = ByteArray(8) { (it + 0xA0).toByte() }

        // Deterministic golden vector
        val (payload1, msgId1) = CampChatCodec.encrypt(
            campNetworkKey = key,
            senderCampIdHex = sender,
            text = "Need 20 water",
            sentAtMs = 1_764_000_000_000L,
            messageIdOverride = fixedMsgId,
            nonceOverride = fixedNonce
        )!!
        val (payload2, _) = CampChatCodec.encrypt(
            campNetworkKey = key,
            senderCampIdHex = sender,
            text = "Need 20 water",
            sentAtMs = 1_764_000_000_000L,
            messageIdOverride = fixedMsgId,
            nonceOverride = fixedNonce
        )!!
        assertTrue(payload1.contentEquals(payload2))
        assertEquals("a0a1a2a3a4a5a6a7", msgId1)
        assertEquals(15 + 128 + 16, payload1.size) // 159 B small bucket

        // Malayalam (3 bytes/char): 80 chars = 240 bytes -> accepted in large bucket, <= 493 B signed packet
        val ml80 = "അ".repeat(80)
        assertEquals(240, CampChatCodec.utf8ByteLength(ml80))
        val (mlPayload, _) = CampChatCodec.encrypt(key, sender, ml80, 1_764_000_000_000L)!!
        assertEquals(15 + 288 + 16, mlPayload.size) // 319 B large bucket

        val signedPacket = BitchatPacket(
            version = 1u,
            type = MessageType.CAMP_CHAT.value,
            senderID = hexTo8(sender),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_764_000_000_000UL,
            payload = mlPayload,
            signature = ByteArray(64) { 1 },
            ttl = 7u
        )
        val unpaddedBytes = signedPacket.toBinaryData(padding = false)!!
        assertTrue("Unpadded signed CAMP_CHAT packet (${unpaddedBytes.size} B) must be <= 493 B", unpaddedBytes.size <= 493)
        val wireBytes = signedPacket.toBinaryData(padding = true)!!
        assertTrue("Padded signed CAMP_CHAT packet (${wireBytes.size} B) must be <= 512 B", wireBytes.size <= 512)

        val decMl = CampChatCodec.decrypt(mlPayload, key, sender)
        assertEquals(ml80, decMl?.text)

        // Hindi (3 bytes/char): 81 chars = 243 bytes -> rejected (> 240 B)
        val hi81 = "अ".repeat(81)
        assertEquals(243, CampChatCodec.utf8ByteLength(hi81))
        assertNull(CampChatCodec.encrypt(key, sender, hi81, 1_764_000_000_000L))
    }

    @Test
    fun codec_rejectsWrongKey_tamperedHeaderCiphertextAad_andFuzzedInputNeverThrows() {
        val key = ByteArray(32) { 0x33 }
        val wrongKey = ByteArray(32) { 0x44 }
        val sender = "1111111111111111"
        val otherSender = "2222222222222222"

        val (payload, _) = CampChatCodec.encrypt(key, sender, "Secret camp update", 1_764_000_000_000L)!!

        // Wrong key / unknown key ID
        assertNull(CampChatCodec.decrypt(payload, wrongKey, sender))
        // Tampered AAD (different sender)
        assertNull(CampChatCodec.decrypt(payload, key, otherSender))
        // Tampered header version
        val badVer = payload.copyOf().apply { this[0] = 0x02 }
        assertNull(CampChatCodec.decrypt(badVer, key, sender))
        // Tampered ciphertext byte
        val badCipher = payload.copyOf().apply { this[payload.size - 1] = (this[payload.size - 1].toInt() xor 0xFF).toByte() }
        assertNull(CampChatCodec.decrypt(badCipher, key, sender))
        // Truncated
        assertNull(CampChatCodec.decrypt(payload.copyOf(20), key, sender))

        // Fuzz test: never throws
        val rng = Random(42)
        repeat(100) {
            val len = rng.nextInt(0, 400)
            val fuzzed = ByteArray(len).also { rng.nextBytes(it) }
            assertNull(CampChatCodec.decrypt(fuzzed, key, sender))
        }
    }

    @Test
    fun codec_noncesDifferAcross50Sends() {
        val key = ByteArray(32) { 0x55 }
        val sender = "1111111111111111"
        val nonces = HashSet<String>()
        repeat(50) { i ->
            val (payload, _) = CampChatCodec.encrypt(key, sender, "msg $i", 1_764_000_000_000L)!!
            val nonceHex = CampChatCodec.parseHeader(payload)!!.nonce.joinToString("") { "%02x".format(it) }
            assertTrue("Duplicate nonce detected", nonces.add(nonceHex))
        }
        assertEquals(50, nonces.size)
    }

    @Test
    fun bridge_enforcesReplayTombstoneAfterPurge_rateLimit_andRelayWithoutPlaintext() = runBlocking {
        val key = ByteArray(32) { 0x77 }
        val sender = "aaaa000000000001"
        val campRepo = FakeCampRepo().apply {
            upsertIfNewer(Camp(sender, "Verified Camp A", 0.0, 0.0, 1000L, 1L))
        }
        var now = 1_764_000_000_000L

        val receiverBridge = AidLinkCampChatBridge(
            localPeerIdProvider = { "cccc000000000003" },
            localCampNameProvider = { "Camp C" },
            userRoleProvider = { UserRole.CAMP_HOST },
            peerNicknameProvider = { "SpoofedName" },
            campKeyRepository = newKeyRepo(key),
            campRepository = campRepo,
            chatRepository = chatRepo,
            broadcastCampChatPayload = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { now }
        )

        val (payload, _) = CampChatCodec.encrypt(key, sender, "Medical kit needed", now)!!
        val pkt = BitchatPacket(
            version = 1u,
            type = MessageType.CAMP_CHAT.value,
            senderID = hexTo8(sender),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = now.toULong(),
            payload = payload,
            signature = ByteArray(64) { 1 },
            ttl = 7u
        )

        // First delivery accepted; sender name comes from verified camp record
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, receiverBridge.onInboundPacket(RoutedPacket(pkt, sender)))
        val stored = chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first()
        assertEquals(1, stored.size)
        assertEquals("Verified Camp A", stored[0].senderName)

        // Purge chat_messages completely, then replay the exact same packet -> tombstone blocks it!
        chatRepo.purgeOlderThan(now + 10_000L)
        assertTrue(chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().isEmpty())
        assertEquals(AidLinkMeshBridge.InboundResult.REJECTED, receiverBridge.onInboundPacket(RoutedPacket(pkt, sender)))

        // Helper (no key) relays ciphertext without storing plaintext
        val helperDb = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AidLinkDatabase::class.java)
            .allowMainThreadQueries().build()
        val helperChatRepo = RoomChatRepository(helperDb.chatMessageDao(), helperDb.chatTombstoneDao())
        val helperBridge = AidLinkCampChatBridge(
            localPeerIdProvider = { "bbbb000000000002" },
            localCampNameProvider = { "Helper-bbbb" },
            userRoleProvider = { UserRole.VOLUNTEER_HELPER },
            peerNicknameProvider = { null },
            campKeyRepository = newKeyRepo(null),
            campRepository = campRepo,
            chatRepository = helperChatRepo,
            broadcastCampChatPayload = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { now }
        )
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, helperBridge.onInboundPacket(RoutedPacket(pkt, sender)))
        assertTrue(helperChatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().isEmpty())
        helperDb.close()

        // Rate limit: 3 more unique messages succeed (1 initial + 1 replay = 2 tokens already consumed),
        // 6th attempt trips RATE_LIMITED, recovers after 12.5s
        for (i in 2..4) {
            val (p, _) = CampChatCodec.encrypt(key, sender, "msg $i", now)!!
            assertEquals(
                AidLinkMeshBridge.InboundResult.ACCEPTED,
                receiverBridge.onInboundPacket(RoutedPacket(pkt.copy(payload = p), sender))
            )
        }
        val (p5, _) = CampChatCodec.encrypt(key, sender, "msg 5", now)!!
        assertEquals(
            AidLinkMeshBridge.InboundResult.RATE_LIMITED,
            receiverBridge.onInboundPacket(RoutedPacket(pkt.copy(payload = p5), sender))
        )
        now += 12_500L
        assertEquals(
            AidLinkMeshBridge.InboundResult.ACCEPTED,
            receiverBridge.onInboundPacket(RoutedPacket(pkt.copy(payload = p5), sender))
        )
    }

    @Test
    fun securityManager_dropsUnsignedCampChatBeforeRelay() {
        val enc = org.mockito.Mockito.mock(EncryptionService::class.java)
        val sec = SecurityManager(enc, "0000000000000001")
        val key = ByteArray(32) { 0x11 }
        val (payload, _) = CampChatCodec.encrypt(key, "1111111111111111", "Hello", 1_764_000_000_000L)!!
        val unsignedPkt = BitchatPacket(
            version = 1u,
            type = MessageType.CAMP_CHAT.value,
            senderID = hexTo8("1111111111111111"),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_764_000_000_000UL,
            payload = payload,
            signature = null,
            ttl = 7u
        )
        assertFalse(sec.validatePacket(unsignedPkt, "1111111111111111"))
    }

    @Test
    fun gossipSyncManager_separateChatCaches_neverEvictInventory_andNotPrunedByStaleAnnounce() = runBlocking {
        var now = 1_764_000_000_000L
        val sent = mutableListOf<BitchatPacket>()
        val gossip = GossipSyncManager(
            myPeerID = "0000000000000001",
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            configProvider = object : GossipSyncManager.ConfigProvider {
                override fun seenCapacity(): Int = 50
                override fun gcsMaxBytes(): Int = 1024
                override fun gcsTargetFpr(): Double = 0.01
            },
            chatMaxRecords = 5,
            clockMs = { now }
        ).apply {
            delegate = object : GossipSyncManager.Delegate {
                override fun sendPacket(packet: BitchatPacket) {}
                override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) { sent.add(packet) }
                override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket = packet
            }
        }

        // Seed 1 inventory update
        val invPayload = AidLinkCodec.encodeInventoryUpdate(
            AidLinkCodec.InventoryUpdatePayload(
                campIdHex = "1111111111111111",
                campVersion = 1L,
                lat = 0.0,
                lon = 0.0,
                lastUpdatedMs = now,
                campName = "Camp A",
                items = listOf(
                    AidLinkCodec.EncodedItem(
                        itemId = 1,
                        type = ItemType.SHORTAGE,
                        urgency = Urgency.CRITICAL,
                        status = ItemStatus.OPEN,
                        category = ItemCategory.WATER,
                        quantity = 50L,
                        unit = UnitType.BOTTLE,
                        itemName = "Water",
                        itemVersion = 1L,
                        expiresAtMs = null
                    )
                )
            )
        )!!
        gossip.onPublicPacketSeen(
            BitchatPacket(
                version = 1u,
                type = MessageType.INVENTORY_UPDATE.value,
                senderID = hexTo8("1111111111111111"),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = (now + 1000).toULong(),
                payload = invPayload,
                ttl = 7u
            )
        )

        // Add 10 CAMP_CHAT packets (exceeding chatMaxRecords=5) and 3 Everyone-chat packets
        val key = ByteArray(32) { 0x22 }
        for (i in 1..10) {
            val (cp, _) = CampChatCodec.encrypt(key, "2222222222222222", "camp $i", now + i)!!
            gossip.onPublicPacketSeen(
                BitchatPacket(
                    version = 1u,
                    type = MessageType.CAMP_CHAT.value,
                    senderID = hexTo8("2222222222222222"),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = (now + i).toULong(),
                    payload = cp,
                    ttl = 7u
                )
            )
        }
        val evPkt = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = hexTo8("3333333333333333"),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (now + 50).toULong(),
            payload = "public hello".toByteArray(),
            ttl = 7u
        )
        // Add to both upstream messages and everyoneChatEntries -> must be deduplicated in snapshot!
        gossip.onPublicPacketSeen(evPkt)
        gossip.onEveryoneChatPacketSeen(evPkt)

        // Removing peer announcement must NOT prune campChatEntries or everyoneChatEntries
        gossip.removeAnnouncementForPeer("2222222222222222")
        gossip.removeAnnouncementForPeer("3333333333333333")

        gossip.handleRequestSync("4444444444444444", RequestSyncPacket(p = 10, m = 1024, data = ByteArray(0)))
        delay(400L)

        assertTrue(sent.any { it.type == MessageType.INVENTORY_UPDATE.value })
        assertEquals(5, sent.count { it.type == MessageType.CAMP_CHAT.value }) // oldest-first capped at 5
        assertEquals(1, sent.count { it.type == MessageType.MESSAGE.value }) // never listed twice!
    }

    @Test
    fun bridge_decryptFailureLogsNoSecrets_unknownCampFallback_clockBounds_andDifferentNetworkCount() = runBlocking {
        val keyA = ByteArray(32) { 0x31 }
        val keyB = ByteArray(32) { 0x32 }
        val keyAHex = keyA.joinToString("") { "%02x".format(it) }
        val wireKeyIdA = CampChatCodec.wireKeyIdHex(keyA)
        val wireKeyIdB = CampChatCodec.wireKeyIdHex(keyB)
        val sender = "aaaa000000000001"
        val secretText = "TopSecretFuelCache"
        var now = 1_764_000_000_000L

        val bridge = AidLinkCampChatBridge(
            localPeerIdProvider = { "cccc000000000003" },
            localCampNameProvider = { "Camp C" },
            userRoleProvider = { UserRole.CAMP_HOST },
            peerNicknameProvider = { null },
            campKeyRepository = newKeyRepo(keyA),
            campRepository = FakeCampRepo(), // empty -> unknown camp
            chatRepository = chatRepo,
            broadcastCampChatPayload = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { now }
        )

        // 1. Unknown camp falls back to "A camp"
        val (validPayload, _) = CampChatCodec.encrypt(keyA, sender, secretText, now)!!
        val validPkt = BitchatPacket(
            version = 1u,
            type = MessageType.CAMP_CHAT.value,
            senderID = hexTo8(sender),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = now.toULong(),
            payload = validPayload,
            signature = ByteArray(64) { 1 },
            ttl = 7u
        )
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, bridge.onInboundPacket(RoutedPacket(validPkt, sender)))
        val stored = chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first()
        assertEquals(1, stored.size)
        assertEquals("A camp", stored[0].senderName)

        // 2. Clock-bounds guard drops >7 days old or >1 day in future
        val tooOldPayload = CampChatCodec.encrypt(keyA, sender, "Ancient", now - 8L * 24 * 3600 * 1000L)!!.first
        val tooOldPkt = validPkt.copy(payload = tooOldPayload)
        assertEquals(AidLinkMeshBridge.InboundResult.REJECTED, bridge.onInboundPacket(RoutedPacket(tooOldPkt, sender)))

        val tooFuturePayload = CampChatCodec.encrypt(keyA, sender, "Future", now + 2L * 24 * 3600 * 1000L)!!.first
        val tooFuturePkt = validPkt.copy(payload = tooFuturePayload)
        assertEquals(AidLinkMeshBridge.InboundResult.REJECTED, bridge.onInboundPacket(RoutedPacket(tooFuturePkt, sender)))

        // 3. Different network key ID increments differentNetworkCountFlow once per packet
        val (otherNetPayload, _) = CampChatCodec.encrypt(keyB, sender, "Other net", now)!!
        val otherNetPkt = validPkt.copy(payload = otherNetPayload)
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, bridge.onInboundPacket(RoutedPacket(otherNetPkt, sender)))
        assertEquals(1, bridge.differentNetworkCountFlow.value)
        // Re-delivery of same packet does not double-count
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, bridge.onInboundPacket(RoutedPacket(otherNetPkt, sender)))
        assertEquals(1, bridge.differentNetworkCountFlow.value)

        // 4. Decrypt failure (same wireKeyIdA, corrupted ciphertext) emits NO plaintext, key bytes, or key IDs in logs
        now += 60_000L // refill rate-limit bucket
        org.robolectric.shadows.ShadowLog.clear()
        val tampered = validPayload.copyOf().apply { this[size - 1] = (this[size - 1].toInt() xor 0xFF).toByte() }
        val tamperedPkt = validPkt.copy(payload = tampered)
        assertEquals(AidLinkMeshBridge.InboundResult.REJECTED, bridge.onInboundPacket(RoutedPacket(tamperedPkt, sender)))

        val logs = org.robolectric.shadows.ShadowLog.getLogs()
        val allLogText = logs.joinToString("\n") { "${it.tag}: ${it.msg} ${it.throwable?.message ?: ""}" }
        assertFalse(allLogText.contains(secretText))
        assertFalse(allLogText.contains(keyAHex, ignoreCase = true))
        assertFalse(allLogText.contains(wireKeyIdA, ignoreCase = true))
        assertFalse(allLogText.contains(wireKeyIdB, ignoreCase = true))

        // DecryptedMessage.toString() also omits key IDs
        val dec = CampChatCodec.decrypt(validPayload, keyA, sender)!!
        assertFalse(dec.toString().contains(wireKeyIdA, ignoreCase = true))
        assertFalse(dec.toString().contains(secretText))
    }
}
