package com.bitchat.android.aidlink.mesh

import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import com.bitchat.android.aidlink.protocol.CampChatCodec
import com.bitchat.android.aidlink.security.CampKeyRepository
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.PacketIdUtil
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Handles inbound/outbound encrypted `CAMP_CHAT` (`0x34`) messages.
 *
 * - Relays and helpers without the camp key (or with a different/unknown key ID)
 *   return [AidLinkMeshBridge.InboundResult.ACCEPTED] so ciphertext is cached and relayed
 *   without ever attempting decryption or logging plaintext.
 * - Rate limits per sender (5 msgs/min, burst 5) before deduplication poisoning.
 * - Enforces `campId == authenticatedSenderId` binding, ignores plaintext names, and
 *   stores 48-hour message-ID tombstones to block replay after local purge.
 */
class AidLinkCampChatBridge(
    private val localPeerIdProvider: () -> String,
    private val localCampNameProvider: () -> String,
    private val userRoleProvider: () -> UserRole,
    private val peerNicknameProvider: (String) -> String?,
    private val campKeyRepository: CampKeyRepository,
    private val campRepository: CampRepository,
    private val chatRepository: ChatRepository,
    private val broadcastCampChatPayload: (ByteArray) -> Unit,
    private val scope: CoroutineScope,
    private val onAcceptedNotification: ((ChatMessage) -> Unit)? = null,
    private val secureRandom: SecureRandom = SecureRandom(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    sealed class SendResult {
        data class Sent(val message: ChatMessage) : SendResult()
        data class Rejected(val reason: String) : SendResult()
        data object RateLimited : SendResult()
    }

    private data class TokenBucket(var tokens: Double, var lastRefillMs: Long)

    private val rateBuckets = ConcurrentHashMap<String, TokenBucket>()
    private val outboundBucket = TokenBucket(RATE_BURST, clockMs())
    private val seenDifferentNetworkIds: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private val _differentNetworkCount = MutableStateFlow(0)
    val differentNetworkCountFlow: StateFlow<Int> = _differentNetworkCount.asStateFlow()

    fun resetDifferentNetworkCount() {
        seenDifferentNetworkIds.clear()
        _differentNetworkCount.value = 0
    }

    fun sendCampMessage(rawText: String): SendResult {
        if (userRoleProvider() != UserRole.CAMP_HOST) {
            return SendResult.Rejected("Only camps can send private camp messages")
        }
        val key = campKeyRepository.currentKey()
            ?: return SendResult.Rejected("No camp network key set")

        val trimmed = rawText.trim()
        val byteLen = CampChatCodec.utf8ByteLength(trimmed)
        if (byteLen == 0) {
            return SendResult.Rejected("Message is empty")
        }
        if (byteLen > CampChatCodec.MAX_TEXT_BYTES) {
            return SendResult.Rejected("Message is too long (max ${CampChatCodec.MAX_TEXT_BYTES} bytes)")
        }
        if (!consumeBucket(outboundBucket)) {
            return SendResult.RateLimited
        }

        val now = clockMs()
        val myPeerId = localPeerIdProvider().lowercase()
        val (payload, msgIdHex) = CampChatCodec.encrypt(
            campNetworkKey = key,
            senderCampIdHex = myPeerId,
            text = trimmed,
            sentAtMs = now,
            random = secureRandom
        ) ?: return SendResult.Rejected("Failed to encrypt message")

        val wireKeyIdHex = CampChatCodec.wireKeyIdHex(key)
        val senderName = localCampNameProvider().ifBlank { "Camp-${myPeerId.take(4)}" }
        val localMsg = ChatMessage(
            id = "camp_${wireKeyIdHex}_$msgIdHex",
            scope = ChatScope.CAMPS_ONLY,
            senderPeerId = myPeerId,
            senderName = senderName,
            text = trimmed,
            sentAt = now,
            receivedAt = now,
            isMine = true,
            isRead = true,
            keyId = wireKeyIdHex
        )

        scope.launch {
            chatRepository.recordTombstone(wireKeyIdHex, msgIdHex, now)
            chatRepository.insertIfNew(localMsg)
        }
        broadcastCampChatPayload(payload)
        return SendResult.Sent(localMsg)
    }

    suspend fun onInboundPacket(routed: RoutedPacket): AidLinkMeshBridge.InboundResult {
        val packet = routed.packet
        if (packet.type != MessageType.CAMP_CHAT.value) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }
        val isBroadcast = packet.recipientID == null || packet.recipientID.contentEquals(SpecialRecipients.BROADCAST)
        if (!isBroadcast) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }

        val senderPeerId = (routed.peerID ?: packet.senderID.toHexString()).lowercase()
        val myPeerId = localPeerIdProvider().lowercase()
        if (senderPeerId == myPeerId || senderPeerId == "unknown") {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }

        // Validate outer header structure before rate-limit or relay
        val header = CampChatCodec.parseHeader(packet.payload)
            ?: return AidLinkMeshBridge.InboundResult.REJECTED

        // Per-sender token bucket rate limit (5 msgs/min, burst 5)
        if (!consumeRateToken(senderPeerId)) {
            return AidLinkMeshBridge.InboundResult.RATE_LIMITED
        }

        // Non-key-holders (helpers, or camps without key / with different key ID)
        // relay and cache ciphertext without decrypting or logging plaintext.
        if (userRoleProvider() != UserRole.CAMP_HOST) {
            return AidLinkMeshBridge.InboundResult.ACCEPTED
        }
        val key = campKeyRepository.currentKey()
            ?: return AidLinkMeshBridge.InboundResult.ACCEPTED
        val localWireKeyIdHex = CampChatCodec.wireKeyIdHex(key)
        if (header.wireKeyIdHex != localWireKeyIdHex) {
            val packetId = PacketIdUtil.computeIdHex(packet)
            if (seenDifferentNetworkIds.add(packetId)) {
                if (seenDifferentNetworkIds.size > MAX_SEEN_DIFFERENT_NETWORK_IDS) {
                    val iter = seenDifferentNetworkIds.iterator()
                    if (iter.hasNext()) {
                        iter.next()
                        iter.remove()
                    }
                }
                _differentNetworkCount.value = seenDifferentNetworkIds.size
            }
            return AidLinkMeshBridge.InboundResult.ACCEPTED
        }

        // Decrypt & verify AAD + campId == senderPeerId binding
        val decrypted = CampChatCodec.decrypt(packet.payload, key, senderPeerId)
            ?: return AidLinkMeshBridge.InboundResult.REJECTED

        val now = clockMs()
        // Extra clock-bounds guard (not the main replay protection, which is 48h tombstones)
        if (decrypted.sentAtMs < now - MAX_PAST_AGE_MS || decrypted.sentAtMs > now + MAX_FUTURE_SKEW_MS) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }
        if (chatRepository.hasTombstone(decrypted.wireKeyIdHex, decrypted.messageIdHex, now)) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }

        // Resolve display name strictly from verified camp record or verified peer nickname
        val verifiedName = campRepository.getCampOnce(senderPeerId)?.name?.takeIf { it.isNotBlank() }
            ?: peerNicknameProvider(senderPeerId)?.takeIf { it.isNotBlank() && !it.equals(senderPeerId, ignoreCase = true) }
            ?: "A camp"

        chatRepository.recordTombstone(decrypted.wireKeyIdHex, decrypted.messageIdHex, now)
        val msg = ChatMessage(
            id = "camp_${decrypted.wireKeyIdHex}_${decrypted.messageIdHex}",
            scope = ChatScope.CAMPS_ONLY,
            senderPeerId = senderPeerId,
            senderName = verifiedName,
            text = decrypted.text,
            sentAt = decrypted.sentAtMs,
            receivedAt = now,
            isMine = false,
            isRead = false,
            keyId = decrypted.wireKeyIdHex
        )
        val inserted = chatRepository.insertIfNew(msg)
        if (inserted) {
            onAcceptedNotification?.invoke(msg)
        }
        return AidLinkMeshBridge.InboundResult.ACCEPTED
    }

    private fun consumeRateToken(senderPeerId: String): Boolean {
        val bucket = rateBuckets.computeIfAbsent(senderPeerId) {
            TokenBucket(RATE_BURST, clockMs())
        }
        return consumeBucket(bucket)
    }

    private fun consumeBucket(bucket: TokenBucket): Boolean {
        val now = clockMs()
        synchronized(bucket) {
            val elapsed = (now - bucket.lastRefillMs).coerceAtLeast(0L)
            bucket.tokens = minOf(RATE_BURST, bucket.tokens + elapsed * REFILL_PER_MS)
            bucket.lastRefillMs = now
            return if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0
                true
            } else {
                false
            }
        }
    }

    companion object {
        const val RATE_BURST = 5.0
        const val REFILL_PER_MS = 5.0 / 60_000.0
        const val MAX_PAST_AGE_MS = 7L * 24 * 3600 * 1000L
        const val MAX_FUTURE_SKEW_MS = 24L * 3600 * 1000L
        const val MAX_SEEN_DIFFERENT_NETWORK_IDS = 200
    }
}
