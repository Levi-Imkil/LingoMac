package com.lingomac.android.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.lingomac.android.MainActivity
import com.lingomac.android.QuickTranslateActivity
import com.lingomac.core.security.CaptureHandoffStore
import java.io.File
import java.io.FileOutputStream

class ScreenCaptureService : Service() {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentWidth = 0
    private var currentHeight = 0
    private var currentDpi = 0

    @Volatile
    private var capturePending = false
    @Volatile
    private var captureNotBeforeMs = 0L
    @Volatile
    private var pendingTarget = ScreenCaptureActivity.TARGET_MAIN_APP

    private val idleRunnable = Runnable {
        cleanupAndStop()
    }

    private val nudgeRunnable = Runnable {
        if (capturePending) {
            mainHandler.post { FloatingOverlayService.nudgeCompositorFrame() }
        }
    }

    private val timeoutRunnable = Runnable {
        if (capturePending) {
            capturePending = false
            val target = pendingTarget
            if (target == ScreenCaptureActivity.TARGET_MAIN_APP && FloatingOverlayService.activeInstance != null) {
                mainHandler.post {
                    FloatingOverlayService.setBubbleHiddenForCapture(false)
                    FloatingOverlayService.notifyCaptureFailed("当前画面无刷新，请轻微滑动页面后重试")
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val thread = HandlerThread("LingoScreenCapture").apply { start() }
        captureThread = thread
        captureHandler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SESSION -> {
                cleanupAndStop()
                return START_NOT_STICKY
            }
            ACTION_CAPTURE_NOW -> {
                val target = intent.getStringExtra(EXTRA_CAPTURE_TARGET) ?: ScreenCaptureActivity.TARGET_MAIN_APP
                if (mediaProjection != null && virtualDisplay != null) {
                    resetIdleTimer()
                    ensureDisplayMatchesScreen()
                    captureNextFrame(target)
                } else {
                    if (FloatingOverlayService.activeInstance != null) {
                        FloatingOverlayService.notifyCaptureFailed("截屏通道已断开，请重新点击悬浮球授权")
                    }
                    cleanupAndStop()
                }
                return START_NOT_STICKY
            }
            else -> {
                ensureNotificationChannel()
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)

                val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
                val target = intent?.getStringExtra(EXTRA_CAPTURE_TARGET) ?: ScreenCaptureActivity.TARGET_MAIN_APP
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent?.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (data == null) {
                    if (FloatingOverlayService.activeInstance != null) {
                        FloatingOverlayService.notifyCaptureCancelled()
                    }
                    cleanupAndStop()
                    return START_NOT_STICKY
                }

                startProjectionSession(resultCode, data, target)
                return START_NOT_STICKY
            }
        }
    }

    private fun startProjectionSession(resultCode: Int, data: Intent, target: String) {
        releaseProjectionResources()

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = runCatching { mgr.getMediaProjection(resultCode, data) }.getOrNull()
        if (projection == null) {
            if (FloatingOverlayService.activeInstance != null) {
                FloatingOverlayService.notifyCaptureFailed("无法获取屏幕录制权限")
            }
            cleanupAndStop()
            return
        }

        mediaProjection = projection
        isSessionActive = true
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { cleanupAndStop() }
            }
        }, captureHandler ?: mainHandler)

        val (w, h, dpi) = getRealDisplayMetrics()
        currentWidth = w
        currentHeight = h
        currentDpi = dpi

        val reader = createImageReader(w, h)
        imageReader = reader
        virtualDisplay = runCatching {
            projection.createVirtualDisplay(
                "LingoScreenCapture",
                w,
                h,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                captureHandler
            )
        }.getOrNull()

        if (virtualDisplay == null) {
            if (FloatingOverlayService.activeInstance != null) {
                FloatingOverlayService.notifyCaptureFailed("创建截屏通道失败")
            }
            cleanupAndStop()
            return
        }

        resetIdleTimer()
        captureNextFrame(target)
    }

    private fun createImageReader(width: Int, height: Int): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                if (!capturePending || SystemClock.uptimeMillis() < captureNotBeforeMs) {
                    return@setOnImageAvailableListener
                }
                val bitmap = extractBitmap(image, currentWidth, currentHeight) ?: return@setOnImageAvailableListener
                capturePending = false
                captureHandler?.removeCallbacks(nudgeRunnable)
                captureHandler?.removeCallbacks(timeoutRunnable)
                val target = pendingTarget
                deliverCapturedBitmap(bitmap, target)
            } finally {
                image.close()
            }
        }, captureHandler)
        return reader
    }

    private fun ensureDisplayMatchesScreen() {
        val (w, h, dpi) = getRealDisplayMetrics()
        if (w == currentWidth && h == currentHeight) return
        val oldReader = imageReader
        val newReader = createImageReader(w, h)
        runCatching {
            virtualDisplay?.setSurface(null)
            virtualDisplay?.resize(w, h, dpi)
            virtualDisplay?.setSurface(newReader.surface)
        }
        runCatching { oldReader?.close() }
        imageReader = newReader
        currentWidth = w
        currentHeight = h
        currentDpi = dpi
    }

    private fun captureNextFrame(target: String) {
        pendingTarget = target
        if (target == ScreenCaptureActivity.TARGET_MAIN_APP && FloatingOverlayService.activeInstance != null) {
            mainHandler.post { FloatingOverlayService.setBubbleHiddenForCapture(true) }
        }
        captureNotBeforeMs = SystemClock.uptimeMillis() + 180L
        capturePending = true
        captureHandler?.removeCallbacks(nudgeRunnable)
        captureHandler?.removeCallbacks(timeoutRunnable)
        captureHandler?.postDelayed(nudgeRunnable, 550L)
        captureHandler?.postDelayed(timeoutRunnable, 950L)
    }

    private fun extractBitmap(image: android.media.Image, width: Int, height: Int): Bitmap? = runCatching {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val fullBmp = Bitmap.createBitmap(
            width + (rowPadding / pixelStride).coerceAtLeast(0),
            height,
            Bitmap.Config.ARGB_8888
        )
        fullBmp.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(fullBmp, 0, 0, width.coerceAtMost(fullBmp.width), height.coerceAtMost(fullBmp.height))
        if (cropped !== fullBmp) fullBmp.recycle()
        cropped
    }.getOrNull()

    private fun deliverCapturedBitmap(bitmap: Bitmap, target: String) {
        val capturesDir = File(cacheDir, "captures").apply { mkdirs() }
        if (target == ScreenCaptureActivity.TARGET_MAIN_APP) {
            capturesDir.listFiles()?.forEach { old -> runCatching { old.delete() } }
            val outFile = File(capturesDir, "capture_${System.currentTimeMillis()}.png")
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            bitmap.recycle()

            mainHandler.post {
                FloatingOverlayService.notifyCaptureDelivered()
            }

            val token = CaptureHandoffStore.register(capturesDir, outFile)
            val mainIntent = Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_TRANSLATE_SCREENSHOT
                putExtra(MainActivity.EXTRA_CAPTURE_TOKEN, token)
                putExtra(MainActivity.EXTRA_FROM_FLOATING_CAPTURE, true)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            runCatching { startActivity(mainIntent) }
            if (FloatingOverlayService.activeInstance == null) {
                mainHandler.post { cleanupAndStop() }
            }
            return
        }

        val maxDim = 2048
        val longest = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longest > maxDim) {
            val ratio = maxDim.toFloat() / longest
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true
            )
        } else bitmap

        val outFile = File(capturesDir, "latest.jpg")
        FileOutputStream(outFile).use { fos ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 92, fos)
        }
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()

        val token = CaptureHandoffStore.register(capturesDir, outFile)
        val translateIntent = Intent(this, QuickTranslateActivity::class.java).apply {
            action = QuickTranslateActivity.ACTION_TRANSLATE_CAPTURE
            putExtra(QuickTranslateActivity.EXTRA_CAPTURE_TOKEN, token)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        }
        startActivity(translateIntent)
        if (FloatingOverlayService.activeInstance == null) {
            mainHandler.post { cleanupAndStop() }
        }
    }

    private fun getRealDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dpi = resources.configuration.densityDpi.takeIf { it > 0 } ?: resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), dpi)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Triple(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1), dm.densityDpi.coerceAtLeast(120))
        }
    }

    private fun resetIdleTimer() {
        captureHandler?.removeCallbacks(idleRunnable)
        captureHandler?.postDelayed(idleRunnable, IDLE_TIMEOUT_MS)
    }

    private fun releaseProjectionResources() {
        capturePending = false
        captureHandler?.removeCallbacks(idleRunnable)
        captureHandler?.removeCallbacks(nudgeRunnable)
        captureHandler?.removeCallbacks(timeoutRunnable)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        isSessionActive = false
    }

    private fun cleanupAndStop() {
        releaseProjectionResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseProjectionResources()
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "同屏截屏翻译", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP_SESSION
        }
        val stopPending = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Lingo 截屏翻译通道就绪")
            .setContentText("单击悬浮球自动截屏并在 Lingo 中翻译（空闲 10 分钟自动停止）")
            .setOngoing(true)
            .addAction(0, "停止截屏通道", stopPending)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "lingo_capture_channel"
        const val NOTIFICATION_ID = 2402
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_CAPTURE_TARGET = "capture_target"
        const val ACTION_START_SESSION_AND_CAPTURE = "com.lingomac.android.capture.START_AND_CAPTURE"
        const val ACTION_CAPTURE_NOW = "com.lingomac.android.capture.CAPTURE_NOW"
        const val ACTION_STOP_SESSION = "com.lingomac.android.capture.STOP_SESSION"
        private const val IDLE_TIMEOUT_MS = 10 * 60 * 1000L

        @Volatile
        var isSessionActive: Boolean = false
            private set

        fun startSessionAndCapture(context: Context, resultCode: Int, data: Intent, target: String) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START_SESSION_AND_CAPTURE
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_CAPTURE_TARGET, target)
            }
            context.startForegroundService(intent)
        }

        fun requestCaptureIfActive(context: Context, target: String = ScreenCaptureActivity.TARGET_MAIN_APP): Boolean {
            if (!isSessionActive) return false
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_CAPTURE_NOW
                putExtra(EXTRA_CAPTURE_TARGET, target)
            }
            return runCatching {
                context.startService(intent)
                true
            }.getOrDefault(false)
        }

        fun stopSession(context: Context) {
            if (!isSessionActive) {
                runCatching { context.stopService(Intent(context, ScreenCaptureService::class.java)) }
                return
            }
            runCatching {
                context.stopService(Intent(context, ScreenCaptureService::class.java))
            }
        }
    }
}
