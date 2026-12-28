package com.bitchat.android.aidlink.data.local.entity

import androidx.room.Entity

@Entity(
    tableName = "chat_tombstones",
    primaryKeys = ["keyId", "messageId"]
)
data class ChatTombstoneEntity(
    val keyId: String,
    val messageId: String,
    val seenAt: Long,
    val expiresAt: Long
)
