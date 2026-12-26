package com.lingomac.android.storage

import android.content.Context
import com.lingomac.core.storage.SettingsStore
import java.io.File

object LingoStoreProvider {
    @Volatile
    private var instance: SettingsStore? = null

    fun get(context: Context): SettingsStore {
        val existing = instance
        if (existing != null) return existing
        return synchronized(this) {
            instance ?: run {
                val appContext = context.applicationContext
                SettingsStore(
                    directory = File(appContext.filesDir, "lingo_data"),
                    secrets = KeystoreSecretStore(appContext)
                ).also { instance = it }
            }
        }
    }
}
