package com.bitchat.android.aidlink.data.repository

import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import kotlinx.coroutines.flow.Flow

interface ChatRepository {
    fun observeMessages(scope: ChatScope): Flow<List<ChatMessage>>
    fun observeUnreadCount(scope: ChatScope): Flow<Int>
    fun observeTotalUnreadCount(): Flow<Int>
    suspend fun insertIfNew(message: ChatMessage): Boolean
    suspend fun markScopeRead(scope: ChatScope)
    suspend fun hasTombstone(keyId: String, messageId: String, nowMs: Long): Boolean = false
    suspend fun recordTombstone(keyId: String, messageId: String, nowMs: Long, ttlMs: Long = TOMBSTONE_RETENTION_MS) {}
    suspend fun purgeExpiredTombstones(nowMs: Long): Int = 0
    suspend fun purgeOlderThan(cutoffMs: Long): Int
    suspend fun clearAll()

    companion object {
        const val MAX_MESSAGES_PER_SCOPE = 200
        const val MAX_CHAT_TEXT_CHARS = 200
        const val TOMBSTONE_RETENTION_MS = 48L * 3600L * 1000L // 2x 24h camp-chat retention
    }
}
