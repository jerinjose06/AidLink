package com.bitchat.android.aidlink.domain.matching

import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.floor

/**
 * Deterministic, pure-Kotlin greedy bipartite matching engine.
 * Guarantees identical output and exchange IDs across all phones with the same synced state.
 */
class GreedyMatchingEngine : ExchangeMatcher {

    private data class MutableSurplus(
        val item: InventoryItem,
        var remainingNative: Double
    )

    override fun match(
        camps: List<Camp>,
        items: List<InventoryItem>,
        nowMs: Long,
        config: MatchingConfig
    ): MatchingResult {
        val campById = camps.associateBy { it.campId }
        val staleCamps = HashSet<String>()

        fun isCampHardStale(campId: String): Boolean {
            val camp = campById[campId] ?: return false
            val ageMs = (nowMs - camp.lastUpdated).coerceAtLeast(0L)
            if (ageMs > config.softStaleAgeMs) staleCamps.add(campId)
            val cutoff = config.hardStaleCutoffMs ?: return false
            return ageMs > cutoff
        }

        val eligibleItems = items.filter { item ->
            item.status == ItemStatus.OPEN &&
                item.quantity > 0 &&
                (item.expiresAt == null || item.expiresAt > nowMs) &&
                !isCampHardStale(item.campId)
        }

        val shortages = eligibleItems
            .filter { it.type == ItemType.SHORTAGE }
            .sortedWith(
                compareByDescending<InventoryItem> { it.urgency.weight }
                    .thenBy { it.campId }
                    .thenBy { it.itemId }
            )

        val surpluses = eligibleItems
            .filter { it.type == ItemType.SURPLUS }
            .sortedWith(compareBy<InventoryItem> { it.campId }.thenBy { it.itemId })
            .map { MutableSurplus(it, it.quantity.toDouble()) }

        val suggestions = mutableListOf<Exchange>()
        val unmet = mutableListOf<UnmetShortage>()

        for (shortage in shortages) {
            var remainingShortageNative = shortage.quantity.toDouble()
            val candidates = surpluses.mapNotNull { sup ->
                if (sup.remainingNative <= 1e-6) return@mapNotNull null
                if (sup.item.campId == shortage.campId) return@mapNotNull null
                if (sup.item.category != shortage.category) return@mapNotNull null
                if (!UnitNormalizer.canConvert(shortage.category, shortage.unit, sup.item.unit)) {
                    return@mapNotNull null
                }

                val availCanonical = if (shortage.unit == sup.item.unit) {
                    sup.remainingNative
                } else {
                    UnitNormalizer.toCanonical(sup.item.category, sup.remainingNative, sup.item.unit)
                        ?: return@mapNotNull null
                }
                val needCanonical = if (shortage.unit == sup.item.unit) {
                    remainingShortageNative
                } else {
                    UnitNormalizer.toCanonical(shortage.category, remainingShortageNative, shortage.unit)
                        ?: return@mapNotNull null
                }
                if (availCanonical <= 1e-6 || needCanonical <= 1e-6) return@mapNotNull null

                val distKm = computeDistanceKm(
                    campById[sup.item.campId],
                    campById[shortage.campId],
                    config.missingCoordDistanceKm
                )
                val agePenalty = computeAgePenalty(
                    campById[sup.item.campId],
                    campById[shortage.campId],
                    nowMs,
                    config
                )
                val fillRatio = minOf(1.0, availCanonical / needCanonical)
                val score = config.wUrgency * shortage.urgency.weight +
                    config.wDistance * (1.0 / (1.0 + distKm)) +
                    config.wFillRatio * fillRatio -
                    config.wAgePenalty * agePenalty

                sup to score
            }.sortedWith(
                compareByDescending<Pair<MutableSurplus, Double>> { it.second }
                    .thenBy { it.first.item.campId }
                    .thenBy { it.first.item.itemId }
            )

            for ((sup, score) in candidates) {
                if (remainingShortageNative <= 1e-6) break
                val allocNativeInShortageUnit: Int
                val consumedFromSurplusNative: Double

                if (shortage.unit == sup.item.unit) {
                    val alloc = floor(minOf(remainingShortageNative, sup.remainingNative)).toInt()
                    if (alloc <= 0) continue
                    allocNativeInShortageUnit = alloc
                    consumedFromSurplusNative = alloc.toDouble()
                } else {
                    val availCanonical = UnitNormalizer.toCanonical(
                        sup.item.category, sup.remainingNative, sup.item.unit
                    ) ?: continue
                    val needCanonical = UnitNormalizer.toCanonical(
                        shortage.category, remainingShortageNative, shortage.unit
                    ) ?: continue
                    val allocCanonical = minOf(availCanonical, needCanonical)
                    val inShortage = floor(
                        UnitNormalizer.fromCanonical(shortage.category, allocCanonical, shortage.unit)
                    ).toInt()
                    if (inShortage <= 0) continue
                    val usedCanonical = UnitNormalizer.toCanonical(
                        shortage.category, inShortage.toDouble(), shortage.unit
                    ) ?: continue
                    allocNativeInShortageUnit = inShortage
                    consumedFromSurplusNative = UnitNormalizer.fromCanonical(
                        sup.item.category, usedCanonical, sup.item.unit
                    )
                }

                sup.remainingNative = (sup.remainingNative - consumedFromSurplusNative).coerceAtLeast(0.0)
                remainingShortageNative = (remainingShortageNative - allocNativeInShortageUnit).coerceAtLeast(0.0)

                suggestions.add(
                    Exchange(
                        exchangeId = deterministicExchangeId(
                            fromCampId = sup.item.campId,
                            toCampId = shortage.campId,
                            category = shortage.category.name,
                            itemName = shortage.itemName,
                            fromVersion = sup.item.version,
                            toVersion = shortage.version
                        ),
                        fromCampId = sup.item.campId,
                        toCampId = shortage.campId,
                        category = shortage.category,
                        itemName = shortage.itemName,
                        quantity = allocNativeInShortageUnit,
                        score = score,
                        status = ExchangeStatus.SUGGESTED,
                        isOfficial = false,
                        lastUpdated = nowMs,
                        version = 1L
                    )
                )
            }

            val remInt = floor(remainingShortageNative + 1e-6).toInt()
            if (remInt > 0) {
                unmet.add(
                    UnmetShortage(
                        campId = shortage.campId,
                        itemId = shortage.itemId,
                        itemName = shortage.itemName,
                        category = shortage.category,
                        remainingQuantity = remInt,
                        unit = shortage.unit,
                        urgency = shortage.urgency
                    )
                )
            }
        }

        val unused = surpluses.mapNotNull { sup ->
            val rem = floor(sup.remainingNative + 1e-6).toInt()
            if (rem > 0) {
                UnusedSurplus(
                    campId = sup.item.campId,
                    itemId = sup.item.itemId,
                    itemName = sup.item.itemName,
                    category = sup.item.category,
                    remainingQuantity = rem,
                    unit = sup.item.unit
                )
            } else null
        }

        return MatchingResult(
            suggestedExchanges = suggestions,
            unmetShortages = unmet,
            unusedSurpluses = unused,
            staleSourceCampIds = staleCamps
        )
    }

    private fun computeDistanceKm(from: Camp?, to: Camp?, fallbackKm: Double): Double {
        if (from == null || to == null) return fallbackKm
        if ((from.lat == 0.0 && from.lon == 0.0) || (to.lat == 0.0 && to.lon == 0.0)) {
            return fallbackKm
        }
        return Haversine.distanceKm(from.lat, from.lon, to.lat, to.lon)
    }

    private fun computeAgePenalty(from: Camp?, to: Camp?, nowMs: Long, config: MatchingConfig): Double {
        val fromAge = from?.let { (nowMs - it.lastUpdated).coerceAtLeast(0L) } ?: config.softStaleAgeMs
        val toAge = to?.let { (nowMs - it.lastUpdated).coerceAtLeast(0L) } ?: config.softStaleAgeMs
        val maxOverMs = maxOf(fromAge - config.softStaleAgeMs, toAge - config.softStaleAgeMs).coerceAtLeast(0L)
        val overHours = maxOverMs.toDouble() / 3_600_000.0
        return (overHours * config.staleAgePenaltyPerHour).coerceAtMost(5.0)
    }

    private fun deterministicExchangeId(
        fromCampId: String,
        toCampId: String,
        category: String,
        itemName: String,
        fromVersion: Long,
        toVersion: Long
    ): String {
        val input = "$fromCampId|$toCampId|$category|$itemName|$fromVersion|$toVersion"
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(Locale.US, it) }
    }
}
