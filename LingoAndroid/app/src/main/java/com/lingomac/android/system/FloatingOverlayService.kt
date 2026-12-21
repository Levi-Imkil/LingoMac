package com.lingomac.android.system

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lingomac.android.MainActivity
import com.lingomac.android.storage.KeystoreSecretStore
import com.lingomac.core.storage.SettingsStore
import java.io.File
import kotlin.math.abs

class FloatingOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var bubbleView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var menuBackdrop: View? = null
    private var nudgeView: View? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var settingsStore: SettingsStore

    private var isCapturing = false
    private var longPressTriggered = false

    private val longPressRunnable = Runnable {
        longPressTriggered = true
        showContextMenuNearBubble()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        startOverlayForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        activeInstance = this
        settingsStore = SettingsStore(
            directory = File(filesDir, "lingo_data"),
            secrets = KeystoreSecretStore(this)
        )

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val sizePx = (52 * density).toInt()

        val bubble = TextView(this).apply {
            text = "译"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF2563EB.toInt(), 0xFF4F46E5.toInt())
            ).apply {
                shape = GradientDrawable.OVAL
            }
            elevation = 10 * density
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels - sizePx - (12 * density).toInt()).coerceAtLeast(0)
            y = (resources.displayMetrics.heightPixels * 0.35f).toInt()
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    longPressTriggered = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, 500L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(event.rawX - touchX)
                    val dy = abs(event.rawY - touchY)
                    if (dx > 16 || dy > 16) {
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (!longPressTriggered) {
                        val maxX = (resources.displayMetrics.widthPixels - sizePx).coerceAtLeast(0)
                        val maxY = (resources.displayMetrics.heightPixels - sizePx).coerceAtLeast(0)
                        params.x = (initialX + (event.rawX - touchX).toInt()).coerceIn(0, maxX)
                        params.y = (initialY + (event.rawY - touchY).toInt()).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(bubble, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    val dx = abs(event.rawX - touchX)
                    val dy = abs(event.rawY - touchY)
                    if (event.action == MotionEvent.ACTION_UP && !longPressTriggered && dx < 16 && dy < 16) {
                        onBubbleSingleTap()
                    } else if (!longPressTriggered) {
                        snapBubbleToEdge(bubble, params, sizePx, density)
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        bubbleParams = params
        runCatching { wm.addView(bubble, params) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_OVERLAY) {
            if (::settingsStore.isInitialized) {
                settingsStore.updateSettings { it.copy(floatingOverlayEnabled = false) }
            }
            onOverlayEnabledChanged?.invoke(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startOverlayForeground()
        return START_STICKY
    }

    private fun startOverlayForeground() {
        ensureNotificationChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildOverlayNotification(), fgsType)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "悬浮翻译球",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持悬浮翻译球后台驻留"
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildOverlayNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, FloatingOverlayService::class.java).apply {
            action = ACTION_STOP_OVERLAY
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Lingo 悬浮翻译球运行中")
            .setContentText("单击悬浮球自动截屏并在 Lingo 中翻译")
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "隐藏悬浮球", stopPending)
            .build()
    }

    private fun snapBubbleToEdge(bubble: TextView, params: WindowManager.LayoutParams, sizePx: Int, density: Float) {
        val wm = windowManager ?: return
        val screenW = resources.displayMetrics.widthPixels
        val margin = (8 * density).toInt()
        params.x = if (params.x + sizePx / 2 < screenW / 2) {
            margin
        } else {
            (screenW - sizePx - margin).coerceAtLeast(0)
        }
        runCatching { wm.updateViewLayout(bubble, params) }
    }

    private fun onBubbleSingleTap() {
        dismissContextMenu()
        if (isCapturing) return
        triggerCaptureToApp()
    }

    fun triggerCaptureToApp() {
        dismissContextMenu()
        isCapturing = true
        bubbleView?.text = "…"

        if (ScreenCaptureService.requestCaptureIfActive(this, ScreenCaptureActivity.TARGET_MAIN_APP)) {
            return
        }

        val intent = Intent(this, ScreenCaptureActivity::class.java).apply {
            putExtra(ScreenCaptureActivity.EXTRA_CAPTURE_TARGET, ScreenCaptureActivity.TARGET_MAIN_APP)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
        runCatching { startActivity(intent) }.onFailure {
            resetBubbleIdle()
            Toast.makeText(this, "无法发起屏幕抓取", Toast.LENGTH_SHORT).show()
        }
    }

    private fun resetBubbleIdle() {
        isCapturing = false
        bubbleView?.text = "译"
        setBubbleVisible(true)
    }

    private fun setBubbleVisible(visible: Boolean) {
        bubbleView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    private fun showContextMenuNearBubble() {
        dismissContextMenu()
        val wm = windowManager ?: return
        val bp = bubbleParams ?: return
        val density = resources.displayMetrics.density

        val backdrop = android.widget.FrameLayout(this).apply {
            setOnClickListener { dismissContextMenu() }
        }
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padV = (4 * density).toInt()
            setPadding(0, padV, 0, padV)
            background = GradientDrawable().apply {
                setColor(0xF20F172A.toInt())
                cornerRadius = 12 * density
                setStroke((1 * density).toInt(), 0x5594A3B8)
            }
            elevation = 16 * density
        }

        fun addItem(label: String, color: Int = Color.WHITE, onClick: () -> Unit) {
            menu.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(color)
                setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
                setOnClickListener {
                    dismissContextMenu()
                    onClick()
                }
            })
        }

        addItem("截屏并翻译") { triggerCaptureToApp() }
        if (ScreenCaptureService.isSessionActive) {
            addItem("关闭截屏通道", 0xFFFCA5A5.toInt()) {
                ScreenCaptureService.stopSession(this)
                Toast.makeText(this, "已关闭截屏通道", Toast.LENGTH_SHORT).show()
            }
        }
        addItem("隐藏悬浮球") {
            settingsStore.updateSettings { it.copy(floatingOverlayEnabled = false) }
            onOverlayEnabledChanged?.invoke(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        addItem("打开 Lingo 主页", 0xFF93C5FD.toInt()) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }

        val screenW = resources.displayMetrics.widthPixels
        val menuParams = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (bp.x > screenW / 2) Gravity.TOP or Gravity.END else Gravity.TOP or Gravity.START
            topMargin = (bp.y - (8 * density).toInt()).coerceAtLeast((48 * density).toInt())
            marginStart = (16 * density).toInt()
            marginEnd = (16 * density).toInt()
        }
        backdrop.addView(menu, menuParams)

        val winParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        menuBackdrop = backdrop
        runCatching { wm.addView(backdrop, winParams) }
    }

    private fun dismissContextMenu() {
        menuBackdrop?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        menuBackdrop = null
    }

    private fun triggerCompositorNudge() {
        val wm = windowManager ?: return
        val existing = nudgeView
        if (existing != null) {
            existing.alpha = if (existing.alpha < 0.015f) 0.02f else 0.01f
            return
        }
        val dot = View(this).apply { alpha = 0.01f }
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        nudgeView = dot
        runCatching { wm.addView(dot, params) }
        mainHandler.postDelayed({
            dot.alpha = 0.02f
            mainHandler.postDelayed({
                nudgeView?.let { v -> runCatching { windowManager?.removeView(v) } }
                nudgeView = null
            }, 180L)
        }, 40L)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(longPressRunnable)
        dismissContextMenu()
        nudgeView?.let { v -> runCatching { windowManager?.removeView(v) } }
        nudgeView = null
        bubbleView?.let { view ->
            runCatching { windowManager?.removeView(view) }
        }
        bubbleView = null
        if (activeInstance === this) {
            activeInstance = null
        }
        ScreenCaptureService.stopSession(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "lingo_overlay_channel"
        const val NOTIFICATION_ID = 2403
        const val ACTION_STOP_OVERLAY = "com.lingomac.android.overlay.ACTION_STOP"

        @Volatile
        var activeInstance: FloatingOverlayService? = null
            private set

        @Volatile
        var onOverlayEnabledChanged: ((Boolean) -> Unit)? = null

        fun start(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) return false
            if (activeInstance != null) return true
            return runCatching {
                ContextCompat.startForegroundService(context, Intent(context, FloatingOverlayService::class.java))
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }

        fun setBubbleHiddenForCapture(hidden: Boolean) {
            activeInstance?.setBubbleVisible(!hidden)
        }

        fun nudgeCompositorFrame() {
            activeInstance?.triggerCompositorNudge()
        }

        fun notifyCaptureDelivered() {
            activeInstance?.resetBubbleIdle()
        }

        fun notifyCaptureCancelled() {
            activeInstance?.resetBubbleIdle()
        }

        fun notifyCaptureFailed(message: String) {
            val instance = activeInstance ?: return
            instance.resetBubbleIdle()
            Toast.makeText(instance, message, Toast.LENGTH_SHORT).show()
        }
    }
}
