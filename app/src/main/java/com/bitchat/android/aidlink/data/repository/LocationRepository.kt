package com.bitchat.android.aidlink.data.repository

import com.bitchat.android.aidlink.data.local.dao.DeviceLocationDao
import com.bitchat.android.aidlink.data.local.entity.DeviceLocationEntity
import kotlinx.coroutines.flow.Flow

/** Stores and retrieves the latest GPS position for each mesh device. */
interface LocationRepository {
    /**
     * Store or replace the latest position for the given device.
     * Also prunes rows older than [PRUNE_AGE_SEC] on every write.
     */
    suspend fun upsertLocation(entity: DeviceLocationEntity)

    /** Live stream of all current device locations. */
    fun locations(): Flow<List<DeviceLocationEntity>>

    /** Panic wipe: remove all rows. */
    suspend fun clearAll()

    companion object {
        /** Rows older than 24 hours are pruned on upsert. */
        const val PRUNE_AGE_SEC = 24 * 3600L
    }
}

class RoomLocationRepository(
    private val dao: DeviceLocationDao,
    private val clockSec: () -> Long = { System.currentTimeMillis() / 1000L }
) : LocationRepository {

    override suspend fun upsertLocation(entity: DeviceLocationEntity) {
        dao.upsert(entity)
        // Prune rows that are older than 24 hours by their sentAt field
        val cutoff = clockSec() - LocationRepository.PRUNE_AGE_SEC
        dao.deleteOlderThan(cutoff)
    }

    override fun locations(): Flow<List<DeviceLocationEntity>> = dao.getAll()

    override suspend fun clearAll() = dao.deleteAll()
}
