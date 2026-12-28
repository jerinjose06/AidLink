package com.bitchat.android.aidlink.data.repository

import com.bitchat.android.aidlink.data.local.dao.ChatMessageDao
import com.bitchat.android.aidlink.data.local.dao.ChatTombstoneDao
import com.bitchat.android.aidlink.data.local.entity.ChatMessageEntity
import com.bitchat.android.aidlink.data.local.entity.ChatTombstoneEntity
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomChatRepository(
    private val dao: ChatMessageDao,
    private val tombstoneDao: ChatTombstoneDao? = null,
    private val maxMessagesPerScope: Int = ChatRepository.MAX_MESSAGES_PER_SCOPE
) : ChatRepository {

    override fun observeMessages(scope: ChatScope): Flow<List<ChatMessage>> =
        dao.observeByScope(scope.name).map { list -> list.map { it.toDomain() } }

    override fun observeUnreadCount(scope: ChatScope): Flow<Int> =
        dao.observeUnreadCount(scope.name)

    override fun observeTotalUnreadCount(): Flow<Int> =
        dao.observeTotalUnreadCount()

    override suspend fun insertIfNew(message: ChatMessage): Boolean {
        val inserted = dao.insertIgnore(ChatMessageEntity.fromDomain(message))
        if (inserted == -1L) return false
        dao.trimToCap(message.scope.name, maxMessagesPerScope)
        return true
    }

    override suspend fun markScopeRead(scope: ChatScope) {
        dao.markScopeRead(scope.name)
    }

    override suspend fun hasTombstone(keyId: String, messageId: String, nowMs: Long): Boolean =
        tombstoneDao?.exists(keyId, messageId, nowMs) ?: false

    override suspend fun recordTombstone(keyId: String, messageId: String, nowMs: Long, ttlMs: Long) {
        tombstoneDao?.insertIgnore(
            ChatTombstoneEntity(
                keyId = keyId,
                messageId = messageId,
                seenAt = nowMs,
                expiresAt = nowMs + ttlMs
            )
        )
    }

    override suspend fun purgeExpiredTombstones(nowMs: Long): Int =
        tombstoneDao?.purgeExpired(nowMs) ?: 0

    override suspend fun purgeOlderThan(cutoffMs: Long): Int =
        dao.purgeOlderThan(cutoffMs)

    override suspend fun clearAll() {
        dao.clearAll()
        tombstoneDao?.clearAll()
    }
}
