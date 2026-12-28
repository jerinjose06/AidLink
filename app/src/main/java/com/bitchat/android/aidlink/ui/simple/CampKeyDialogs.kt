package com.bitchat.android.aidlink.ui.simple

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.security.CampKeyShareCodec
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.concurrent.Executors

object CampKeyTags {
    const val LOCKED_HELPER = "camp_key_locked_helper"
    const val NO_KEY_STATE = "camp_key_no_key_state"
    const val HAS_KEY_STATE = "camp_key_has_key_state"
    const val CREATE_BUTTON = "camp_key_create_button"
    const val SCAN_BUTTON = "camp_key_scan_button"
    const val SHARE_BUTTON = "camp_key_share_button"
    const val NEW_NETWORK_BUTTON = "camp_key_new_network_button"
    const val JOIN_OTHER_BUTTON = "camp_key_join_other_button"
    const val NETWORK_CODE_LABEL = "camp_key_network_code"
    const val COMING_NEXT_LABEL = "camp_key_coming_next"
    const val SHARE_CONFIRM_DIALOG = "camp_key_share_confirm_dialog"
    const val SHARE_CONFIRM_BUTTON = "camp_key_share_confirm_button"
    const val SHARE_QR_DIALOG = "camp_key_share_qr_dialog"
    const val SHARE_TEXT_FALLBACK = "camp_key_share_text_fallback"
    const val JOIN_DIALOG = "camp_key_join_dialog"
    const val JOIN_PASTE_INPUT = "camp_key_join_paste_input"
    const val JOIN_CHECK_BUTTON = "camp_key_join_check_button"
    const val JOIN_ERROR = "camp_key_join_error"
    const val JOIN_CONFIRM_BUTTON = "camp_key_join_confirm_button"
    const val REPLACE_WARNING_DIALOG = "camp_key_replace_warning_dialog"
    const val REPLACE_CONFIRM_BUTTON = "camp_key_replace_confirm_button"
}

@Composable
fun CampKeyShareDialog(
    userRole: UserRole,
    sharePayload: String,
    shortId: String,
    onDismiss: () -> Unit
) {
    // Strict role gate: helpers never see key share UI
    if (userRole != UserRole.CAMP_HOST) {
        onDismiss()
        return
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showRawText by remember { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf(false) }

    // Auto-hide when app goes to background
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                onDismiss()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(onDismissRequest = onDismiss) {
        // Enforce FLAG_SECURE on the dialog window while the secret key is displayed
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            val window = (dialogView.parent as? DialogWindowProvider)?.window
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp)
                .testTag(CampKeyTags.SHARE_QR_DIALOG)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = SimpleStrings.campKeyNetworkCode(shortId),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFFFF8E1),
                    border = BorderStroke(1.dp, Color(0xFFFFB300)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = SimpleStrings.CAMP_KEY_SHARE_WARNING,
                        fontSize = 15.sp,
                        color = Color(0xFF5D4037),
                        modifier = Modifier.padding(12.dp)
                    )
                }

                val qrBitmap = remember(sharePayload) { generateCampQrBitmap(sharePayload, 480) }
                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Camp network QR code",
                        modifier = Modifier.size(220.dp)
                    )
                }

                OutlinedButton(
                    onClick = { showRawText = !showRawText },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Text(if (showRawText) "Hide text code" else "Show text code", fontSize = 16.sp)
                }

                if (showRawText) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag(CampKeyTags.SHARE_TEXT_FALLBACK)
                    ) {
                        Text(
                            text = sharePayload,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cb?.setPrimaryClip(ClipData.newPlainText("Camp Code", sharePayload))
                            copiedNotice = true
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    ) {
                        Text(if (copiedNotice) "Copied" else "Copy text code", fontSize = 16.sp)
                    }
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                ) {
                    Text("Done", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun CampKeyJoinDialog(
    userRole: UserRole,
    hasExistingKey: Boolean,
    onImportConfirmed: (ByteArray) -> Unit,
    onDismiss: () -> Unit
) {
    // Strict role gate: helpers never see key import UI
    if (userRole != UserRole.CAMP_HOST) {
        onDismiss()
        return
    }

    val context = LocalContext.current
    var pasteInput by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var parsedCandidate by remember { mutableStateOf<CampKeyShareCodec.ParseResult.Valid?>(null) }
    var awaitSecondConfirm by remember { mutableStateOf(false) }

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPerm = granted
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp)
                .testTag(CampKeyTags.JOIN_DIALOG)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = SimpleStrings.CAMP_KEY_JOIN_TITLE,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )

                val candidate = parsedCandidate
                if (candidate == null) {
                    if (hasCameraPerm) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                        ) {
                            CampQrScannerPreview(
                                onCodeScanned = { raw ->
                                    when (val res = CampKeyShareCodec.parse(raw)) {
                                        is CampKeyShareCodec.ParseResult.Valid -> {
                                            parsedCandidate = res
                                            errorText = null
                                        }
                                        is CampKeyShareCodec.ParseResult.Invalid -> {
                                            errorText = res.reason
                                        }
                                    }
                                }
                            )
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(SimpleStrings.CAMP_KEY_CAMERA_DENIED, fontSize = 15.sp)
                                OutlinedButton(
                                    onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                ) {
                                    Text(SimpleStrings.CAMP_KEY_CAMERA_ALLOW, fontSize = 16.sp)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, Color.Gray),
                            modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                        ) {
                            Box(modifier = Modifier.padding(14.dp)) {
                                if (pasteInput.isEmpty()) {
                                    Text(
                                        text = SimpleStrings.CAMP_KEY_JOIN_PASTE_HINT,
                                        fontSize = 16.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                BasicTextField(
                                    value = pasteInput,
                                    onValueChange = {
                                        pasteInput = it
                                        errorText = null
                                    },
                                    textStyle = TextStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface),
                                    modifier = Modifier.fillMaxWidth().testTag(CampKeyTags.JOIN_PASTE_INPUT)
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clipText = cb?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                if (!clipText.isNullOrBlank()) {
                                    pasteInput = clipText.trim()
                                    errorText = null
                                }
                            },
                            modifier = Modifier.heightIn(min = 56.dp)
                        ) {
                            Text("Paste", fontSize = 14.sp)
                        }
                    }

                    errorText?.let { err ->
                        Text(
                            text = err,
                            fontSize = 15.sp,
                            color = Color(0xFFC62828),
                            modifier = Modifier.testTag(CampKeyTags.JOIN_ERROR)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                        ) { Text("Cancel", fontSize = 16.sp) }

                        Button(
                            onClick = {
                                when (val res = CampKeyShareCodec.parse(pasteInput)) {
                                    is CampKeyShareCodec.ParseResult.Valid -> {
                                        parsedCandidate = res
                                        errorText = null
                                    }
                                    is CampKeyShareCodec.ParseResult.Invalid -> {
                                        errorText = res.reason
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .testTag(CampKeyTags.JOIN_CHECK_BUTTON)
                        ) { Text(SimpleStrings.CAMP_KEY_JOIN_CHECK_BUTTON, fontSize = 16.sp) }
                    }
                } else if (!awaitSecondConfirm) {
                    Text(
                        text = SimpleStrings.campKeyNetworkCode(candidate.shortId),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Compare this code with the other camp before saving.",
                        fontSize = 16.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { parsedCandidate = null },
                            modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                        ) { Text("Back", fontSize = 16.sp) }

                        Button(
                            onClick = {
                                if (hasExistingKey) {
                                    awaitSecondConfirm = true
                                } else {
                                    onImportConfirmed(candidate.keyBytes)
                                    onDismiss()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .testTag(CampKeyTags.JOIN_CONFIRM_BUTTON)
                        ) { Text(SimpleStrings.CAMP_KEY_JOIN_SAVE_BUTTON, fontSize = 16.sp) }
                    }
                } else {
                    Text(
                        text = SimpleStrings.CAMP_KEY_REPLACE_WARNING,
                        fontSize = 17.sp,
                        color = Color(0xFFC62828),
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                        ) { Text("Cancel", fontSize = 16.sp) }

                        Button(
                            onClick = {
                                onImportConfirmed(candidate.keyBytes)
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .testTag(CampKeyTags.REPLACE_CONFIRM_BUTTON)
                        ) { Text(SimpleStrings.CAMP_KEY_REPLACE_CONFIRM, fontSize = 16.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CampQrScannerPreview(onCodeScanned: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var surfaceRequest by remember { mutableStateOf<SurfaceRequest?>(null) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        )
    }
    DisposableEffect(Unit) {
        onDispose {
            cameraExecutor.shutdown()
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
                    setAnalyzer(cameraExecutor) { imageProxy ->
                        @Suppress("UnsafeOptInUsageError")
                        val mediaImage = imageProxy.image
                        if (mediaImage != null) {
                            val img = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                            scanner.process(img)
                                .addOnSuccessListener { barcodes ->
                                    val raw = barcodes.firstOrNull()?.rawValue
                                    if (!raw.isNullOrBlank()) {
                                        onCodeScanned(raw)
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
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
            }
        }, ContextCompat.getMainExecutor(context))
    }

    surfaceRequest?.let { req ->
        CameraXViewfinder(
            surfaceRequest = req,
            modifier = Modifier.fillMaxSize()
        )
    }
}

private fun generateCampQrBitmap(data: String, sizePx: Int): Bitmap? = try {
    val matrix = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
        }
    }
    bmp
} catch (_: Exception) {
    null
}
