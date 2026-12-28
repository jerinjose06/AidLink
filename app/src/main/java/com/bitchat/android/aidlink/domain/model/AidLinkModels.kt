package com.bitchat.android.aidlink.domain.model

/**
 * Pure Kotlin domain models for AidLink.
 * Kept free of Android / Room dependencies so [MatchingEngine] and [AidLinkCodec]
 * can share them across JVM unit tests and Android runtime.
 */

enum class ItemType {
    SHORTAGE,
    SURPLUS
}

enum class ItemCategory {
    WATER,
    FOOD,
    MEDICAL,
    SHELTER,
    BLANKET,
    FUEL,
    OTHER
}

enum class Urgency(val weight: Int) {
    CRITICAL(4),
    HIGH(3),
    MEDIUM(2),
    LOW(1)
}

enum class ItemStatus {
    OPEN,
    MATCHED,
    FULFILLED,
    RETRACTED
}

enum class UnitType(val displayLabel: String) {
    UNIT("units"),
    BOTTLE("bottles"),
    LITRE("litres"),
    KG("kg"),
    PACKET("packets"),
    BOX("boxes"),
    KIT("kits"),
    PIECE("pieces"),
    CAN("cans")
}

enum class ExchangeStatus {
    SUGGESTED,
    ACCEPTED,
    IN_TRANSIT,
    DONE
}

data class Camp(
    val campId: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val lastUpdated: Long,
    val version: Long
)

data class InventoryItem(
    val itemId: String,
    val campId: String,
    val type: ItemType,
    val category: ItemCategory,
    val itemName: String,
    val quantity: Int,
    val unit: UnitType,
    val urgency: Urgency,
    val expiresAt: Long?,
    val status: ItemStatus,
    val version: Long,
    val lastUpdated: Long
)

data class Exchange(
    val exchangeId: String,
    val fromCampId: String,
    val toCampId: String,
    val category: ItemCategory,
    val itemName: String,
    val quantity: Int,
    val score: Double,
    val status: ExchangeStatus,
    val isOfficial: Boolean = false,
    val lastUpdated: Long = 0L,
    val version: Long = 1L
)

data class PeerSummary(
    val peerId: String,
    val nickname: String,
    val lastSeen: Long,
    val hopCount: Int,
    val isConnected: Boolean
)

data class SyncState(
    val campId: String,
    val lastSyncTimestamp: Long,
    val highestVersionSeen: Long,
    val packetsRelayed: Long
)
