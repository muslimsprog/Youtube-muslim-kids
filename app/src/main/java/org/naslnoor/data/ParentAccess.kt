package org.naslnoor.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.naslnoor.core.NoorFailure
import org.naslnoor.core.Problem
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

interface SecretVault {
    fun contains(name: String): Boolean
    fun read(name: String): ByteArray?
    fun write(name: String, value: ByteArray?)
}

class AndroidSecretVault(context: Context) : SecretVault {
    private val prefs = context.getSharedPreferences("protected-values", Context.MODE_PRIVATE)

    override fun contains(name: String) = prefs.contains(name)

    @Synchronized
    override fun read(name: String): ByteArray? {
        val value = prefs.getString(name, null) ?: return null
        return safely {
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            cipher.doFinal(bytes.copyOfRange(12, bytes.size))
        }
    }

    @Synchronized
    override fun write(name: String, value: ByteArray?) {
        safely {
            val edit = prefs.edit()
            if (value == null) {
                edit.remove(name)
            } else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key())
                cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
                edit.putString(name, Base64.encodeToString(cipher.iv + cipher.doFinal(value), Base64.NO_WRAP))
            }
            check(edit.commit())
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null)
        if (existing is SecretKey) return existing
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }

    private inline fun <T> safely(action: () -> T): T = try {
        action()
    } catch (_: Exception) {
        throw NoorFailure(Problem.STORAGE)
    }

    private companion object { const val ALIAS = "org.naslnoor.parent.aes.v1" }
}

data class PinResult(val accepted: Boolean, val retrySeconds: Long = 0)

class ParentAccess(
    private val vault: SecretVault,
    private val database: NoorDatabase,
    private val elapsed: () -> Long,
    private val wall: () -> Long
) {
    @Volatile private var sessionUntil = 0L
    private val random = SecureRandom()

    val hasPin get() = vault.contains("pin")
    val authorized get() = sessionUntil > elapsed()

    @Synchronized
    fun setup(pin: String, confirm: String): PinResult {
        if (hasPin || pin != confirm || !valid(pin)) return PinResult(false)
        save(pin)
        sessionUntil = elapsed() + SESSION_MS
        return PinResult(true)
    }

    @Synchronized
    fun unlock(pin: String): PinResult {
        val now = wall()
        val wait = (database.setting("pin_retry_after")?.toLongOrNull() ?: 0L) - now
        if (wait > 0) return PinResult(false, (wait + 999) / 1000)
        if (valid(pin) && matches(pin)) {
            database.set("pin_fails", "0")
            database.set("pin_retry_after", "0")
            sessionUntil = elapsed() + SESSION_MS
            return PinResult(true)
        }
        val failures = ((database.setting("pin_fails")?.toIntOrNull() ?: 0) + 1).coerceAtMost(20)
        database.set("pin_fails", failures.toString())
        val delay = if (failures < 5) 0L else (30L shl (failures - 5).coerceAtMost(5))
        database.set("pin_retry_after", (now + delay * 1000L).toString())
        return PinResult(false, delay)
    }

    @Synchronized
    fun change(old: String, pin: String, confirm: String): PinResult {
        requireAccess()
        if (pin != confirm || !valid(pin)) return PinResult(false)
        val result = unlock(old)
        if (result.accepted) save(pin)
        if (!result.accepted && result.retrySeconds > 0) lock()
        return result
    }

    @Synchronized
    fun lock() { sessionUntil = 0 }

    @Synchronized
    fun requireAccess() {
        if (!authorized) throw NoorFailure(Problem.PIN)
        sessionUntil = elapsed() + SESSION_MS
    }

    private fun valid(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }

    private fun save(pin: String) {
        val salt = ByteArray(16).also(random::nextBytes)
        val digest = derive(pin, salt)
        try {
            vault.write("pin", salt + digest)
        } finally {
            digest.fill(0)
        }
    }

    private fun matches(pin: String): Boolean {
        val verifier = vault.read("pin") ?: return false
        if (verifier.size != 48) throw NoorFailure(Problem.STORAGE)
        val digest = derive(pin, verifier.copyOfRange(0, 16))
        return try {
            MessageDigest.isEqual(digest, verifier.copyOfRange(16, 48))
        } finally {
            verifier.fill(0)
            digest.fill(0)
        }
    }

    private fun derive(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 210_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private companion object { const val SESSION_MS = 10 * 60 * 1000L }
}
