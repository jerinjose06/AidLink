package com.bitchat.android.aidlink.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.bitchat.android.aidlink.data.local.entity.ChatMessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages WHERE scope = :scope ORDER BY receivedAt ASC, id ASC")
    fun observeByScope(scope: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT COUNT(*) FROM chat_messages WHERE scope = :scope AND isRead = 0 AND isMine = 0")
    fun observeUnreadCount(scope: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM chat_messages WHERE isRead = 0 AND isMine = 0")
    fun observeTotalUnreadCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: ChatMessageEntity): Long

    @Query("UPDATE chat_messages SET isRead = 1 WHERE scope = :scope AND isRead = 0")
    suspend fun markScopeRead(scope: String)

    @Query(
        """
        DELETE FROM chat_messages
        WHERE scope = :scope
          AND id NOT IN (
            SELECT id FROM chat_messages
            WHERE scope = :scope
            ORDER BY receivedAt DESC, id DESC
            LIMIT :cap
          )
        """
    )
    suspend fun trimToCap(scope: String, cap: Int): Int

    @Query("DELETE FROM chat_messages WHERE receivedAt < :cutoffMs")
    suspend fun purgeOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM chat_messages")
    suspend fun clearAll()
}
