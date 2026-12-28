package com.bitchat.android.aidlink.protocol

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.security.OrganizerKeyCrypto
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.PacketProcessor
import com.bitchat.android.mesh.PacketProcessorDelegate
import com.bitchat.android.mesh.SecurityManager
import com.bitchat.android.mesh.SecurityManagerDelegate
import com.bitchat.android.model.RoutedPacket
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessagePadding
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Workaround: targetSdk 37 is not supported by Robolectric 4.15, so pin sdk = 35 here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AidLinkMeshIntegrationTest {

    private class TestEncryptionService(context: Context) : EncryptionService(context) {
        override fun initialize() = Unit
        override fun verifyEd25519Signature(
            signature: ByteArray,
            data: ByteArray,
            publicKeyBytes: ByteArray
        ): Boolean = OrganizerKeyCrypto.verifyEd25519(publicKeyBytes, data, signature)
    }

    @Test
    fun maxSize400ByteSignedAidLinkPacket_staysUnder512BytesAndNeverFragments() {
        val (privKey, _) = OrganizerKeyCrypto.generateEd25519Keypair()
        val myPeerId = "a1b2c3d4e5f60708"

        // Construct a payload right at AidLinkCodec.MAX_PACKET_BYTES (400 B)
        val basePayload = AidLinkCodec.encodeTombstone(
            AidLinkCodec.InventoryTombstonePayload(
                campIdHex = myPeerId,
                itemId = 1,
                finalStatus = ItemStatus.RETRACTED,
                itemVersion = 1L,
                timestampMs = 1_764_000_000_000L,
                tlvs = listOf(
                    AidLinkCodec.TlvExtension(0x70, ByteArray(188) { 0x11 }),
                    AidLinkCodec.TlvExtension(0x71, ByteArray(188) { 0x22 })
                )
            )
        )!!
        assertEquals(AidLinkCodec.MAX_PACKET_BYTES, basePayload.size)

        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes(myPeerId),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_764_000_000_000uL,
            payload = basePayload,
            signature = null,
            ttl = 7u
        )
        packet.signature = OrganizerKeyCrypto.signEd25519(privKey, packet.toBinaryDataForSigning()!!)

        val wireBytes = BinaryProtocol.encode(packet, padding = false)!!
        val unpadded = MessagePadding.unpad(wireBytes)
        // 13 B header + 8 B sender + 8 B recipient + 400 B payload + 64 B sig = 493 B <= 512 B
        assertTrue("On-air size ${unpadded.size} B must be <= 512 B", unpadded.size <= 512)

        val fragments = FragmentManager().createFragments(packet)
        assertEquals(1, fragments.size)
    }

    @Test
    fun binaryProtocolRoundTrip_forAllFourAidLinkMessageTypes() {
        val types = listOf(
            MessageType.INVENTORY_UPDATE,
            MessageType.INVENTORY_TOMBSTONE,
            MessageType.EXCHANGE_PROPOSAL,
            MessageType.EXCHANGE_ACK
        )
        val samplePayload = AidLinkCodec.encodeTombstone(
            AidLinkCodec.InventoryTombstonePayload(
                campIdHex = "a1b2c3d4e5f60708",
                itemId = 1,
                finalStatus = ItemStatus.FULFILLED,
                itemVersion = 2L,
                timestampMs = 1_764_000_000_000L
            )
        )!!

        for (mt in types) {
            val pkt = BitchatPacket(
                version = 1u,
                type = mt.value,
                senderID = hexTo8Bytes("a1b2c3d4e5f60708"),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = 1_764_000_000_000uL,
                payload = samplePayload,
                signature = ByteArray(64) { 0x5A },
                ttl = 7u
            )
            val encoded = BinaryProtocol.encode(pkt)
            assertNotNull(encoded)
            val decoded = BinaryProtocol.decode(encoded!!)
            assertNotNull(decoded)
            assertEquals(mt.value, decoded!!.type)
            assertArrayEquals(samplePayload, decoded.payload)
        }
    }

    @Test
    fun securityManager_enforcesSignaturesBeforeRelay_allowsTtlDecrement_andDeduplicates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val senderId = "a1b2c3d4e5f60708"
        val (privKey, pubKey) = OrganizerKeyCrypto.generateEd25519Keypair()
        val encryption = TestEncryptionService(context)
        val security = SecurityManager(encryption, myPeerID = "1122334455667788")
        security.delegate = object : SecurityManagerDelegate {
            override fun onKeyExchangeCompleted(
                peerID: String,
                authenticatedRemoteStaticKey: ByteArray,
                authenticatedSessionToken: ByteArray,
                directRelayAddress: String?,
                ingressLinkID: String?
            ) = Unit
            override fun sendHandshakeResponse(peerID: String, response: ByteArray) = Unit
            override fun getPeerInfo(peerID: String): com.bitchat.android.mesh.PeerInfo? =
                if (peerID == senderId) {
                    com.bitchat.android.mesh.PeerInfo(
                        id = senderId,
                        nickname = "CampA",
                        isConnected = true,
                        noisePublicKey = ByteArray(32) { 1 },
                        signingPublicKey = pubKey,
                        isVerifiedNickname = true,
                        lastSeen = System.currentTimeMillis(),
                        isDirectConnection = true
                    )
                } else null
        }

        val payload = AidLinkCodec.encodeTombstone(
            AidLinkCodec.InventoryTombstonePayload(
                campIdHex = senderId,
                itemId = 10,
                finalStatus = ItemStatus.RETRACTED,
                itemVersion = 1L,
                timestampMs = System.currentTimeMillis()
            )
        )!!

        // 1. Unsigned 0x30-0x33 must be rejected (never relayed)
        val unsignedPacket = BitchatPacket(
            version = 1u,
            type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes(senderId),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            signature = null,
            ttl = 7u
        )
        assertFalse(security.validatePacket(unsignedPacket, senderId))

        // 2. Signed packet with TTL decremented by relay (7u -> 5u) must verify
        val signedPacket = unsignedPacket.copy(ttl = 7u)
        signedPacket.signature = OrganizerKeyCrypto.signEd25519(privKey, signedPacket.toBinaryDataForSigning()!!)
        val relayedPacket = signedPacket.copy(ttl = 5u)
        assertTrue(security.validatePacket(relayedPacket, senderId))

        // 3. Duplicate of same packet must be deduplicated
        assertFalse(security.validatePacket(relayedPacket, senderId))

        // 4. Tampered payload with original signature must be rejected
        val tampered = signedPacket.copy(
            timestamp = (System.currentTimeMillis() + 5_000L).toULong(),
            payload = payload.copyOf().apply { this[payload.lastIndex] = (this[payload.lastIndex].toInt() xor 0xFF).toByte() }
        )
        assertFalse(security.validatePacket(tampered, senderId))

        // 5. Valid signed packet from unknown sender (no ANNOUNCE received yet) is dropped
        val unknownSender = "9988776655443322"
        val (uPriv, _) = OrganizerKeyCrypto.generateEd25519Keypair()
        val unknownPkt = unsignedPacket.copy(
            senderID = hexTo8Bytes(unknownSender),
            timestamp = (System.currentTimeMillis() + 6_000L).toULong()
        )
        unknownPkt.signature = OrganizerKeyCrypto.signEd25519(uPriv, unknownPkt.toBinaryDataForSigning()!!)
        assertFalse(security.validatePacket(unknownPkt, unknownSender))
    }

    @Test
    fun packetProcessor_neverHandlesOrRelays_whenSecurityValidationFails() = runBlocking {
        val processor = PacketProcessor(myPeerID = "1122334455667788")
        var handleCalls = 0
        var relayCalls = 0

        processor.delegate = object : PacketProcessorDelegate {
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean = false
            override fun updatePeerLastSeen(peerID: String) = Unit
            override fun getPeerNickname(peerID: String): String? = null
            override fun getNetworkSize(): Int = 1
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket) = Unit
            override fun handleAidLinkPacket(routed: RoutedPacket): Boolean {
                handleCalls++
                return true
            }
            override suspend fun handleLeave(routed: RoutedPacket) = Unit
            override fun handleFragment(packet: BitchatPacket): BitchatPacket? = null
            override fun handleRequestSync(routed: RoutedPacket) = Unit
            override fun sendAnnouncementToPeer(peerID: String) = Unit
            override fun relayPacket(routed: RoutedPacket) { relayCalls++ }
            override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean = false
        }

        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes("a1b2c3d4e5f60708"),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = System.currentTimeMillis().toULong(),
            payload = byteArrayOf(1, 2, 3),
            signature = null,
            ttl = 7u
        )
        processor.processPacket(RoutedPacket(packet, peerID = "a1b2c3d4e5f60708"))
        delay(100L)
        processor.shutdown()

        assertEquals(0, handleCalls)
        assertEquals(0, relayCalls)
    }

    @Test
    fun packetProcessor_rateLimitedPacketAcceptedOnRetryAfterRefill_whileGenuineDuplicateDropped() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val senderId = "a1b2c3d4e5f60708"
        val (privKey, pubKey) = OrganizerKeyCrypto.generateEd25519Keypair()
        val encryption = TestEncryptionService(context)
        val security = SecurityManager(encryption, myPeerID = "1122334455667788")
        security.delegate = object : SecurityManagerDelegate {
            override fun onKeyExchangeCompleted(
                peerID: String, authenticatedRemoteStaticKey: ByteArray,
                authenticatedSessionToken: ByteArray, directRelayAddress: String?, ingressLinkID: String?
            ) = Unit
            override fun sendHandshakeResponse(peerID: String, response: ByteArray) = Unit
            override fun getPeerInfo(peerID: String) = if (peerID == senderId) {
                com.bitchat.android.mesh.PeerInfo(
                    id = senderId, nickname = "CampA", isConnected = true,
                    noisePublicKey = ByteArray(32) { 1 }, signingPublicKey = pubKey,
                    isVerifiedNickname = true, lastSeen = System.currentTimeMillis(), isDirectConnection = true
                )
            } else null
        }

        val processor = PacketProcessor(myPeerID = "1122334455667788")
        var tokensAvailable = false
        var acceptedCount = 0
        processor.delegate = object : PacketProcessorDelegate {
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean =
                security.validatePacket(packet, peerID)
            override fun updatePeerLastSeen(peerID: String) = Unit
            override fun getPeerNickname(peerID: String): String? = "CampA"
            override fun getNetworkSize(): Int = 1
            override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST
            override fun handleNoiseHandshake(routed: RoutedPacket): Boolean = false
            override fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = false
            override suspend fun handleAnnounce(routed: RoutedPacket): Boolean = false
            override suspend fun handleMessage(routed: RoutedPacket) = Unit
            override fun handleAidLinkPacket(routed: RoutedPacket): Boolean {
                if (!tokensAvailable) {
                    security.forgetProcessedMessage(routed.packet, routed.peerID!!)
                    return false
                }
                acceptedCount++
                return true
            }
            override suspend fun handleLeave(routed: RoutedPacket) = Unit
            override fun handleFragment(packet: BitchatPacket): BitchatPacket? = null
            override fun handleRequestSync(routed: RoutedPacket) = Unit
            override fun sendAnnouncementToPeer(peerID: String) = Unit
            override fun relayPacket(routed: RoutedPacket) = Unit
            override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean = false
        }

        val payload = AidLinkCodec.encodeTombstone(
            AidLinkCodec.InventoryTombstonePayload(senderId, 1, ItemStatus.RETRACTED, 1L, System.currentTimeMillis())
        )!!
        val pkt = BitchatPacket(
            version = 1u, type = MessageType.INVENTORY_UPDATE.value,
            senderID = hexTo8Bytes(senderId), recipientID = SpecialRecipients.BROADCAST,
            timestamp = System.currentTimeMillis().toULong(), payload = payload, signature = null, ttl = 7u
        )
        pkt.signature = OrganizerKeyCrypto.signEd25519(privKey, pkt.toBinaryDataForSigning()!!)

        // 1. First attempt dropped by rate limiter (tokensAvailable = false) -> dedup entry forgotten
        processor.processPacket(RoutedPacket(pkt, peerID = senderId))
        delay(80L)
        assertEquals(0, acceptedCount)

        // 2. Tokens refill -> exact same packet is accepted without 5-minute wait
        tokensAvailable = true
        processor.processPacket(RoutedPacket(pkt, peerID = senderId))
        delay(80L)
        assertEquals(1, acceptedCount)

        // 3. Genuine duplicate of accepted packet is dropped by SecurityManager dedup
        processor.processPacket(RoutedPacket(pkt, peerID = senderId))
        delay(80L)
        assertEquals(1, acceptedCount)
        processor.shutdown()
    }

    private fun hexTo8Bytes(hex: String): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
