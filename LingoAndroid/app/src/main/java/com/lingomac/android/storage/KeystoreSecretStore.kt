package com.lingomac.android.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.lingomac.core.storage.SecretStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreSecretStore(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadSecret(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return runCatching {
            val parts = encoded.split(":", limit = 2)
            if (parts.size == 2) {
                val iv = Base64.decode(parts[0], Base64.NO_WRAP)
                val cipherText = Base64.decode(parts[1], Base64.NO_WRAP)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(cipherText), Charsets.UTF_8)
            } else {
                // One-way legacy migration: attempt to re-encrypt older unencrypted Base64 values with Keystore
                val legacy = String(Base64.decode(encoded, Base64.NO_WRAP), Charsets.UTF_8)
                runCatching { saveSecret(legacy, key) }
                legacy
            }
        }.getOrNull()
    }

    override fun saveSecret(value: String, key: String) {
        if (value.isEmpty()) {
            deleteSecret(key)
            return
        }
        val stored = try {
            encryptWithKeystore(value)
        } catch (_: Exception) {
            // Retry once after rotating a potentially invalidated Keystore key (e.g. after OS update)
            try {
                runCatching { resetKey() }
                encryptWithKeystore(value)
            } catch (err: Exception) {
                throw IllegalStateException("无法使用 Android Keystore 安全加密保存 API Key", err)
            }
        }
        prefs.edit().putString(key, stored).apply()
    }

    override fun deleteSecret(key: String) {
        prefs.edit().remove(key).apply()
    }

    private fun encryptWithKeystore(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val encrypted = Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$iv:$encrypted"
    }

    private fun resetKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "lingo_secrets_v1"
        private const val PREFS_NAME = "lingo_secure_prefs"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
