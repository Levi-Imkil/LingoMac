package com.lingomac.core.engine

import com.lingomac.core.models.TargetLanguage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

class TranslationCache(private val maxEntries: Int = 500) {
    private val mutex = Mutex()
    private val map = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxEntries
    }

    suspend fun get(key: String): String? = mutex.withLock { map[key] }

    suspend fun set(value: String, key: String) = mutex.withLock {
        map[key] = value
    }

    suspend fun clear() = mutex.withLock {
        map.clear()
    }

    companion object {
        fun makeKey(
            text: String,
            targetLang: TargetLanguage,
            model: String,
            styleKey: String
        ): String {
            val raw = "${targetLang.code}|$model|$styleKey|$text"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
