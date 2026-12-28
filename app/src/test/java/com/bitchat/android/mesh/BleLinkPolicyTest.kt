package com.bitchat.android.mesh

import android.app.Application
import android.bluetooth.BluetoothGatt
import android.bluetooth.le.ScanSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BleLinkPolicyTest {

    @Test
    fun resolveBleLinkPolicy_usesBalancedSteadyState_boostsToHigh_andSlowsForBatterySaver() {
        val defaultPolicy = PowerManager.resolveBleLinkPolicy(
            batterySaver = false,
            isScreenOffIdle = false,
            isTransferBoostActive = false
        )
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_BALANCED, defaultPolicy.connectionPriority)
        assertEquals(15_000L, defaultPolicy.rssiPollInterval.intervalMs)

        val boostedPolicy = PowerManager.resolveBleLinkPolicy(
            batterySaver = false,
            isScreenOffIdle = false,
            isTransferBoostActive = true
        )
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_HIGH, boostedPolicy.connectionPriority)
        assertEquals(15_000L, boostedPolicy.rssiPollInterval.intervalMs)

        val saverPolicy = PowerManager.resolveBleLinkPolicy(
            batterySaver = true,
            isScreenOffIdle = false,
            isTransferBoostActive = false
        )
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER, saverPolicy.connectionPriority)
        assertNull(saverPolicy.rssiPollInterval.intervalMs)

        val idlePolicy = PowerManager.resolveBleLinkPolicy(
            batterySaver = false,
            isScreenOffIdle = true,
            isTransferBoostActive = false
        )
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_BALANCED, idlePolicy.connectionPriority)
        assertNull(idlePolicy.rssiPollInterval.intervalMs)
    }

    @Test
    fun resolveScanSchedule_usesLowPowerDefault_balancedOnForegroundDiscovery_andStopsScreenOffIdle() {
        val fgDiscovery = PowerManager.resolveScanSchedule(
            isBackground = false,
            isOnDiscoveryScreen = true,
            batterySaver = false,
            isScreenOffIdle = false,
            isTransferBoostActive = false
        )
        assertTrue(fgDiscovery.shouldScan)
        assertEquals(ScanSettings.SCAN_MODE_BALANCED, fgDiscovery.scanMode)
        assertEquals(25_000L, fgDiscovery.scanOnMs)

        val bgDefault = PowerManager.resolveScanSchedule(
            isBackground = true,
            isOnDiscoveryScreen = true,
            batterySaver = false,
            isScreenOffIdle = false,
            isTransferBoostActive = false
        )
        assertTrue(bgDefault.shouldScan)
        assertEquals(ScanSettings.SCAN_MODE_LOW_POWER, bgDefault.scanMode)
        assertEquals(2_000L, bgDefault.reportDelayMs)

        val screenOffIdle = PowerManager.resolveScanSchedule(
            isBackground = true,
            isOnDiscoveryScreen = false,
            batterySaver = false,
            isScreenOffIdle = true,
            isTransferBoostActive = false
        )
        assertFalse(screenOffIdle.shouldScan)

        val screenOffDuringTransfer = PowerManager.resolveScanSchedule(
            isBackground = true,
            isOnDiscoveryScreen = false,
            batterySaver = false,
            isScreenOffIdle = true,
            isTransferBoostActive = true
        )
        assertTrue(screenOffDuringTransfer.shouldScan)
    }

    @Test
    fun powerManager_transferBoost_screenOffIdle_andActivityWakeupTransitions() {
        val pm = PowerManager.getInstance(RuntimeEnvironment.getApplication())
        pm.setBatterySaverEnabled(false)
        pm.endBulkTransferBoost("reset")
        val t0 = 1_000_000L

        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_BALANCED, pm.bleLinkPolicy.value.connectionPriority)
        assertEquals(15_000L, pm.bleLinkPolicy.value.rssiPollInterval.intervalMs)

        // Fragmented / bulk transfer temporarily raises priority to HIGH, then returns to BALANCED
        pm.requestBulkTransferBoost("fragmented")
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_HIGH, pm.bleLinkPolicy.value.connectionPriority)
        pm.endBulkTransferBoost("fragmented")
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_BALANCED, pm.bleLinkPolicy.value.connectionPriority)

        // Reset activity timestamp after boost so screen-off idle evaluates cleanly against t0
        pm.recordAidLinkActivity(t0)

        // Screen-off idle stops RSSI polling after 3 minutes of inactivity
        assertFalse(pm.evaluateScreenOffIdle(isScreenOff = true, nowMs = t0 + 60_000L))
        assertTrue(pm.evaluateScreenOffIdle(isScreenOff = true, nowMs = t0 + PowerManager.SCREEN_OFF_IDLE_MS + 1L))
        assertNull(pm.bleLinkPolicy.value.rssiPollInterval.intervalMs)

        // AidLink activity wakes immediately back to active 15s RSSI refresh
        pm.recordAidLinkActivity(t0 + PowerManager.SCREEN_OFF_IDLE_MS + 10L)
        assertEquals(15_000L, pm.bleLinkPolicy.value.rssiPollInterval.intervalMs)

        pm.setBatterySaverEnabled(true)
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER, pm.bleLinkPolicy.value.connectionPriority)
        assertNull(pm.bleLinkPolicy.value.rssiPollInterval.intervalMs)

        // Restore singleton defaults for subsequent tests
        pm.setBatterySaverEnabled(false)
        pm.evaluateScreenOffIdle(isScreenOff = false)
        pm.recordAidLinkActivity(System.currentTimeMillis())
    }
}
