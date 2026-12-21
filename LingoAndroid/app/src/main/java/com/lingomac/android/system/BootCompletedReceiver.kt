package com.lingomac.android.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.lingomac.android.storage.KeystoreSecretStore
import com.lingomac.core.storage.SettingsStore
import java.io.File

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching {
            val store = SettingsStore(
                directory = File(context.filesDir, "lingo_data"),
                secrets = KeystoreSecretStore(context)
            )
            val s = store.settings
            val shouldStart = when (action) {
                Intent.ACTION_BOOT_COMPLETED -> s.launchAtBoot && s.floatingOverlayEnabled
                Intent.ACTION_MY_PACKAGE_REPLACED -> s.floatingOverlayEnabled
                else -> false
            }
            if (shouldStart && Settings.canDrawOverlays(context)) {
                FloatingOverlayService.start(context)
            }
        }
    }
}
