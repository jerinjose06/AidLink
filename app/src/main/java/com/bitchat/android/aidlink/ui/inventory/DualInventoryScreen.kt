package com.bitchat.android.aidlink.ui.inventory

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import com.bitchat.android.aidlink.mesh.NoOpInventoryBroadcastHook
import kotlinx.coroutines.launch
import java.util.UUID

object DualInventoryTags {
    const val TAB_SHORTAGE = "tab_shortage"
    const val TAB_SURPLUS = "tab_surplus"
    const val CATEGORY_BUTTON = "category_button"
    const val ITEM_NAME_INPUT = "item_name_input"
    const val QUANTITY_INPUT = "quantity_input"
    const val UNIT_BUTTON = "unit_button"
    const val EXPIRY_INPUT = "expiry_input"
    const val URGENCY_ROW = "urgency_row"
    const val SUBMIT_BUTTON = "submit_inventory_button"
    const val ERROR_TEXT = "inventory_error_text"
    const val SUCCESS_TEXT = "inventory_success_text"
}

private val SHORTAGE_RED = Color(0xFFD32F2F)
private val SURPLUS_GREEN = Color(0xFF2E7D32)
private const val MAX_ITEM_NAME_UTF8_BYTES = 24

@Composable
fun DualInventoryScreen(
    localCampId: String,
    inventoryRepository: InventoryRepository,
    broadcastHook: InventoryBroadcastHook = NoOpInventoryBroadcastHook,
    onSaved: (InventoryItem) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()

    var selectedType by remember { mutableStateOf(ItemType.SHORTAGE) }
    var category by remember { mutableStateOf(ItemCategory.WATER) }
    var itemName by remember { mutableStateOf("") }
    var quantityText by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(UnitType.BOTTLE) }
    var urgency by remember { mutableStateOf(Urgency.HIGH) }
    var expiryHoursText by remember { mutableStateOf("") }

    var categoryMenuExpanded by remember { mutableStateOf(false) }
    var unitMenuExpanded by remember { mutableStateOf(false) }

    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }

    val isShortage = selectedType == ItemType.SHORTAGE
    val accentColor = if (isShortage) SHORTAGE_RED else SURPLUS_GREEN
    val nameByteCount = remember(itemName) { itemName.trim().toByteArray(Charsets.UTF_8).size }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Log Camp Inventory",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        // High-contrast two-tab switcher
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                color = if (isShortage) SHORTAGE_RED else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .testTag(DualInventoryTags.TAB_SHORTAGE)
                    .clickable {
                        selectedType = ItemType.SHORTAGE
                        errorMessage = null
                        successMessage = null
                    }
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "LOG SHORTAGE",
                        fontWeight = FontWeight.Bold,
                        color = if (isShortage) Color.White else SHORTAGE_RED
                    )
                }
            }
            Surface(
                color = if (!isShortage) SURPLUS_GREEN else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .testTag(DualInventoryTags.TAB_SURPLUS)
                    .clickable {
                        selectedType = ItemType.SURPLUS
                        errorMessage = null
                        successMessage = null
                    }
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "LOG SURPLUS",
                        fontWeight = FontWeight.Bold,
                        color = if (!isShortage) Color.White else SURPLUS_GREEN
                    )
                }
            }
        }

        // Category selector (expandable inline list for large touch targets & Robolectric safety)
        OutlinedButton(
            onClick = { categoryMenuExpanded = !categoryMenuExpanded },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(DualInventoryTags.CATEGORY_BUTTON)
        ) {
            Text("Category: ${category.name}")
        }
        if (categoryMenuExpanded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ItemCategory.entries.forEach { cat ->
                    OutlinedButton(
                        onClick = {
                            category = cat
                            categoryMenuExpanded = false
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text(cat.name)
                    }
                }
            }
        }

        // Item Name (max 24 UTF-8 bytes)
        AidLinkTextInput(
            label = "Item Name ($nameByteCount / $MAX_ITEM_NAME_UTF8_BYTES bytes)",
            value = itemName,
            onValueChange = {
                itemName = it
                errorMessage = null
            },
            isError = nameByteCount > MAX_ITEM_NAME_UTF8_BYTES,
            testTag = DualInventoryTags.ITEM_NAME_INPUT
        )

        // Quantity + Unit
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                AidLinkTextInput(
                    label = "Quantity",
                    value = quantityText,
                    onValueChange = {
                        quantityText = it
                        errorMessage = null
                    },
                    keyboardType = KeyboardType.Number,
                    testTag = DualInventoryTags.QUANTITY_INPUT
                )
            }

            OutlinedButton(
                onClick = { unitMenuExpanded = !unitMenuExpanded },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .testTag(DualInventoryTags.UNIT_BUTTON)
            ) {
                Text("Unit: ${unit.displayLabel}")
            }
        }
        if (unitMenuExpanded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                UnitType.entries.forEach { u ->
                    OutlinedButton(
                        onClick = {
                            unit = u
                            unitMenuExpanded = false
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text(u.displayLabel)
                    }
                }
            }
        }

        // Urgency Selector (Shortage only)
        if (isShortage) {
            Text(
                text = "Urgency Level",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(DualInventoryTags.URGENCY_ROW),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Urgency.entries.forEach { level ->
                    val selected = urgency == level
                    Surface(
                        color = if (selected) SHORTAGE_RED else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (selected) SHORTAGE_RED else Color.Gray),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable { urgency = level }
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                            Text(
                                text = level.name,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        // Optional Expiry
        AidLinkTextInput(
            label = "Expires in hours (optional)",
            value = expiryHoursText,
            onValueChange = {
                expiryHoursText = it
                errorMessage = null
            },
            keyboardType = KeyboardType.Number,
            testTag = DualInventoryTags.EXPIRY_INPUT
        )

        errorMessage?.let { err ->
            Surface(
                color = SHORTAGE_RED.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, SHORTAGE_RED),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = err,
                    color = SHORTAGE_RED,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .padding(12.dp)
                        .testTag(DualInventoryTags.ERROR_TEXT)
                )
            }
        }

        successMessage?.let { msg ->
            Surface(
                color = SURPLUS_GREEN.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, SURPLUS_GREEN),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = msg,
                    color = SURPLUS_GREEN,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .padding(12.dp)
                        .testTag(DualInventoryTags.SUCCESS_TEXT)
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = {
                val trimmedName = itemName.trim()
                val utf8Bytes = trimmedName.toByteArray(Charsets.UTF_8).size
                val qty = quantityText.trim().toIntOrNull()
                val expiryHours = expiryHoursText.trim().takeIf { it.isNotEmpty() }?.toLongOrNull()

                val validationError = when {
                    trimmedName.isEmpty() -> "Item name is required"
                    utf8Bytes > MAX_ITEM_NAME_UTF8_BYTES ->
                        "Item name exceeds $MAX_ITEM_NAME_UTF8_BYTES UTF-8 bytes ($utf8Bytes bytes)"
                    qty == null || qty <= 0 -> "Quantity must be greater than 0"
                    expiryHoursText.trim().isNotEmpty() && (expiryHours == null || expiryHours <= 0L) ->
                        "Expiry hours must be a positive number"
                    else -> null
                }

                if (validationError != null) {
                    errorMessage = validationError
                    successMessage = null
                    return@Button
                }

                scope.launch {
                    val versionResult = inventoryRepository.nextVersionForCamp(localCampId)
                    val version = versionResult.getOrElse { err ->
                        errorMessage = err.message ?: "Unable to allocate item version"
                        successMessage = null
                        return@launch
                    }

                    val nowMs = System.currentTimeMillis()
                    val expiresAt = expiryHours?.let { nowMs + it * 3600L * 1000L }
                    val item = InventoryItem(
                        itemId = UUID.randomUUID().toString().take(8),
                        campId = localCampId,
                        type = selectedType,
                        category = category,
                        itemName = trimmedName,
                        quantity = qty!!,
                        unit = unit,
                        urgency = if (isShortage) urgency else Urgency.MEDIUM,
                        expiresAt = expiresAt,
                        status = ItemStatus.OPEN,
                        version = version,
                        lastUpdated = nowMs
                    )

                    val saved = inventoryRepository.upsertIfNewer(item, nowMs)
                    if (saved) {
                        broadcastHook.onItemSaved(item)
                        errorMessage = null
                        successMessage = "Saved ${item.type.name}: ${item.itemName} (v${item.version})"
                        itemName = ""
                        quantityText = ""
                        expiryHoursText = ""
                        onSaved(item)
                    } else {
                        errorMessage = "Record rejected by conflict check"
                        successMessage = null
                    }
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = accentColor),
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .testTag(DualInventoryTags.SUBMIT_BUTTON)
        ) {
            Text(
                text = if (isShortage) "Broadcast Shortage" else "Broadcast Surplus",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }
    }
}

@Composable
private fun AidLinkTextInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    isError: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    testTag: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (isError) SHORTAGE_RED else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Surface(
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(
                width = 1.5.dp,
                color = if (isError) SHORTAGE_RED else MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .background(MaterialTheme.colorScheme.surface)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                textStyle = TextStyle(
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 14.dp)
                    .testTag(testTag)
            )
        }
    }
}
