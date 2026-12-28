package com.bitchat.android.aidlink.ui.status

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitchat.android.aidlink.data.repository.SyncStateRepository
import com.bitchat.android.aidlink.domain.matching.MatchingConfig
import com.bitchat.android.aidlink.security.OrganizerKeyRepository

object MeshStatusTags {
    const val NO_PEERS_WARNING = "mesh_no_peers_warning"
    const val ORG_FINGERPRINT = "mesh_organizer_fingerprint"
    const val DROPPED_COUNTERS = "mesh_dropped_counters"
    const val PANIC_WIPE_BUTTON = "mesh_panic_wipe_button"
}

@Composable
fun MeshStatusScreen(
    syncStateRepository: SyncStateRepository,
    organizerKeyRepository: OrganizerKeyRepository,
    droppedRateLimit: Long = 0L,
    droppedBinding: Long = 0L,
    droppedCap: Long = 0L,
    onPanicWipe: () -> Unit = {},
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val peers by syncStateRepository.observePeers().collectAsState(initial = emptyList())
    val syncStates by syncStateRepository.observeAllSyncStates().collectAsState(initial = emptyList())
    val orgKey by organizerKeyRepository.observeTrustedKey().collectAsState(
        initial = organizerKeyRepository.getTrustedKeyOnce()
    )

    val connectedPeers = peers.filter { it.isConnected }
    val nowMs = nowMsProvider()
    val staleMs = MatchingConfig().softStaleAgeMs

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Mesh Status",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        if (connectedPeers.isEmpty()) {
            Surface(
                color = Color(0xFFFFF3E0),
                border = BorderStroke(1.dp, Color(0xFFE65100)),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().testTag(MeshStatusTags.NO_PEERS_WARNING)
            ) {
                Text(
                    text = "No mesh peers nearby. Keep Bluetooth ON (even in airplane mode) to relay and sync.",
                    color = Color(0xFFE65100),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            Text(
                text = "Connected Peers: ${connectedPeers.size}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            connectedPeers.forEach { p ->
                Text("• ${p.nickname} (${p.peerId.take(8)}) — hops: ${p.hopCount}")
            }
        }

        // Organizer fingerprint
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Trusted Organizer Key", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = orgKey?.fingerprint ?: "Not provisioned",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag(MeshStatusTags.ORG_FINGERPRINT)
                )
            }
        }

        // Security & Rate-Limit Counters
        Text(
            text = "Drops — Rate-Limit: $droppedRateLimit | Binding: $droppedBinding | Cap: $droppedCap",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag(MeshStatusTags.DROPPED_COUNTERS)
        )

        // Camp Sync Times
        Text("Camp Sync History", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (syncStates.isEmpty()) {
            Text("No remote camps synced yet.")
        } else {
            syncStates.forEach { st ->
                val minsAgo = ((nowMs - st.lastSyncTimestamp).coerceAtLeast(0L) / 60_000L)
                val isStale = (nowMs - st.lastSyncTimestamp) > staleMs
                Text(
                    text = "Camp ${st.campId.take(8)} — v${st.highestVersionSeen}, ${minsAgo}m ago" +
                        if (isStale) " [STALE]" else "",
                    color = if (isStale) Color(0xFFD32F2F) else MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Button(
            onClick = onPanicWipe,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
            modifier = Modifier.fillMaxWidth().height(54.dp).testTag(MeshStatusTags.PANIC_WIPE_BUTTON)
        ) {
            Text("Emergency Panic Wipe", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}
