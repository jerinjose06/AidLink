package com.bitchat.android.aidlink.mesh

import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import com.bitchat.android.aidlink.protocol.CampChatCodec
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.PacketIdUtil
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Handles inbound/outbound AidLink "Everyone" public chat messages over bitchat's
 * existing [MessageType.MESSAGE] broadcast path.
 *
 * Enforces:
 * - Verified-nickname gate (`isVerifiedNickname == true`)
 * - Plain-text only (drops [BitchatFilePacket] / file / image / voice payloads)
 * - Length cap ([ChatRepository.MAX_CHAT_TEXT_CHARS] = 200 chars)
 * - Per-sender token-bucket rate limit (5 messages / minute, burst 5)
 * - Persistence in Room `chat_messages` with local `receivedAt`
 */
class AidLinkEveryoneChatBridge(
    private val localPeerIdProvider: () -> String,
    private val localSenderNameProvider: () -> String,
    private val isPeerVerified: (String) -> Boolean,
    private val peerNicknameProvider: (String) -> String?,
    private val campRepository: CampRepository,
    private val chatRepository: ChatRepository,
    private val sendBroadcastText: (String) -> Unit,
    private val scope: CoroutineScope,
    private val onAcceptedNotification: ((ChatMessage) -> Unit)? = null,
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

    fun sendEveryoneMessage(rawText: String): SendResult {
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
        val senderName = localSenderNameProvider().ifBlank { "Helper-${myPeerId.take(4)}" }
        val localMsg = ChatMessage(
            id = "local_${myPeerId}_${now}_${trimmed.hashCode()}",
            scope = ChatScope.EVERYONE,
            senderPeerId = myPeerId,
            senderName = senderName,
            text = trimmed,
            sentAt = now,
            receivedAt = now,
            isMine = true,
            isRead = true
        )

        scope.launch {
            chatRepository.insertIfNew(localMsg)
        }
        sendBroadcastText(trimmed)
        return SendResult.Sent(localMsg)
    }

    suspend fun onInboundPacket(routed: RoutedPacket): AidLinkMeshBridge.InboundResult {
        val packet = routed.packet
        if (packet.type != MessageType.MESSAGE.value) {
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

        // Verified-nickname gate (must have completed verified ANNOUNCE)
        if (!isPeerVerified(senderPeerId)) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }

        // Text-only filter: ignore file/image/voice packets without crashing
        val decodedFile = try {
            BitchatFilePacket.decode(packet.payload)
        } catch (_: Exception) {
            null
        }
        if (decodedFile != null) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }

        val text = try {
            String(packet.payload, Charsets.UTF_8).trim()
        } catch (_: Exception) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }
        if (text.isEmpty() || CampChatCodec.utf8ByteLength(text) > CampChatCodec.MAX_TEXT_BYTES) {
            return AidLinkMeshBridge.InboundResult.REJECTED
        }

        // Per-sender token bucket rate limit (5 msgs/min, burst 5)
        if (!consumeRateToken(senderPeerId)) {
            return AidLinkMeshBridge.InboundResult.RATE_LIMITED
        }

        val now = clockMs()
        val campName = campRepository.getCampOnce(senderPeerId)?.name?.takeIf { it.isNotBlank() }
        val announcedNick = peerNicknameProvider(senderPeerId)
            ?.takeIf { it.isNotBlank() && !it.equals(senderPeerId, ignoreCase = true) }
        val displayName = campName ?: announcedNick ?: "Helper-${senderPeerId.take(4)}"

        val packetId = PacketIdUtil.computeIdHex(packet).uppercase()
        val message = ChatMessage(
            id = packetId,
            scope = ChatScope.EVERYONE,
            senderPeerId = senderPeerId,
            senderName = displayName,
            text = text,
            sentAt = packet.timestamp.toLong(),
            receivedAt = now,
            isMine = false,
            isRead = false
        )

        val inserted = chatRepository.insertIfNew(message)
        if (inserted) {
            onAcceptedNotification?.invoke(message)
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
    }
}
