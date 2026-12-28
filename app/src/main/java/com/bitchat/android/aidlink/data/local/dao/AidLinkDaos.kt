package com.bitchat.android.aidlink.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.bitchat.android.aidlink.data.local.entity.CampEntity
import com.bitchat.android.aidlink.data.local.entity.ExchangeEntity
import com.bitchat.android.aidlink.data.local.entity.InventoryItemEntity
import com.bitchat.android.aidlink.data.local.entity.PeerEntity
import com.bitchat.android.aidlink.data.local.entity.PurgedItemMarkerEntity
import com.bitchat.android.aidlink.data.local.entity.SyncStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CampDao {
    @Query("SELECT * FROM camps ORDER BY lastUpdated DESC, campId ASC")
    fun observeAll(): Flow<List<CampEntity>>

    @Query("SELECT * FROM camps WHERE campId = :campId LIMIT 1")
    fun observeById(campId: String): Flow<CampEntity?>

    @Query("SELECT * FROM camps WHERE campId = :campId LIMIT 1")
    suspend fun getByIdOnce(campId: String): CampEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(camp: CampEntity)

    @Query("DELETE FROM camps")
    suspend fun deleteAll()
}

@Dao
interface InventoryItemDao {
    @Query("SELECT * FROM inventory_items ORDER BY lastUpdated DESC, campId ASC, itemId ASC")
    fun observeAll(): Flow<List<InventoryItemEntity>>

    @Query("SELECT * FROM inventory_items WHERE status = :status ORDER BY lastUpdated DESC, campId ASC, itemId ASC")
    fun observeByStatus(status: String): Flow<List<InventoryItemEntity>>

    @Query("SELECT * FROM inventory_items WHERE campId = :campId ORDER BY lastUpdated DESC, itemId ASC")
    fun observeByCamp(campId: String): Flow<List<InventoryItemEntity>>

    @Query("SELECT * FROM inventory_items WHERE campId = :campId AND itemId = :itemId LIMIT 1")
    suspend fun getByKeyOnce(campId: String, itemId: String): InventoryItemEntity?

    @Query("SELECT COALESCE(MAX(version), 0) FROM inventory_items WHERE campId = :campId")
    suspend fun getMaxVersionForCamp(campId: String): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(item: InventoryItemEntity)

    @Query("SELECT * FROM inventory_items WHERE status IN ('RETRACTED', 'FULFILLED') AND lastUpdated < :cutoffMs")
    suspend fun getExpiredTombstonesOnce(cutoffMs: Long): List<InventoryItemEntity>

    @Query("DELETE FROM inventory_items WHERE status IN ('RETRACTED', 'FULFILLED') AND lastUpdated < :cutoffMs")
    suspend fun purgeExpiredTombstones(cutoffMs: Long): Int

    @Query("DELETE FROM inventory_items")
    suspend fun deleteAll()
}

@Dao
interface PurgedItemMarkerDao {
    @Query("SELECT * FROM purged_item_markers WHERE campId = :campId AND itemId = :itemId LIMIT 1")
    suspend fun getMarkerOnce(campId: String, itemId: String): PurgedItemMarkerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(markers: List<PurgedItemMarkerEntity>)

    @Query("DELETE FROM purged_item_markers WHERE campId = :campId AND itemId = :itemId")
    suspend fun deleteMarker(campId: String, itemId: String)

    @Query("DELETE FROM purged_item_markers WHERE purgedAt < :cutoffMs")
    suspend fun purgeExpiredMarkers(cutoffMs: Long): Int

    @Query("DELETE FROM purged_item_markers")
    suspend fun deleteAll()
}

@Dao
interface ExchangeDao {
    @Query("SELECT * FROM exchanges ORDER BY score DESC, exchangeId ASC")
    fun observeAll(): Flow<List<ExchangeEntity>>

    @Query("SELECT * FROM exchanges WHERE exchangeId = :exchangeId LIMIT 1")
    suspend fun getByIdOnce(exchangeId: String): ExchangeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(exchange: ExchangeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(exchanges: List<ExchangeEntity>)

    @Query("DELETE FROM exchanges WHERE status = :status")
    suspend fun deleteByStatus(status: String)

    @Query("DELETE FROM exchanges")
    suspend fun deleteAll()
}

@Dao
interface PeerDao {
    @Query("SELECT * FROM peers ORDER BY isConnected DESC, lastSeen DESC")
    fun observeAll(): Flow<List<PeerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(peer: PeerEntity)

    @Query("DELETE FROM peers")
    suspend fun deleteAll()
}

@Dao
interface SyncStateDao {
    @Query("SELECT * FROM sync_state ORDER BY lastSyncTimestamp DESC")
    fun observeAll(): Flow<List<SyncStateEntity>>

    @Query("SELECT * FROM sync_state WHERE campId = :campId LIMIT 1")
    suspend fun getByCampOnce(campId: String): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(state: SyncStateEntity)

    @Query("DELETE FROM sync_state")
    suspend fun deleteAll()
}
