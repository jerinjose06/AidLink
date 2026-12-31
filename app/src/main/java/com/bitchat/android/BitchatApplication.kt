package com.bitchat.android

import android.app.Application
import com.bitchat.android.nostr.RelayDirectory
import com.bitchat.android.ui.theme.ThemePreferenceManager
import com.bitchat.android.net.ArtiTorManager

/**
 * Main application class for bitchat Android
 */
class BitchatApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        // Start the single process-wide power policy before transport components are constructed.
        com.bitchat.android.mesh.PowerManager.getInstance(this).apply {
            setBatterySaverEnabled(
                com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
                    .getInstance(this@BitchatApplication)
                    .isBatterySaverEnabled()
            )
            start()
        }

        if (com.bitchat.android.util.AppConstants.ENABLE_NOSTR) {
            // Initialize Tor first so any early network goes over Tor
            try {
                val torProvider = ArtiTorManager.getInstance()
                torProvider.init(this)
            } catch (_: Exception){}

            // Initialize relay directory (loads assets/nostr_relays.csv)
            RelayDirectory.initialize(this)

            // Initialize LocationNotesManager dependencies early so sheet subscriptions can start immediately
            try { com.bitchat.android.nostr.LocationNotesInitializer.initialize(this) } catch (_: Exception) { }
        }

        // Initialize favorites persistence early so MessageRouter/NostrTransport can use it on startup
        try {
            com.bitchat.android.favorites.FavoritesPersistenceService.initialize(this)
        } catch (_: Exception) { }

        // Restore private conversations before background transports can deliver new messages.
        // AppStateStore merges any in-flight arrivals by message ID, so startup cannot replace
        // newer transport state with an older database snapshot.
        try {
            com.bitchat.android.services.AppStateStore.initializeConversationPersistence(this)
        } catch (_: Exception) { }

        // Start AidLink tombstone purge scheduler (runs immediately on startup + every 6 hours)
        try {
            val aidDb = com.bitchat.android.aidlink.data.local.AidLinkDatabase.getInstance(this)
            val inventoryRepo = com.bitchat.android.aidlink.data.local.repository.RoomInventoryRepository(
                aidDb.inventoryItemDao(),
                aidDb.purgedItemMarkerDao()
            )
            val purgeScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
            )
            com.bitchat.android.aidlink.data.local.TombstonePurgeScheduler(inventoryRepo, purgeScope).start()
        } catch (_: Exception) { }

        if (com.bitchat.android.util.AppConstants.ENABLE_NOSTR) {
            // Warm up Nostr identity to ensure npub is available for favorite notifications
            try {
                com.bitchat.android.nostr.NostrIdentityBridge.getCurrentNostrIdentity(this)
            } catch (_: Exception) { }
        }

        // Restore the spam filter toggle before transports start admitting public messages
        com.bitchat.android.spam.SpamFilterPreferences.init(this)

        // Initialize theme preference
        ThemePreferenceManager.init(this)

        // Initialize chat UI mode (matrix transcript vs bubbles)
        com.bitchat.android.ui.theme.ChatUiModeManager.init(this)

        // Initialize debug preference manager (persists debug toggles)
        try { com.bitchat.android.ui.debug.DebugPreferenceManager.init(this) } catch (_: Exception) { }

        // Initialize Wi‑Fi Aware controller with persisted default
        try {
            val enabled = com.bitchat.android.ui.debug.DebugPreferenceManager.getWifiAwareEnabled(false)
            com.bitchat.android.wifiaware.WifiAwareController.initialize(this, enabled)
        } catch (_: Exception) { }

        if (com.bitchat.android.util.AppConstants.ENABLE_NOSTR) {
            // Initialize Geohash Registries for persistence
            try {
                com.bitchat.android.nostr.GeohashAliasRegistry.initialize(this)
                com.bitchat.android.nostr.GeohashConversationRegistry.initialize(this)
            } catch (_: Exception) { }

            // Own relay connectivity, selected-channel subscriptions, and presence scheduling at the
            // process level so closing the Activity does not disconnect Nostr.
            try { com.bitchat.android.nostr.NostrBackgroundRuntime.initialize(this) } catch (_: Exception) { }
        }

        // Initialize mesh service preferences
        try { com.bitchat.android.service.MeshServicePreferences.init(this) } catch (_: Exception) { }

        // Proactively start the foreground service to keep mesh alive
        try { com.bitchat.android.service.MeshForegroundService.start(this) } catch (_: Exception) { }

        // TorManager already initialized above
    }
}
