package com.bitchat.android.aidlink.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.bitchat.android.aidlink.data.local.dao.CampDao
import com.bitchat.android.aidlink.data.local.dao.ChatMessageDao
import com.bitchat.android.aidlink.data.local.dao.ChatTombstoneDao
import com.bitchat.android.aidlink.data.local.dao.DeviceLocationDao
import com.bitchat.android.aidlink.data.local.dao.ExchangeDao
import com.bitchat.android.aidlink.data.local.dao.InventoryItemDao
import com.bitchat.android.aidlink.data.local.dao.PeerDao
import com.bitchat.android.aidlink.data.local.dao.PurgedItemMarkerDao
import com.bitchat.android.aidlink.data.local.dao.SyncStateDao
import com.bitchat.android.aidlink.data.local.entity.CampEntity
import com.bitchat.android.aidlink.data.local.entity.ChatMessageEntity
import com.bitchat.android.aidlink.data.local.entity.ChatTombstoneEntity
import com.bitchat.android.aidlink.data.local.entity.DeviceLocationEntity
import com.bitchat.android.aidlink.data.local.entity.ExchangeEntity
import com.bitchat.android.aidlink.data.local.entity.InventoryItemEntity
import com.bitchat.android.aidlink.data.local.entity.PeerEntity
import com.bitchat.android.aidlink.data.local.entity.PurgedItemMarkerEntity
import com.bitchat.android.aidlink.data.local.entity.SyncStateEntity

@Database(
    entities = [
        CampEntity::class,
        InventoryItemEntity::class,
        ExchangeEntity::class,
        PeerEntity::class,
        SyncStateEntity::class,
        PurgedItemMarkerEntity::class,
        ChatMessageEntity::class,
        ChatTombstoneEntity::class,
        DeviceLocationEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class AidLinkDatabase : RoomDatabase() {
    abstract fun campDao(): CampDao
    abstract fun inventoryItemDao(): InventoryItemDao
    abstract fun exchangeDao(): ExchangeDao
    abstract fun peerDao(): PeerDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun purgedItemMarkerDao(): PurgedItemMarkerDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun chatTombstoneDao(): ChatTombstoneDao
    abstract fun deviceLocationDao(): DeviceLocationDao

    companion object {
        @Volatile
        private var instance: AidLinkDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_messages` (
                        `id` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `senderPeerId` TEXT NOT NULL,
                        `senderName` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `sentAt` INTEGER NOT NULL,
                        `receivedAt` INTEGER NOT NULL,
                        `isMine` INTEGER NOT NULL,
                        `isRead` INTEGER NOT NULL,
                        `keyId` TEXT,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_chat_messages_scope_receivedAt` ON `chat_messages` (`scope`, `receivedAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_chat_messages_scope_isRead` ON `chat_messages` (`scope`, `isRead`)"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_tombstones` (
                        `keyId` TEXT NOT NULL,
                        `messageId` TEXT NOT NULL,
                        `seenAt` INTEGER NOT NULL,
                        `expiresAt` INTEGER NOT NULL,
                        PRIMARY KEY(`keyId`, `messageId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `device_locations` (
                        `deviceId` TEXT NOT NULL,
                        `campId` TEXT NOT NULL,
                        `lat` REAL NOT NULL,
                        `lon` REAL NOT NULL,
                        `accuracyMetres` REAL NOT NULL,
                        `sentAt` INTEGER NOT NULL,
                        `receivedAt` INTEGER NOT NULL,
                        `isPrecise` INTEGER NOT NULL,
                        PRIMARY KEY(`deviceId`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): AidLinkDatabase {
            return instance ?: synchronized(this) {
                val builder = Room.databaseBuilder(
                    context.applicationContext,
                    AidLinkDatabase::class.java,
                    "aidlink.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                if (com.bitchat.android.BuildConfig.DEBUG) {
                    builder.fallbackToDestructiveMigration(dropAllTables = true)
                }
                builder.build().also { instance = it }
            }
        }
    }
}

