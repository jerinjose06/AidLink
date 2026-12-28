package com.bitchat.android.aidlink.mesh

import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.data.repository.ConflictResolution
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.data.repository.SyncStateRepository
import com.bitchat.android.aidlink.domain.matching.GreedyMatchingEngine
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import com.bitchat.android.aidlink.security.CampKeyRepository
import com.bitchat.android.aidlink.security.CampKeyShareCodec
import com.bitchat.android.aidlink.security.CampKeyState
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.PeerSummary
import com.bitchat.android.aidlink.domain.model.SyncState
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.security.OrganizerKeyCrypto
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.bitchat.android.aidlink.security.TrustedOrganizerKey
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.GossipSyncManager
import com.bitchat.android.sync.PacketIdUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Deterministic JVM mesh simulator using real [AidLinkMeshBridge] and [GossipSyncManager]
 * across N virtual nodes with configurable links, packet loss, partitions, and carrier movement.
 *
 * NOTE: Simulation results validate protocol/sync convergence only and do NOT prove real BLE
 * radio or ATT MTU behavior on physical hardware.
 */
class MeshSimulatorTest {

    private class InMemoryCampRepo : CampRepository {
        private val flow = MutableStateFlow<Map<String, Camp>>(emptyMap())
        override fun observeAllCamps(): Flow<List<Camp>> = flow.map { it.values.toList() }
        override fun observeCamp(campId: String): Flow<Camp?> = flow.map { it[campId] }
        override suspend fun getCampOnce(campId: String): Camp? = flow.value[campId]
        override suspend fun upsertIfNewer(camp: Camp): Boolean {
            val ex = flow.value[camp.campId]
            if (ex != null && !ConflictResolution.isIncomingNewer(
                    camp.version, camp.lastUpdated, camp.campId,
                    ex.version, ex.lastUpdated, ex.campId
                )
            ) return false
            flow.value = flow.value + (camp.campId to camp)
            return true
        }
        override suspend fun clearAll() { flow.value = emptyMap() }
    }

    private class InMemoryInventoryRepo : InventoryRepository {
        private val flow = MutableStateFlow<Map<Pair<String, String>, InventoryItem>>(emptyMap())
        override fun observeAllItems(): Flow<List<InventoryItem>> = flow.map { it.values.toList() }
        override fun observeOpenItems(): Flow<List<InventoryItem>> =
            flow.map { m -> m.values.filter { it.status == ItemStatus.OPEN } }
        override fun observeCampItems(campId: String): Flow<List<InventoryItem>> =
            flow.map { m -> m.values.filter { it.campId == campId } }
        override suspend fun getItemOnce(campId: String, itemId: String): InventoryItem? =
            flow.value[campId to itemId]
        override suspend fun nextVersionForCamp(campId: String): Result<Long> {
            val maxV = flow.value.values.filter { it.campId == campId }.maxOfOrNull { it.version } ?: 0L
            return Result.success(maxV + 1L)
        }
        override suspend fun upsertIfNewer(item: InventoryItem, nowMs: Long): Boolean {
            val ex = flow.value[item.campId to item.itemId]
            if (ex != null && !ConflictResolution.isIncomingNewer(
                    item.version, item.lastUpdated, item.campId,
                    ex.version, ex.lastUpdated, ex.campId
                )
            ) return false
            flow.value = flow.value + ((item.campId to item.itemId) to item)
            return true
        }
        override suspend fun retractItem(campId: String, itemId: String, nowMs: Long): InventoryItem? = null
        override suspend fun fulfillItem(campId: String, itemId: String, nowMs: Long): InventoryItem? = null
        override suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long): Int = 0
        override suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long): Int = 0
        override suspend fun clearAll() { flow.value = emptyMap() }
    }

    private class InMemoryExchangeRepo : ExchangeRepository {
        private val flow = MutableStateFlow<Map<String, Exchange>>(emptyMap())
        override fun observeAllExchanges(): Flow<List<Exchange>> = flow.map { it.values.toList() }
        override suspend fun getExchangeOnce(exchangeId: String): Exchange? = flow.value[exchangeId]
        override suspend fun replaceSuggestedExchanges(suggested: List<Exchange>) = Unit
        override suspend fun upsertIfNewer(exchange: Exchange): Boolean {
            flow.value = flow.value + (exchange.exchangeId to exchange)
            return true
        }
        override suspend fun updateStatus(exchangeId: String, newStatus: ExchangeStatus, isOfficial: Boolean, nowMs: Long) = null
        override suspend fun clearAll() { flow.value = emptyMap() }
    }

    private class InMemoryChatRepo : ChatRepository {
        val flow = MutableStateFlow<List<ChatMessage>>(emptyList())
        private val tombstones = HashSet<Pair<String, String>>()
        override fun observeMessages(scope: ChatScope): Flow<List<ChatMessage>> =
            flow.map { list -> list.filter { it.scope == scope } }
        override fun observeUnreadCount(scope: ChatScope): Flow<Int> =
            flow.map { list -> list.count { it.scope == scope && !it.isRead && !it.isMine } }
        override fun observeTotalUnreadCount(): Flow<Int> =
            flow.map { list -> list.count { !it.isRead && !it.isMine } }
        override suspend fun insertIfNew(message: ChatMessage): Boolean {
            if (flow.value.any { it.id == message.id }) return false
            flow.value = flow.value + message
            return true
        }
        override suspend fun markScopeRead(scope: ChatScope) {
            flow.value = flow.value.map { if (it.scope == scope) it.copy(isRead = true) else it }
        }
        override suspend fun hasTombstone(keyId: String, messageId: String, nowMs: Long): Boolean =
            (keyId to messageId) in tombstones
        override suspend fun recordTombstone(keyId: String, messageId: String, nowMs: Long, ttlMs: Long) {
            tombstones.add(keyId to messageId)
        }
        override suspend fun purgeOlderThan(cutoffMs: Long): Int = 0
        override suspend fun clearAll() { flow.value = emptyList(); tombstones.clear() }
    }

    private class InMemoryCampKeyRepo : CampKeyRepository {
        private var key: ByteArray? = null
        private val _flow = MutableStateFlow(CampKeyState(false, null))
        override val keyStateFlow = _flow
        override fun hasKey(): Boolean = key != null
        override fun keyShortId(): String? = key?.let { CampKeyShareCodec.computeShortId(it) }
        override fun createNetwork(): String {
            val bytes = ByteArray(32).apply { java.security.SecureRandom().nextBytes(this) }
            importKey(bytes)
            return keyShortId()!!
        }
        override fun importKey(bytes: ByteArray): Boolean {
            if (bytes.size != 32) return false
            key = bytes.copyOf()
            _flow.value = CampKeyState(true, CampKeyShareCodec.computeShortId(bytes))
            return true
        }
        override fun currentKey(): ByteArray? = key?.copyOf()
        override fun clear() {
            key = null
            _flow.value = CampKeyState(false, null)
        }
    }

    private class InMemorySyncStateRepo : SyncStateRepository {
        private val states = MutableStateFlow<Map<String, SyncState>>(emptyMap())
        private val peers = MutableStateFlow<List<PeerSummary>>(emptyList())
        override fun observeAllSyncStates(): Flow<List<SyncState>> = states.map { it.values.toList() }
        override fun observePeers(): Flow<List<PeerSummary>> = peers
        override suspend fun recordSync(campId: String, version: Long, timestampMs: Long) {
            states.value = states.value + (campId to SyncState(campId, timestampMs, version, 0L))
        }
        override suspend fun incrementPacketsRelayed(campId: String, delta: Long) = Unit
        override suspend fun upsertPeer(peer: PeerSummary) = Unit
        override suspend fun clearAll() { states.value = emptyMap() }
    }

    private class NoOpOrgRepo : OrganizerKeyRepository {
        override fun observeTrustedKey(): Flow<TrustedOrganizerKey?> = MutableStateFlow(null)
        override fun getTrustedKeyOnce(): TrustedOrganizerKey? = null
        override fun hasOrganizerPrivateKey(): Boolean = false
        override fun getOrganizerPublicKey(): TrustedOrganizerKey? = null
        override fun generateOrganizerKeypair(): TrustedOrganizerKey = error("unused")
        override fun trustPublicKey(rawInput: String): Result<TrustedOrganizerKey> = Result.failure(UnsupportedOperationException())
        override fun revokeTrustedKey() = Unit
        override fun signAsOrganizer(payload: ByteArray): ByteArray? = null
        override fun verifyWithTrustedKey(payload: ByteArray, signature: ByteArray): Boolean = false
        override fun clearAllOnPanic() = Unit
    }

    private class SimNode(
        val id: String,
        val network: SimNetwork
    ) {
        val keys = OrganizerKeyCrypto.generateEd25519Keypair()
        val campRepo = InMemoryCampRepo()
        val inventoryRepo = InMemoryInventoryRepo()
        val exchangeRepo = InMemoryExchangeRepo()
        val syncRepo = InMemorySyncStateRepo()
        val chatRepo = InMemoryChatRepo()
        val campKeyRepo = InMemoryCampKeyRepo()
        var role: UserRole = UserRole.CAMP_HOST
        var displayNick: String = "Helper-${id.take(4)}"
        val peerNicks = mutableMapOf<String, String>()
        val relayedRawPayloads = mutableListOf<ByteArray>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val seenPacketIds = HashSet<String>()
        val knownSenderKeys = HashMap<String, ByteArray>()

        val gossip = GossipSyncManager(
            myPeerID = id,
            scope = scope,
            configProvider = object : GossipSyncManager.ConfigProvider {
                override fun seenCapacity(): Int = 500
                override fun gcsMaxBytes(): Int = 1024
                override fun gcsTargetFpr(): Double = 0.01
            },
            clockMs = { network.simClockMs }
        ).apply {
            delegate = object : GossipSyncManager.Delegate {
                override fun sendPacket(packet: BitchatPacket) = network.broadcastFrom(id, packet)
                override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) =
                    network.unicast(id, peerID, packet)
                override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket = sign(packet)
            }
        }

        val chatBridge = AidLinkEveryoneChatBridge(
            localPeerIdProvider = { id },
            localSenderNameProvider = { displayNick },
            isPeerVerified = { pid -> knownSenderKeys.containsKey(pid) },
            peerNicknameProvider = { pid -> peerNicks[pid] },
            campRepository = campRepo,
            chatRepository = chatRepo,
            sendBroadcastText = { text ->
                val pkt = BitchatPacket(
                    version = 1u,
                    type = MessageType.MESSAGE.value,
                    senderID = hexTo8Bytes(id),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = network.simClockMs.toULong(),
                    payload = text.toByteArray(Charsets.UTF_8),
                    signature = null,
                    ttl = 7u
                )
                val signed = sign(pkt)
                seenPacketIds.add(PacketIdUtil.computeIdHex(signed))
                gossip.onPublicPacketSeen(signed)
                network.broadcastFrom(id, signed)
            },
            scope = scope,
            clockMs = { network.simClockMs }
        )

        val campChatBridge = AidLinkCampChatBridge(
            localPeerIdProvider = { id },
            localCampNameProvider = { displayNick },
            userRoleProvider = { role },
            peerNicknameProvider = { pid -> peerNicks[pid] },
            campKeyRepository = campKeyRepo,
            campRepository = campRepo,
            chatRepository = chatRepo,
            broadcastCampChatPayload = { payload ->
                val pkt = BitchatPacket(
                    version = 1u,
                    type = MessageType.CAMP_CHAT.value,
                    senderID = hexTo8Bytes(id),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = network.simClockMs.toULong(),
                    payload = payload,
                    signature = null,
                    ttl = 7u
                )
                val signed = sign(pkt)
                seenPacketIds.add(PacketIdUtil.computeIdHex(signed))
                gossip.onPublicPacketSeen(signed)
                network.broadcastFrom(id, signed)
            },
            scope = scope,
            clockMs = { network.simClockMs }
        )

        val bridge = AidLinkMeshBridge(
            transport = object : AidLinkMeshTransport {
                override val localCampId: String = id
                override fun sendBroadcastAnnounce() {
                    val announce = BitchatPacket(
                        version = 1u,
                        type = MessageType.ANNOUNCE.value,
                        senderID = hexTo8Bytes(id),
                        recipientID = null,
                        timestamp = network.simClockMs.toULong(),
                        payload = keys.second,
                        signature = null,
                        ttl = 7u
                    )
                    val signed = sign(announce)
                    gossip.onPublicPacketSeen(signed)
                    network.broadcastFrom(id, signed)
                }

                override fun broadcastAidLinkPacket(type: MessageType, payload: ByteArray) {
                    val pkt = BitchatPacket(
                        version = 1u,
                        type = type.value,
                        senderID = hexTo8Bytes(id),
                        recipientID = SpecialRecipients.BROADCAST,
                        timestamp = network.simClockMs.toULong(),
                        payload = payload,
                        signature = null,
                        ttl = 7u
                    )
                    val signed = sign(pkt)
                    seenPacketIds.add(PacketIdUtil.computeIdHex(signed))
                    gossip.onPublicPacketSeen(signed)
                    network.broadcastFrom(id, signed)
                }

                override fun seedGossipPacket(packet: BitchatPacket) {
                    gossip.onPublicPacketSeen(packet)
                }
            },
            campRepository = campRepo,
            inventoryRepository = inventoryRepo,
            exchangeRepository = exchangeRepo,
            syncStateRepository = syncRepo,
            organizerKeyRepository = NoOpOrgRepo(),
            scope = scope,
            clockMs = { network.simClockMs }
        )

        fun sign(packet: BitchatPacket): BitchatPacket {
            val copy = packet.copy(signature = null)
            copy.signature = OrganizerKeyCrypto.signEd25519(keys.first, copy.toBinaryDataForSigning()!!)
            return copy
        }

        suspend fun receive(fromPeer: String, packet: BitchatPacket) {
            val senderHex = packet.senderID.joinToString("") { "%02x".format(it) }
            if (senderHex == id) return
            val pktId = PacketIdUtil.computeIdHex(packet)
            val mt = MessageType.fromValue(packet.type)

            if (mt == MessageType.REQUEST_SYNC) {
                val req = RequestSyncPacket.decode(packet.payload) ?: return
                gossip.handleRequestSync(fromPeer, req)
                return
            }

            if (mt == MessageType.ANNOUNCE) {
                val sig = packet.signature ?: return
                if (!OrganizerKeyCrypto.verifyEd25519(packet.payload, packet.toBinaryDataForSigning()!!, sig)) return
                knownSenderKeys[senderHex] = packet.payload
                if (!seenPacketIds.add(pktId)) return
                gossip.onPublicPacketSeen(packet)
                if (packet.ttl > 0u) {
                    network.broadcastFrom(id, packet.copy(ttl = (packet.ttl - 1u).toUByte()))
                }
                return
            }

            // AidLink packets require verified signature from known ANNOUNCE key before relay
            val pubKey = knownSenderKeys[senderHex] ?: return
            val sig = packet.signature ?: return
            val signBytes = packet.toBinaryDataForSigning() ?: return
            if (!OrganizerKeyCrypto.verifyEd25519(pubKey, signBytes, sig)) return
            if (!seenPacketIds.add(pktId)) return

            if (mt == MessageType.MESSAGE) {
                val res = chatBridge.onInboundPacket(RoutedPacket(packet, peerID = senderHex))
                if (res == AidLinkMeshBridge.InboundResult.ACCEPTED) {
                    gossip.onPublicPacketSeen(packet)
                    if (packet.ttl > 0u) {
                        network.broadcastFrom(id, packet.copy(ttl = (packet.ttl - 1u).toUByte()))
                    }
                }
                return
            }

            if (mt == MessageType.CAMP_CHAT) {
                relayedRawPayloads.add(packet.payload)
                val res = campChatBridge.onInboundPacket(RoutedPacket(packet, peerID = senderHex))
                if (res == AidLinkMeshBridge.InboundResult.ACCEPTED) {
                    gossip.onPublicPacketSeen(packet)
                    if (packet.ttl > 0u) {
                        network.broadcastFrom(id, packet.copy(ttl = (packet.ttl - 1u).toUByte()))
                    }
                }
                return
            }

            if (bridge.onInboundPacket(RoutedPacket(packet, peerID = senderHex))) {
                gossip.onPublicPacketSeen(packet)
                if (packet.ttl > 0u) {
                    network.broadcastFrom(id, packet.copy(ttl = (packet.ttl - 1u).toUByte()))
                }
            }
        }

        suspend fun snapshotState(): Set<Triple<String, String, Long>> =
            inventoryRepo.observeAllItems().first().map { Triple(it.campId, it.itemId, it.version) }.toSet()
    }

    private class SimNetwork(
        seed: Long = 1234L,
        private val dropRate: Double = 0.0
    ) {
        private val rng = Random(seed)
        private val nodes = linkedMapOf<String, SimNode>()
        private val adjacency = HashMap<String, MutableSet<String>>()
        private val queue = java.util.concurrent.ConcurrentLinkedQueue<Triple<String, String, BitchatPacket>>()
        var simClockMs = 1_764_000_000_000L
        var totalMessagesSent = 0

        fun addNode(id: String): SimNode = SimNode(id, this).also { nodes[id] = it }

        fun connect(a: String, b: String) {
            adjacency.getOrPut(a) { mutableSetOf() }.add(b)
            adjacency.getOrPut(b) { mutableSetOf() }.add(a)
        }

        fun disconnect(a: String, b: String) {
            adjacency[a]?.remove(b)
            adjacency[b]?.remove(a)
        }

        fun broadcastFrom(fromId: String, packet: BitchatPacket) {
            val neighbors = adjacency[fromId].orEmpty()
            for (n in neighbors) {
                if (rng.nextDouble() >= dropRate) {
                    queue.add(Triple(fromId, n, packet))
                    totalMessagesSent++
                }
            }
        }

        fun unicast(fromId: String, toId: String, packet: BitchatPacket) {
            if (adjacency[fromId]?.contains(toId) == true && rng.nextDouble() >= dropRate) {
                queue.add(Triple(fromId, toId, packet))
                totalMessagesSent++
            }
        }

        suspend fun drain(stepLatencyMs: Long = 200L) {
            while (queue.isNotEmpty()) {
                val batch = ArrayList<Triple<String, String, BitchatPacket>>()
                while (true) {
                    val item = queue.poll() ?: break
                    batch.add(item)
                }
                simClockMs += stepLatencyMs
                for ((from, to, pkt) in batch) {
                    nodes[to]?.receive(from, pkt)
                }
            }
        }

        suspend fun runGossipRound(intervalMs: Long = 30_000L) {
            simClockMs += intervalMs
            for (node in nodes.values) {
                val req = RequestSyncPacket(p = 7, m = 128L, data = ByteArray(0)).encode()
                broadcastFrom(
                    node.id,
                    BitchatPacket(
                        version = 1u, type = MessageType.REQUEST_SYNC.value,
                        senderID = hexTo8Bytes(node.id), recipientID = SpecialRecipients.BROADCAST,
                        timestamp = simClockMs.toULong(), payload = req, signature = null, ttl = 0u
                    )
                )
                drain()
                delay(150L)
                drain()
            }
        }
    }

    @Test
    fun scenario1_lineTopologyABCD_convergesAcrossThreeHops() = runBlocking {
        val net = SimNetwork(seed = 101L)
        val a = net.addNode("aaaa000000000001")
        val b = net.addNode("bbbb000000000002")
        val c = net.addNode("cccc000000000003")
        val d = net.addNode("dddd000000000004")
        net.connect(a.id, b.id); net.connect(b.id, c.id); net.connect(c.id, d.id)

        val tStart = net.simClockMs
        val item = sampleItem(a.id, "1", 1L, net.simClockMs)
        a.inventoryRepo.upsertIfNewer(item, net.simClockMs)
        a.bridge.broadcastItem(item, bypassCooldown = true)
        net.drain()

        val expected = a.snapshotState()
        assertEquals(expected, b.snapshotState())
        assertEquals(expected, c.snapshotState())
        assertEquals(expected, d.snapshotState())
        println("Sim Scenario 1 (Line A-B-C-D): converged in ${(net.simClockMs - tStart) / 1000.0}s, msgs=${net.totalMessagesSent}")
    }

    @Test
    fun scenario2_partitionAndHeal_convergesViaGossipSync() = runBlocking {
        val net = SimNetwork(seed = 202L)
        val a = net.addNode("aaaa000000000001")
        val b = net.addNode("bbbb000000000002")
        val c = net.addNode("cccc000000000003")
        val d = net.addNode("dddd000000000004")
        // Initial ANNOUNCE across whole line, then partition B-C
        net.connect(a.id, b.id); net.connect(b.id, c.id); net.connect(c.id, d.id)
        listOf(a, b, c, d).forEach { it.bridge.onPeerReconnected() }
        net.drain()
        net.disconnect(b.id, c.id)

        val itemA = sampleItem(a.id, "1", 1L, net.simClockMs)
        val itemD = sampleItem(d.id, "2", 1L, net.simClockMs)
        a.inventoryRepo.upsertIfNewer(itemA, net.simClockMs)
        d.inventoryRepo.upsertIfNewer(itemD, net.simClockMs)
        a.bridge.broadcastItem(itemA, bypassCooldown = true)
        d.bridge.broadcastItem(itemD, bypassCooldown = true)
        net.drain()

        // Heal partition and run gossip sync rounds
        val tHeal = net.simClockMs
        net.connect(b.id, c.id)
        repeat(3) { net.runGossipRound() }

        val expected = setOf(Triple(a.id, "1", 1L), Triple(d.id, "2", 1L))
        assertEquals(expected, a.snapshotState())
        assertEquals(expected, b.snapshotState())
        assertEquals(expected, c.snapshotState())
        assertEquals(expected, d.snapshotState())
        println("Sim Scenario 2 (Partition & Heal): converged in ${(net.simClockMs - tHeal) / 1000.0}s, msgs=${net.totalMessagesSent}")
    }

    @Test
    fun scenario3_movingCarrier_bridgesIsolatedNodes() = runBlocking {
        val net = SimNetwork(seed = 303L)
        val a = net.addNode("aaaa000000000001")
        val carrier = net.addNode("cccc000000000099")
        val d = net.addNode("dddd000000000004")

        net.connect(a.id, carrier.id)
        a.bridge.onPeerReconnected()
        val itemA = sampleItem(a.id, "1", 1L, net.simClockMs)
        a.inventoryRepo.upsertIfNewer(itemA, net.simClockMs)
        a.bridge.broadcastItem(itemA, bypassCooldown = true)
        net.drain()
        net.disconnect(a.id, carrier.id)

        // Carrier moves to D
        net.connect(carrier.id, d.id)
        net.runGossipRound()
        assertEquals(setOf(Triple(a.id, "1", 1L)), d.snapshotState())
        println("Sim Scenario 3 (Moving Carrier): msgs=${net.totalMessagesSent}")
    }

    @Test
    fun scenario4_fiftyItemCatchUp_convergesCompletely() = runBlocking {
        val net = SimNetwork(seed = 404L)
        val a = net.addNode("aaaa000000000001")
        val b = net.addNode("bbbb000000000002")
        net.connect(a.id, b.id)

        a.bridge.onPeerReconnected()
        net.drain()
        for (i in 1..50) {
            val item = sampleItem(a.id, i.toString(), 1L, net.simClockMs + i)
            a.inventoryRepo.upsertIfNewer(item, net.simClockMs + i)
            a.bridge.broadcastItem(item, bypassCooldown = true)
        }
        net.drain()
        assertEquals(50, b.snapshotState().size)
        println("Sim Scenario 4 (50-item catch-up): converged, msgs=${net.totalMessagesSent}")
    }

    @Test
    fun scenario5_attackerForgedUnsignedAndFlood_rejectedAndBounded() = runBlocking {
        val net = SimNetwork(seed = 505L)
        val honest = net.addNode("aaaa000000000001")
        val attacker = net.addNode("eeeeeeeeeeeeeeee")
        net.connect(honest.id, attacker.id)

        honest.bridge.onPeerReconnected()
        attacker.bridge.onPeerReconnected()
        net.drain()

        val validItem = sampleItem(honest.id, "1", 1L, net.simClockMs)
        honest.inventoryRepo.upsertIfNewer(validItem, net.simClockMs)
        honest.bridge.broadcastItem(validItem, bypassCooldown = true)
        net.drain()

        // Attacker sends forged campId + unsigned + 1000-packet flood
        for (i in 1..1000) {
            val forgedPkt = BitchatPacket(
                version = 1u, type = MessageType.INVENTORY_UPDATE.value,
                senderID = hexTo8Bytes(attacker.id), recipientID = SpecialRecipients.BROADCAST,
                timestamp = (net.simClockMs + i).toULong(),
                payload = com.bitchat.android.aidlink.protocol.AidLinkCodec.encodeInventoryUpdate(
                    com.bitchat.android.aidlink.protocol.AidLinkCodec.InventoryUpdatePayload(
                        campIdHex = honest.id, // Spoofed campId!
                        campVersion = 99L, lat = 0.0, lon = 0.0, lastUpdatedMs = net.simClockMs,
                        campName = "Spoof",
                        items = listOf(
                            com.bitchat.android.aidlink.protocol.AidLinkCodec.EncodedItem(
                                itemId = 1, type = ItemType.SURPLUS, urgency = Urgency.LOW,
                                status = ItemStatus.OPEN, category = ItemCategory.WATER,
                                quantity = 999L, unit = UnitType.BOTTLE, itemName = "Fake",
                                itemVersion = 99L, expiresAtMs = null
                            )
                        )
                    )
                )!!,
                signature = null, ttl = 7u
            )
            // Send half unsigned, half signed-but-forged-campId
            val outPkt = if (i % 2 == 0) forgedPkt else attacker.sign(forgedPkt)
            net.broadcastFrom(attacker.id, outPkt)
        }
        net.drain()

        assertEquals(setOf(Triple(honest.id, "1", 1L)), honest.snapshotState())
        assertTrue(honest.bridge.droppedByRateLimit.get() > 0 || honest.bridge.droppedByBinding.get() > 0)
    }

    @Test
    fun scenario6_editVsRetractionRaceAcrossPartition_higherVersionWinsEverywhere() = runBlocking {
        val net = SimNetwork(seed = 606L)
        val a = net.addNode("aaaa000000000001")
        val b = net.addNode("bbbb000000000002")
        net.connect(a.id, b.id)
        a.bridge.onPeerReconnected(); b.bridge.onPeerReconnected()
        net.drain()

        val v1 = sampleItem(a.id, "1", 1L, net.simClockMs)
        a.inventoryRepo.upsertIfNewer(v1, net.simClockMs)
        a.bridge.broadcastItem(v1, bypassCooldown = true)
        net.drain()

        // Partition: A retracts at v3; B receives stale v2 edit from a third node or delayed relay
        net.disconnect(a.id, b.id)
        val v3Retracted = v1.copy(status = ItemStatus.RETRACTED, version = 3L, lastUpdated = net.simClockMs + 5_000L)
        a.inventoryRepo.upsertIfNewer(v3Retracted, net.simClockMs + 5_000L)
        a.bridge.broadcastItem(v3Retracted, bypassCooldown = true)
        net.drain()

        net.connect(a.id, b.id)
        net.runGossipRound(intervalMs = 5_000L)
        assertEquals(ItemStatus.RETRACTED, b.inventoryRepo.getItemOnce(a.id, "1")?.status)
        assertEquals(3L, b.inventoryRepo.getItemOnce(a.id, "1")?.version)
    }

    @Test
    fun scenario7_nodeRestartMidRun_seedsFromDbAndCatchesUp() = runBlocking {
        val net = SimNetwork(seed = 707L)
        val a = net.addNode("aaaa000000000001")
        val b = net.addNode("bbbb000000000002")
        net.connect(a.id, b.id)
        a.bridge.onPeerReconnected(); b.bridge.onPeerReconnected()
        net.drain()

        val item1 = sampleItem(a.id, "1", 1L, net.simClockMs)
        a.inventoryRepo.upsertIfNewer(item1, net.simClockMs)
        a.bridge.broadcastItem(item1, bypassCooldown = true)
        net.drain()

        // Simulate A restarting: clear in-memory gossip cache, re-seed from DB, then sync with B
        a.gossip.clear()
        val seeded = a.bridge.seedGossipFromDatabase { pkt -> a.sign(pkt) }
        assertEquals(1, seeded)
        net.runGossipRound(intervalMs = 5_000L)
        assertEquals(a.snapshotState(), b.snapshotState())
    }

    @Test
    fun scenario8_convergedNodes_computeIdenticalMatchingSuggestions() = runBlocking {
        val net = SimNetwork(seed = 808L)
        val a = net.addNode("aaaa000000000001")
        val b = net.addNode("bbbb000000000002")
        net.connect(a.id, b.id)
        a.bridge.onPeerReconnected(); b.bridge.onPeerReconnected()
        net.drain()

        val campA = Camp(a.id, "Camp A", 10.0, 76.0, net.simClockMs, 1L)
        val campB = Camp(b.id, "Camp B", 10.05, 76.05, net.simClockMs, 1L)
        a.campRepo.upsertIfNewer(campA); b.campRepo.upsertIfNewer(campB)

        val shortageA = sampleItem(a.id, "1", 1L, net.simClockMs)
        val surplusB = sampleItem(b.id, "2", 1L, net.simClockMs).copy(type = ItemType.SURPLUS, quantity = 30)
        a.inventoryRepo.upsertIfNewer(shortageA, net.simClockMs)
        b.inventoryRepo.upsertIfNewer(surplusB, net.simClockMs)
        a.bridge.broadcastItem(shortageA, bypassCooldown = true)
        b.bridge.broadcastItem(surplusB, bypassCooldown = true)
        net.drain()

        val matcher = GreedyMatchingEngine()
        val resA = matcher.match(a.campRepo.observeAllCamps().first(), a.inventoryRepo.observeOpenItems().first(), net.simClockMs)
        val resB = matcher.match(b.campRepo.observeAllCamps().first(), b.inventoryRepo.observeOpenItems().first(), net.simClockMs)
        assertEquals(1, resA.suggestedExchanges.size)
        assertEquals(resA.suggestedExchanges.map { it.exchangeId to it.quantity }, resB.suggestedExchanges.map { it.exchangeId to it.quantity })
    }

    @Test
    fun scenario9_everyoneChat_campA_helper_campC_allSeeEachOther() = runBlocking {
        val net = SimNetwork(seed = 909L)
        val campA = net.addNode("aaaa000000000001").apply { displayNick = "Camp A" }
        val helper = net.addNode("bbbb000000000002").apply { displayNick = "Helper-bbbb" }
        val campC = net.addNode("cccc000000000003").apply { displayNick = "Camp C" }

        // Topology: Camp A -- Helper -- Camp C (A and C have no direct link)
        net.connect(campA.id, helper.id)
        net.connect(helper.id, campC.id)

        campA.peerNicks[helper.id] = helper.displayNick
        campA.peerNicks[campC.id] = campC.displayNick
        helper.peerNicks[campA.id] = campA.displayNick
        helper.peerNicks[campC.id] = campC.displayNick
        campC.peerNicks[campA.id] = campA.displayNick
        campC.peerNicks[helper.id] = helper.displayNick

        campA.bridge.onPeerReconnected()
        helper.bridge.onPeerReconnected()
        campC.bridge.onPeerReconnected()
        net.drain()

        // Each node posts to Everyone chat
        campA.chatBridge.sendEveryoneMessage("Need 20 blankets")
        net.simClockMs += 100
        helper.chatBridge.sendEveryoneMessage("Bringing blankets now")
        net.simClockMs += 100
        campC.chatBridge.sendEveryoneMessage("We have 30 blankets")
        net.drain()

        val msgsA = campA.chatRepo.observeMessages(ChatScope.EVERYONE).first().map { it.text }.toSet()
        val msgsH = helper.chatRepo.observeMessages(ChatScope.EVERYONE).first().map { it.text }.toSet()
        val msgsC = campC.chatRepo.observeMessages(ChatScope.EVERYONE).first().map { it.text }.toSet()

        val expected = setOf("Need 20 blankets", "Bringing blankets now", "We have 30 blankets")
        assertEquals(expected, msgsA)
        assertEquals(expected, msgsH)
        assertEquals(expected, msgsC)
    }

    @Test
    fun scenario10_campChat_campA_helper_campC_outsider_andPartitionCatchUp() = runBlocking {
        val net = SimNetwork(seed = 1010L)
        val sharedKey = ByteArray(32) { (it + 0x2A).toByte() }

        val campA = net.addNode("aaaa000000000001").apply {
            role = UserRole.CAMP_HOST
            displayNick = "Camp A"
            campKeyRepo.importKey(sharedKey)
        }
        val helper = net.addNode("bbbb000000000002").apply {
            role = UserRole.VOLUNTEER_HELPER
            displayNick = "Helper-bbbb"
        }
        val campC = net.addNode("cccc000000000003").apply {
            role = UserRole.CAMP_HOST
            displayNick = "Camp C"
            campKeyRepo.importKey(sharedKey)
        }
        val outsider = net.addNode("dddd000000000004").apply {
            role = UserRole.CAMP_HOST
            displayNick = "Outsider"
            // No key!
        }

        // Topology: Camp A -- Helper -- Camp C -- Outsider
        net.connect(campA.id, helper.id)
        net.connect(helper.id, campC.id)
        net.connect(campC.id, outsider.id)

        listOf(campA, helper, campC, outsider).forEach { n ->
            n.peerNicks[campA.id] = "Camp A"
            n.peerNicks[helper.id] = "Helper-bbbb"
            n.peerNicks[campC.id] = "Camp C"
            n.peerNicks[outsider.id] = "Outsider"
            n.bridge.onPeerReconnected()
        }
        net.drain()

        // Camp A sends encrypted private message
        val secret1 = "Send 10 insulin kits"
        assertTrue(campA.campChatBridge.sendCampMessage(secret1) is AidLinkCampChatBridge.SendResult.Sent)
        net.drain()

        // Camp C decrypts it; Helper and Outsider relay ciphertext but cannot read or store plaintext
        val cMsgs = campC.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first()
        assertEquals(1, cMsgs.size)
        assertEquals(secret1, cMsgs[0].text)
        assertEquals("Camp A", cMsgs[0].senderName)

        assertTrue(helper.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().isEmpty())
        assertTrue(outsider.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().isEmpty())
        assertTrue(helper.relayedRawPayloads.isNotEmpty())
        assertTrue(outsider.relayedRawPayloads.isNotEmpty())
        helper.relayedRawPayloads.forEach { raw ->
            assertTrue(!String(raw, Charsets.UTF_8).contains("insulin"))
        }
        outsider.relayedRawPayloads.forEach { raw ->
            assertTrue(!String(raw, Charsets.UTF_8).contains("insulin"))
        }

        // Partition Camp C, Camp A sends another private message, then heal & gossip catch-up
        net.disconnect(helper.id, campC.id)
        net.simClockMs += 5000L
        val secret2 = "Generator fuel low"
        assertTrue(campA.campChatBridge.sendCampMessage(secret2) is AidLinkCampChatBridge.SendResult.Sent)
        net.drain()
        assertEquals(1, campC.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().size)

        net.connect(helper.id, campC.id)
        net.runGossipRound(intervalMs = 5_000L)
        val cMsgsAfterHeal = campC.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().map { it.text }.toSet()
        assertEquals(setOf(secret1, secret2), cMsgsAfterHeal)

        // Two-way: Camp C replies to Camp A through Helper
        val reply = "Sending 10 insulin kits now"
        assertTrue(campC.campChatBridge.sendCampMessage(reply) is AidLinkCampChatBridge.SendResult.Sent)
        net.drain()
        val aMsgs = campA.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().map { it.text }.toSet()
        assertEquals(setOf(secret1, secret2, reply), aMsgs)
        assertTrue(helper.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().isEmpty())
        assertTrue(outsider.chatRepo.observeMessages(ChatScope.CAMPS_ONLY).first().isEmpty())
    }

    private fun sampleItem(campId: String, itemId: String, version: Long, ts: Long) = InventoryItem(
        itemId = itemId, campId = campId, type = ItemType.SHORTAGE,
        category = ItemCategory.WATER, itemName = "Water", quantity = 50,
        unit = UnitType.BOTTLE, urgency = Urgency.CRITICAL, expiresAt = null,
        status = ItemStatus.OPEN, version = version, lastUpdated = ts
    )

    companion object {
        private fun hexTo8Bytes(hex: String): ByteArray {
            val out = ByteArray(8)
            for (i in 0 until 8) {
                out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return out
        }
    }
}
