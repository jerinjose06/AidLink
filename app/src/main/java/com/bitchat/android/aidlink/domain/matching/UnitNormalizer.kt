package com.bitchat.android.aidlink.domain.matching

import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.UnitType

/**
 * Pure Kotlin category-aware unit conversion table.
 * Unknown or unmapped units only match with the exact same [UnitType].
 */
object UnitNormalizer {
    private val conversions: Map<ItemCategory, Map<UnitType, Double>> = mapOf(
        ItemCategory.WATER to mapOf(
            UnitType.LITRE to 1.0,
            UnitType.BOTTLE to 1.0,
            UnitType.CAN to 0.5
        ),
        ItemCategory.FOOD to mapOf(
            UnitType.KG to 1.0,
            UnitType.PACKET to 0.5,
            UnitType.BOX to 5.0
        ),
        ItemCategory.FUEL to mapOf(
            UnitType.LITRE to 1.0,
            UnitType.CAN to 20.0
        ),
        ItemCategory.MEDICAL to mapOf(
            UnitType.UNIT to 1.0,
            UnitType.PIECE to 1.0,
            UnitType.KIT to 1.0
        ),
        ItemCategory.SHELTER to mapOf(
            UnitType.UNIT to 1.0,
            UnitType.PIECE to 1.0,
            UnitType.KIT to 1.0
        ),
        ItemCategory.BLANKET to mapOf(
            UnitType.UNIT to 1.0,
            UnitType.PIECE to 1.0,
            UnitType.KIT to 1.0
        ),
        ItemCategory.OTHER to mapOf(
            UnitType.UNIT to 1.0,
            UnitType.PIECE to 1.0,
            UnitType.KIT to 1.0
        )
    )

    fun canConvert(category: ItemCategory, a: UnitType, b: UnitType): Boolean {
        if (a == b) return true
        val table = conversions[category] ?: return false
        return table.containsKey(a) && table.containsKey(b)
    }

    fun toCanonical(category: ItemCategory, quantity: Double, unit: UnitType): Double? {
        if (quantity < 0.0) return null
        val factor = conversions[category]?.get(unit) ?: return quantity
        return quantity * factor
    }

    fun fromCanonical(category: ItemCategory, canonicalQty: Double, targetUnit: UnitType): Double {
        val factor = conversions[category]?.get(targetUnit) ?: return canonicalQty
        return if (factor > 0.0) canonicalQty / factor else canonicalQty
    }
}
