package com.example.live

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

@Composable
fun LiveCameraPreview(
    useFrontCamera: Boolean,
    onFrameJpeg: (ByteArray) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnFrame by rememberUpdatedState(onFrameJpeg)
    val latestOnError by rememberUpdatedState(onCameraError)

    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(lifecycleOwner, useFrontCamera) {
        var boundProvider: ProcessCameraProvider? = null
        val lastSentMs = AtomicLong(0L)
        val future = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)

        future.addListener({
            runCatching {
                val provider = future.get()
                boundProvider = provider
                val selector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(720, 960))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                    try {
                        val now = System.currentTimeMillis()
                        if (now - lastSentMs.get() >= 950L) {
                            val jpeg = encodeImageProxyToJpeg(imageProxy, maxEdge = 768, quality = 70)
                            if (jpeg != null && jpeg.isNotEmpty()) {
                                lastSentMs.set(now)
                                latestOnFrame(jpeg)
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        imageProxy.close()
                    }
                }

                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            }.onFailure { t ->
                latestOnError(t.message ?: "Camera initialization failed")
            }
        }, mainExecutor)

        onDispose {
            runCatching { boundProvider?.unbindAll() }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdownNow()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}

private fun encodeImageProxyToJpeg(
    imageProxy: ImageProxy,
    maxEdge: Int,
    quality: Int
): ByteArray? {
    val base = runCatching { imageProxy.toBitmap() }.getOrNull() ?: return null
    val rotation = imageProxy.imageInfo.rotationDegrees
    val oriented = if (rotation != 0) {
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        Bitmap.createBitmap(base, 0, 0, base.width, base.height, m, true).also {
            if (it !== base) base.recycle()
        }
    } else {
        base
    }

    val maxDim = maxOf(oriented.width, oriented.height).coerceAtLeast(1)
    val scaled = if (maxDim > maxEdge) {
        val ratio = maxEdge.toFloat() / maxDim.toFloat()
        val w = (oriented.width * ratio).toInt().coerceAtLeast(2)
        val h = (oriented.height * ratio).toInt().coerceAtLeast(2)
        Bitmap.createScaledBitmap(oriented, w, h, true).also {
            if (it !== oriented) oriented.recycle()
        }
    } else {
        oriented
    }

    return try {
        ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        }
    } finally {
        scaled.recycle()
    }
}
