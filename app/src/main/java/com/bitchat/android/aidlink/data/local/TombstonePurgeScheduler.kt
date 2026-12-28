package com.bitchat.android.aidlink.data.local

import com.bitchat.android.aidlink.data.repository.InventoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs tombstone purge immediately on startup and periodically thereafter
 * so RETRACTED / FULFILLED items remain gossip-syncable for [retentionMs] (default 72h)
 * before being garbage-collected.
 */
class TombstonePurgeScheduler(
    private val inventoryRepository: InventoryRepository,
    private val scope: CoroutineScope,
    private val intervalMs: Long = 6L * 3600L * 1000L,
    private val retentionMs: Long = InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS,
    private val markerRetentionMs: Long = InventoryRepository.DEFAULT_MARKER_RETENTION_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var job: Job? = null

    fun start() {
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                runCatching {
                    val now = clockMs()
                    inventoryRepository.purgeExpiredTombstones(now, retentionMs)
                    inventoryRepository.purgeExpiredMarkers(now, markerRetentionMs)
                }
                delay(intervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
