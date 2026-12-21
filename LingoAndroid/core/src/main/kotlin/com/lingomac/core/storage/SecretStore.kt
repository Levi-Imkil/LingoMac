package com.lingomac.core.storage

import java.util.concurrent.ConcurrentHashMap

interface SecretStore {
    fun loadSecret(key: String): String?
    fun saveSecret(value: String, key: String)
    fun deleteSecret(key: String)
}

class InMemorySecretStore : SecretStore {
    private val map = ConcurrentHashMap<String, String>()

    override fun loadSecret(key: String): String? = map[key]

    override fun saveSecret(value: String, key: String) {
        if (value.isEmpty()) {
            map.remove(key)
        } else {
            map[key] = value
        }
    }

    override fun deleteSecret(key: String) {
        map.remove(key)
    }
}
