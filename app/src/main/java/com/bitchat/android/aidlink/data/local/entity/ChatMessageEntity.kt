package com.bitchat.android.aidlink.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope

@Entity(
    tableName = "chat_messages",
    indices = [
        Index(value = ["scope", "receivedAt"]),
        Index(value = ["scope", "isRead"])
    ]
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val scope: String,
    val senderPeerId: String,
    val senderName: String,
    val text: String,
    val sentAt: Long,
    val receivedAt: Long,
    val isMine: Boolean,
    val isRead: Boolean,
    val keyId: String? = null
) {
    fun toDomain(): ChatMessage = ChatMessage(
        id = id,
        scope = try { ChatScope.valueOf(scope) } catch (_: Exception) { ChatScope.EVERYONE },
        senderPeerId = senderPeerId,
        senderName = senderName,
        text = text,
        sentAt = sentAt,
        receivedAt = receivedAt,
        isMine = isMine,
        isRead = isRead,
        keyId = keyId
    )

    companion object {
        fun fromDomain(msg: ChatMessage): ChatMessageEntity = ChatMessageEntity(
            id = msg.id,
            scope = msg.scope.name,
            senderPeerId = msg.senderPeerId,
            senderName = msg.senderName,
            text = msg.text,
            sentAt = msg.sentAt,
            receivedAt = msg.receivedAt,
            isMine = msg.isMine,
            isRead = msg.isRead,
            keyId = msg.keyId
        )
    }
}
