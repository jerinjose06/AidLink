package com.bitchat.android.aidlink.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.protocol.LocationBeaconCodec
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.util.concurrent.atomic.AtomicReference

/**
 * Shares this phone's GPS position with nearby AidLink peers when the user opts in.
 *
 * Privacy contract:
 * - Sharing is OFF by default.
 * - Only the latest position is kept; no history is recorded.
 * - Updates every 2 minutes or 25 m displacement, whichever comes first.
 * - If only ACCESS_COARSE_LOCATION is granted, isPrecise = false.
 * - Calling [clearSharedLocation] removes the own entry and stops broadcasting.
 * - No position data ever leaves the BLE mesh.
 */
class AidLinkLocationProvider(
    private val context: Context,
    private val prefs: AidLinkPreferences,
    private val scope: CoroutineScope,
    private val meshServiceProvider: () -> BluetoothMeshService?
) {

    companion object {
        private const val TAG = "AidLinkLocationProvider"
        private const val MIN_TIME_MS = 2 * 60_000L   // 2 minutes
        private const val MIN_DIST_M = 25f             // 25 metres
    }

    private val _ownLocation = MutableStateFlow<Location?>(null)
    val ownLocation: StateFlow<Location?> = _ownLocation.asStateFlow()

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val activeListener = AtomicReference<LocationListener?>(null)

    init {
        // React to location-sharing toggle changes
        prefs.locationSharingFlow
            .onEach { enabled ->
                if (enabled) startUpdates() else stopUpdates()
            }
            .launchIn(scope)
    }

    /** Stop broadcasting and remove the own location (called by Settings "Clear" and panic wipe). */
    fun clearSharedLocation() {
        stopUpdates()
        _ownLocation.value = null
    }

    // ── Permission helpers ────────────────────────────────────────────────────

    fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasCoarsePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    // ── Internal ──────────────────────────────────────────────────────────────

    @SuppressLint("MissingPermission")
    private fun startUpdates() {
        if (!hasCoarsePermission()) {
            Log.d(TAG, "Location sharing enabled but permission not granted yet; will retry on next toggle")
            return
        }
        val lm = locationManager ?: return
        stopUpdates()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                _ownLocation.value = location
                broadcastBeacon(location)
            }
            @Deprecated("Provided for older API compat")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        // Prefer GPS; fall back to NETWORK if GPS not available
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        providers.firstOrNull()?.let { provider ->
            runCatching {
                lm.requestLocationUpdates(provider, MIN_TIME_MS, MIN_DIST_M, listener)
                activeListener.set(listener)
                Log.d(TAG, "Location updates started via $provider")
                // Seed with last known fix immediately
                lm.getLastKnownLocation(provider)?.let { loc ->
                    _ownLocation.value = loc
                    broadcastBeacon(loc)
                }
            }.onFailure { Log.e(TAG, "Failed to request location updates: ${it.message}") }
        }
    }

    private fun stopUpdates() {
        activeListener.getAndSet(null)?.let { listener ->
            runCatching { locationManager?.removeUpdates(listener) }
        }
    }

    private fun broadcastBeacon(location: Location) {
        val meshService = meshServiceProvider() ?: return
        val peerId = meshService.myPeerID
        val senderIdBytes = hexTo8Bytes(peerId)
        val nowSec = System.currentTimeMillis() / 1000L
        val isPrecise = hasFinePermission() && location.accuracy < 100f

        val beacon = LocationBeaconCodec.LocationBeacon(
            formatVersion = LocationBeaconCodec.FORMAT_VERSION.toInt(),
            senderIdBytes = senderIdBytes,
            latitudeDeg = location.latitude,
            longitudeDeg = location.longitude,
            accuracyMetres = location.accuracy.toInt().coerceIn(0, 10_000),
            sentAtSec = nowSec,
            isPrecise = isPrecise
        )
        val payload = LocationBeaconCodec.encode(beacon)

        // Build a signed packet (signing is handled by broadcastAidLinkPacket internals)
        meshService.broadcastAidLinkPacket(MessageType.LOCATION_BEACON, payload)
    }

    private fun hexTo8Bytes(hex: String): ByteArray {
        val clean = hex.padEnd(16, '0').take(16)
        return ByteArray(8) { i ->
            clean.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
    }
}
