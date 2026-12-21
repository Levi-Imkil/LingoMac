package com.lingomac.core.storage

import com.lingomac.core.models.AppSettings
import com.lingomac.core.models.TranslationHistoryItem
import com.lingomac.core.models.sanitizeApiKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class SettingsStore(
    private val directory: File,
    private val secrets: SecretStore = InMemorySecretStore()
) {
    private val settingsFile = File(directory, "settings.json")
    private val historyFile = File(directory, "history.json")
    private val lock = ReentrantLock()

    private var cachedSettings: AppSettings
    private var cachedHistory: MutableList<TranslationHistoryItem>

    init {
        if (!directory.exists()) {
            directory.mkdirs()
        }

        cachedSettings = loadOrInitSettings()
        cachedHistory = loadHistory().toMutableList()
    }

    private fun loadOrInitSettings(): AppSettings {
        if (!settingsFile.exists()) {
            return AppSettings().normalized().also { writeFileAtomic(settingsFile, json.encodeToString(it)) }
        }
        val raw = runCatching { settingsFile.readText(Charsets.UTF_8) }.getOrNull()
        if (raw != null) {
            val decoded = runCatching { json.decodeFromString<AppSettings>(raw).normalized() }.getOrNull()
            if (decoded != null) return decoded
        }

        // Never silently overwrite unreadable settings.json: keep a timestamped backup first
        val stamp = System.currentTimeMillis() / 1000L
        val backupFile = File(directory, "settings.backup-$stamp.json")
        runCatching { settingsFile.copyTo(backupFile, overwrite = true) }

        return AppSettings().normalized().also { writeFileAtomic(settingsFile, json.encodeToString(it)) }
    }

    private fun loadHistory(): List<TranslationHistoryItem> {
        if (!historyFile.exists()) return emptyList()
        val raw = runCatching { historyFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString<List<TranslationHistoryItem>>(raw) }.getOrDefault(emptyList())
    }

    val settings: AppSettings
        get() = lock.withLock { cachedSettings }

    fun updateSettings(mutate: (AppSettings) -> AppSettings) {
        val snapshot = lock.withLock {
            val updated = mutate(cachedSettings).normalized()
            cachedSettings = updated
            updated
        }
        writeFileAtomic(settingsFile, json.encodeToString(snapshot))
    }

    fun saveSettings(newSettings: AppSettings) {
        val normalized = newSettings.normalized()
        lock.withLock {
            cachedSettings = normalized
        }
        writeFileAtomic(settingsFile, json.encodeToString(normalized))
    }

    fun apiKey(profileID: String): String =
        sanitizeApiKey(secrets.loadSecret("profile_$profileID").orEmpty())

    fun setAPIKey(key: String, profileID: String) {
        secrets.saveSecret(sanitizeApiKey(key), "profile_$profileID")
    }

    fun deleteAPIKey(profileID: String) {
        secrets.deleteSecret("profile_$profileID")
    }

    val history: List<TranslationHistoryItem>
        get() = lock.withLock { cachedHistory.toList() }

    fun appendHistory(item: TranslationHistoryItem) {
        val snapshot = lock.withLock {
            val maxCount = cachedSettings.maxHistoryCount.coerceAtLeast(10)
            cachedHistory.add(0, item)
            if (cachedHistory.size > maxCount) {
                cachedHistory = cachedHistory.take(maxCount).toMutableList()
            }
            cachedHistory.toList()
        }
        writeFileAtomic(historyFile, json.encodeToString(snapshot))
    }

    fun clearHistory() {
        lock.withLock {
            cachedHistory.clear()
        }
        runCatching { historyFile.delete() }
    }

    private fun writeFileAtomic(target: File, content: String) {
        val temp = File(directory, ".${target.name}.${System.nanoTime()}.tmp")
        temp.writeText(content, Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }
    }
}
