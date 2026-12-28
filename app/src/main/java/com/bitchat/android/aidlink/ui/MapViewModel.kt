package com.bitchat.android.aidlink.ui

import android.location.Location
import com.bitchat.android.aidlink.data.local.entity.DeviceLocationEntity
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.LocationRepository
import com.bitchat.android.aidlink.location.AidLinkLocationProvider
import com.bitchat.android.aidlink.ui.simple.DeviceMapEntry
import com.bitchat.android.aidlink.ui.simple.MapState
import com.bitchat.android.services.AppStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Combines [LocationRepository], [AidLinkLocationProvider], [AppStateStore.directPeers],
 * and [CampRepository] into [MapState] for the Map tab.
 *
 * Display names are resolved from CampRepository (by campId) first;
 * the fallback "A camp" is used when the camp record is unknown.
 * Names are NEVER taken from the location packet payload.
 */
class MapViewModel(
    locationRepository: LocationRepository,
    locationProvider: AidLinkLocationProvider,
    campRepository: CampRepository,
    private val localPeerIdProvider: () -> String,
    scope: CoroutineScope
) {

    val mapState: StateFlow<MapState> = combine(
        locationRepository.locations(),
        locationProvider.ownLocation,
        AppStateStore.directPeers
    ) { entities, ownLoc, directPeerIds ->
        buildMapState(entities, ownLoc, directPeerIds, campRepository)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), MapState(null, emptyList(), emptySet()))

    private suspend fun buildMapState(
        entities: List<DeviceLocationEntity>,
        ownLoc: Location?,
        directPeerIds: Set<String>,
        campRepository: CampRepository
    ): MapState {
        val nowSec = System.currentTimeMillis() / 1000L
        val localId = localPeerIdProvider()

        // Build device entries, pruning entries >24 h old (belt-and-suspenders; repo already prunes)
        val entries = entities
            .filter { nowSec - it.sentAt <= LocationRepository.PRUNE_AGE_SEC }
            .map { entity ->
                val name = campRepository.getCampOnce(entity.campId)?.name
                    ?: "A camp"
                DeviceMapEntry(
                    deviceId = entity.deviceId,
                    campId = entity.campId,
                    displayName = name,
                    lat = entity.lat,
                    lon = entity.lon,
                    accuracyMetres = entity.accuracyMetres,
                    sentAtSec = entity.sentAt,
                    isPrecise = entity.isPrecise,
                    isSelf = entity.deviceId.equals(localId, ignoreCase = true)
                )
            }

        // Build direct-link pairs from AppStateStore.directPeers (1-hop only)
        // A link exists if both endpoints are in entries and one of them is in directPeerIds
        val entryIds = entries.map { it.deviceId.lowercase() }.toSet()
        val directSet = directPeerIds.map { it.lowercase() }.toSet()
        val links = mutableSetOf<Pair<String, String>>()
        for (a in entryIds) {
            for (b in entryIds) {
                if (a >= b) continue
                // A link is direct if at least one of them is a direct peer of the local phone
                if (a in directSet || b in directSet) {
                    links.add(a to b)
                }
            }
        }

        return MapState(
            ownLocation = ownLoc,
            devices = entries,
            directLinks = links
        )
    }
}
