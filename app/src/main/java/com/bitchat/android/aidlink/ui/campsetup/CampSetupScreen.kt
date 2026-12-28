package com.bitchat.android.aidlink.ui.campsetup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.map.GnssLocationHelper
import com.bitchat.android.aidlink.map.MapViewport
import com.bitchat.android.aidlink.map.OfflineMapRenderer
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun CampSetupScreen(
    localCampId: String,
    campRepository: CampRepository,
    mapRenderer: OfflineMapRenderer,
    onSaved: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var campName by remember { mutableStateOf("") }
    var lat by remember { mutableStateOf(10.0) }
    var lon by remember { mutableStateOf(76.0) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var archiveStatus by remember { mutableStateOf(mapRenderer.getArchiveStatus()) }

    val archivePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            archiveStatus = mapRenderer.loadArchiveFromUri(uri)
            statusMessage = if (archiveStatus.loaded) {
                "Loaded map archive: ${archiveStatus.fileName}"
            } else {
                "Could not read raster tiles; using offline grid fallback"
            }
        }
    }

    LaunchedEffect(localCampId) {
        val existing = campRepository.getCampOnce(localCampId)
        if (existing != null) {
            campName = existing.name
            lat = existing.lat
            lon = existing.lon
        } else {
            val fix = GnssLocationHelper.getLastKnownGnssFix(context)
            if (fix != null) {
                lat = fix.first
                lon = fix.second
                statusMessage = "GNSS fix acquired"
            } else {
                statusMessage = "No GNSS fix — tap or drag on map/grid to place pin"
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Camp Setup",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        OutlinedTextField(
            value = campName,
            onValueChange = { campName = it },
            label = { Text("Camp Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    val fix = GnssLocationHelper.getLastKnownGnssFix(context)
                    if (fix != null) {
                        lat = fix.first
                        lon = fix.second
                        statusMessage = "Updated from GNSS"
                    } else {
                        statusMessage = "No GNSS fix available; place pin manually"
                    }
                },
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Text("Use GNSS")
            }

            OutlinedButton(
                onClick = { archivePicker.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Text(if (archiveStatus.loaded) "Change Tiles" else "Load Map File")
            }
        }

        Text(
            text = String.format(Locale.US, "Coordinates: %.5f, %.5f", lat, lon),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )

        statusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        mapRenderer.RenderMap(
            viewport = MapViewport(centerLat = lat, centerLon = lon, zoomLevel = 13.0),
            markers = emptyList(),
            exchanges = emptyList(),
            pinSelectionMode = true,
            selectedPin = lat to lon,
            onPinMoved = { newLat, newLon ->
                lat = newLat
                lon = newLon
                statusMessage = "Pin updated manually"
            },
            onMarkerClick = {},
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = {
                val trimmed = campName.trim()
                if (trimmed.isEmpty()) {
                    statusMessage = "Enter a camp name first"
                    return@Button
                }
                scope.launch {
                    val existing = campRepository.getCampOnce(localCampId)
                    val nextVersion = (existing?.version ?: 0L) + 1L
                    campRepository.upsertIfNewer(
                        Camp(
                            campId = localCampId,
                            name = trimmed,
                            lat = lat,
                            lon = lon,
                            lastUpdated = System.currentTimeMillis(),
                            version = nextVersion
                        )
                    )
                    onSaved()
                }
            },
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) {
            Text("Save Camp", style = MaterialTheme.typography.titleMedium)
        }
    }
}
