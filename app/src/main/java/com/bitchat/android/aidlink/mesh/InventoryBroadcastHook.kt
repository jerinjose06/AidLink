package com.bitchat.android.aidlink.mesh

import com.bitchat.android.aidlink.domain.model.InventoryItem

/**
 * Hook invoked after a local inventory record is persisted and its version bumped.
 * Wired to [BluetoothMeshService] + [AidLinkCodec] in Phase 2.
 */
fun interface InventoryBroadcastHook {
    fun onItemSaved(item: InventoryItem)
}

object NoOpInventoryBroadcastHook : InventoryBroadcastHook {
    override fun onItemSaved(item: InventoryItem) = Unit
}
