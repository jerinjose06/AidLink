package com.bitchat.android.mesh

import android.app.Application
import android.bluetooth.BluetoothAdapter
import com.bitchat.android.aidlink.protocol.CampChatCodec
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.services.AppStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LowMtuBroadcasterTest {

    @Test
    fun lowMtu_skipsPaddingOrFragments_while517KeepsPaddedFrame() {
        val ctx = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val powerManager = PowerManager.getInstance(ctx)
        val tracker = BluetoothConnectionTracker(scope, powerManager)
        val fragmentManager = FragmentManager()
        val broadcaster = BluetoothPacketBroadcaster(scope, tracker, fragmentManager, "1111111111111111")

        // 1. Public MESSAGE (~110 B unpadded, padded to 256 B)
        val msgPacket = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = ByteArray(8) { 1 },
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_764_000_000_000uL,
            payload = "Hello nearby camps".toByteArray(Charsets.UTF_8),
            signature = ByteArray(64) { 2 },
            ttl = 7u
        )
        val padded = msgPacket.toBinaryData(padding = true)!!
        assertTrue(padded.size >= 256)

        // 517 MTU keeps padded frame intact
        val frames517 = broadcaster.prepareFramesForMtu(msgPacket, padded, 517)
        assertEquals(1, frames517.size)
        assertEquals(padded.size, frames517[0].size)

        // 247 MTU (max ATT payload 244 B) skips 256 B padding -> unpadded fits in 1 frame
        val frames247 = broadcaster.prepareFramesForMtu(msgPacket, padded, 247)
        assertEquals(1, frames247.size)
        assertTrue(frames247[0].size <= 244)

        // 2. Large CAMP_CHAT (319 B unpadded -> 512 B padded) on 185 MTU (max ATT payload 182 B) fragments
        val key = ByteArray(32) { 0x33 }
        val (campPayload, _) = CampChatCodec.encrypt(key, "1111111111111111", "a".repeat(120), 1_764_000_000_000L)!!
        val campPkt = BitchatPacket(
            version = 1u,
            type = MessageType.CAMP_CHAT.value,
            senderID = ByteArray(8) { 1 },
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_764_000_000_000uL,
            payload = campPayload,
            signature = ByteArray(64) { 3 },
            ttl = 7u
        )
        val paddedCamp = campPkt.toBinaryData(padding = true)!!
        val frames185 = broadcaster.prepareFramesForMtu(campPkt, paddedCamp, 185)
        assertTrue(frames185.size > 1)
        assertTrue(frames185.all { it.size <= 182 })

        // 3. Tracker flags AppStateStore.hasLimitedMtu when a low-MTU device connects
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val dev = adapter.getRemoteDevice("00:11:22:33:44:55")
        tracker.addDeviceConnection(
            "00:11:22:33:44:55",
            BluetoothConnectionTracker.DeviceConnection(device = dev, isClient = true, negotiatedMtu = 185)
        )
        assertTrue(AppStateStore.hasLimitedMtu.value)
        tracker.stop()
        assertFalse(AppStateStore.hasLimitedMtu.value)
    }
}
