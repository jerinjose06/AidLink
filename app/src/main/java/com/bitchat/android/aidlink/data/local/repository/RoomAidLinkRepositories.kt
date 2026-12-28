package com.bitchat.android.aidlink.data.local.repository

import com.bitchat.android.aidlink.data.local.dao.CampDao
import com.bitchat.android.aidlink.data.local.dao.ExchangeDao
import com.bitchat.android.aidlink.data.local.dao.InventoryItemDao
import com.bitchat.android.aidlink.data.local.dao.PeerDao
import com.bitchat.android.aidlink.data.local.dao.PurgedItemMarkerDao
import com.bitchat.android.aidlink.data.local.dao.SyncStateDao
import com.bitchat.android.aidlink.data.local.entity.CampEntity
import com.bitchat.android.aidlink.data.local.entity.ExchangeEntity
import com.bitchat.android.aidlink.data.local.entity.InventoryItemEntity
import com.bitchat.android.aidlink.data.local.entity.PeerEntity
import com.bitchat.android.aidlink.data.local.entity.PurgedItemMarkerEntity
import com.bitchat.android.aidlink.data.local.entity.SyncStateEntity
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ConflictResolution
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.data.repository.SyncStateRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.PeerSummary
import com.bitchat.android.aidlink.domain.model.SyncState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class RoomCampRepository(
    private val campDao: CampDao
) : CampRepository {
    private val writeMutex = Mutex()

    override fun observeAllCamps(): Flow<List<Camp>> =
        campDao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeCamp(campId: String): Flow<Camp?> =
        campDao.observeById(campId).map { it?.toDomain() }

    override suspend fun getCampOnce(campId: String): Camp? =
        campDao.getByIdOnce(campId)?.toDomain()

    override suspend fun upsertIfNewer(camp: Camp): Boolean = writeMutex.withLock {
        val existing = campDao.getByIdOnce(camp.campId)
        if (existing != null && !ConflictResolution.isIncomingNewer(
                incomingVersion = camp.version,
                incomingTimestamp = camp.lastUpdated,
                incomingCampId = camp.campId,
                existingVersion = existing.version,
                existingTimestamp = existing.lastUpdated,
                existingCampId = existing.campId
            )
        ) {
            return false
        }
        campDao.insertOrReplace(CampEntity.fromDomain(camp))
        true
    }

    override suspend fun clearAll() = writeMutex.withLock {
        campDao.deleteAll()
    }
}

class RoomInventoryRepository(
    private val itemDao: InventoryItemDao,
    private val purgedItemMarkerDao: PurgedItemMarkerDao
) : InventoryRepository {
    private val writeMutex = Mutex()

    override fun observeAllItems(): Flow<List<InventoryItem>> =
        itemDao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeOpenItems(): Flow<List<InventoryItem>> =
        itemDao.observeByStatus(ItemStatus.OPEN.name).map { list -> list.map { it.toDomain() } }

    override fun observeCampItems(campId: String): Flow<List<InventoryItem>> =
        itemDao.observeByCamp(campId).map { list -> list.map { it.toDomain() } }

    override suspend fun getItemOnce(campId: String, itemId: String): InventoryItem? =
        itemDao.getByKeyOnce(campId, itemId)?.toDomain()

    override suspend fun nextVersionForCamp(campId: String): Result<Long> = writeMutex.withLock {
        val next = itemDao.getMaxVersionForCamp(campId) + 1L
        if (next > InventoryRepository.MAX_ITEM_VERSION) {
            Result.failure(
                IllegalStateException(
                    "Item version limit (${InventoryRepository.MAX_ITEM_VERSION}) reached for camp $campId"
                )
            )
        } else {
            Result.success(next)
        }
    }

    override suspend fun upsertIfNewer(item: InventoryItem, nowMs: Long): Boolean = writeMutex.withLock {
        if (item.version !in 1L..InventoryRepository.MAX_ITEM_VERSION) {
            return false
        }
        // Check purge marker by monotonic version (never reject old OPEN records from offline camps)
        val purgeMarker = purgedItemMarkerDao.getMarkerOnce(item.campId, item.itemId)
        if (purgeMarker != null) {
            if (item.version <= purgeMarker.finalVersion) {
                return false
            }
            // A strictly higher version supersedes the purged tombstone
            purgedItemMarkerDao.deleteMarker(item.campId, item.itemId)
        }
        val existing = itemDao.getByKeyOnce(item.campId, item.itemId)
        if (existing != null && !ConflictResolution.isIncomingNewer(
                incomingVersion = item.version,
                incomingTimestamp = item.lastUpdated,
                incomingCampId = item.campId,
                existingVersion = existing.version,
                existingTimestamp = existing.lastUpdated,
                existingCampId = existing.campId
            )
        ) {
            return false
        }
        itemDao.insertOrReplace(InventoryItemEntity.fromDomain(item))
        true
    }

    override suspend fun retractItem(campId: String, itemId: String, nowMs: Long): InventoryItem? =
        transitionStatus(campId, itemId, ItemStatus.RETRACTED, nowMs)

    override suspend fun fulfillItem(campId: String, itemId: String, nowMs: Long): InventoryItem? =
        transitionStatus(campId, itemId, ItemStatus.FULFILLED, nowMs)

    private suspend fun transitionStatus(
        campId: String,
        itemId: String,
        targetStatus: ItemStatus,
        nowMs: Long
    ): InventoryItem? = writeMutex.withLock {
        val existing = itemDao.getByKeyOnce(campId, itemId)?.toDomain() ?: return null
        val nextVersion = existing.version + 1L
        if (nextVersion > InventoryRepository.MAX_ITEM_VERSION) {
            return null
        }
        val updated = existing.copy(
            status = targetStatus,
            version = nextVersion,
            lastUpdated = nowMs
        )
        itemDao.insertOrReplace(InventoryItemEntity.fromDomain(updated))
        updated
    }

    override suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long): Int =
        writeMutex.withLock {
            val cutoff = nowMs - retentionMs
            val expired = itemDao.getExpiredTombstonesOnce(cutoff)
            if (expired.isEmpty()) return@withLock 0
            val markers = expired.map {
                PurgedItemMarkerEntity(
                    campId = it.campId,
                    itemId = it.itemId,
                    finalVersion = it.version,
                    purgedAt = nowMs
                )
            }
            purgedItemMarkerDao.insertAll(markers)
            itemDao.purgeExpiredTombstones(cutoff)
        }

    override suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long): Int =
        writeMutex.withLock {
            purgedItemMarkerDao.purgeExpiredMarkers(nowMs - markerRetentionMs)
        }

    override suspend fun clearAll() = writeMutex.withLock {
        itemDao.deleteAll()
        purgedItemMarkerDao.deleteAll()
    }
}

class RoomExchangeRepository(
    private val exchangeDao: ExchangeDao
) : ExchangeRepository {
    private val writeMutex = Mutex()

    override fun observeAllExchanges(): Flow<List<Exchange>> =
        exchangeDao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun getExchangeOnce(exchangeId: String): Exchange? =
        exchangeDao.getByIdOnce(exchangeId)?.toDomain()

    override suspend fun replaceSuggestedExchanges(suggested: List<Exchange>) = writeMutex.withLock {
        exchangeDao.deleteByStatus(ExchangeStatus.SUGGESTED.name)
        val entities = suggested.mapNotNull { candidate ->
            val existing = exchangeDao.getByIdOnce(candidate.exchangeId)
            if (existing == null || existing.status == ExchangeStatus.SUGGESTED.name) {
                ExchangeEntity.fromDomain(candidate)
            } else {
                null
            }
        }
        if (entities.isNotEmpty()) {
            exchangeDao.insertAll(entities)
        }
    }

    override suspend fun upsertIfNewer(exchange: Exchange): Boolean = writeMutex.withLock {
        val existing = exchangeDao.getByIdOnce(exchange.exchangeId)
        if (existing != null && !ConflictResolution.isIncomingNewer(
                incomingVersion = exchange.version,
                incomingTimestamp = exchange.lastUpdated,
                incomingCampId = exchange.fromCampId,
                existingVersion = existing.version,
                existingTimestamp = existing.lastUpdated,
                existingCampId = existing.fromCampId
            )
        ) {
            return false
        }
        exchangeDao.insertOrReplace(ExchangeEntity.fromDomain(exchange))
        true
    }

    override suspend fun updateStatus(
        exchangeId: String,
        newStatus: ExchangeStatus,
        isOfficial: Boolean,
        nowMs: Long
    ): Exchange? = writeMutex.withLock {
        val existing = exchangeDao.getByIdOnce(exchangeId)?.toDomain() ?: return null
        val updated = existing.copy(
            status = newStatus,
            isOfficial = existing.isOfficial || isOfficial,
            lastUpdated = nowMs,
            version = existing.version + 1L
        )
        exchangeDao.insertOrReplace(ExchangeEntity.fromDomain(updated))
        updated
    }

    override suspend fun clearAll() = writeMutex.withLock {
        exchangeDao.deleteAll()
    }
}

class RoomSyncStateRepository(
    private val syncStateDao: SyncStateDao,
    private val peerDao: PeerDao
) : SyncStateRepository {
    private val writeMutex = Mutex()

    override fun observeAllSyncStates(): Flow<List<SyncState>> =
        syncStateDao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observePeers(): Flow<List<PeerSummary>> =
        peerDao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun recordSync(campId: String, version: Long, timestampMs: Long) =
        writeMutex.withLock {
            val existing = syncStateDao.getByCampOnce(campId)
            val updated = SyncStateEntity(
                campId = campId,
                lastSyncTimestamp = maxOf(existing?.lastSyncTimestamp ?: 0L, timestampMs),
                highestVersionSeen = maxOf(existing?.highestVersionSeen ?: 0L, version),
                packetsRelayed = existing?.packetsRelayed ?: 0L
            )
            syncStateDao.insertOrReplace(updated)
        }

    override suspend fun incrementPacketsRelayed(campId: String, delta: Long) =
        writeMutex.withLock {
            val existing = syncStateDao.getByCampOnce(campId)
            val updated = SyncStateEntity(
                campId = campId,
                lastSyncTimestamp = existing?.lastSyncTimestamp ?: 0L,
                highestVersionSeen = existing?.highestVersionSeen ?: 0L,
                packetsRelayed = (existing?.packetsRelayed ?: 0L) + delta
            )
            syncStateDao.insertOrReplace(updated)
        }

    override suspend fun upsertPeer(peer: PeerSummary) = writeMutex.withLock {
        peerDao.insertOrReplace(PeerEntity.fromDomain(peer))
    }

    override suspend fun clearAll() = writeMutex.withLock {
        syncStateDao.deleteAll()
        peerDao.deleteAll()
    }
}
