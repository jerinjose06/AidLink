package com.bitchat.android.aidlink.mesh

import android.util.Log
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.data.repository.SyncStateRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.protocol.AidLinkCodec
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Abstraction over [BluetoothMeshService] so [AidLinkMeshBridge] can be unit-tested
 * with a fake mesh transport without Android BLE dependencies.
 */
interface AidLinkMeshTransport {
    val localCampId: String
    fun sendBroadcastAnnounce()
    fun broadcastAidLinkPacket(type: MessageType, payload: ByteArray)
    fun seedGossipPacket(packet: BitchatPacket)
}

/**
 * Bridges AidLink repositories + [InventoryBroadcastHook] with bitchat's BLE mesh & GossipSyncManager.
 *
 * Enforces:
 * - Sender-to-campId binding for INVENTORY_UPDATE and INVENTORY_TOMBSTONE
 * - Organizer Ed25519 signature check for official exchanges
 * - Per-sender token-bucket rate limiting (burst 60, refill 10/min), 50 items/camp, 500 total records
 * - Outbound announce-before-data and coalesced rebroadcast cooldown (5m normal, 5s CRITICAL)
 */
class AidLinkMeshBridge(
    val transport: AidLinkMeshTransport,
    private val campRepository: CampRepository,
    private val inventoryRepository: InventoryRepository,
    private val exchangeRepository: ExchangeRepository,
    private val syncStateRepository: SyncStateRepository,
    private val organizerKeyRepository: OrganizerKeyRepository,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onItemAccepted: ((campName: String, item: InventoryItem, receivedAtMs: Long) -> Unit)? = null
) : InventoryBroadcastHook {

    companion object {
        private const val TAG = "AidLinkMeshBridge"
        const val TOKEN_BUCKET_CAPACITY = 60.0
        const val TOKEN_REFILL_PER_MIN = 10.0
        const val NORMAL_REBROADCAST_COOLDOWN_MS = 5L * 60_000L
        const val CRITICAL_REBROADCAST_COOLDOWN_MS = 5_000L
        const val MAX_ITEMS_PER_CAMP = 50
        const val MAX_TOTAL_RECORDS = 500
    }

    private data class TokenBucket(var tokens: Double, var lastRefillMs: Long)

    private val announceSent = AtomicBoolean(false)
    private val lastRebroadcastByItemKey = ConcurrentHashMap<String, Long>()
    private val pendingRebroadcasts = ConcurrentHashMap<String, InventoryItem>()
    private val pendingFlushJobs = ConcurrentHashMap<String, Job>()
    private val senderBuckets = ConcurrentHashMap<String, TokenBucket>()
    val droppedByRateLimit = AtomicLong(0L)
    val droppedByBinding = AtomicLong(0L)
    val droppedByCap = AtomicLong(0L)

    enum class InboundResult {
        ACCEPTED,
        RATE_LIMITED,
        REJECTED
    }

    fun onPeerReconnected() {
        transport.sendBroadcastAnnounce()
        announceSent.set(true)
    }

    override fun onItemSaved(item: InventoryItem) {
        scope.launch {
            broadcastItem(item, bypassCooldown = false)
        }
    }

    suspend fun broadcastItem(item: InventoryItem, bypassCooldown: Boolean = false): Boolean {
        val key = "${item.campId}:${item.itemId}"
        val now = clockMs()
        val lastSent = lastRebroadcastByItemKey[key]
        val cooldownMs = if (item.urgency == Urgency.CRITICAL) {
            CRITICAL_REBROADCAST_COOLDOWN_MS
        } else {
            NORMAL_REBROADCAST_COOLDOWN_MS
        }

        if (!bypassCooldown && lastSent != null && now - lastSent < cooldownMs) {
            pendingRebroadcasts[key] = item
            schedulePendingFlush(key, cooldownMs - (now - lastSent))
            return false
        }

        pendingRebroadcasts.remove(key)
        pendingFlushJobs.remove(key)?.cancel()
        return sendNow(item, key, now)
    }

    private fun schedulePendingFlush(key: String, delayMs: Long) {
        if (pendingFlushJobs.containsKey(key)) return
        pendingFlushJobs[key] = scope.launch {
            delay(delayMs.coerceAtLeast(1L))
            pendingFlushJobs.remove(key)
            val latest = pendingRebroadcasts.remove(key) ?: return@launch
            sendNow(latest, key, clockMs())
        }
    }

    private suspend fun sendNow(item: InventoryItem, key: String, now: Long): Boolean {
        if (announceSent.compareAndSet(false, true)) {
            transport.sendBroadcastAnnounce()
        }

        val wireItemId = itemIdToWireU16(item.itemId)
        if (item.status == ItemStatus.RETRACTED || item.status == ItemStatus.FULFILLED) {
            val payload = AidLinkCodec.encodeTombstone(
                AidLinkCodec.InventoryTombstonePayload(
                    campIdHex = item.campId,
                    itemId = wireItemId,
                    finalStatus = item.status,
                    itemVersion = item.version,
                    timestampMs = item.lastUpdated
                )
            ) ?: return false
            transport.broadcastAidLinkPacket(MessageType.INVENTORY_TOMBSTONE, payload)
        } else {
            val camp = campRepository.getCampOnce(item.campId)
            val payload = AidLinkCodec.encodeInventoryUpdate(
                AidLinkCodec.InventoryUpdatePayload(
                    campIdHex = item.campId,
                    campVersion = camp?.version ?: 1L,
                    lat = camp?.lat ?: 0.0,
                    lon = camp?.lon ?: 0.0,
                    lastUpdatedMs = item.lastUpdated,
                    campName = camp?.name ?: "Camp-${item.campId.take(4)}",
                    items = listOf(
                        AidLinkCodec.EncodedItem(
                            itemId = wireItemId,
                            type = item.type,
                            urgency = item.urgency,
                            status = item.status,
                            category = item.category,
                            quantity = item.quantity.toLong(),
                            unit = item.unit,
                            itemName = item.itemName,
                            itemVersion = item.version,
                            expiresAtMs = item.expiresAt
                        )
                    )
                )
            ) ?: return false
            transport.broadcastAidLinkPacket(MessageType.INVENTORY_UPDATE, payload)
        }
        lastRebroadcastByItemKey[key] = now
        return true
    }

    suspend fun onInboundPacket(routed: RoutedPacket): Boolean =
        onInboundPacketWithResult(routed) == InboundResult.ACCEPTED

    suspend fun onInboundPacketWithResult(routed: RoutedPacket): InboundResult {
        val packet = routed.packet
        val senderId = (routed.peerID ?: packet.senderID.toHexString()).lowercase()
        val now = clockMs()

        if (!allowSenderPacket(senderId, now)) {
            droppedByRateLimit.incrementAndGet()
            Log.w(TAG, "Rate-limited AidLink packet from sender")
            return InboundResult.RATE_LIMITED
        }

        val mt = MessageType.fromValue(packet.type) ?: return InboundResult.REJECTED
        val ok = when (mt) {
            MessageType.INVENTORY_UPDATE -> handleInventoryUpdate(packet, senderId, now)
            MessageType.INVENTORY_TOMBSTONE -> handleTombstone(packet, senderId, now)
            MessageType.EXCHANGE_PROPOSAL, MessageType.EXCHANGE_ACK -> handleExchange(mt, packet, now)
            else -> false
        }
        return if (ok) InboundResult.ACCEPTED else InboundResult.REJECTED
    }

    private suspend fun handleInventoryUpdate(packet: BitchatPacket, senderId: String, now: Long): Boolean {
        val decoded = AidLinkCodec.decodeInventoryUpdate(packet.payload) ?: return false
        if (!decoded.campIdHex.equals(senderId, ignoreCase = true)) {
            droppedByBinding.incrementAndGet()
            Log.w(TAG, "Rejected INVENTORY_UPDATE due to campId/sender mismatch")
            return false
        }

        campRepository.upsertIfNewer(
            Camp(
                campId = decoded.campIdHex.lowercase(),
                name = decoded.campName,
                lat = decoded.lat,
                lon = decoded.lon,
                lastUpdated = decoded.lastUpdatedMs,
                version = decoded.campVersion
            )
        )

        val allItems = inventoryRepository.observeAllItems().first()
        var campCount = allItems.count { it.campId == decoded.campIdHex.lowercase() }
        var totalCount = allItems.size

        var acceptedAny = false
        for (enc in decoded.items) {
            val itemIdStr = enc.itemId.toString()
            val exists = allItems.any { it.campId == decoded.campIdHex.lowercase() && it.itemId == itemIdStr }
            if (!exists && (campCount >= MAX_ITEMS_PER_CAMP || totalCount >= MAX_TOTAL_RECORDS)) {
                droppedByCap.incrementAndGet()
                continue
            }
            val domainItem = InventoryItem(
                itemId = itemIdStr,
                campId = decoded.campIdHex.lowercase(),
                type = enc.type,
                category = enc.category,
                itemName = enc.itemName,
                quantity = enc.quantity.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                unit = enc.unit,
                urgency = enc.urgency,
                expiresAt = enc.expiresAtMs,
                status = enc.status,
                version = enc.itemVersion,
                lastUpdated = decoded.lastUpdatedMs
            )
            if (inventoryRepository.upsertIfNewer(domainItem, now)) {
                acceptedAny = true
                if (!exists) {
                    campCount++
                    totalCount++
                }
                syncStateRepository.recordSync(domainItem.campId, domainItem.version, now)
                onItemAccepted?.invoke(decoded.campName, domainItem, now)
            }
        }
        return acceptedAny
    }

    private suspend fun handleTombstone(packet: BitchatPacket, senderId: String, now: Long): Boolean {
        val decoded = AidLinkCodec.decodeTombstone(packet.payload) ?: return false
        if (!decoded.campIdHex.equals(senderId, ignoreCase = true)) {
            droppedByBinding.incrementAndGet()
            Log.w(TAG, "Rejected INVENTORY_TOMBSTONE due to campId/sender mismatch")
            return false
        }
        val itemIdStr = decoded.itemId.toString()
        val existing = inventoryRepository.getItemOnce(decoded.campIdHex.lowercase(), itemIdStr)
        val updated = existing?.copy(
            status = decoded.finalStatus,
            version = decoded.itemVersion,
            lastUpdated = decoded.timestampMs
        ) ?: InventoryItem(
            itemId = itemIdStr,
            campId = decoded.campIdHex.lowercase(),
            type = com.bitchat.android.aidlink.domain.model.ItemType.SHORTAGE,
            category = com.bitchat.android.aidlink.domain.model.ItemCategory.OTHER,
            itemName = "Item #$itemIdStr",
            quantity = 1,
            unit = com.bitchat.android.aidlink.domain.model.UnitType.UNIT,
            urgency = com.bitchat.android.aidlink.domain.model.Urgency.LOW,
            expiresAt = null,
            status = decoded.finalStatus,
            version = decoded.itemVersion,
            lastUpdated = decoded.timestampMs
        )
        val ok = inventoryRepository.upsertIfNewer(updated, now)
        if (ok) {
            syncStateRepository.recordSync(updated.campId, updated.version, now)
        }
        return ok
    }

    private suspend fun handleExchange(mt: MessageType, packet: BitchatPacket, now: Long): Boolean {
        val decoded = AidLinkCodec.decodeExchange(packet.payload) ?: return false
        val sig = packet.signature
        val signData = packet.toBinaryDataForSigning()
        val isOfficial = sig != null && signData != null &&
            organizerKeyRepository.verifyWithTrustedKey(signData, sig)

        val exchange = Exchange(
            exchangeId = decoded.exchangeIdHex,
            fromCampId = decoded.fromCampIdHex,
            toCampId = decoded.toCampIdHex,
            category = decoded.category,
            itemName = decoded.itemName,
            quantity = decoded.quantity.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            score = 0.0,
            status = decoded.status,
            isOfficial = isOfficial && mt == MessageType.EXCHANGE_ACK,
            lastUpdated = decoded.timestampMs,
            version = decoded.version
        )
        return exchangeRepository.upsertIfNewer(exchange)
    }

    suspend fun seedGossipFromDatabase(
        signPacket: (BitchatPacket) -> BitchatPacket
    ): Int {
        val now = clockMs()
        val items = inventoryRepository.observeAllItems().first()
        var seeded = 0
        for (item in items) {
            if (!item.campId.equals(transport.localCampId, ignoreCase = true)) continue
            if (now - item.lastUpdated > InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS) continue
            val wireItemId = itemIdToWireU16(item.itemId)
            val (mt, payload) = if (item.status == ItemStatus.RETRACTED || item.status == ItemStatus.FULFILLED) {
                MessageType.INVENTORY_TOMBSTONE to AidLinkCodec.encodeTombstone(
                    AidLinkCodec.InventoryTombstonePayload(
                        campIdHex = item.campId,
                        itemId = wireItemId,
                        finalStatus = item.status,
                        itemVersion = item.version,
                        timestampMs = item.lastUpdated
                    )
                )
            } else {
                val camp = campRepository.getCampOnce(item.campId)
                MessageType.INVENTORY_UPDATE to AidLinkCodec.encodeInventoryUpdate(
                    AidLinkCodec.InventoryUpdatePayload(
                        campIdHex = item.campId,
                        campVersion = camp?.version ?: 1L,
                        lat = camp?.lat ?: 0.0,
                        lon = camp?.lon ?: 0.0,
                        lastUpdatedMs = item.lastUpdated,
                        campName = camp?.name ?: "Camp-${item.campId.take(4)}",
                        items = listOf(
                            AidLinkCodec.EncodedItem(
                                itemId = wireItemId,
                                type = item.type,
                                urgency = item.urgency,
                                status = item.status,
                                category = item.category,
                                quantity = item.quantity.toLong(),
                                unit = item.unit,
                                itemName = item.itemName,
                                itemVersion = item.version,
                                expiresAtMs = item.expiresAt
                            )
                        )
                    )
                )
            }
            if (payload != null) {
                val pkt = BitchatPacket(
                    version = 1u,
                    type = mt.value,
                    senderID = hexTo8Bytes(item.campId),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = item.lastUpdated.toULong(),
                    payload = payload,
                    signature = null,
                    ttl = 7u
                )
                transport.seedGossipPacket(signPacket(pkt))
                seeded++
            }
        }
        return seeded
    }

    private fun allowSenderPacket(senderId: String, nowMs: Long): Boolean {
        val bucket = senderBuckets.computeIfAbsent(senderId) {
            TokenBucket(tokens = TOKEN_BUCKET_CAPACITY, lastRefillMs = nowMs)
        }
        synchronized(bucket) {
            val elapsedMs = (nowMs - bucket.lastRefillMs).coerceAtLeast(0L)
            if (elapsedMs > 0L) {
                val refill = (elapsedMs.toDouble() / 60_000.0) * TOKEN_REFILL_PER_MIN
                bucket.tokens = (bucket.tokens + refill).coerceAtMost(TOKEN_BUCKET_CAPACITY)
                bucket.lastRefillMs = nowMs
            }
            if (bucket.tokens < 1.0) {
                return false
            }
            bucket.tokens -= 1.0
            return true
        }
    }

    private fun itemIdToWireU16(itemId: String): Int {
        val parsed = itemId.toIntOrNull()
        if (parsed != null && parsed in 0..0xFFFF) return parsed
        return itemId.hashCode() and 0xFFFF
    }

    private fun hexTo8Bytes(hex: String): ByteArray {
        val clean = hex.padEnd(16, '0').take(16)
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
        return out
    }
}
