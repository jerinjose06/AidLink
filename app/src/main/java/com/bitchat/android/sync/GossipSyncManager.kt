package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.aidlink.protocol.AidLinkCodec
import com.bitchat.android.mesh.BluetoothPacketBroadcaster
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex

/**
 * Gossip-based synchronization manager using on-demand GCS filters.
 * Tracks seen public packets (ANNOUNCE, broadcast MESSAGE, and AidLink 0x30-0x33)
 * and periodically requests sync from neighbors. Responds to REQUEST_SYNC by sending missing packets.
 */
class GossipSyncManager(
    private val myPeerID: String,
    private val scope: CoroutineScope,
    private val configProvider: ConfigProvider,
    private val aidLinkRetentionMs: Long = DEFAULT_AIDLINK_RETENTION_MS,
    private val aidLinkMaxRecords: Int = DEFAULT_AIDLINK_MAX_RECORDS,
    private val campChatRetentionMs: Long = DEFAULT_CAMP_CHAT_RETENTION_MS,
    private val everyoneChatRetentionMs: Long = DEFAULT_EVERYONE_CHAT_RETENTION_MS,
    private val chatMaxRecords: Int = DEFAULT_CHAT_MAX_RECORDS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    interface Delegate {
        fun sendPacket(packet: BitchatPacket)
        fun sendPacketToPeer(peerID: String, packet: BitchatPacket)
        fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket
    }

    interface ConfigProvider {
        fun seenCapacity(): Int // max packets we sync per request (cap across types)
        fun gcsMaxBytes(): Int
        fun gcsTargetFpr(): Double // percent -> 0.0..1.0
    }

    companion object {
        private const val TAG = "GossipSyncManager"
        const val DEFAULT_AIDLINK_RETENTION_MS: Long = 72L * 3600L * 1000L
        const val DEFAULT_AIDLINK_MAX_RECORDS: Int = 500
        const val DEFAULT_CAMP_CHAT_RETENTION_MS: Long = 24L * 3600L * 1000L
        const val DEFAULT_EVERYONE_CHAT_RETENTION_MS: Long = 3600L * 1000L
        const val DEFAULT_CHAT_MAX_RECORDS: Int = 200
    }

    data class AidLinkCacheKey(val campId: String, val itemId: String)

    data class AidLinkCacheEntry(
        val packetId: String,
        val version: Long,
        val timestampMs: Long,
        val packet: BitchatPacket,
        val isTombstone: Boolean = false,
        val urgencyRank: Int = 2 // 1=LOW, 2=MEDIUM, 3=HIGH, 4=CRITICAL
    )

    var delegate: Delegate? = null

    // Defaults (configurable constants)
    private val defaultMaxBytes = SyncDefaults.DEFAULT_FILTER_BYTES
    private val defaultFpr = SyncDefaults.DEFAULT_FPR_PERCENT

    // Stored packets for sync:
    // - broadcast messages: keep up to seenCapacity() most recent, keyed by packetId
    private val messages = LinkedHashMap<String, BitchatPacket>()
    // - announcements: only keep latest per sender peerID
    private val latestAnnouncementByPeer = ConcurrentHashMap<String, Pair<String, BitchatPacket>>()
    // - AidLink records: keyed by (campId, itemId), keeping only latest version per key (72h retention)
    private val aidLinkEntries = LinkedHashMap<AidLinkCacheKey, AidLinkCacheEntry>()
    // - Encrypted CAMP_CHAT (0x34) cache: separate quota (24h retention, max 200, oldest-first eviction)
    private val campChatEntries = LinkedHashMap<String, Pair<Long, BitchatPacket>>()
    // - AidLink Everyone-chat cache: separate bounded quota (1h retention, max 200, oldest-first eviction)
    private val everyoneChatEntries = LinkedHashMap<String, Pair<Long, BitchatPacket>>()

    private val responseMutex = Mutex()
    private var responseJob: Job? = null
    private var periodicJob: Job? = null
    private var cleanupJob: Job? = null
    fun start() {
        periodicJob?.cancel()
        periodicJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    delay(30_000)
                    sendRequestSync()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.e(TAG, "Periodic sync error: ${e.message}") }
            }
        }

        // Start periodic cleanup of stale announcements and messages
        cleanupJob?.cancel()
        cleanupJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    delay(com.bitchat.android.util.AppConstants.Sync.CLEANUP_INTERVAL_MS)
                    pruneStaleAnnouncements()
                    pruneExpiredAidLinkPackets()
                    pruneExpiredChatPackets()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.e(TAG, "Periodic cleanup error: ${e.message}") }
            }
        }
    }

    @Synchronized
    fun stop() {
        responseJob?.cancel(); responseJob = null
        periodicJob?.cancel(); periodicJob = null
        cleanupJob?.cancel(); cleanupJob = null
    }

    @Synchronized
    fun clear() {
        responseJob?.cancel(); responseJob = null
        synchronized(messages) {
            messages.clear()
        }
        synchronized(aidLinkEntries) {
            aidLinkEntries.clear()
        }
        synchronized(campChatEntries) {
            campChatEntries.clear()
        }
        synchronized(everyoneChatEntries) {
            everyoneChatEntries.clear()
        }
        latestAnnouncementByPeer.clear()
        Log.d(TAG, "Cleared all gossip sync messages and announcements")
    }

    fun scheduleInitialSync(delayMs: Long = 5_000L) {
        scope.launch(Dispatchers.IO) {
            delay(delayMs)
            sendRequestSync()
        }
    }

    fun scheduleInitialSyncToPeer(peerID: String, delayMs: Long = 5_000L) {
        scope.launch(Dispatchers.IO) {
            delay(delayMs)
            sendRequestSyncToPeer(peerID)
        }
    }

    fun onPublicPacketSeen(packet: BitchatPacket) {
        val mt = MessageType.fromValue(packet.type)
        val isBroadcast = (packet.recipientID == null || packet.recipientID.contentEquals(SpecialRecipients.BROADCAST))
        val isBroadcastMessage = (mt == MessageType.MESSAGE && isBroadcast)
        val isAnnouncement = (mt == MessageType.ANNOUNCE)
        val isAidLink = isBroadcast && (
            mt == MessageType.INVENTORY_UPDATE ||
                mt == MessageType.INVENTORY_TOMBSTONE ||
                mt == MessageType.EXCHANGE_PROPOSAL ||
                mt == MessageType.EXCHANGE_ACK
            )
        val isCampChat = (mt == MessageType.CAMP_CHAT && isBroadcast)
        if (!isBroadcastMessage && !isAnnouncement && !isAidLink && !isCampChat) return

        val idBytes = PacketIdUtil.computeIdBytes(packet)
        val id = idBytes.joinToString("") { b -> "%02x".format(b) }

        if (isCampChat) {
            onCampChatPacketSeen(packet, id)
            return
        }

        if (isAidLink && mt != null) {
            onAidLinkPacketSeen(mt, packet, id)
            return
        }

        if (isBroadcastMessage) {
            synchronized(messages) {
                messages[id] = packet
                // Enforce capacity (remove oldest when exceeded)
                val cap = configProvider.seenCapacity().coerceAtLeast(1)
                while (messages.size > cap) {
                    val it = messages.entries.iterator()
                    if (it.hasNext()) { it.next(); it.remove() } else break
                }
            }
        } else if (isAnnouncement) {
            // Ignore stale announcements older than STALE_PEER_TIMEOUT
            val now = clockMs()
            val age = now - packet.timestamp.toLong()
            if (age > com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                Log.d(TAG, "Ignoring stale ANNOUNCE (age=${age}ms > ${com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS}ms)")
                return
            }
            // senderID is fixed-size 8 bytes; map to hex string for key
            val sender = packet.senderID.joinToString("") { b -> "%02x".format(b) }
            latestAnnouncementByPeer[sender] = id to packet
            // Enforce capacity (remove oldest when exceeded)
            val cap = configProvider.seenCapacity().coerceAtLeast(1)
            while (latestAnnouncementByPeer.size > cap) {
                val it = latestAnnouncementByPeer.entries.iterator()
                if (it.hasNext()) { it.next(); it.remove() } else break
            }
        }
    }

    private fun sendRequestSync() {
        com.bitchat.android.aidlink.debug.BatteryDiagnosticsTracker.recordGossipSyncRun()
        val payload = buildGcsPayload()

        val packet = BitchatPacket(
            type = MessageType.REQUEST_SYNC.value,
            senderID = hexStringToByteArray(myPeerID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS // neighbors only
        )
        // Sign and broadcast
        val signed = delegate?.signPacketForBroadcast(packet) ?: packet
        delegate?.sendPacket(signed)
    }

    private fun sendRequestSyncToPeer(peerID: String) {
        val payload = buildGcsPayload()

        val packet = BitchatPacket(
            type = MessageType.REQUEST_SYNC.value,
            senderID = hexStringToByteArray(myPeerID),
            recipientID = hexStringToByteArray(peerID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS // neighbor only
        )
        Log.d(TAG, "Sending sync request to $peerID (${payload.size} bytes)")
        // Sign and send directly to peer
        val signed = delegate?.signPacketForBroadcast(packet) ?: packet
        delegate?.sendPacketToPeer(peerID, signed)
    }

    @Synchronized
    fun handleRequestSync(fromPeerID: String, request: RequestSyncPacket) {
        // Decode GCS into sorted set for membership checks
        val sorted = GCSFilter.decodeToSortedSet(request.p, request.m, request.data)
        fun mightContain(id: ByteArray): Boolean {
            val v = GCSFilter.h64(id) % request.m
            val nonZeroV = if (v == 0L) 1L else v
            return GCSFilter.contains(sorted, nonZeroV)
        }

        // The same bounded window is advertised and offered. Otherwise every request
        // incorrectly treats older packets omitted from the filter as missing forever.
        if (!responseMutex.tryLock()) return
        responseJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val missing = buildSyncSnapshot().packets
                    .filter { (id, _) -> !mightContain(hexToBytes(id)) }
                    .sortedWith(compareBy<Pair<String, BitchatPacket>> {
                        if (it.second.type == MessageType.ANNOUNCE.value) 0 else 1
                    }.thenBy { it.second.timestamp }.thenBy { it.first })
                missing.forEachIndexed { index, (_, packet) ->
                    if (index > 0) delay(20L)
                    ensureActive()
                    delegate?.sendPacketToPeer(
                        fromPeerID,
                        packet.copy(ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS)
                    )
                }
            } finally {
                responseMutex.unlock()
            }
        }
    }

    private fun hexStringToByteArray(hexString: String): ByteArray {
        val result = ByteArray(8) { 0 }
        var tempID = hexString
        var index = 0
        while (tempID.length >= 2 && index < 8) {
            val hexByte = tempID.substring(0, 2)
            val byte = hexByte.toIntOrNull(16)?.toByte()
            if (byte != null) result[index] = byte
            tempID = tempID.substring(2)
            index++
        }
        return result
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = if (hex.length % 2 == 0) hex else "0$hex"
        val out = ByteArray(clean.length / 2)
        var i = 0
        while (i < clean.length) {
            out[i/2] = clean.substring(i, i+2).toInt(16).toByte()
            i += 2
        }
        return out
    }

    private data class SyncSnapshot(
        val packets: List<Pair<String, BitchatPacket>>,
        val filter: GCSFilter.Params
    )

    private fun buildSyncSnapshot(): SyncSnapshot {
        val announcements = latestAnnouncementByPeer.toMap()
        val candidates = announcements.values.toMutableList()
        synchronized(messages) {
            candidates.addAll(messages.entries.map { it.key to it.value })
        }
        synchronized(aidLinkEntries) {
            candidates.addAll(aidLinkEntries.values.map { it.packetId to it.packet })
        }
        synchronized(campChatEntries) {
            candidates.addAll(campChatEntries.entries.map { it.key to it.value.second })
        }
        synchronized(everyoneChatEntries) {
            candidates.addAll(everyoneChatEntries.entries.map { it.key to it.value.second })
        }
        // Stable tie-breaking makes equal caches advertise the same window on different nodes.
        candidates.sortWith(compareByDescending<Pair<String, BitchatPacket>> { it.second.timestamp }
            .thenBy { it.first })
        val maxBytes = try { configProvider.gcsMaxBytes() } catch (_: Exception) { defaultMaxBytes }
        val fpr = try { configProvider.gcsTargetFpr() } catch (_: Exception) { defaultFpr }
        val cap = configProvider.seenCapacity().coerceAtLeast(1)
        val limit = minOf(cap, GCSFilter.estimateMaxElementsForSize(maxBytes, GCSFilter.deriveP(fpr)))
        val selectedById = linkedMapOf<String, BitchatPacket>()
        for ((id, packet) in candidates) {
            if (id in selectedById) continue
            val mt = MessageType.fromValue(packet.type)
            val needsAnnouncement = mt == MessageType.MESSAGE ||
                mt == MessageType.INVENTORY_UPDATE ||
                mt == MessageType.INVENTORY_TOMBSTONE ||
                mt == MessageType.EXCHANGE_PROPOSAL ||
                mt == MessageType.EXCHANGE_ACK ||
                mt == MessageType.CAMP_CHAT ||
                mt == MessageType.LOCATION_BEACON
            val announcement = if (needsAnnouncement) {
                val sender = packet.senderID.joinToString("") { "%02x".format(it) }
                announcements[sender]?.takeUnless { it.first in selectedById }
            } else null
            val required = if (announcement == null) 1 else 2
            if (selectedById.size + required > limit) continue
            // Keep every prefix dependency-closed: filter encoding may trim its tail.
            if (announcement != null) selectedById[announcement.first] = announcement.second
            selectedById[id] = packet
        }
        val selected = selectedById.entries.map { it.key to it.value }
        val filter = GCSFilter.buildFilter(selected.map { hexToBytes(it.first) }, maxBytes, fpr)
        // buildFilter can trim further to meet its byte budget. Offer exactly what it encoded.
        val encodedCount = (filter.m ushr filter.p).toInt().coerceIn(0, selected.size)
        return SyncSnapshot(selected.take(encodedCount), filter)
    }

    private fun buildGcsPayload(): ByteArray {
        val params = buildSyncSnapshot().filter
        return RequestSyncPacket(p = params.p, m = params.m.coerceAtLeast(1), data = params.data).encode()
    }

    // Periodically remove stale announcements and all their messages
    private fun pruneStaleAnnouncements() {
        val now = clockMs()
        val stalePeers = mutableListOf<String>()

        // Identify stale announcements by age
        for ((peerID, pair) in latestAnnouncementByPeer.entries) {
            val pkt = pair.second
            val age = now - pkt.timestamp.toLong()
            if (age > com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                stalePeers.add(peerID)
            }
        }

        if (stalePeers.isEmpty()) return

        // Remove announcements and their messages
        var totalPrunedMsgs = 0
        for (peerID in stalePeers) {
            // Count messages to be pruned for logging
            val toRemove = mutableListOf<String>()
            synchronized(messages) {
                for ((id, message) in messages) {
                    val sender = message.senderID.joinToString("") { b -> "%02x".format(b) }
                    if (sender == peerID) toRemove.add(id)
                }
            }
            totalPrunedMsgs += toRemove.size

            // Reuse existing removal which also clears announcement entry
            removeAnnouncementForPeer(peerID)
        }

        Log.d(TAG, "Pruned ${stalePeers.size} stale announcements and $totalPrunedMsgs messages")
    }

    // Explicitly remove stored announcement for a given peer (hex ID)
    fun removeAnnouncementForPeer(peerID: String) {
        val key = peerID.lowercase()
        if (latestAnnouncementByPeer.remove(key) != null) {
            Log.d(TAG, "Removed stored announcement for peer $peerID")
        }

        // Collect IDs to remove first to avoid modifying collection while iterating
        val idsToRemove = mutableListOf<String>()
        synchronized(messages) {
            for ((id, message) in messages) {
                val sender = message.senderID.joinToString("") { b -> "%02x".format(b) }
                if (sender == key) {
                    idsToRemove.add(id)
                }
            }
        }
        
        // Now remove the collected IDs
        synchronized(messages) {
            for (id in idsToRemove) {
                messages.remove(id)
            }
        }
        
        if (idsToRemove.isNotEmpty()) {
            Log.d(TAG, "Pruned ${idsToRemove.size} messages with senders without announcements")
        }
    }

    fun onEveryoneChatPacketSeen(packet: BitchatPacket) {
        if (MessageType.fromValue(packet.type) != MessageType.MESSAGE) return
        val isBroadcast = packet.recipientID == null || packet.recipientID.contentEquals(SpecialRecipients.BROADCAST)
        if (!isBroadcast) return
        val now = clockMs()
        val id = PacketIdUtil.computeIdHex(packet)
        synchronized(everyoneChatEntries) {
            everyoneChatEntries.remove(id)
            everyoneChatEntries[id] = now to packet
            pruneChatMapLocked(everyoneChatEntries, now, everyoneChatRetentionMs)
        }
    }

    private fun onCampChatPacketSeen(packet: BitchatPacket, packetId: String) {
        val now = clockMs()
        synchronized(campChatEntries) {
            campChatEntries.remove(packetId)
            campChatEntries[packetId] = now to packet
            pruneChatMapLocked(campChatEntries, now, campChatRetentionMs)
        }
    }

    private fun pruneExpiredChatPackets() {
        val now = clockMs()
        synchronized(campChatEntries) {
            pruneChatMapLocked(campChatEntries, now, campChatRetentionMs)
        }
        synchronized(everyoneChatEntries) {
            pruneChatMapLocked(everyoneChatEntries, now, everyoneChatRetentionMs)
        }
    }

    private fun pruneChatMapLocked(
        map: LinkedHashMap<String, Pair<Long, BitchatPacket>>,
        nowMs: Long,
        retentionMs: Long
    ) {
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (nowMs - entry.value.first > retentionMs) {
                it.remove()
            }
        }
        val cap = chatMaxRecords.coerceAtLeast(1)
        while (map.size > cap) {
            val oldest = map.entries.iterator()
            if (oldest.hasNext()) {
                oldest.next()
                oldest.remove()
            } else break
        }
    }

    private fun onAidLinkPacketSeen(mt: MessageType, packet: BitchatPacket, packetId: String) {
        val now = clockMs()
        val tsMs = packet.timestamp.toLong()
        if (now - tsMs > aidLinkRetentionMs) {
            return
        }

        val (key, version, isTombstone, urgencyRank) = when (mt) {
            MessageType.INVENTORY_UPDATE -> {
                val decoded = AidLinkCodec.decodeInventoryUpdate(packet.payload) ?: return
                val firstItem = decoded.items.firstOrNull() ?: return
                val isTomb = firstItem.status == com.bitchat.android.aidlink.domain.model.ItemStatus.RETRACTED ||
                    firstItem.status == com.bitchat.android.aidlink.domain.model.ItemStatus.FULFILLED
                Quad(
                    AidLinkCacheKey(decoded.campIdHex, firstItem.itemId.toString()),
                    firstItem.itemVersion,
                    isTomb,
                    firstItem.urgency.weight
                )
            }
            MessageType.INVENTORY_TOMBSTONE -> {
                val decoded = AidLinkCodec.decodeTombstone(packet.payload) ?: return
                Quad(
                    AidLinkCacheKey(decoded.campIdHex, decoded.itemId.toString()),
                    decoded.itemVersion,
                    true,
                    0
                )
            }
            MessageType.EXCHANGE_PROPOSAL, MessageType.EXCHANGE_ACK -> {
                val decoded = AidLinkCodec.decodeExchange(packet.payload) ?: return
                Quad(
                    AidLinkCacheKey("ex:${decoded.exchangeIdHex}", "0"),
                    decoded.version,
                    false,
                    2
                )
            }
            else -> return
        }

        synchronized(aidLinkEntries) {
            val existing = aidLinkEntries[key]
            if (existing != null) {
                if (version < existing.version) return
                if (version == existing.version && (tsMs / 1000L) <= (existing.timestampMs / 1000L)) return
                // Evict older version so it leaves both the cache and the GCS filter immediately
                aidLinkEntries.remove(key)
            }
            aidLinkEntries[key] = AidLinkCacheEntry(
                packetId = packetId,
                version = version,
                timestampMs = tsMs,
                packet = packet,
                isTombstone = isTombstone,
                urgencyRank = urgencyRank
            )
            // Priority eviction at cap: expired -> tombstones -> lowest urgency/oldest -> oldest CRITICAL
            val cap = aidLinkMaxRecords.coerceAtLeast(1)
            if (aidLinkEntries.size > cap) {
                pruneExpiredLocked(now)
            }
            while (aidLinkEntries.size > cap) {
                val victim = aidLinkEntries.entries.minWithOrNull(
                    compareBy<Map.Entry<AidLinkCacheKey, AidLinkCacheEntry>>(
                        { if (it.value.isTombstone) 0 else 1 },
                        { it.value.urgencyRank },
                        { it.value.timestampMs },
                        { it.key.campId },
                        { it.key.itemId }
                    )
                )?.key ?: break
                aidLinkEntries.remove(victim)
            }
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun pruneExpiredLocked(nowMs: Long): Int {
        var pruned = 0
        val it = aidLinkEntries.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value
            if (nowMs - entry.timestampMs > aidLinkRetentionMs) {
                it.remove()
                pruned++
            }
        }
        return pruned
    }

    fun pruneExpiredAidLinkPackets(nowMs: Long = clockMs()): Int = synchronized(aidLinkEntries) {
        pruneExpiredLocked(nowMs)
    }

    fun getAidLinkCacheSnapshot(): List<AidLinkCacheEntry> = synchronized(aidLinkEntries) {
        aidLinkEntries.values.toList()
    }

    internal fun getSyncCandidatePacketIdsForTest(): List<String> =
        buildSyncSnapshot().packets.map { it.first }
}
