package com.bitchat.android.aidlink.data

import android.app.Application
import androidx.room.Room
import com.bitchat.android.aidlink.data.local.AidLinkDatabase
import com.bitchat.android.aidlink.data.local.entity.DeviceLocationEntity
import com.bitchat.android.aidlink.data.repository.RoomLocationRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocationRepositoryTest {

    private lateinit var db: AidLinkDatabase
    private var nowSec = 1_700_000_000L
    private lateinit var repo: RoomLocationRepository

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            AidLinkDatabase::class.java
        ).allowMainThreadQueries().build()
        repo = RoomLocationRepository(db.deviceLocationDao(), clockSec = { nowSec })
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `upsert replaces previous location for same deviceId (latest only)`() = runBlocking {
        repo.upsertLocation(
            DeviceLocationEntity("dev-a", "camp-a", 10.0, 76.0, 15f, nowSec - 100, (nowSec - 100) * 1000L, true)
        )
        repo.upsertLocation(
            DeviceLocationEntity("dev-a", "camp-a", 10.5, 76.5, 20f, nowSec, nowSec * 1000L, true)
        )

        val list = repo.locations().first()
        assertEquals(1, list.size)
        assertEquals(10.5, list.first().lat, 1e-6)
        assertEquals(76.5, list.first().lon, 1e-6)
    }

    @Test
    fun `prunes locations older than 24 hours on upsert`() = runBlocking {
        // Old location: 25 hours ago
        repo.upsertLocation(
            DeviceLocationEntity("dev-old", "camp-old", 10.0, 76.0, 15f, nowSec - 25 * 3600L, 1000L, true)
        )
        // Fresh location triggers prune
        repo.upsertLocation(
            DeviceLocationEntity("dev-new", "camp-new", 11.0, 77.0, 15f, nowSec, nowSec * 1000L, true)
        )

        val list = repo.locations().first()
        assertEquals(1, list.size)
        assertEquals("dev-new", list.first().deviceId)
    }

    @Test
    fun `clearAll removes all stored locations`() = runBlocking {
        repo.upsertLocation(
            DeviceLocationEntity("dev-a", "camp-a", 10.0, 76.0, 15f, nowSec, nowSec * 1000L, true)
        )
        repo.clearAll()
        assertTrue(repo.locations().first().isEmpty())
    }
}
