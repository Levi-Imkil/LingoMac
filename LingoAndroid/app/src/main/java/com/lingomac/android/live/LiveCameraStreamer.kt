package com.lingomac.android.live

import android.graphics.Bitmap
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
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

@Composable
fun LiveCameraPreview(
    enabled: Boolean,
    onJpegFrame: (ByteArray) -> Unit,
    modifier: Modifier = Modifier,
    frameIntervalMs: Long = 1000L,
    maxDimension: Int = 768
) {
    if (!enabled) return

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnJpegFrame by rememberUpdatedState(onJpegFrame)
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            analyzerExecutor.shutdown()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            providerFuture.addListener({
                val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                var lastSentAt = 0L
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analyzerExecutor) { proxy ->
                    try {
                        val now = System.currentTimeMillis()
                        if (now - lastSentAt >= frameIntervalMs) {
                            lastSentAt = now
                            val bitmap = proxy.toBitmap()
                            val longest = maxOf(bitmap.width, bitmap.height)
                            val scaled = if (longest > maxDimension) {
                                val ratio = maxDimension.toFloat() / longest
                                Bitmap.createScaledBitmap(
                                    bitmap,
                                    (bitmap.width * ratio).toInt().coerceAtLeast(1),
                                    (bitmap.height * ratio).toInt().coerceAtLeast(1),
                                    true
                                )
                            } else {
                                bitmap
                            }
                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                            if (scaled !== bitmap) scaled.recycle()
                            bitmap.recycle()
                            latestOnJpegFrame(out.toByteArray())
                        }
                    } catch (_: Exception) {
                        // Drop single frame on error to keep stream resilient
                    } finally {
                        proxy.close()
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
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
        onRelease = {
            runCatching {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            }
        }
    )
}
