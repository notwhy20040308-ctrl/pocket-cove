package com.lumi.agentpocket

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.lumi.agentpocket.core.theme.PocketDialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

private const val QR_DECODE_THROTTLE_MS = 150L
private const val INVALID_HINT_AUTO_CLEAR_MS = 2400L

/**
 * Crisp custom vector QR viewfinder icon (4 corner brackets + inner QR modules).
 * Shared across Onboarding, Liquid Glass Settings, Paper Journal Settings, and ConnectionDialog.
 */
@Composable
internal fun QrScanIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokeW = (w * 0.11f).coerceAtLeast(1.4f)
        val pad = strokeW * 0.75f
        val arm = w * 0.24f
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)

        // Top-left bracket
        drawPath(
            path = Path().apply {
                moveTo(pad, pad + arm)
                lineTo(pad, pad)
                lineTo(pad + arm, pad)
            },
            color = tint,
            style = stroke
        )
        // Top-right bracket
        drawPath(
            path = Path().apply {
                moveTo(w - pad - arm, pad)
                lineTo(w - pad, pad)
                lineTo(w - pad, pad + arm)
            },
            color = tint,
            style = stroke
        )
        // Bottom-left bracket
        drawPath(
            path = Path().apply {
                moveTo(pad, h - pad - arm)
                lineTo(pad, h - pad)
                lineTo(pad + arm, h - pad)
            },
            color = tint,
            style = stroke
        )
        // Bottom-right bracket
        drawPath(
            path = Path().apply {
                moveTo(w - pad - arm, h - pad)
                lineTo(w - pad, h - pad)
                lineTo(w - pad, h - pad - arm)
            },
            color = tint,
            style = stroke
        )

        // Minimal inner QR modules (3 finder dots + 1 data dot)
        val dot = w * 0.16f
        val r = CornerRadius(dot * 0.25f, dot * 0.25f)
        val inset = w * 0.28f
        val right = w - inset - dot
        val bottom = h - inset - dot
        drawRoundRect(color = tint, topLeft = Offset(inset, inset), size = Size(dot, dot), cornerRadius = r)
        drawRoundRect(color = tint, topLeft = Offset(right, inset), size = Size(dot, dot), cornerRadius = r)
        drawRoundRect(color = tint, topLeft = Offset(inset, bottom), size = Size(dot, dot), cornerRadius = r)
        drawRoundRect(
            color = tint.copy(alpha = 0.78f),
            topLeft = Offset(right, bottom),
            size = Size(dot, dot),
            cornerRadius = r
        )
    }
}

@Composable
private fun TorchBoltIcon(
    active: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val bolt = Path().apply {
            moveTo(w * 0.56f, h * 0.10f)
            lineTo(w * 0.22f, h * 0.54f)
            lineTo(w * 0.48f, h * 0.54f)
            lineTo(w * 0.40f, h * 0.90f)
            lineTo(w * 0.78f, h * 0.44f)
            lineTo(w * 0.52f, h * 0.44f)
            close()
        }
        if (active) {
            drawPath(path = bolt, color = tint)
        } else {
            drawPath(
                path = bolt,
                color = tint,
                style = Stroke(width = (w * 0.085f).coerceAtLeast(1.4f), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

/**
 * Full-screen in-app CameraX + ZXing QR code pairing scanner overlay.
 *
 * Pure Apache-2.0 stack (zero GMS / zero ML Kit), paper-safe & glass-safe.
 */
@Composable
internal fun PairingQrScannerOverlay(
    onScannedPairingUri: (String) -> Unit,
    onFallbackPaste: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    var permissionGranted by remember { mutableStateOf(hasCameraPermission()) }
    var permissionRequested by remember { mutableStateOf(false) }
    var cameraUnavailable by remember { mutableStateOf(false) }
    var hasFlashUnit by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var invalidHintNonce by remember { mutableIntStateOf(0) }
    var showInvalidHint by remember { mutableStateOf(false) }

    val latestOnScanned by rememberUpdatedState(onScannedPairingUri)

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted
        permissionRequested = true
    }

    LaunchedEffect(Unit) {
        if (!permissionGranted && !permissionRequested) {
            permissionRequested = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Re-check permission when returning from Android App Settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowGranted = hasCameraPermission()
                if (nowGranted != permissionGranted) {
                    permissionGranted = nowGranted
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(invalidHintNonce) {
        if (invalidHintNonce > 0) {
            showInvalidHint = true
            delay(INVALID_HINT_AUTO_CLEAR_MS)
            showInvalidHint = false
        }
    }

    PocketDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            when {
                permissionGranted && !cameraUnavailable -> {
                    CameraQrPreviewSurface(
                        onCameraBound = { cam ->
                            boundCamera = cam
                            hasFlashUnit = cam.cameraInfo.hasFlashUnit()
                            if (!hasFlashUnit) torchEnabled = false
                        },
                        onCameraError = {
                            boundCamera = null
                            hasFlashUnit = false
                            torchEnabled = false
                            cameraUnavailable = true
                        },
                        onValidQrScanned = { rawUri ->
                            val haptic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                HapticFeedbackConstants.CONFIRM
                            } else {
                                HapticFeedbackConstants.LONG_PRESS
                            }
                            runCatching { view.performHapticFeedback(haptic) }
                            latestOnScanned(rawUri)
                        },
                        onInvalidQrScanned = {
                            invalidHintNonce++
                        }
                    )

                    ScannerReticleScrim(modifier = Modifier.fillMaxSize())

                    // Bottom guidance & non-blocking invalid-QR pill
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (showInvalidHint) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xD93B2512))
                                    .border(0.8.dp, Color(0x99F5A623), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 14.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.qr_scanner_invalid_qr),
                                    color = Color(0xFFFFE5B8),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Text(
                            text = stringResource(R.string.qr_scanner_hint),
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color.White.copy(alpha = 0.14f))
                                .border(0.8.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(22.dp))
                                .clickable(role = Role.Button, onClick = onFallbackPaste)
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.qr_scanner_paste_fallback),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                cameraUnavailable -> {
                    ScannerFallbackCard(
                        title = stringResource(R.string.qr_scanner_camera_unavailable_title),
                        body = stringResource(R.string.qr_scanner_camera_unavailable_body),
                        primaryLabel = null,
                        onPrimary = null,
                        secondaryLabel = stringResource(R.string.qr_scanner_paste_fallback),
                        onSecondary = onFallbackPaste
                    )
                }

                else -> {
                    ScannerFallbackCard(
                        title = stringResource(R.string.qr_scanner_permission_title),
                        body = stringResource(R.string.qr_scanner_permission_body),
                        primaryLabel = stringResource(R.string.qr_scanner_open_settings),
                        onPrimary = {
                            val settingsIntent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(settingsIntent) }
                        },
                        secondaryLabel = stringResource(R.string.qr_scanner_paste_fallback),
                        onSecondary = onFallbackPaste
                    )
                }
            }

            // Top overlay bar: Close + Title + Torch toggle (when flash unit present)
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val closeDesc = stringResource(R.string.common_close)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .border(0.8.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .semantics { contentDescription = closeDesc }
                        .clickable(role = Role.Button, onClick = onDismiss)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Text(
                    text = stringResource(R.string.qr_scanner_title),
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                )

                if (permissionGranted && !cameraUnavailable && hasFlashUnit) {
                    val torchDesc = stringResource(
                        if (torchEnabled) R.string.qr_scanner_torch_off else R.string.qr_scanner_torch_on
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                if (torchEnabled) Color.White.copy(alpha = 0.26f)
                                else Color.Black.copy(alpha = 0.45f)
                            )
                            .border(
                                width = 0.8.dp,
                                color = if (torchEnabled) Color.White.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.22f),
                                shape = CircleShape
                            )
                            .semantics { contentDescription = torchDesc }
                            .clickable(role = Role.Button) {
                                val next = !torchEnabled
                                boundCamera?.cameraControl?.enableTorch(next)
                                torchEnabled = next
                            }
                    ) {
                        TorchBoltIcon(
                            active = torchEnabled,
                            tint = if (torchEnabled) Color(0xFFFFE082) else Color.White,
                            size = 20.dp
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.size(44.dp))
                }
            }
        }
    }
}

@Composable
private fun CameraQrPreviewSurface(
    onCameraBound: (Camera) -> Unit,
    onCameraError: () -> Unit,
    onValidQrScanned: (String) -> Unit,
    onInvalidQrScanned: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    val latestOnBound by rememberUpdatedState(onCameraBound)
    val latestOnError by rememberUpdatedState(onCameraError)
    val latestOnValid by rememberUpdatedState(onValidQrScanned)
    val latestOnInvalid by rememberUpdatedState(onInvalidQrScanned)

    DisposableEffect(previewView, lifecycleOwner) {
        val analysisExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "agentpocket-qr-analyzer").apply { isDaemon = true }
        }
        val deliveredValid = AtomicBoolean(false)
        var disposed = false
        var boundProvider: ProcessCameraProvider? = null
        var lastDecodeAtMs = 0L
        var reusableYBuffer = ByteArray(0)

        val analyzer = ImageAnalysis.Analyzer { imageProxy: ImageProxy ->
            try {
                if (disposed || deliveredValid.get()) return@Analyzer
                val now = SystemClock.elapsedRealtime()
                if (now - lastDecodeAtMs < QR_DECODE_THROTTLE_MS) return@Analyzer
                lastDecodeAtMs = now

                val plane = imageProxy.planes.firstOrNull() ?: return@Analyzer
                val buffer = plane.buffer
                buffer.rewind()
                val size = buffer.remaining()
                if (size <= 0) return@Analyzer
                if (reusableYBuffer.size < size) {
                    reusableYBuffer = ByteArray(size)
                }
                buffer.get(reusableYBuffer, 0, size)

                val decoded = decodeQrFromLuminance(
                    yBytes = reusableYBuffer,
                    width = imageProxy.width,
                    height = imageProxy.height,
                    rowStride = plane.rowStride
                ) ?: return@Analyzer

                when (val outcome = classifyScannedPairingQr(decoded)) {
                    is PairingQrScanOutcome.Valid -> {
                        if (deliveredValid.compareAndSet(false, true)) {
                            mainExecutor.execute {
                                if (!disposed) latestOnValid(outcome.rawUri)
                            }
                        }
                    }
                    is PairingQrScanOutcome.Invalid -> {
                        mainExecutor.execute {
                            if (!disposed) latestOnInvalid()
                        }
                    }
                }
            } finally {
                imageProxy.close()
            }
        }

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener(
            {
                if (disposed) return@addListener
                runCatching {
                    val provider = cameraProviderFuture.get()
                    if (disposed) return@runCatching
                    boundProvider = provider

                    val selector = when {
                        provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                        provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                        else -> throw IllegalStateException("No camera available")
                    }

                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val imageAnalysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { it.setAnalyzer(analysisExecutor, analyzer) }

                    provider.unbindAll()
                    val camera = provider.bindToLifecycle(
                        lifecycleOwner,
                        selector,
                        preview,
                        imageAnalysis
                    )
                    latestOnBound(camera)
                }.onFailure {
                    if (!disposed) latestOnError()
                }
            },
            mainExecutor
        )

        onDispose {
            disposed = true
            runCatching { boundProvider?.unbindAll() }
            boundProvider = null
            analysisExecutor.shutdownNow()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun ScannerReticleScrim(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val maxSide = 268.dp.toPx()
        val boxSide = (minOf(w, h) * 0.68f).coerceAtMost(maxSide)
        val left = (w - boxSide) / 2f
        val top = (h - boxSide) * 0.44f
        val right = left + boxSide
        val bottom = top + boxSide

        val scrim = Color.Black.copy(alpha = 0.56f)
        // Four outer translucent bands keep the viewfinder cutout crisp without offscreen compositing glitches.
        drawRect(color = scrim, topLeft = Offset.Zero, size = Size(w, top.coerceAtLeast(0f)))
        drawRect(color = scrim, topLeft = Offset(0f, bottom), size = Size(w, (h - bottom).coerceAtLeast(0f)))
        drawRect(color = scrim, topLeft = Offset(0f, top), size = Size(left.coerceAtLeast(0f), boxSide))
        drawRect(color = scrim, topLeft = Offset(right, top), size = Size((w - right).coerceAtLeast(0f), boxSide))

        // Subtle frame outline
        drawRect(
            color = Color.White.copy(alpha = 0.22f),
            topLeft = Offset(left, top),
            size = Size(boxSide, boxSide),
            style = Stroke(width = 1.dp.toPx())
        )

        // Crisp L-shaped corner brackets
        val cornerLen = 26.dp.toPx()
        val bracketStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bracketColor = Color.White

        // Top-left
        drawPath(
            path = Path().apply {
                moveTo(left, top + cornerLen)
                lineTo(left, top)
                lineTo(left + cornerLen, top)
            },
            color = bracketColor,
            style = bracketStroke
        )
        // Top-right
        drawPath(
            path = Path().apply {
                moveTo(right - cornerLen, top)
                lineTo(right, top)
                lineTo(right, top + cornerLen)
            },
            color = bracketColor,
            style = bracketStroke
        )
        // Bottom-left
        drawPath(
            path = Path().apply {
                moveTo(left, bottom - cornerLen)
                lineTo(left, bottom)
                lineTo(left + cornerLen, bottom)
            },
            color = bracketColor,
            style = bracketStroke
        )
        // Bottom-right
        drawPath(
            path = Path().apply {
                moveTo(right - cornerLen, bottom)
                lineTo(right, bottom)
                lineTo(right, bottom - cornerLen)
            },
            color = bracketColor,
            style = bracketStroke
        )
    }
}

@Composable
private fun ScannerFallbackCard(
    title: String,
    body: String,
    primaryLabel: String?,
    onPrimary: (() -> Unit)?,
    secondaryLabel: String,
    onSecondary: () -> Unit
) {
    val cardShape = RoundedCornerShape(16.dp)
    val buttonShape = RoundedCornerShape(10.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .clip(cardShape)
                .background(Color(0xFF1A1C1E))
                .border(0.9.dp, Color.White.copy(alpha = 0.14f), cardShape)
                .padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
            ) {
                QrScanIcon(tint = Color.White, size = 24.dp)
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Text(
                text = body,
                color = Color.White.copy(alpha = 0.74f),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            if (primaryLabel != null && onPrimary != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(buttonShape)
                        .background(Color.White)
                        .clickable(role = Role.Button, onClick = onPrimary)
                        .padding(horizontal = 16.dp, vertical = 11.dp)
                ) {
                    Text(
                        text = primaryLabel,
                        color = Color(0xFF111315),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(buttonShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.22f), buttonShape)
                    .clickable(role = Role.Button, onClick = onSecondary)
                    .padding(horizontal = 16.dp, vertical = 11.dp)
            ) {
                Text(
                    text = secondaryLabel,
                    color = Color.White,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
