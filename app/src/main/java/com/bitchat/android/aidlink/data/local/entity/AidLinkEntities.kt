package com.bitchat.android.aidlink.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.PeerSummary
import com.bitchat.android.aidlink.domain.model.SyncState
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency

@Entity(tableName = "camps")
data class CampEntity(
    @PrimaryKey val campId: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val lastUpdated: Long,
    val version: Long
) {
    fun toDomain(): Camp = Camp(
        campId = campId,
        name = name,
        lat = lat,
        lon = lon,
        lastUpdated = lastUpdated,
        version = version
    )

    companion object {
        fun fromDomain(camp: Camp): CampEntity = CampEntity(
            campId = camp.campId,
            name = camp.name,
            lat = camp.lat,
            lon = camp.lon,
            lastUpdated = camp.lastUpdated,
            version = camp.version
        )
    }
}

@Entity(
    tableName = "inventory_items",
    primaryKeys = ["campId", "itemId"],
    indices = [
        Index(value = ["campId", "itemId"], unique = true),
        Index(value = ["status"]),
        Index(value = ["type"])
    ]
)
data class InventoryItemEntity(
    val itemId: String,
    val campId: String,
    val type: String,
    val category: String,
    val itemName: String,
    val quantity: Int,
    val unit: String,
    val urgency: String,
    val expiresAt: Long?,
    val status: String,
    val version: Long,
    val lastUpdated: Long
) {
    fun toDomain(): InventoryItem = InventoryItem(
        itemId = itemId,
        campId = campId,
        type = ItemType.valueOf(type),
        category = ItemCategory.valueOf(category),
        itemName = itemName,
        quantity = quantity,
        unit = UnitType.valueOf(unit),
        urgency = Urgency.valueOf(urgency),
        expiresAt = expiresAt,
        status = ItemStatus.valueOf(status),
        version = version,
        lastUpdated = lastUpdated
    )

    companion object {
        fun fromDomain(item: InventoryItem): InventoryItemEntity = InventoryItemEntity(
            itemId = item.itemId,
            campId = item.campId,
            type = item.type.name,
            category = item.category.name,
            itemName = item.itemName,
            quantity = item.quantity,
            unit = item.unit.name,
            urgency = item.urgency.name,
            expiresAt = item.expiresAt,
            status = item.status.name,
            version = item.version,
            lastUpdated = item.lastUpdated
        )
    }
}

@Entity(
    tableName = "exchanges",
    indices = [
        Index(value = ["status"]),
        Index(value = ["fromCampId"]),
        Index(value = ["toCampId"])
    ]
)
data class ExchangeEntity(
    @PrimaryKey val exchangeId: String,
    val fromCampId: String,
    val toCampId: String,
    val category: String,
    val itemName: String,
    val quantity: Int,
    val score: Double,
    val status: String,
    val isOfficial: Boolean,
    val lastUpdated: Long,
    val version: Long
) {
    fun toDomain(): Exchange = Exchange(
        exchangeId = exchangeId,
        fromCampId = fromCampId,
        toCampId = toCampId,
        category = ItemCategory.valueOf(category),
        itemName = itemName,
        quantity = quantity,
        score = score,
        status = ExchangeStatus.valueOf(status),
        isOfficial = isOfficial,
        lastUpdated = lastUpdated,
        version = version
    )

    companion object {
        fun fromDomain(exchange: Exchange): ExchangeEntity = ExchangeEntity(
            exchangeId = exchange.exchangeId,
            fromCampId = exchange.fromCampId,
            toCampId = exchange.toCampId,
            category = exchange.category.name,
            itemName = exchange.itemName,
            quantity = exchange.quantity,
            score = exchange.score,
            status = exchange.status.name,
            isOfficial = exchange.isOfficial,
            lastUpdated = exchange.lastUpdated,
            version = exchange.version
        )
    }
}

@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey val peerId: String,
    val nickname: String,
    val lastSeen: Long,
    val hopCount: Int,
    val isConnected: Boolean
) {
    fun toDomain(): PeerSummary = PeerSummary(
        peerId = peerId,
        nickname = nickname,
        lastSeen = lastSeen,
        hopCount = hopCount,
        isConnected = isConnected
    )

    companion object {
        fun fromDomain(peer: PeerSummary): PeerEntity = PeerEntity(
            peerId = peer.peerId,
            nickname = peer.nickname,
            lastSeen = peer.lastSeen,
            hopCount = peer.hopCount,
            isConnected = peer.isConnected
        )
    }
}

@Entity(
    tableName = "sync_state",
    indices = [Index(value = ["campId"], unique = true)]
)
data class SyncStateEntity(
    @PrimaryKey val campId: String,
    val lastSyncTimestamp: Long,
    val highestVersionSeen: Long,
    val packetsRelayed: Long
) {
    fun toDomain(): SyncState = SyncState(
        campId = campId,
        lastSyncTimestamp = lastSyncTimestamp,
        highestVersionSeen = highestVersionSeen,
        packetsRelayed = packetsRelayed
    )

    companion object {
        fun fromDomain(state: SyncState): SyncStateEntity = SyncStateEntity(
            campId = state.campId,
            lastSyncTimestamp = state.lastSyncTimestamp,
            highestVersionSeen = state.highestVersionSeen,
            packetsRelayed = state.packetsRelayed
        )
    }
}

/**
 * Records the final version of a purged RETRACTED/FULFILLED item so late gossip
 * packets with version <= finalVersion cannot resurrect a purged tombstone,
 * while older OPEN records for unpurged keys are still accepted.
 *
 * Trade-off: Markers are retained for a long configurable window (default 30 days)
 * to bound table growth; once a marker expires and is purged, a very stale copy
 * (>30 days old) of that key could theoretically be accepted if re-introduced.
 */
@Entity(
    tableName = "purged_item_markers",
    primaryKeys = ["campId", "itemId"]
)
data class PurgedItemMarkerEntity(
    val campId: String,
    val itemId: String,
    val finalVersion: Long,
    val purgedAt: Long
)
