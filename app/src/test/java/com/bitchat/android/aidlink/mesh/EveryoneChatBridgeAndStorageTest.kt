package com.bitchat.android.aidlink.mesh

import android.app.Application
import androidx.room.Room
import com.bitchat.android.aidlink.data.local.AidLinkDatabase
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.data.repository.RoomChatRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.protocol.AidLinkCodec
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.services.NicknameProvider
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EveryoneChatBridgeAndStorageTest {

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
        AidLinkPreferences.getInstance(ctx).clearAll()
        db = Room.inMemoryDatabaseBuilder(ctx, AidLinkDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        chatRepo = RoomChatRepository(db.chatMessageDao(), maxMessagesPerScope = 200)
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun hexToBytes8(hex: String): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun makePublicPacket(senderHex: String, payload: ByteArray, ts: Long): BitchatPacket =
        BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = hexToBytes8(senderHex),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = ts.toULong(),
            payload = payload,
            ttl = 7u
        )

    @Test
    fun nicknameProvider_providesUsableNicknameForHelperAndCampHost() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = AidLinkPreferences.getInstance(ctx)

        prefs.setUserRole(UserRole.VOLUNTEER_HELPER)
        val helperNick = NicknameProvider.getNickname(ctx, "a1b2c3d4e5f60708")
        assertTrue(helperNick.startsWith("Helper-a1b2"))

        prefs.setUserRole(UserRole.CAMP_HOST)
        NicknameProvider.setNickname(ctx, "River Camp")
        assertEquals("River Camp", NicknameProvider.getNickname(ctx, "a1b2c3d4e5f60708"))

        // Updating camp name updates announced nickname
        NicknameProvider.setNickname(ctx, "Hill Camp")
        assertEquals("Hill Camp", NicknameProvider.getNickname(ctx, "a1b2c3d4e5f60708"))
    }

    @Test
    fun bridge_enforcesVerifiedNicknameGate_andAcceptsBothRoles() = runBlocking {
        val campRepo = FakeCampRepo()
        val campSender = "1111111111111111"
        val helperSender = "2222222222222222"
        val unverifiedSender = "3333333333333333"
        campRepo.upsertIfNewer(Camp(campSender, "Alpha Camp", 0.0, 0.0, 1000L, 1L))

        val verified = setOf(campSender, helperSender)
        val nicks = mapOf(campSender to "Alpha Camp", helperSender to "Helper-2222")
        var now = 5000L
        val bridge = AidLinkEveryoneChatBridge(
            localPeerIdProvider = { "9999999999999999" },
            localSenderNameProvider = { "Local" },
            isPeerVerified = { it in verified },
            peerNicknameProvider = { nicks[it] },
            campRepository = campRepo,
            chatRepository = chatRepo,
            sendBroadcastText = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { now }
        )

        // Unverified peer dropped
        val resUnverified = bridge.onInboundPacket(
            RoutedPacket(makePublicPacket(unverifiedSender, "Hello".toByteArray(), now), unverifiedSender)
        )
        assertEquals(AidLinkMeshBridge.InboundResult.REJECTED, resUnverified)

        // Verified camp host accepted
        val resCamp = bridge.onInboundPacket(
            RoutedPacket(makePublicPacket(campSender, "Need water".toByteArray(), now), campSender)
        )
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, resCamp)

        now += 100L
        // Verified helper accepted
        val resHelper = bridge.onInboundPacket(
            RoutedPacket(makePublicPacket(helperSender, "On the way".toByteArray(), now), helperSender)
        )
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, resHelper)

        val stored = chatRepo.observeMessages(ChatScope.EVERYONE).first()
        assertEquals(2, stored.size)
        assertEquals("Alpha Camp", stored[0].senderName)
        assertEquals("Helper-2222", stored[1].senderName)
    }

    @Test
    fun bridge_ignoresFileImageVoicePayloads_withoutCrashing() = runBlocking {
        val campRepo = FakeCampRepo()
        val sender = "1111111111111111"
        val bridge = AidLinkEveryoneChatBridge(
            localPeerIdProvider = { "9999999999999999" },
            localSenderNameProvider = { "Local" },
            isPeerVerified = { true },
            peerNicknameProvider = { "Camp A" },
            campRepository = campRepo,
            chatRepository = chatRepo,
            sendBroadcastText = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { 5000L }
        )

        val filePacket = BitchatFilePacket(
            fileName = "photo.jpg",
            fileSize = 4L,
            mimeType = "image/jpeg",
            content = byteArrayOf(1, 2, 3, 4)
        ).encode()!!

        val res = bridge.onInboundPacket(
            RoutedPacket(makePublicPacket(sender, filePacket, 5000L), sender)
        )
        assertEquals(AidLinkMeshBridge.InboundResult.REJECTED, res)
        assertTrue(chatRepo.observeMessages(ChatScope.EVERYONE).first().isEmpty())
    }

    @Test
    fun bridge_enforcesRateLimit_andLengthLimit() = runBlocking {
        val campRepo = FakeCampRepo()
        val sender = "1111111111111111"
        var now = 10_000L
        val bridge = AidLinkEveryoneChatBridge(
            localPeerIdProvider = { "9999999999999999" },
            localSenderNameProvider = { "Local" },
            isPeerVerified = { true },
            peerNicknameProvider = { "Camp A" },
            campRepository = campRepo,
            chatRepository = chatRepo,
            sendBroadcastText = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { now }
        )

        // Length limit (>240 UTF-8 bytes) rejected on outbound & inbound
        val tooLong = "a".repeat(241)
        assertTrue(bridge.sendEveryoneMessage(tooLong) is AidLinkEveryoneChatBridge.SendResult.Rejected)
        assertEquals(
            AidLinkMeshBridge.InboundResult.REJECTED,
            bridge.onInboundPacket(RoutedPacket(makePublicPacket(sender, tooLong.toByteArray(), now), sender))
        )

        // Burst of 5 accepted, 6th rate-limited
        for (i in 1..5) {
            val res = bridge.onInboundPacket(
                RoutedPacket(makePublicPacket(sender, "msg $i".toByteArray(), now + i), sender)
            )
            assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, res)
        }
        val res6 = bridge.onInboundPacket(
            RoutedPacket(makePublicPacket(sender, "msg 6".toByteArray(), now + 6), sender)
        )
        assertEquals(AidLinkMeshBridge.InboundResult.RATE_LIMITED, res6)

        // After 12s (1 token refilled), 6th message is accepted
        now += 12_500L
        val resRetry = bridge.onInboundPacket(
            RoutedPacket(makePublicPacket(sender, "msg 6".toByteArray(), now), sender)
        )
        assertEquals(AidLinkMeshBridge.InboundResult.ACCEPTED, resRetry)
    }

    @Test
    fun roomChatRepository_persistsAcrossReopen_capsAt200_andPurgesOld() = runBlocking {
        for (i in 1..210) {
            chatRepo.insertIfNew(
                ChatMessage(
                    id = "id_$i",
                    scope = ChatScope.EVERYONE,
                    senderPeerId = "1111111111111111",
                    senderName = "Camp A",
                    text = "Message $i",
                    sentAt = i.toLong() * 1000L,
                    receivedAt = i.toLong() * 1000L,
                    isMine = false,
                    isRead = false
                )
            )
        }

        // Re-wrap DAO in a fresh RoomChatRepository instance (simulating restart)
        val reopenedRepo = RoomChatRepository(db.chatMessageDao(), maxMessagesPerScope = 200)
        val all = reopenedRepo.observeMessages(ChatScope.EVERYONE).first()
        assertEquals(200, all.size)
        assertEquals("id_11", all.first().id)
        assertEquals("id_210", all.last().id)

        // Purge messages older than 100_000L
        val purged = reopenedRepo.purgeOlderThan(100_000L)
        assertTrue(purged > 0)
        val afterPurge = reopenedRepo.observeMessages(ChatScope.EVERYONE).first()
        assertTrue(afterPurge.all { it.receivedAt >= 100_000L })
    }

    @Test
    fun gossipSyncManager_everyoneChatTraffic_cannotEvictAidLinkInventoryRecords() = runBlocking {
        var now = 1_000_000L
        val sentToPeer = mutableListOf<BitchatPacket>()
        val gossip = GossipSyncManager(
            myPeerID = "0000000000000001",
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            configProvider = object : GossipSyncManager.ConfigProvider {
                override fun seenCapacity(): Int = 10
                override fun gcsMaxBytes(): Int = 512
                override fun gcsTargetFpr(): Double = 0.01
            },
            clockMs = { now }
        )
        gossip.delegate = object : GossipSyncManager.Delegate {
            override fun sendPacket(packet: BitchatPacket) {}
            override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
                sentToPeer.add(packet)
            }
            override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket = packet
        }

        // Seed 1 AidLink inventory update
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
                        category = ItemCategory.WATER,
                        urgency = Urgency.CRITICAL,
                        status = ItemStatus.OPEN,
                        quantity = 50,
                        unit = UnitType.BOTTLE,
                        itemName = "Water",
                        itemVersion = 1L,
                        expiresAtMs = null
                    )
                )
            )
        )!!
        val invPacket = BitchatPacket(
            version = 1u,
            type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexToBytes8("1111111111111111"),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (now + 100).toULong(),
            payload = invPayload,
            ttl = 7u
        )
        gossip.onPublicPacketSeen(invPacket)

        // Flood 50 Everyone-chat MESSAGE packets (5x seenCapacity)
        for (i in 1..50) {
            gossip.onPublicPacketSeen(makePublicPacket("2222222222222222", "chat $i".toByteArray(), now + i))
        }

        // Request sync with empty GCS filter; inventory packet must still be present and served!
        gossip.handleRequestSync("3333333333333333", RequestSyncPacket(p = 10, m = 1024, data = ByteArray(0)))
        kotlinx.coroutines.delay(500L)
        assertTrue(sentToPeer.any { it.type == MessageType.INVENTORY_UPDATE.value })
    }

    @Test
    fun everyoneChat_enforces240Utf8ByteLimit_forMalayalamHindiAndEmoji() = runBlocking {
        val sent = mutableListOf<String>()
        val bridge = AidLinkEveryoneChatBridge(
            localPeerIdProvider = { "1111111111111111" },
            localSenderNameProvider = { "Camp A" },
            isPeerVerified = { true },
            peerNicknameProvider = { "Camp B" },
            campRepository = FakeCampRepo(),
            chatRepository = chatRepo,
            sendBroadcastText = { sent.add(it) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        // 80 Malayalam characters = 240 UTF-8 bytes -> accepted
        val mal80 = "അ".repeat(80)
        assertTrue(bridge.sendEveryoneMessage(mal80) is AidLinkEveryoneChatBridge.SendResult.Sent)
        // 81 Malayalam characters = 243 UTF-8 bytes -> rejected without truncation
        val mal81 = "അ".repeat(81)
        assertTrue(bridge.sendEveryoneMessage(mal81) is AidLinkEveryoneChatBridge.SendResult.Rejected)

        // 80 Hindi characters = 240 UTF-8 bytes -> accepted; 81 -> rejected
        val hi80 = "अ".repeat(80)
        assertTrue(bridge.sendEveryoneMessage(hi80) is AidLinkEveryoneChatBridge.SendResult.Sent)
        val hi81 = "अ".repeat(81)
        assertTrue(bridge.sendEveryoneMessage(hi81) is AidLinkEveryoneChatBridge.SendResult.Rejected)

        // 60 4-byte emoji = 240 UTF-8 bytes -> accepted; 61 -> rejected
        val emoji60 = "🚨".repeat(60)
        assertTrue(bridge.sendEveryoneMessage(emoji60) is AidLinkEveryoneChatBridge.SendResult.Sent)
        val emoji61 = "🚨".repeat(61)
        assertTrue(bridge.sendEveryoneMessage(emoji61) is AidLinkEveryoneChatBridge.SendResult.Rejected)

        assertEquals(3, sent.size)
    }
}
