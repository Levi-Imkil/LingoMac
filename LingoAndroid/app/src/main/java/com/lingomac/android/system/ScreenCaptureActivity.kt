package com.lingomac.android.system

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class ScreenCaptureActivity : ComponentActivity() {
    private var captureTarget: String = TARGET_MAIN_APP

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureService.startSessionAndCapture(
                context = this,
                resultCode = result.resultCode,
                data = result.data!!,
                target = captureTarget
            )
        } else if (FloatingOverlayService.activeInstance != null) {
            FloatingOverlayService.notifyCaptureCancelled()
        }
        finishSilently()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        disableTransitions()
        super.onCreate(savedInstanceState)
        captureTarget = intent?.getStringExtra(EXTRA_CAPTURE_TARGET) ?: TARGET_MAIN_APP

        if (captureTarget == TARGET_MAIN_APP && ScreenCaptureService.requestCaptureIfActive(this, captureTarget)) {
            finishSilently()
            return
        }

        if (savedInstanceState == null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            runCatching {
                captureLauncher.launch(mgr.createScreenCaptureIntent())
            }.onFailure {
                if (FloatingOverlayService.activeInstance != null) {
                    FloatingOverlayService.notifyCaptureFailed("无法打开系统截屏授权窗口")
                }
                finishSilently()
            }
        }
    }

    private fun disableTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun finishSilently() {
        finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val EXTRA_CAPTURE_TARGET = "capture_target"
        const val TARGET_MAIN_APP = "main_app"
        const val TARGET_QUICK_ACTIVITY = "quick_activity"
    }
}
