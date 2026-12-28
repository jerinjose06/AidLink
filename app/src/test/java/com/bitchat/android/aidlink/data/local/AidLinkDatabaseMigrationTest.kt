package com.bitchat.android.aidlink.data.local

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AidLinkDatabaseMigrationTest {

    private fun resolveSchemaFile(version: Int): File {
        val pkgDir = "com.bitchat.android.aidlink.data.local.AidLinkDatabase"
        val candidates = listOf(
            File("schemas/$pkgDir/$version.json"),
            File("app/schemas/$pkgDir/$version.json")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Exported Room schema $version.json not found in ${candidates.map { it.path }}")
    }

    @Test
    fun migrate1To3_preservesExistingCampsInventoryExchangesAndPurgeMarkers() {
        val v1Json = JSONObject(resolveSchemaFile(1).readText())
        val v3Json = JSONObject(resolveSchemaFile(3).readText())
        val v1Entities = v1Json.getJSONObject("database").getJSONArray("entities")

        val ctx = RuntimeEnvironment.getApplication()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(null) // in-memory SQLite
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        for (i in 0 until v1Entities.length()) {
                            val entity = v1Entities.getJSONObject(i)
                            val tableName = entity.getString("tableName")
                            val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
                            db.execSQL(createSql)
                            val indices = entity.optJSONArray("indices")
                            if (indices != null) {
                                for (j in 0 until indices.length()) {
                                    val idxSql = indices.getJSONObject(j)
                                        .getString("createSql")
                                        .replace("\${TABLE_NAME}", tableName)
                                    db.execSQL(idxSql)
                                }
                            }
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        val db = helper.writableDatabase
        db.execSQL(
            """
            INSERT INTO camps (campId, name, lat, lon, lastUpdated, version)
            VALUES ('camp-1', 'Alpha Camp', 10.0, 76.0, 1000, 1)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO inventory_items (
                itemId, campId, type, category, itemName, quantity, unit,
                urgency, expiresAt, status, version, lastUpdated
            ) VALUES (
                'item-1', 'camp-1', 'SHORTAGE', 'WATER', 'Water', 50, 'BOTTLE',
                'CRITICAL', NULL, 'OPEN', 1, 1000
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO exchanges (
                exchangeId, fromCampId, toCampId, category, itemName,
                quantity, score, status, isOfficial, lastUpdated, version
            ) VALUES (
                'ex-1', 'camp-2', 'camp-1', 'WATER', 'Water',
                20, 1.0, 'PROPOSED', 0, 1000, 1
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO purged_item_markers (campId, itemId, finalVersion, purgedAt)
            VALUES ('camp-1', 'item-old', 2, 900)
            """.trimIndent()
        )

        // Run actual Room Migration(1, 2), Migration(2, 3), and Migration(3, 4)
        AidLinkDatabase.MIGRATION_1_2.migrate(db)
        AidLinkDatabase.MIGRATION_2_3.migrate(db)
        AidLinkDatabase.MIGRATION_3_4.migrate(db)

        // Verify device_locations table exists after 3->4
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='device_locations'").use { c ->
            assertTrue("Expected table device_locations after migration 3->4", c.moveToFirst())
        }

        // Verify all v3 schema tables exist
        val v3Entities = v3Json.getJSONObject("database").getJSONArray("entities")
        val expectedTables = (0 until v3Entities.length()).map {
            v3Entities.getJSONObject(it).getString("tableName")
        }
        for (table in expectedTables) {
            db.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { c ->
                assertTrue("Expected table $table after migration", c.moveToFirst())
            }
        }

        // Verify existing rows survived
        db.query("SELECT name, version FROM camps WHERE campId = 'camp-1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Alpha Camp", c.getString(0))
            assertEquals(1L, c.getLong(1))
        }
        db.query("SELECT itemName, quantity FROM inventory_items WHERE itemId = 'item-1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Water", c.getString(0))
            assertEquals(50L, c.getLong(1))
        }
        db.query("SELECT status, quantity FROM exchanges WHERE exchangeId = 'ex-1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("PROPOSED", c.getString(0))
            assertEquals(20L, c.getLong(1))
        }
        db.query("SELECT finalVersion FROM purged_item_markers WHERE itemId = 'item-old'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2L, c.getLong(0))
        }

        // Verify new chat_messages table works
        db.execSQL(
            """
            INSERT INTO chat_messages (
                id, scope, senderPeerId, senderName, text, sentAt, receivedAt, isMine, isRead, keyId
            ) VALUES (
                'msg-1', 'EVERYONE', 'camp-1', 'Alpha Camp', 'Hello', 2000, 2001, 0, 0, NULL
            )
            """.trimIndent()
        )
        db.query("SELECT text FROM chat_messages WHERE id = 'msg-1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Hello", c.getString(0))
        }
        helper.close()
    }
}
