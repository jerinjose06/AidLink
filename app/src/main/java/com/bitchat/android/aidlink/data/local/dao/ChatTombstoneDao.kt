package com.bitchat.android.aidlink.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.bitchat.android.aidlink.data.local.entity.ChatTombstoneEntity

@Dao
interface ChatTombstoneDao {
    @Query("SELECT EXISTS(SELECT 1 FROM chat_tombstones WHERE keyId = :keyId AND messageId = :messageId AND expiresAt > :nowMs)")
    suspend fun exists(keyId: String, messageId: String, nowMs: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: ChatTombstoneEntity): Long

    @Query("DELETE FROM chat_tombstones WHERE expiresAt <= :nowMs")
    suspend fun purgeExpired(nowMs: Long): Int

    @Query("DELETE FROM chat_tombstones")
    suspend fun clearAll()
}
