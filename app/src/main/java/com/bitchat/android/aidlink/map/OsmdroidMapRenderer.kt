package com.bitchat.android.aidlink.map

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.modules.ArchiveFileFactory
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.FileBasedTileSource
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class OsmdroidMapRenderer(private val context: Context) : OfflineMapRenderer {

    companion object {
        private const val TAG = "OsmdroidMapRenderer"
        private const val MAPS_DIR_NAME = "AidLink/maps"
    }

    private val appContext = context.applicationContext
    private val mapsDir = File(appContext.filesDir, MAPS_DIR_NAME).apply { mkdirs() }
    private var currentArchiveStatus by mutableStateOf(discoverExistingArchive())

    init {
        val osmdroidBase = File(appContext.filesDir, "osmdroid").apply { mkdirs() }
        val tileCache = File(osmdroidBase, "tiles").apply { mkdirs() }
        Configuration.getInstance().apply {
            userAgentValue = "AidLink/1.0 (offline-mesh)"
            osmdroidBasePath = osmdroidBase
            osmdroidTileCache = tileCache
            tileFileSystemCacheMaxBytes = 64L * 1024L * 1024L
            tileFileSystemCacheTrimBytes = 48L * 1024L * 1024L
        }
    }

    override fun getArchiveStatus(): TileArchiveStatus = currentArchiveStatus

    override fun loadArchiveFromUri(uri: Uri): TileArchiveStatus {
        return try {
            val fileName = resolveFileName(uri) ?: "offline_tiles.mbtiles"
            val destFile = File(mapsDir, fileName)
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return TileArchiveStatus(loaded = false)

            currentArchiveStatus = inspectArchiveFile(destFile)
            currentArchiveStatus
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load offline map archive: ${e.message}")
            TileArchiveStatus(loaded = false)
        }
    }

    private fun discoverExistingArchive(): TileArchiveStatus {
        val candidate = mapsDir.listFiles()
            ?.firstOrNull { isSupportedArchive(it) }
            ?: return TileArchiveStatus(loaded = false)
        return inspectArchiveFile(candidate)
    }

    private fun isSupportedArchive(file: File): Boolean {
        val lower = file.name.lowercase(Locale.US)
        return file.isFile && (lower.endsWith(".mbtiles") || lower.endsWith(".zip") || lower.endsWith(".sqlite"))
    }

    private fun inspectArchiveFile(file: File): TileArchiveStatus {
        return try {
            val archive = ArchiveFileFactory.getArchiveFile(file)
            val sourceName = archive?.tileSources?.firstOrNull()
            archive?.close()
            if (sourceName != null) {
                TileArchiveStatus(loaded = true, fileName = file.name, tileSourceName = sourceName)
            } else {
                TileArchiveStatus(loaded = false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unsupported or unreadable archive ${file.name}: ${e.message}")
            TileArchiveStatus(loaded = false)
        }
    }

    private fun resolveFileName(uri: Uri): String? {
        appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    @Composable
    override fun RenderMap(
        viewport: MapViewport,
        markers: List<MapMarker>,
        exchanges: List<MapExchangeOverlay>,
        pinSelectionMode: Boolean,
        selectedPin: Pair<Double, Double>?,
        onPinMoved: (lat: Double, lon: Double) -> Unit,
        onMarkerClick: (MapMarker) -> Unit,
        modifier: Modifier
    ) {
        val status = currentArchiveStatus
        val archiveFile = remember(status) {
            status.fileName?.let { File(mapsDir, it) }?.takeIf { it.exists() }
        }

        if (status.loaded && status.tileSourceName != null && archiveFile != null) {
            OsmdroidArchiveMapView(
                archiveFile = archiveFile,
                tileSourceName = status.tileSourceName,
                viewport = viewport,
                markers = markers,
                exchanges = exchanges,
                pinSelectionMode = pinSelectionMode,
                selectedPin = selectedPin,
                onPinMoved = onPinMoved,
                onMarkerClick = onMarkerClick,
                modifier = modifier
            )
        } else {
            CoordinateGridFallbackMap(
                viewport = viewport,
                markers = markers,
                exchanges = exchanges,
                pinSelectionMode = pinSelectionMode,
                selectedPin = selectedPin,
                onPinMoved = onPinMoved,
                onMarkerClick = onMarkerClick,
                modifier = modifier
            )
        }
    }
}

@Composable
private fun OsmdroidArchiveMapView(
    archiveFile: File,
    tileSourceName: String,
    viewport: MapViewport,
    markers: List<MapMarker>,
    exchanges: List<MapExchangeOverlay>,
    pinSelectionMode: Boolean,
    selectedPin: Pair<Double, Double>?,
    onPinMoved: (lat: Double, lon: Double) -> Unit,
    onMarkerClick: (MapMarker) -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember(archiveFile.absolutePath, tileSourceName) {
        MapView(context).apply {
            setUseDataConnection(false)
            setMultiTouchControls(true)
            tileProvider = OfflineTileProvider(SimpleRegisterReceiver(context), arrayOf(archiveFile))
            setTileSource(FileBasedTileSource.getSource(tileSourceName))
            controller.setZoom(viewport.zoomLevel)
            controller.setCenter(GeoPoint(viewport.centerLat, viewport.centerLon))
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDetach()
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier,
        update = { view ->
            view.overlays.clear()

            if (pinSelectionMode) {
                view.overlays.add(
                    MapEventsOverlay(object : MapEventsReceiver {
                        override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                            onPinMoved(p.latitude, p.longitude)
                            return true
                        }

                        override fun longPressHelper(p: GeoPoint): Boolean {
                            onPinMoved(p.latitude, p.longitude)
                            return true
                        }
                    })
                )
            }

            exchanges.forEach { ex ->
                val line = Polyline(view).apply {
                    addPoint(GeoPoint(ex.fromLat, ex.fromLon))
                    addPoint(GeoPoint(ex.toLat, ex.toLon))
                    outlinePaint.color = AndroidColor.rgb(25, 118, 210)
                    outlinePaint.strokeWidth = 6f
                    outlinePaint.pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
                    outlinePaint.style = Paint.Style.STROKE
                    title = ex.label
                }
                view.overlays.add(line)
            }

            markers.forEach { item ->
                val marker = Marker(view).apply {
                    position = GeoPoint(item.lat, item.lon)
                    title = item.title
                    snippet = item.subtitle
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    setOnMarkerClickListener { _, _ ->
                        onMarkerClick(item)
                        true
                    }
                }
                view.overlays.add(marker)
            }

            if (selectedPin != null) {
                val pinMarker = Marker(view).apply {
                    position = GeoPoint(selectedPin.first, selectedPin.second)
                    title = "Camp Pin"
                    isDraggable = pinSelectionMode
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
                        override fun onMarkerDrag(marker: Marker) = Unit
                        override fun onMarkerDragStart(marker: Marker) = Unit
                        override fun onMarkerDragEnd(marker: Marker) {
                            onPinMoved(marker.position.latitude, marker.position.longitude)
                        }
                    })
                }
                view.overlays.add(pinMarker)
            }

            view.invalidate()
        }
    )
}

@Composable
private fun CoordinateGridFallbackMap(
    viewport: MapViewport,
    markers: List<MapMarker>,
    exchanges: List<MapExchangeOverlay>,
    pinSelectionMode: Boolean,
    selectedPin: Pair<Double, Double>?,
    onPinMoved: (lat: Double, lon: Double) -> Unit,
    onMarkerClick: (MapMarker) -> Unit,
    modifier: Modifier
) {
    val spanDeg = remember(viewport.zoomLevel) { MapProjection.spanDegreesForZoom(viewport.zoomLevel) }
    var canvasWidth by remember { mutableStateOf(1f) }
    var canvasHeight by remember { mutableStateOf(1f) }

    Box(
        modifier = modifier
            .background(Color(0xFF101820))
            .pointerInput(pinSelectionMode, viewport, spanDeg, markers) {
                detectTapGestures(
                    onTap = { offset ->
                        val tappedMarker = markers.firstOrNull { m ->
                            val (mx, my) = MapProjection.latLonToCanvas(
                                m.lat, m.lon, viewport.centerLat, viewport.centerLon,
                                canvasWidth, canvasHeight, spanDeg
                            )
                            (offset - Offset(mx, my)).getDistance() <= 36f
                        }
                        if (tappedMarker != null) {
                            onMarkerClick(tappedMarker)
                        } else if (pinSelectionMode) {
                            val (lat, lon) = MapProjection.canvasToLatLon(
                                offset.x, offset.y, viewport.centerLat, viewport.centerLon,
                                canvasWidth, canvasHeight, spanDeg
                            )
                            onPinMoved(lat, lon)
                        }
                    },
                    onLongPress = { offset ->
                        if (pinSelectionMode) {
                            val (lat, lon) = MapProjection.canvasToLatLon(
                                offset.x, offset.y, viewport.centerLat, viewport.centerLon,
                                canvasWidth, canvasHeight, spanDeg
                            )
                            onPinMoved(lat, lon)
                        }
                    }
                )
            }
            .pointerInput(pinSelectionMode, viewport, spanDeg) {
                if (pinSelectionMode) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val (lat, lon) = MapProjection.canvasToLatLon(
                            change.position.x, change.position.y,
                            viewport.centerLat, viewport.centerLon,
                            canvasWidth, canvasHeight, spanDeg
                        )
                        onPinMoved(lat, lon)
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            canvasWidth = size.width
            canvasHeight = size.height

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

            // Blue dashed exchange lines
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 10f), 0f)
            exchanges.forEach { ex ->
                val (fx, fy) = MapProjection.latLonToCanvas(
                    ex.fromLat, ex.fromLon, viewport.centerLat, viewport.centerLon,
                    size.width, size.height, spanDeg
                )
                val (tx, ty) = MapProjection.latLonToCanvas(
                    ex.toLat, ex.toLon, viewport.centerLat, viewport.centerLon,
                    size.width, size.height, spanDeg
                )
                drawLine(
                    color = Color(0xFF42A5F5),
                    start = Offset(fx, fy),
                    end = Offset(tx, ty),
                    strokeWidth = 5f,
                    pathEffect = dashEffect
                )
            }

            // Camp markers (distinct shapes + color: triangle = shortage, circle = surplus, square = stale)
            markers.forEach { marker ->
                val (mx, my) = MapProjection.latLonToCanvas(
                    marker.lat, marker.lon, viewport.centerLat, viewport.centerLon,
                    size.width, size.height, spanDeg
                )
                val color = when (marker.kind) {
                    MapMarkerKind.SHORTAGE_CRITICAL -> Color(0xFFD32F2F)
                    MapMarkerKind.SHORTAGE -> Color(0xFFEF5350)
                    MapMarkerKind.SURPLUS -> Color(0xFF2E7D32)
                    MapMarkerKind.STALE -> Color(0xFF78909C)
                    MapMarkerKind.SELECTED_PIN -> Color(0xFFFFCA28)
                }
                when (marker.kind) {
                    MapMarkerKind.SHORTAGE_CRITICAL, MapMarkerKind.SHORTAGE -> {
                        val tri = Path().apply {
                            moveTo(mx, my - 20f)
                            lineTo(mx - 18f, my + 14f)
                            lineTo(mx + 18f, my + 14f)
                            close()
                        }
                        drawPath(tri, color = color)
                        drawPath(tri, color = Color.White, style = Stroke(width = 3f))
                    }
                    else -> {
                        drawCircle(color = color, radius = 18f, center = Offset(mx, my))
                        drawCircle(color = Color.White, radius = 18f, center = Offset(mx, my), style = Stroke(width = 3f))
                    }
                }
            }

            // Selected pin
            if (selectedPin != null) {
                val (px, py) = MapProjection.latLonToCanvas(
                    selectedPin.first, selectedPin.second, viewport.centerLat, viewport.centerLon,
                    size.width, size.height, spanDeg
                )
                drawCircle(color = Color(0xFFFFCA28), radius = 16f, center = Offset(px, py))
                drawCircle(color = Color.Black, radius = 16f, center = Offset(px, py), style = Stroke(width = 3f))
            }
        }

        // North arrow & grid indicator
        Text(
            text = "N ↑  |  Offline Grid (No Tile Archive)",
            color = Color(0xFFB0BEC5),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
        )
    }
}
