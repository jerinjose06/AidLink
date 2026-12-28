package com.bitchat.android.aidlink.domain.matching

import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class MatchingConfig(
    val wUrgency: Double = 2.0,
    val wDistance: Double = 1.5,
    val wFillRatio: Double = 1.0,
    val wAgePenalty: Double = 0.5,
    val softStaleAgeMs: Long = 12L * 3600L * 1000L,
    val hardStaleCutoffMs: Long? = null,
    val staleAgePenaltyPerHour: Double = 0.05,
    val missingCoordDistanceKm: Double = 50.0
)

data class UnmetShortage(
    val campId: String,
    val itemId: String,
    val itemName: String,
    val category: ItemCategory,
    val remainingQuantity: Int,
    val unit: UnitType,
    val urgency: Urgency
)

data class UnusedSurplus(
    val campId: String,
    val itemId: String,
    val itemName: String,
    val category: ItemCategory,
    val remainingQuantity: Int,
    val unit: UnitType
)

data class MatchingResult(
    val suggestedExchanges: List<Exchange>,
    val unmetShortages: List<UnmetShortage>,
    val unusedSurpluses: List<UnusedSurplus>,
    val staleSourceCampIds: Set<String> = emptySet()
)

/**
 * Pure Kotlin solver interface so greedy allocation can be swapped for a
 * min-cost-flow or Hungarian-style optimal solver without changing callers.
 */
interface ExchangeMatcher {
    fun match(
        camps: List<Camp>,
        items: List<InventoryItem>,
        nowMs: Long,
        config: MatchingConfig = MatchingConfig()
    ): MatchingResult
}

object Haversine {
    private const val EARTH_RADIUS_KM = 6371.0

    fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2).pow(2) + cos(rLat1) * cos(rLat2) * sin(dLon / 2).pow(2)
        val c = 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
        return EARTH_RADIUS_KM * c
    }
}
