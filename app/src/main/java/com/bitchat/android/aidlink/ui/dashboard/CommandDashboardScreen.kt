package com.bitchat.android.aidlink.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.matching.MatchingConfig
import com.bitchat.android.aidlink.domain.matching.MatchingResult
import com.bitchat.android.aidlink.domain.matching.ObserveMatchingSuggestionsUseCase
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.map.MapExchangeOverlay
import com.bitchat.android.aidlink.map.MapMarker
import com.bitchat.android.aidlink.map.MapMarkerKind
import com.bitchat.android.aidlink.map.MapViewport
import com.bitchat.android.aidlink.map.OfflineMapRenderer
import kotlinx.coroutines.launch

object DashboardTags {
    const val SUMMARY_CARD = "dashboard_summary_card"
    const val SHORTAGES_COUNT = "dashboard_shortages_count"
    const val SURPLUSES_COUNT = "dashboard_surpluses_count"
    const val MATCHED_COUNT = "dashboard_matched_count"
    const val UNMET_COUNT = "dashboard_unmet_count"
    const val FILTER_ALL = "filter_cat_ALL"
    const val DEMO_BUTTON = "load_demo_data_button"
}

@Composable
fun CommandDashboardScreen(
    campRepository: CampRepository,
    inventoryRepository: InventoryRepository,
    exchangeRepository: ExchangeRepository,
    mapRenderer: OfflineMapRenderer,
    isDebugBuild: Boolean = false,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val camps by campRepository.observeAllCamps().collectAsState(initial = emptyList())
    val openItems by inventoryRepository.observeOpenItems().collectAsState(initial = emptyList())
    val matchingUseCase = remember(campRepository, inventoryRepository, exchangeRepository) {
        ObserveMatchingSuggestionsUseCase(campRepository, inventoryRepository, exchangeRepository, clockMs = nowMsProvider)
    }
    val matchingResult by matchingUseCase().collectAsState(
        initial = MatchingResult(emptyList(), emptyList(), emptyList())
    )

    var selectedCategory by remember { mutableStateOf<ItemCategory?>(null) }
    var selectedCampId by remember { mutableStateOf<String?>(null) }
    var selectedMarkerCamp by remember { mutableStateOf<Camp?>(null) }

    val filteredItems = remember(openItems, selectedCategory, selectedCampId) {
        openItems.filter { item ->
            (selectedCategory == null || item.category == selectedCategory) &&
                (selectedCampId == null || item.campId == selectedCampId)
        }
    }
    val filteredExchanges = remember(matchingResult, selectedCategory, selectedCampId) {
        matchingResult.suggestedExchanges.filter { ex ->
            (selectedCategory == null || ex.category == selectedCategory) &&
                (selectedCampId == null || ex.fromCampId == selectedCampId || ex.toCampId == selectedCampId)
        }
    }

    val totalShortages = filteredItems.count { it.type == ItemType.SHORTAGE }
    val totalSurpluses = filteredItems.count { it.type == ItemType.SURPLUS }
    val matchedCount = filteredExchanges.size
    val unmetCount = matchingResult.unmetShortages.count { u ->
        (selectedCategory == null || u.category == selectedCategory) &&
            (selectedCampId == null || u.campId == selectedCampId)
    }

    val nowMs = nowMsProvider()
    val staleCutoffMs = MatchingConfig().softStaleAgeMs
    val campById = remember(camps) { camps.associateBy { it.campId } }

    val markers = remember(camps, filteredItems, nowMs) {
        camps.filter { selectedCampId == null || it.campId == selectedCampId }.map { camp ->
            val campItems = filteredItems.filter { it.campId == camp.campId }
            val hasCritical = campItems.any { it.type == ItemType.SHORTAGE && it.urgency == Urgency.CRITICAL }
            val hasShortage = campItems.any { it.type == ItemType.SHORTAGE }
            val isStale = (nowMs - camp.lastUpdated) > staleCutoffMs
            val kind = when {
                isStale -> MapMarkerKind.STALE
                hasCritical -> MapMarkerKind.SHORTAGE_CRITICAL
                hasShortage -> MapMarkerKind.SHORTAGE
                else -> MapMarkerKind.SURPLUS
            }
            val shapeLabel = if (hasShortage) "[▲ Shortage]" else "[● Surplus]"
            MapMarker(
                id = camp.campId,
                title = "${camp.name} $shapeLabel",
                subtitle = "${campItems.size} open items",
                lat = camp.lat,
                lon = camp.lon,
                kind = kind
            )
        }
    }

    val overlays = remember(filteredExchanges, campById) {
        filteredExchanges.mapNotNull { ex ->
            val from = campById[ex.fromCampId] ?: return@mapNotNull null
            val to = campById[ex.toCampId] ?: return@mapNotNull null
            MapExchangeOverlay(
                id = ex.exchangeId,
                fromLat = from.lat,
                fromLon = from.lon,
                toLat = to.lat,
                toLon = to.lon,
                label = "${ex.quantity} ${ex.itemName}"
            )
        }
    }

    val viewport = remember(camps) {
        val first = camps.firstOrNull()
        MapViewport(centerLat = first?.lat ?: 10.0, centerLon = first?.lon ?: 76.0, zoomLevel = 11.0)
    }

    Column(
        modifier = modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Summary Card
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().testTag(DashboardTags.SUMMARY_CARD)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SummaryMetric("Shortages", totalShortages, Color(0xFFD32F2F), DashboardTags.SHORTAGES_COUNT)
                SummaryMetric("Surpluses", totalSurpluses, Color(0xFF2E7D32), DashboardTags.SURPLUSES_COUNT)
                SummaryMetric("Matched", matchedCount, Color(0xFF1976D2), DashboardTags.MATCHED_COUNT)
                SummaryMetric("Unmet", unmetCount, Color(0xFFE65100), DashboardTags.UNMET_COUNT)
            }
        }

        // Category Filter Row
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = { selectedCategory = null },
                colors = if (selectedCategory == null) ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.heightIn(min = 44.dp).testTag(DashboardTags.FILTER_ALL)
            ) { Text("ALL") }

            ItemCategory.entries.forEach { cat ->
                OutlinedButton(
                    onClick = { selectedCategory = cat },
                    colors = if (selectedCategory == cat) ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ButtonDefaults.outlinedButtonColors(),
                    modifier = Modifier.heightIn(min = 44.dp).testTag("filter_cat_${cat.name}")
                ) { Text(cat.name) }
            }
        }

        // Camp Filter Row
        if (camps.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { selectedCampId = null },
                    colors = if (selectedCampId == null) ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ButtonDefaults.outlinedButtonColors(),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) { Text("All Camps") }
                camps.forEach { c ->
                    OutlinedButton(
                        onClick = { selectedCampId = c.campId },
                        colors = if (selectedCampId == c.campId) ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ButtonDefaults.outlinedButtonColors(),
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) { Text(c.name) }
                }
            }
        }

        // Offline Map + Overlays
        mapRenderer.RenderMap(
            viewport = viewport,
            markers = markers,
            exchanges = overlays,
            pinSelectionMode = false,
            selectedPin = null,
            onPinMoved = { _, _ -> },
            onMarkerClick = { marker -> selectedMarkerCamp = campById[marker.id] },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )

        if (isDebugBuild) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        loadLocalDemoData(campRepository, inventoryRepository, nowMsProvider())
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag(DashboardTags.DEMO_BUTTON)
            ) {
                Text("Load Demo Data (Local Only — Not Broadcast)")
            }
        }
    }

    selectedMarkerCamp?.let { camp ->
        val campItems = openItems.filter { it.campId == camp.campId }
        val minsAgo = ((nowMs - camp.lastUpdated).coerceAtLeast(0L) / 60_000L)
        val isStale = (nowMs - camp.lastUpdated) > staleCutoffMs
        Dialog(onDismissRequest = { selectedMarkerCamp = null }) {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(camp.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (isStale) "STALE DATA — Last heard ${minsAgo}m ago" else "Last heard ${minsAgo}m ago",
                        color = if (isStale) Color(0xFFD32F2F) else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                    campItems.forEach { item ->
                        Text("${item.type.name} [${item.urgency.name}]: ${item.itemName} (${item.quantity} ${item.unit.displayLabel})")
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(onClick = { selectedMarkerCamp = null }, modifier = Modifier.fillMaxWidth()) {
                        Text("Close")
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryMetric(label: String, count: Int, color: Color, tag: String) {
    Column {
        Text(text = count.toString(), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.testTag(tag))
        Text(text = label, style = MaterialTheme.typography.labelSmall)
    }
}

suspend fun loadLocalDemoData(
    campRepository: CampRepository,
    inventoryRepository: InventoryRepository,
    nowMs: Long
) {
    val campA = Camp("demo000000000001", "DEMO Camp Alpha", 10.01, 76.27, nowMs, 1L)
    val campB = Camp("demo000000000002", "DEMO Camp Beta", 10.06, 76.31, nowMs, 1L)
    campRepository.upsertIfNewer(campA)
    campRepository.upsertIfNewer(campB)
    inventoryRepository.upsertIfNewer(
        InventoryItem(
            itemId = "1", campId = campA.campId, type = ItemType.SHORTAGE,
            category = ItemCategory.WATER, itemName = "Drinking Water",
            quantity = 60, unit = UnitType.BOTTLE, urgency = Urgency.CRITICAL,
            expiresAt = null, status = ItemStatus.OPEN, version = 1L, lastUpdated = nowMs
        ),
        nowMs
    )
    inventoryRepository.upsertIfNewer(
        InventoryItem(
            itemId = "2", campId = campB.campId, type = ItemType.SURPLUS,
            category = ItemCategory.WATER, itemName = "Water Bottles",
            quantity = 80, unit = UnitType.BOTTLE, urgency = Urgency.LOW,
            expiresAt = null, status = ItemStatus.OPEN, version = 1L, lastUpdated = nowMs
        ),
        nowMs
    )
}
