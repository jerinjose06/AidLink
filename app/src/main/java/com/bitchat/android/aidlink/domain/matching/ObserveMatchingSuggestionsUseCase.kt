package com.bitchat.android.aidlink.domain.matching

import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * Pure Kotlin reactive use case observing repository Flows and merging deterministic
 * local suggestions with official / accepted exchanges from [ExchangeRepository].
 */
class ObserveMatchingSuggestionsUseCase(
    private val campRepository: CampRepository,
    private val inventoryRepository: InventoryRepository,
    private val exchangeRepository: ExchangeRepository,
    private val matcher: ExchangeMatcher = GreedyMatchingEngine(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    operator fun invoke(config: MatchingConfig = MatchingConfig()): Flow<MatchingResult> {
        return combine(
            campRepository.observeAllCamps(),
            inventoryRepository.observeOpenItems(),
            exchangeRepository.observeAllExchanges()
        ) { camps, openItems, persistedExchanges ->
            val local = matcher.match(camps, openItems, clockMs(), config)
            val persistedById = persistedExchanges.associateBy { it.exchangeId }
            val merged = local.suggestedExchanges.map { suggestion ->
                val override = persistedById[suggestion.exchangeId]
                if (override != null && (override.isOfficial || override.status != ExchangeStatus.SUGGESTED)) {
                    override
                } else {
                    suggestion
                }
            } + persistedExchanges.filter { ex ->
                (ex.isOfficial || ex.status != ExchangeStatus.SUGGESTED) &&
                    local.suggestedExchanges.none { it.exchangeId == ex.exchangeId }
            }
            local.copy(suggestedExchanges = merged)
        }
    }
}
