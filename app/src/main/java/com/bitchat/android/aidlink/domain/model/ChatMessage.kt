package com.bitchat.android.aidlink.domain.model

enum class ChatScope {
    EVERYONE,
    CAMPS_ONLY
}

data class ChatMessage(
    val id: String,
    val scope: ChatScope,
    val senderPeerId: String,
    val senderName: String,
    val text: String,
    val sentAt: Long,
    val receivedAt: Long,
    val isMine: Boolean,
    val isRead: Boolean,
    val keyId: String? = null
)
