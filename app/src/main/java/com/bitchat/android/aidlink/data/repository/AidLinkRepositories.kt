package com.bitchat.android.aidlink.data.repository

import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.PeerSummary
import com.bitchat.android.aidlink.domain.model.SyncState
import kotlinx.coroutines.flow.Flow

interface CampRepository {
    fun observeAllCamps(): Flow<List<Camp>>
    fun observeCamp(campId: String): Flow<Camp?>
    suspend fun getCampOnce(campId: String): Camp?
    suspend fun upsertIfNewer(camp: Camp): Boolean
    suspend fun clearAll()
}

interface InventoryRepository {
    fun observeAllItems(): Flow<List<InventoryItem>>
    fun observeOpenItems(): Flow<List<InventoryItem>>
    fun observeCampItems(campId: String): Flow<List<InventoryItem>>
    suspend fun getItemOnce(campId: String, itemId: String): InventoryItem?
    suspend fun nextVersionForCamp(campId: String): Result<Long>
    suspend fun upsertIfNewer(item: InventoryItem, nowMs: Long = System.currentTimeMillis()): Boolean
    suspend fun retractItem(campId: String, itemId: String, nowMs: Long): InventoryItem?
    suspend fun fulfillItem(campId: String, itemId: String, nowMs: Long): InventoryItem?
    suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long = DEFAULT_TOMBSTONE_RETENTION_MS): Int
    suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long = DEFAULT_MARKER_RETENTION_MS): Int
    suspend fun clearAll()

    companion object {
        /** Matches 72-hour gossip sync retention window. */
        const val DEFAULT_TOMBSTONE_RETENTION_MS: Long = 72L * 3600L * 1000L
        /** Long retention (30 days) for purge markers to bound table size. */
        const val DEFAULT_MARKER_RETENTION_MS: Long = 30L * 24L * 3600L * 1000L
        /**
         * Widened to uint32 (0xFFFFFFFF) before protocol wiring (+2 bytes per item on wire)
         * so high-churn camps never exhaust version numbers in multi-day disasters.
         */
        const val MAX_ITEM_VERSION: Long = 0xFFFF_FFFFL
    }
}

interface ExchangeRepository {
    fun observeAllExchanges(): Flow<List<Exchange>>
    suspend fun getExchangeOnce(exchangeId: String): Exchange?
    suspend fun replaceSuggestedExchanges(suggested: List<Exchange>)
    suspend fun upsertIfNewer(exchange: Exchange): Boolean
    suspend fun updateStatus(
        exchangeId: String,
        newStatus: ExchangeStatus,
        isOfficial: Boolean,
        nowMs: Long
    ): Exchange?
    suspend fun clearAll()
}

interface SyncStateRepository {
    fun observeAllSyncStates(): Flow<List<SyncState>>
    fun observePeers(): Flow<List<PeerSummary>>
    suspend fun recordSync(campId: String, version: Long, timestampMs: Long)
    suspend fun incrementPacketsRelayed(campId: String, delta: Long = 1L)
    suspend fun upsertPeer(peer: PeerSummary)
    suspend fun clearAll()
}

/**
 * Deterministic Last-Writer-Wins (LWW) comparison:
 * 1. Monotonic per-camp version counter (primary — immune to offline clock drift)
 * 2. Timestamp tiebreak (normalized to epoch seconds to match wire uint32 precision)
 * 3. Lexical campId tiebreak
 */
object ConflictResolution {
    fun isIncomingNewer(
        incomingVersion: Long,
        incomingTimestamp: Long,
        incomingCampId: String,
        existingVersion: Long,
        existingTimestamp: Long,
        existingCampId: String
    ): Boolean {
        if (incomingVersion != existingVersion) {
            return incomingVersion > existingVersion
        }
        val inSec = incomingTimestamp / 1000L
        val exSec = existingTimestamp / 1000L
        if (inSec != exSec) {
            return inSec > exSec
        }
        return incomingCampId > existingCampId
    }
}
