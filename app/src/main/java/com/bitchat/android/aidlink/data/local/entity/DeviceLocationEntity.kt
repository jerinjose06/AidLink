package com.bitchat.android.aidlink.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Stores the latest known GPS position for each device seen on the mesh.
 * Only the most recent beacon per device is kept (upsert by [deviceId]).
 * Rows older than 24 hours are pruned on each upsert; clearAll() is called on panic wipe.
 *
 * Privacy: positions are volatile in-network data, never transmitted to the internet.
 * No personal identifiers are stored beyond the mesh peer ID (same ID shown elsewhere in the app).
 */
@Entity(tableName = "device_locations")
data class DeviceLocationEntity(
    /** Hex peer ID — same value as BitchatPacket.senderID.toHexString(). */
    @PrimaryKey val deviceId: String,
    /** First 16 hex chars of the sender's camp ID (from the beacon payload). */
    val campId: String,
    val lat: Double,
    val lon: Double,
    /** Accuracy radius in metres (0–10 000). */
    val accuracyMetres: Float,
    /** Unix epoch seconds — from the beacon payload (sender's clock). */
    val sentAt: Long,
    /** System.currentTimeMillis() when this row was written (receiver's clock). */
    val receivedAt: Long,
    val isPrecise: Boolean
)
