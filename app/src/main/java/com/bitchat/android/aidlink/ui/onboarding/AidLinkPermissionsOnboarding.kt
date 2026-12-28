package com.bitchat.android.aidlink.ui.onboarding

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

object AidLinkPermissionChecker {
    fun requiredPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
            list.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        return list.toTypedArray()
    }

    fun hasAllPermissions(context: Context): Boolean =
        requiredPermissions().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    fun isBluetoothEnabled(context: Context): Boolean {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return bm?.adapter?.isEnabled == true
    }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm.isLocationEnabled
        } else {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }
}

@Composable
fun AidLinkPermissionsBanner(
    onPermissionsReady: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var allGranted by remember { mutableStateOf(AidLinkPermissionChecker.hasAllPermissions(context)) }
    var btOn by remember { mutableStateOf(AidLinkPermissionChecker.isBluetoothEnabled(context)) }
    var locOn by remember { mutableStateOf(AidLinkPermissionChecker.isLocationEnabled(context)) }
    var deniedOnce by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        allGranted = AidLinkPermissionChecker.hasAllPermissions(context)
        btOn = AidLinkPermissionChecker.isBluetoothEnabled(context)
        locOn = AidLinkPermissionChecker.isLocationEnabled(context)
        if (allGranted) {
            onPermissionsReady()
        } else {
            deniedOnce = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("AidLink Offline Mesh Setup", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("• Bluetooth (Scan, Advertise, Connect): discover and relay camp inventory over BLE without internet.")
        Text("• Location: required by Android for BLE scanning and offline GNSS camp coordinates.")
        Text("• Notifications: keeps the foreground mesh service alive with the screen off.")
        Text("• Nearby Wi-Fi Devices: optional high-bandwidth local sync on supported phones.")

        Surface(
            color = Color(0xFFE3F2FD),
            border = BorderStroke(1.dp, Color(0xFF1976D2)),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Reminder: If you enable Airplane Mode, turn Bluetooth back ON so the mesh continues working.",
                color = Color(0xFF0D47A1),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(12.dp)
            )
        }

        if (!btOn) {
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("Turn On Bluetooth") }
        }

        if (!locOn) {
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("Enable Location Services (for BLE Scan)") }
        }

        if (!AidLinkPermissionChecker.isBatteryOptimizationIgnored(context)) {
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("Allow Background Mesh (Disable Battery Optimization)") }
        }

        Button(
            onClick = { launcher.launch(AidLinkPermissionChecker.requiredPermissions()) },
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) {
            Text("Grant Mesh Permissions")
        }

        if (deniedOnce && !allGranted) {
            OutlinedButton(
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("Open System Settings") }
        }

        OutlinedButton(
            onClick = onPermissionsReady,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("Continue to App") }
    }
}
