package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

private const val CAMERA_TAG = "LiveCameraPreview"

/**
 * Pure bitmap rotation + downscale + JPEG compression helper used by CameraX ImageAnalysis
 * to stream lightweight vision frames (max edge 640px, quality 70%) to Gemini Live / Custom Live.
 */
fun rotateAndCompressBitmapToJpeg(
    source: Bitmap,
    rotationDegrees: Int,
    maxEdgePx: Int = 640,
    jpegQuality: Int = 70
): ByteArray {
    val safeMaxEdge = maxEdgePx.coerceAtLeast(64)
    val safeQuality = jpegQuality.coerceIn(30, 95)

    val rotated = if (rotationDegrees % 360 != 0) {
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    } else {
        source
    }

    val longest = max(rotated.width, rotated.height)
    val scaled = if (longest > safeMaxEdge && longest > 0) {
        val ratio = safeMaxEdge.toFloat() / longest.toFloat()
        val targetW = (rotated.width * ratio).roundToInt().coerceAtLeast(1)
        val targetH = (rotated.height * ratio).roundToInt().coerceAtLeast(1)
        Bitmap.createScaledBitmap(rotated, targetW, targetH, true)
    } else {
        rotated
    }

    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, safeQuality, out)
    if (scaled !== rotated && scaled !== source) {
        scaled.recycle()
    }
    if (rotated !== source) {
        rotated.recycle()
    }
    return out.toByteArray()
}

private fun imageProxyToResizedJpegBytes(
    imageProxy: ImageProxy,
    maxEdgePx: Int = 640,
    jpegQuality: Int = 70
): ByteArray? {
    return runCatching {
        val bitmap = imageProxy.toBitmap()
        val jpeg = rotateAndCompressBitmapToJpeg(
            source = bitmap,
            rotationDegrees = imageProxy.imageInfo.rotationDegrees,
            maxEdgePx = maxEdgePx,
            jpegQuality = jpegQuality
        )
        bitmap.recycle()
        jpeg
    }.onFailure { err ->
        Log.w(CAMERA_TAG, "Gagal konversi frame kamera ke JPEG: ${err.message}")
    }.getOrNull()
}

@Composable
fun LiveCameraPreviewBox(
    useFrontCamera: Boolean,
    onFrameJpeg: (ByteArray) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier,
    frameIntervalMs: Long = 850L
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnFrame by rememberUpdatedState(onFrameJpeg)
    val currentOnError by rememberUpdatedState(onCameraError)
    val lastFrameSentMs = remember { AtomicLong(0L) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val previewView = remember(context) {
        PreviewView(context).apply {
            // COMPATIBLE uses TextureView so rounded corners, PIP cards, and HUD overlays
            // clip properly across Android 10-12 devices (including MIUI/POCO).
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    var cameraFailureText by remember { mutableStateOf<String?>(null) }

    DisposableEffect(context, lifecycleOwner, useFrontCamera) {
        var boundProvider: ProcessCameraProvider? = null
        var disposed = false
        val mainExecutor = ContextCompat.getMainExecutor(context)

        val providerFuture = runCatching { ProcessCameraProvider.getInstance(context) }
            .onFailure { err ->
                val msg = "Kamera tidak tersedia: ${err.localizedMessage ?: "unknown"}"
                cameraFailureText = msg
                currentOnError(msg)
            }
            .getOrNull()

        providerFuture?.addListener({
            if (disposed) return@addListener
            runCatching {
                val cameraProvider = providerFuture.get()
                boundProvider = cameraProvider

                val preferredLens = if (useFrontCamera) {
                    CameraSelector.LENS_FACING_FRONT
                } else {
                    CameraSelector.LENS_FACING_BACK
                }
                val selector = CameraSelector.Builder()
                    .requireLensFacing(preferredLens)
                    .build()

                val fallbackSelector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_BACK_CAMERA
                } else {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                }

                val effectiveSelector = when {
                    cameraProvider.hasCamera(selector) -> selector
                    cameraProvider.hasCamera(fallbackSelector) -> fallbackSelector
                    else -> throw IllegalStateException("Tidak ada sensor kamera aktif di perangkat ini.")
                }

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                            try {
                                val now = System.currentTimeMillis()
                                val prev = lastFrameSentMs.get()
                                if (now - prev >= frameIntervalMs &&
                                    lastFrameSentMs.compareAndSet(prev, now)
                                ) {
                                    val jpeg = imageProxyToResizedJpegBytes(imageProxy)
                                    if (jpeg != null && jpeg.isNotEmpty()) {
                                        currentOnFrame(jpeg)
                                    }
                                }
                            } finally {
                                imageProxy.close()
                            }
                        }
                    }

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    effectiveSelector,
                    preview,
                    imageAnalysis
                )
                cameraFailureText = null
            }.onFailure { err ->
                val msg = "Gagal membuka kamera: ${err.localizedMessage ?: "cek izin kamera"}"
                Log.w(CAMERA_TAG, msg, err)
                cameraFailureText = msg
                currentOnError(msg)
            }
        }, mainExecutor)

        onDispose {
            disposed = true
            runCatching { boundProvider?.unbindAll() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { analysisExecutor.shutdownNow() }
        }
    }

    Box(
        modifier = modifier.background(Color(0xFF060912)),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )
        if (cameraFailureText != null) {
            Text(
                text = cameraFailureText.orEmpty(),
                color = Color.White.copy(alpha = 0.8f)
            )
        }
    }
}
