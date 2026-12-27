package com.accessqr.unlock.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.accessqr.unlock.qr.QrAnalyzer
import com.accessqr.unlock.ui.theme.Emerald400
import com.accessqr.unlock.ui.theme.Emerald500
import com.accessqr.unlock.ui.theme.Emerald950
import com.accessqr.unlock.ui.theme.Slate400
import com.accessqr.unlock.ui.theme.Slate50
import com.accessqr.unlock.ui.theme.Slate700
import com.accessqr.unlock.ui.theme.Slate800
import com.accessqr.unlock.ui.theme.Slate900
import java.util.concurrent.Executors

@Composable
fun ScannerScreen(
    pairedCount: Int,
    isScannerPaused: Boolean,
    onQrScanned: (String) -> Unit
) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (!hasPermission) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Slate900)
                .padding(28.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Slate800)
                    .border(1.dp, Slate700, RoundedCornerShape(24.dp))
                    .padding(28.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Emerald500.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        tint = Emerald400,
                        modifier = Modifier.size(36.dp)
                    )
                }
                Text(
                    text = "مطلوب إذن الكاميرا",
                    color = Slate50,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "عشان التطبيق يقدر يقرأ كود الـ QR من شاشة MS Access ويفتح البرنامج تلقائياً.",
                    color = Slate400,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 22.sp
                )
                Button(
                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Emerald500,
                        contentColor = Emerald950
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(50.dp)
                ) {
                    Text("السماح بالكاميرا", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val pausedState by rememberUpdatedState(isScannerPaused)
    val callbackState by rememberUpdatedState(onQrScanned)

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchEnabled by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(
                        analysisExecutor,
                        QrAnalyzer(
                            isPaused = { pausedState },
                            onQrDecoded = { text -> callbackState(text) }
                        )
                    )
                }

            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
            } catch (_: Exception) {
                camera = null
            }
        }
        future.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose {
            try {
                future.get().unbindAll()
            } catch (_: Exception) {
            }
        }
    }

    // Animated scan line
    val infiniteTransition = rememberInfiniteTransition(label = "scanLine")
    val lineProgress by infiniteTransition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "lineProgress"
    )

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        // Darkened frame mask with clear rounded square reticle
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        ) {
            drawRect(color = Color.Black.copy(alpha = 0.56f))

            val boxSize = size.minDimension * 0.68f
            val left = (size.width - boxSize) / 2f
            val top = (size.height - boxSize) / 2f - 40f

            // Punch out clear window
            drawRoundRect(
                color = Color.Transparent,
                topLeft = Offset(left, top),
                size = Size(boxSize, boxSize),
                cornerRadius = CornerRadius(42f, 42f),
                blendMode = BlendMode.Clear
            )

            // Draw subtle frame border
            drawRoundRect(
                color = Color.White.copy(alpha = 0.25f),
                topLeft = Offset(left, top),
                size = Size(boxSize, boxSize),
                cornerRadius = CornerRadius(42f, 42f),
                style = Stroke(width = 3f)
            )

            // Draw emerald corner brackets
            val cornerLen = 68f
            val strokeW = 10f
            val color = Emerald400

            // Top-left
            drawLine(color, Offset(left, top + cornerLen), Offset(left, top + 24f), strokeW, StrokeCap.Round)
            drawLine(color, Offset(left + 24f, top), Offset(left + cornerLen, top), strokeW, StrokeCap.Round)
            // Top-right
            drawLine(color, Offset(left + boxSize - cornerLen, top), Offset(left + boxSize - 24f, top), strokeW, StrokeCap.Round)
            drawLine(color, Offset(left + boxSize, top + 24f), Offset(left + boxSize, top + cornerLen), strokeW, StrokeCap.Round)
            // Bottom-left
            drawLine(color, Offset(left, top + boxSize - cornerLen), Offset(left, top + boxSize - 24f), strokeW, StrokeCap.Round)
            drawLine(color, Offset(left + 24f, top + boxSize), Offset(left + cornerLen, top + boxSize), strokeW, StrokeCap.Round)
            // Bottom-right
            drawLine(color, Offset(left + boxSize - cornerLen, top + boxSize), Offset(left + boxSize - 24f, top + boxSize), strokeW, StrokeCap.Round)
            drawLine(color, Offset(left + boxSize, top + boxSize - cornerLen), Offset(left + boxSize, top + boxSize - 24f), strokeW, StrokeCap.Round)

            // Moving laser scan line when active
            if (!isScannerPaused) {
                val yLine = top + boxSize * lineProgress
                drawLine(
                    color = Emerald400.copy(alpha = 0.88f),
                    start = Offset(left + 26f, yLine),
                    end = Offset(left + boxSize - 26f, yLine),
                    strokeWidth = 5f,
                    cap = StrokeCap.Round
                )
            }
        }

        // Top overlay header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Slate900.copy(alpha = 0.82f))
                    .border(1.dp, Emerald500.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = Emerald400,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (pairedCount > 0) "مربوط بـ $pairedCount جهاز" else "امسح QR الربط أولاً",
                    color = Slate50,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            IconButton(
                onClick = {
                    val cam = camera ?: return@IconButton
                    if (cam.cameraInfo.hasFlashUnit()) {
                        torchEnabled = !torchEnabled
                        cam.cameraControl.enableTorch(torchEnabled)
                    }
                },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Slate900.copy(alpha = 0.82f))
                    .border(1.dp, Slate700, CircleShape)
            ) {
                Icon(
                    imageVector = if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                    contentDescription = "الفلاش",
                    tint = if (torchEnabled) Emerald400 else Slate50
                )
            }
        }

        // Hint card near bottom
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(Slate900.copy(alpha = 0.88f))
                    .border(1.dp, Slate700, RoundedCornerShape(18.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = null,
                    tint = Emerald400,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (pairedCount == 0) {
                        "وجّه الكاميرا نحو كود ربط الموبايل على الكمبيوتر"
                    } else {
                        "وجّه الكاميرا نحو الـ QR في MS Access للفتح بالبصمة"
                    },
                    color = Slate50,
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            }
        }
    }
}
