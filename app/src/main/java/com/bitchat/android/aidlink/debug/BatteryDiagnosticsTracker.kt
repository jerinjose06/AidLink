package com.bitchat.android.aidlink.debug

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class BatteryDiagnosticsSnapshot(
    val scanningActive: Boolean = false,
    val scanMode: String = "LOW_POWER",
    val activeGattLinks: Int = 0,
    val linkPriorities: Map<String, String> = emptyMap(),
    val rssiPollCount: Int = 0,
    val advertisingActive: Boolean = false,
    val wakeLocksHeld: Int = 0,
    val gossipSyncRuns: Int = 0,
    val notificationPosts: Int = 0
) {
    fun formatOneLine(): String =
        "scan=${if (scanningActive) "ON" else "OFF"}($scanMode) " +
            "links=$activeGattLinks priorities=$linkPriorities " +
            "rssiPolls=$rssiPollCount adv=${if (advertisingActive) "ON" else "OFF"} " +
            "wakeLocks=$wakeLocksHeld gossipRuns=$gossipSyncRuns notifs=$notificationPosts"
}

/**
 * Lightweight diagnostics counters for AidLink battery profiling.
 * Periodic logcat emission (`AidLinkBatteryDiag`, once per minute) runs ONLY in `BuildConfig.DEBUG`.
 */
object BatteryDiagnosticsTracker {
    private const val TAG = "AidLinkBatteryDiag"
    private const val LOG_INTERVAL_MS = 60_000L

    private val rssiPolls = AtomicInteger(0)
    private val gossipRuns = AtomicInteger(0)
    private val notifPosts = AtomicInteger(0)
    private val wakeLocks = AtomicInteger(0)
    private val linkPriorities = ConcurrentHashMap<String, String>()

    @Volatile private var scanningActive = false
    @Volatile private var scanMode = "LOW_POWER"
    @Volatile private var advertisingActive = false
    @Volatile private var debugEnabled = false
    @Volatile private var loggerJob: Job? = null

    fun setDebugEnabled(enabled: Boolean) {
        debugEnabled = enabled
    }

    private val _snapshot = MutableStateFlow(BatteryDiagnosticsSnapshot())
    val snapshot: StateFlow<BatteryDiagnosticsSnapshot> = _snapshot.asStateFlow()

    fun setScanState(active: Boolean, mode: String) {
        scanningActive = active
        scanMode = mode
        publish()
    }

    fun setAdvertisingState(active: Boolean) {
        advertisingActive = active
        publish()
    }

    fun setLinkPriority(address: String, priorityLabel: String) {
        linkPriorities[address.takeLast(5)] = priorityLabel
        publish()
    }

    fun removeLink(address: String) {
        linkPriorities.remove(address.takeLast(5))
        publish()
    }

    fun recordRssiPoll() {
        rssiPolls.incrementAndGet()
        publish()
    }

    fun recordGossipSyncRun() {
        gossipRuns.incrementAndGet()
        publish()
    }

    fun recordNotificationPost() {
        notifPosts.incrementAndGet()
        publish()
    }

    fun setWakeLocksHeld(count: Int) {
        wakeLocks.set(count.coerceAtLeast(0))
        publish()
    }

    fun startDebugLogger(scope: CoroutineScope) {
        if (!debugEnabled) return
        if (loggerJob?.isActive == true) return
        loggerJob = scope.launch {
            while (isActive) {
                delay(LOG_INTERVAL_MS)
                Log.i(TAG, snapshot.value.formatOneLine())
            }
        }
    }

    fun stopDebugLogger() {
        loggerJob?.cancel()
        loggerJob = null
    }

    private fun publish() {
        _snapshot.value = BatteryDiagnosticsSnapshot(
            scanningActive = scanningActive,
            scanMode = scanMode,
            activeGattLinks = linkPriorities.size,
            linkPriorities = linkPriorities.toMap(),
            rssiPollCount = rssiPolls.get(),
            advertisingActive = advertisingActive,
            wakeLocksHeld = wakeLocks.get(),
            gossipSyncRuns = gossipRuns.get(),
            notificationPosts = notifPosts.get()
        )
    }
}
