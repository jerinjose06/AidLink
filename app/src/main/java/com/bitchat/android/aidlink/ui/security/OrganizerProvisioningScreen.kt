package com.bitchat.android.aidlink.ui.security

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitchat.android.aidlink.security.OrganizerKeyCrypto
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.concurrent.Executors

object OrganizerProvisioningTags {
    const val TRUSTED_FINGERPRINT = "trusted_organizer_fingerprint"
    const val HEX_INPUT = "organizer_hex_input"
    const val PROVISION_BUTTON = "provision_organizer_button"
    const val SCAN_QR_BUTTON = "scan_organizer_qr_button"
    const val REVOKE_BUTTON = "revoke_organizer_button"
    const val GENERATE_ORG_BUTTON = "generate_organizer_keypair_button"
    const val CONFIRM_DIALOG = "organizer_confirm_dialog"
    const val CONFIRM_BUTTON = "organizer_confirm_button"
    const val REPLACE_DIALOG = "organizer_replace_dialog"
    const val REPLACE_CONFIRM_BUTTON = "organizer_replace_confirm_button"
    const val ERROR_TEXT = "organizer_error_text"
}

@Composable
fun OrganizerProvisioningScreen(
    repository: OrganizerKeyRepository,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val trustedKey by repository.observeTrustedKey().collectAsState(initial = repository.getTrustedKeyOnce())
    var orgPublicKey by remember { mutableStateOf(repository.getOrganizerPublicKey()) }
    var hexInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // Prevent screenshots / screen recordings while viewing or provisioning organizer keys
    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        val hadFlagSecure = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (!hadFlagSecure) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    var pendingKeyInput by remember { mutableStateOf<Pair<String, String>?>(null) } // rawInput to fingerprint
    var showFirstConfirm by remember { mutableStateOf(false) }
    var showReplaceConfirm by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showScanner = true
        } else {
            errorMessage = "Camera permission denied; paste hex key instead"
        }
    }

    fun startProvisioningFlow(raw: String) {
        val parsed = OrganizerKeyCrypto.parsePublicKeyInput(raw)
        val bytes = parsed.getOrElse { err ->
            errorMessage = err.message ?: "Invalid organizer key"
            return
        }
        val fp = OrganizerKeyCrypto.computeFingerprint(bytes)
        errorMessage = null
        pendingKeyInput = raw to fp
        showFirstConfirm = true
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Organizer Key Provisioning",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        // Honest trust-model notice
        Surface(
            color = Color(0xFFFFF8E1),
            border = BorderStroke(1.dp, Color(0xFFFFB300)),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Trust Model: Verify and exchange the organizer key in person. Anyone who scans an untrusted QR code will trust the wrong key.",
                color = Color(0xFF5D4037),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }

        // Current trusted key status
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Trusted Organizer Fingerprint", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = trustedKey?.fingerprint ?: "No organizer key provisioned",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    modifier = Modifier.testTag(OrganizerProvisioningTags.TRUSTED_FINGERPRINT)
                )
            }
        }

        // Volunteer Mode: Scan QR or Paste Hex
        Text("Volunteer Mode — Trust an Organizer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        OutlinedButton(
            onClick = {
                val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                if (hasCam) showScanner = true else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(OrganizerProvisioningTags.SCAN_QR_BUTTON)
        ) {
            Text("Scan Organizer QR Code")
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Text("Or paste aidlink-org:v1:<hex> or 64-char hex", style = MaterialTheme.typography.labelMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                BasicTextField(
                    value = hexInput,
                    onValueChange = {
                        hexInput = it
                        errorMessage = null
                    },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .testTag(OrganizerProvisioningTags.HEX_INPUT)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { startProvisioningFlow(hexInput) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .testTag(OrganizerProvisioningTags.PROVISION_BUTTON)
            ) {
                Text("Provision Key")
            }

            if (trustedKey != null) {
                OutlinedButton(
                    onClick = {
                        repository.revokeTrustedKey()
                        errorMessage = null
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFD32F2F)),
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag(OrganizerProvisioningTags.REVOKE_BUTTON)
                ) {
                    Text("Revoke")
                }
            }
        }

        errorMessage?.let { err ->
            Text(
                text = err,
                color = Color(0xFFD32F2F),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag(OrganizerProvisioningTags.ERROR_TEXT)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Organizer Mode: Generate Keypair & Show Public QR
        Text("Organizer Mode — This Device", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        OutlinedButton(
            onClick = {
                orgPublicKey = repository.generateOrganizerKeypair()
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(OrganizerProvisioningTags.GENERATE_ORG_BUTTON)
        ) {
            Text(if (orgPublicKey == null) "Generate Organizer Keypair" else "Rotate Organizer Keypair")
        }

        orgPublicKey?.let { orgKey ->
            val payload = remember(orgKey.publicKeyHex) {
                OrganizerKeyCrypto.formatQrPayload(orgKey.publicKeyHex)
            }
            val qrBitmap = remember(payload) {
                runCatching { encodeQrBitmap(payload, 512) }.getOrNull()
            }
            Surface(
                color = Color.White,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color.LightGray),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    qrBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Organizer Public Key QR",
                            modifier = Modifier.size(200.dp)
                        )
                    }
                    Text(
                        text = "Fingerprint: ${orgKey.fingerprint}",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black
                    )
                    Text(
                        text = payload,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color.DarkGray
                    )
                }
            }
        }
    }

    // First confirmation dialog (displays fingerprint before saving)
    if (showFirstConfirm && pendingKeyInput != null) {
        val (raw, fp) = pendingKeyInput!!
        Dialog(onDismissRequest = { showFirstConfirm = false; pendingKeyInput = null }) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.testTag(OrganizerProvisioningTags.CONFIRM_DIALOG)
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Confirm Organizer Key", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Compare this fingerprint in person with the organizer:")
                    Text(fp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { showFirstConfirm = false; pendingKeyInput = null },
                            modifier = Modifier.weight(1f)
                        ) { Text("Cancel") }
                        Button(
                            onClick = {
                                showFirstConfirm = false
                                if (trustedKey != null) {
                                    showReplaceConfirm = true
                                } else {
                                    repository.trustPublicKey(raw)
                                    hexInput = ""
                                    pendingKeyInput = null
                                }
                            },
                            modifier = Modifier.weight(1f).testTag(OrganizerProvisioningTags.CONFIRM_BUTTON)
                        ) { Text("Trust Key") }
                    }
                }
            }
        }
    }

    // Second confirmation dialog when replacing an existing key
    if (showReplaceConfirm && pendingKeyInput != null) {
        val (raw, fp) = pendingKeyInput!!
        Dialog(onDismissRequest = { showReplaceConfirm = false; pendingKeyInput = null }) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.testTag(OrganizerProvisioningTags.REPLACE_DIALOG)
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Replace Existing Key?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Replacing ${trustedKey?.fingerprint} with $fp. Previously official exchanges from the old key will no longer verify.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { showReplaceConfirm = false; pendingKeyInput = null },
                            modifier = Modifier.weight(1f)
                        ) { Text("Cancel") }
                        Button(
                            onClick = {
                                repository.trustPublicKey(raw)
                                hexInput = ""
                                pendingKeyInput = null
                                showReplaceConfirm = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                            modifier = Modifier.weight(1f).testTag(OrganizerProvisioningTags.REPLACE_CONFIRM_BUTTON)
                        ) { Text("Replace Key") }
                    }
                }
            }
        }
    }

    if (showScanner) {
        Dialog(onDismissRequest = { showScanner = false }) {
            Surface(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(360.dp)) {
                OrganizerQrScannerView(
                    onScanned = { scannedText ->
                        showScanner = false
                        startProvisioningFlow(scannedText)
                    },
                    onCancel = { showScanner = false }
                )
            }
        }
    }
}

@Composable
private fun OrganizerQrScannerView(
    onScanned: (String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var surfaceRequest by remember { mutableStateOf<SurfaceRequest?>(null) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            executor.shutdown()
            scanner.close()
        }
    }

    LaunchedEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().apply {
                setSurfaceProvider { req -> surfaceRequest = req }
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .apply {
                    setAnalyzer(executor) { imageProxy ->
                        val mediaImage = imageProxy.image
                        if (mediaImage != null) {
                            val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                            scanner.process(image)
                                .addOnSuccessListener { barcodes ->
                                    val raw = barcodes.firstOrNull()?.rawValue
                                    if (!raw.isNullOrBlank()) {
                                        onScanned(raw)
                                    }
                                }
                                .addOnCompleteListener { imageProxy.close() }
                        } else {
                            imageProxy.close()
                        }
                    }
                }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    Box(modifier = Modifier.fillMaxSize()) {
        surfaceRequest?.let { req ->
            CameraXViewfinder(surfaceRequest = req, modifier = Modifier.fillMaxSize())
        }
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp)
        ) {
            Text("Cancel Scan")
        }
    }
}

private fun encodeQrBitmap(data: String, sizePx: Int): android.graphics.Bitmap {
    val matrix = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.RGB_565)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    return bmp
}
