package com.bitchat.android.aidlink.ui.simple

import android.graphics.Color as AndroidColor
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.location.Location
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitchat.android.aidlink.map.GeoMath
import com.bitchat.android.aidlink.map.MapProjection
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.modules.ArchiveFileFactory
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.FileBasedTileSource
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.util.Locale

// ── Data model ───────────────────────────────────────────────────────────────

/**
 * A device that has shared a GPS position.
 * [displayName] comes from CampRepository or PeerManager only — never from the location packet.
 */
data class DeviceMapEntry(
    val deviceId: String,
    val campId: String,
    /** Name resolved from CampRepository/PeerManager; "A camp" as fallback if unknown. */
    val displayName: String,
    val lat: Double,
    val lon: Double,
    val accuracyMetres: Float,
    /** Unix epoch seconds — from sender's clock. */
    val sentAtSec: Long,
    val isPrecise: Boolean,
    val isSelf: Boolean
)

data class MapState(
    val ownLocation: Location?,
    val devices: List<DeviceMapEntry>,
    /** deviceId pairs that share a direct BLE link (1-hop). */
    val directLinks: Set<Pair<String, String>>
)

// ── Helpers ───────────────────────────────────────────────────────────────────

private fun formatDistance(metres: Double): String = when {
    metres >= 1000.0 -> String.format(Locale.US, "%.1f km", metres / 1000.0)
    else -> "${metres.toInt()} m"
}

private fun staleLevel(sentAtSec: Long, nowSec: Long): Int {
    val ageSec = nowSec - sentAtSec
    return when {
        ageSec < 10 * 60 -> 0  // fresh — full colour
        ageSec < 60 * 60 -> 1  // stale — faded
        else -> 2               // very stale — grey
    }
}

private fun findOfflineArchive(dir: File?): Pair<File, String>? {
    val candidate = dir?.listFiles()?.firstOrNull { f ->
        val lower = f.name.lowercase(Locale.US)
        f.isFile && (lower.endsWith(".mbtiles") || lower.endsWith(".zip") || lower.endsWith(".sqlite"))
    } ?: return null
    return try {
        val archive = ArchiveFileFactory.getArchiveFile(candidate)
        val source = archive?.tileSources?.firstOrNull()
        archive?.close()
        if (source != null) candidate to source else null
    } catch (_: Exception) {
        null
    }
}

// ── Main screen ───────────────────────────────────────────────────────────────

/**
 * Map tab showing GPS-located AidLink devices.
 *
 * Rules enforced here:
 * - Only devices that have shared a location are shown.
 * - Display names come from [mapState.devices] (resolved outside this composable).
 * - Solid lines = direct BLE links; dashed = multi-hop.
 * - Distance labels say "straight-line distance" in the legend.
 * - Geographic layout: west is left, east is right (osmdroid and [MapProjection] both preserve this).
 * - Positions ≥24 h old are hidden (pruned by repository before reaching here).
 * - Falls back to a plain Canvas coordinate grid with "Offline map not installed for this area."
 *   when no offline tile archive is present.
 */
@Composable
fun MapScreen(
    mapState: MapState,
    locationSharingEnabled: Boolean,
    hasApproxLocationOnly: Boolean,
    mapTilesDir: File?,
    onFitAll: (MapView) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val archiveInfo = remember(mapTilesDir) { findOfflineArchive(mapTilesDir) }
    var mapView by remember { mutableStateOf<MapView?>(null) }

    Column(modifier = modifier.fillMaxSize()) {

        // ── Map / Grid area ───────────────────────────────────────────────────
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (archiveInfo != null) {
                OfflineOsmdroidMeshMap(
                    archiveFile = archiveInfo.first,
                    tileSourceName = archiveInfo.second,
                    mapState = mapState,
                    onMapViewReady = { mapView = it },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                MeshCoordinateGridFallback(
                    mapState = mapState,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (mapState.devices.isNotEmpty() && archiveInfo != null) {
                Button(
                    onClick = { mapView?.let { onFitAll(it) } },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    Text(SimpleStrings.MAP_FIT_ALL, fontSize = 14.sp)
                }
            }
        }

        // ── Bottom info panel ─────────────────────────────────────────────────
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!locationSharingEnabled) {
                    Text(
                        SimpleStrings.MAP_LOCATION_SHARING_OFF,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (hasApproxLocationOnly) {
                    Text(
                        SimpleStrings.MAP_APPROX_LOCATION_WARNING,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (mapState.ownLocation == null) {
                    Text(
                        SimpleStrings.MAP_WAITING_LOCATION,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (mapState.devices.isEmpty() && locationSharingEnabled) {
                    Text(
                        SimpleStrings.MAP_NO_DEVICES,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("— direct link", fontSize = 12.sp, color = Color(0xFF64A0F0))
                    Text("- - via another phone", fontSize = 12.sp, color = Color(0xFF8282C8))
                }
                Text(
                    "${SimpleStrings.MAP_STRAIGHT_LINE_DISTANCE} • faded = stale (>10 min) • circle = GPS accuracy",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    SimpleStrings.MAP_PRIVACY_NOTICE,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "GPS is inaccurate indoors. Positions can be stale. Phones can report wrong locations.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OfflineOsmdroidMeshMap(
    archiveFile: File,
    tileSourceName: String,
    mapState: MapState,
    onMapViewReady: (MapView) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val osmdroidView = remember(archiveFile.absolutePath, tileSourceName) {
        val osmdroidBase = File(context.filesDir, "osmdroid").apply { mkdirs() }
        Configuration.getInstance().apply {
            userAgentValue = "AidLink/1.0 (offline-mesh)"
            osmdroidBasePath = osmdroidBase
            osmdroidTileCache = File(osmdroidBase, "tiles").apply { mkdirs() }
        }
        val centre = mapState.ownLocation?.let { GeoPoint(it.latitude, it.longitude) }
            ?: mapState.devices.firstOrNull()?.let { GeoPoint(it.lat, it.lon) }
            ?: GeoPoint(0.0, 0.0)
        MapView(context).apply {
            setUseDataConnection(false)
            setMultiTouchControls(true)
            tileProvider = OfflineTileProvider(SimpleRegisterReceiver(context), arrayOf(archiveFile))
            setTileSource(FileBasedTileSource.getSource(tileSourceName))
            controller.setZoom(14.0)
            controller.setCenter(centre)
            onMapViewReady(this)
        }
    }

    DisposableEffect(lifecycleOwner, osmdroidView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> osmdroidView.onResume()
                Lifecycle.Event.ON_PAUSE -> osmdroidView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            osmdroidView.onDetach()
        }
    }

    AndroidView(
        factory = { osmdroidView },
        modifier = modifier,
        update = { view ->
            view.overlays.clear()
            val nowSec = System.currentTimeMillis() / 1000L
            val byId = mapState.devices.associateBy { it.deviceId }

            mapState.directLinks.forEach { (aId, bId) ->
                val a = byId[aId] ?: return@forEach
                val b = byId[bId] ?: return@forEach
                val dist = GeoMath.haversineKm(a.lat, a.lon, b.lat, b.lon) * 1000.0
                view.overlays.add(Polyline(view).apply {
                    addPoint(GeoPoint(a.lat, a.lon))
                    addPoint(GeoPoint(b.lat, b.lon))
                    outlinePaint.color = AndroidColor.rgb(100, 160, 240)
                    outlinePaint.strokeWidth = 7f
                    outlinePaint.style = Paint.Style.STROKE
                    title = "${SimpleStrings.MAP_STRAIGHT_LINE_DISTANCE}: ${formatDistance(dist)}"
                })
            }

            val allIds = mapState.devices.map { it.deviceId }
            for (i in allIds.indices) {
                for (j in i + 1 until allIds.size) {
                    val aId = allIds[i]
                    val bId = allIds[j]
                    if ((aId to bId) in mapState.directLinks || (bId to aId) in mapState.directLinks) continue
                    val a = byId[aId] ?: continue
                    val b = byId[bId] ?: continue
                    val dist = GeoMath.haversineKm(a.lat, a.lon, b.lat, b.lon) * 1000.0
                    view.overlays.add(Polyline(view).apply {
                        addPoint(GeoPoint(a.lat, a.lon))
                        addPoint(GeoPoint(b.lat, b.lon))
                        outlinePaint.color = AndroidColor.rgb(130, 130, 200)
                        outlinePaint.strokeWidth = 5f
                        outlinePaint.style = Paint.Style.STROKE
                        outlinePaint.pathEffect = DashPathEffect(floatArrayOf(20f, 14f), 0f)
                        title = "via another phone — ${formatDistance(dist)}"
                    })
                }
            }

            mapState.devices.forEach { entry ->
                val staleLvl = staleLevel(entry.sentAtSec, nowSec)
                view.overlays.add(Marker(view).apply {
                    position = GeoPoint(entry.lat, entry.lon)
                    title = entry.displayName
                    snippet = when (staleLvl) {
                        1 -> "Last seen ${(nowSec - entry.sentAtSec) / 60} min ago"
                        2 -> "Last seen ${(nowSec - entry.sentAtSec) / 3600} h ago (stale)"
                        else -> if (entry.isPrecise) "Precise GPS" else "Approximate location"
                    }
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    alpha = when (staleLvl) {
                        1 -> 0.5f
                        2 -> 0.25f
                        else -> 1.0f
                    }
                })
            }
            view.invalidate()
        }
    )
}

@Composable
private fun MeshCoordinateGridFallback(
    mapState: MapState,
    modifier: Modifier = Modifier
) {
    val devices = mapState.devices
    val centerLat = mapState.ownLocation?.latitude
        ?: devices.map { it.lat }.average().takeIf { !it.isNaN() }
        ?: 0.0
    val centerLon = mapState.ownLocation?.longitude
        ?: devices.map { it.lon }.average().takeIf { !it.isNaN() }
        ?: 0.0
    val spanDeg = remember(devices) {
        if (devices.size < 2) 0.05
        else {
            val latSpan = (devices.maxOf { it.lat } - devices.minOf { it.lat }) * 1.4
            val lonSpan = (devices.maxOf { it.lon } - devices.minOf { it.lon }) * 1.4
            maxOf(latSpan, lonSpan, 0.02)
        }
    }

    Box(modifier = modifier.background(Color(0xFF101820))) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val gridStep = 48f
            val gridColor = Color(0xFF1F2D3A)
            var gx = 0f
            while (gx < size.width) {
                drawLine(gridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                gx += gridStep
            }
            var gy = 0f
            while (gy < size.height) {
                drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                gy += gridStep
            }

            val byId = devices.associateBy { it.deviceId }
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f), 0f)

            // Direct links (solid)
            mapState.directLinks.forEach { (aId, bId) ->
                val a = byId[aId] ?: return@forEach
                val b = byId[bId] ?: return@forEach
                val (ax, ay) = MapProjection.latLonToCanvas(a.lat, a.lon, centerLat, centerLon, size.width, size.height, spanDeg)
                val (bx, by) = MapProjection.latLonToCanvas(b.lat, b.lon, centerLat, centerLon, size.width, size.height, spanDeg)
                drawLine(Color(0xFF64A0F0), Offset(ax, ay), Offset(bx, by), strokeWidth = 6f)
            }

            // Multi-hop links (dashed)
            val allIds = devices.map { it.deviceId }
            for (i in allIds.indices) {
                for (j in i + 1 until allIds.size) {
                    val aId = allIds[i]
                    val bId = allIds[j]
                    if ((aId to bId) in mapState.directLinks || (bId to aId) in mapState.directLinks) continue
                    val a = byId[aId] ?: continue
                    val b = byId[bId] ?: continue
                    val (ax, ay) = MapProjection.latLonToCanvas(a.lat, a.lon, centerLat, centerLon, size.width, size.height, spanDeg)
                    val (bx, by) = MapProjection.latLonToCanvas(b.lat, b.lon, centerLat, centerLon, size.width, size.height, spanDeg)
                    drawLine(Color(0xFF8282C8), Offset(ax, ay), Offset(bx, by), strokeWidth = 4f, pathEffect = dashEffect)
                }
            }

            // Device markers
            val nowSec = System.currentTimeMillis() / 1000L
            devices.forEach { entry ->
                val (mx, my) = MapProjection.latLonToCanvas(entry.lat, entry.lon, centerLat, centerLon, size.width, size.height, spanDeg)
                val alpha = when (staleLevel(entry.sentAtSec, nowSec)) {
                    1 -> 0.5f
                    2 -> 0.25f
                    else -> 1.0f
                }
                val color = if (entry.isSelf) Color(0xFF4CAF50) else Color(0xFFFFB300)
                drawCircle(color = color.copy(alpha = alpha), radius = 16f, center = Offset(mx, my))
                drawCircle(color = Color.White.copy(alpha = alpha), radius = 16f, center = Offset(mx, my), style = Stroke(width = 3f))
            }
        }

        Text(
            text = "N ↑  |  ${SimpleStrings.MAP_NO_TILES}",
            color = Color(0xFFB0BEC5),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
        )
    }
}
