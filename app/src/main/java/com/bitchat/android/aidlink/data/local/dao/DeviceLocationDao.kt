package com.bitchat.android.aidlink.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.bitchat.android.aidlink.data.local.entity.DeviceLocationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DeviceLocationDao {

    /** Insert or replace — keeps only the latest position per device. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DeviceLocationEntity)

    /** Live stream of all stored locations. */
    @Query("SELECT * FROM device_locations")
    fun getAll(): Flow<List<DeviceLocationEntity>>

    /** Remove rows whose sentAt is older than [cutoffSentAtSec] (Unix epoch seconds). */
    @Query("DELETE FROM device_locations WHERE sentAt < :cutoffSentAtSec")
    suspend fun deleteOlderThan(cutoffSentAtSec: Long)

    /** Panic wipe: remove all rows. */
    @Query("DELETE FROM device_locations")
    suspend fun deleteAll()
}
