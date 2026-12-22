package com.example.security

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object PasswordHasher {

    private val random = SecureRandom()
    const val DEFAULT_ITERATIONS = 210_000
    const val LEGACY_ITERATIONS = 12_000
    private const val PREFIX = "pbkdf2$"

    fun generateSalt(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun generateSessionToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun generateStrongPassword(length: Int = 24): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!@#$%^&*-_"
        val out = CharArray(length.coerceAtLeast(16))
        for (i in out.indices) {
            out[i] = chars[random.nextInt(chars.length)]
        }
        return String(out)
    }

    fun sha256Hex(raw: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun hashPassword(password: String, saltBase64: String, iterations: Int = DEFAULT_ITERATIONS): String {
        val digestB64 = deriveBase64(password, saltBase64, iterations)
        return "$PREFIX$iterations$$digestB64"
    }

    fun verifyPassword(password: String, saltBase64: String, expectedHash: String): Boolean {
        val (iterations, targetB64) = parseStoredHash(expectedHash)
        val actualB64 = deriveBase64(password, saltBase64, iterations)
        return MessageDigest.isEqual(
            actualB64.toByteArray(Charsets.UTF_8),
            targetB64.toByteArray(Charsets.UTF_8)
        )
    }

    private fun parseStoredHash(stored: String): Pair<Int, String> {
        if (stored.startsWith(PREFIX)) {
            val rest = stored.removePrefix(PREFIX)
            val sep = rest.indexOf('$')
            if (sep > 0) {
                val iters = rest.substring(0, sep).toIntOrNull()?.coerceIn(1_000, 1_000_000)
                val b64 = rest.substring(sep + 1)
                if (iters != null && b64.isNotBlank()) {
                    return iters to b64
                }
            }
        }
        return LEGACY_ITERATIONS to stored
    }

    private fun deriveBase64(password: String, saltBase64: String, iterations: Int): String {
        val salt = Base64.decode(saltBase64, Base64.NO_WRAP)
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val pbkdf2 = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } catch (_: Throwable) {
            null
        } finally {
            spec.clearPassword()
        }

        val digestBytes = pbkdf2 ?: run {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(salt)
            var current = md.digest(password.toByteArray(Charsets.UTF_8))
            repeat(1000) {
                md.reset()
                md.update(salt)
                current = md.digest(current)
            }
            current
        }
        return Base64.encodeToString(digestBytes, Base64.NO_WRAP)
    }
}
