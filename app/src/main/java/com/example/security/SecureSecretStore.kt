package com.example.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts sensitive local secrets (DuckDNS tokens, local CA keystore password) using
 * AES-256-GCM backed by AndroidKeyStore when available, with a graceful local fallback
 * for JVM/Robolectric unit tests where AndroidKeyStore is not provided.
 */
class SecureSecretStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val random = SecureRandom()

    fun putSecret(key: String, value: String) {
        synchronized(lock) {
            if (value.isEmpty()) {
                prefs.edit().remove(key).apply()
                return
            }
            val secretKey = getOrCreateMasterKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val encoded = buildString {
                append(FORMAT_PREFIX)
                append(Base64.encodeToString(iv, Base64.NO_WRAP))
                append(':')
                append(Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            }
            prefs.edit().putString(key, encoded).apply()
        }
    }

    fun getSecret(key: String): String? {
        synchronized(lock) {
            val raw = prefs.getString(key, null) ?: return null
            if (!raw.startsWith(FORMAT_PREFIX)) return raw
            val payload = raw.removePrefix(FORMAT_PREFIX)
            val sep = payload.indexOf(':')
            if (sep <= 0) return null
            return runCatching {
                val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
                val ciphertext = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            }.getOrNull()
        }
    }

    fun removeSecret(key: String) {
        synchronized(lock) {
            prefs.edit().remove(key).apply()
        }
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keystoreKey = runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) {
                existing
            } else {
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                kg.init(spec)
                kg.generateKey()
            }
        }.getOrNull()
        if (keystoreKey != null) return keystoreKey

        // Fallback for JVM/Robolectric unit tests lacking AndroidKeyStore provider
        val fallbackB64 = prefs.getString(FALLBACK_KEY_PREF, null)
        val keyBytes = if (!fallbackB64.isNullOrBlank()) {
            runCatching { Base64.decode(fallbackB64, Base64.NO_WRAP) }.getOrNull()?.takeIf { it.size == 32 }
        } else null
        val resolved = keyBytes ?: ByteArray(32).also {
            random.nextBytes(it)
            prefs.edit().putString(FALLBACK_KEY_PREF, Base64.encodeToString(it, Base64.NO_WRAP)).apply()
        }
        return SecretKeySpec(resolved, "AES")
    }

    companion object {
        const val PREFS_NAME = "localhost_secure_secrets"
        const val KEY_LOCAL_CA_PASSWORD = "local_ca_password"
        const val KEY_DUCKDNS_TOKEN = "duckdns_token"

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "localhost_master_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_PREFIX = "gcm1:"
        private const val FALLBACK_KEY_PREF = "__jvm_fallback_aes_key__"
    }
}
