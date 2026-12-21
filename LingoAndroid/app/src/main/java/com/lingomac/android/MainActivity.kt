package com.lingomac.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.lingomac.android.state.LingoAppState
import com.lingomac.android.ui.LingoAppShell
import com.lingomac.android.ui.theme.LingoTheme
import com.lingomac.core.security.CaptureHandoffStore
import java.io.File

class MainActivity : ComponentActivity() {
    private val appState: LingoAppState by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LingoTheme {
                LingoAppShell(appState = appState)
            }
        }
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        appState.syncFloatingOverlayState()
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming?.action != ACTION_TRANSLATE_SCREENSHOT) return
        val token = incoming.getStringExtra(EXTRA_CAPTURE_TOKEN)
        val fromFloating = incoming.getBooleanExtra(EXTRA_FROM_FLOATING_CAPTURE, true)
        incoming.action = null
        incoming.removeExtra(EXTRA_CAPTURE_TOKEN)
        val file = CaptureHandoffStore.consume(File(cacheDir, "captures"), token) ?: return
        appState.openAndTranslateScreenshotFile(file, filterSystemBars = fromFloating)
    }

    companion object {
        const val ACTION_TRANSLATE_SCREENSHOT = "com.lingomac.android.action.TRANSLATE_SCREENSHOT"
        const val EXTRA_CAPTURE_TOKEN = "capture_token"
        const val EXTRA_FROM_FLOATING_CAPTURE = "from_floating_capture"
    }
}
