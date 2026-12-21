package com.kalendarp.app.security

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import java.security.SecureRandom
import kotlin.math.min

/**
 * Persists Private Space security configuration inside app-private SharedPreferences.
 * Sensitive PIN hash material and the SQLCipher database passphrase are encrypted with
 * AndroidKeyStore AES-256-GCM (which requires an unlocked device on Android 9+).
 * Plaintext PINs and raw encryption keys are NEVER written to disk.
 */
class SecurityConfigStore(
    context: Context,
    private val cryptoManager: CryptoManager
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "kalendar_p_security_config"
        private const val KEY_PIN_BLOB = "enc_pin_record"
        private const val KEY_PIN_NEEDS_UPGRADE = "pin_needs_upgrade"
        private const val KEY_SQLCIPHER_KEY_BLOB = "enc_sqlcipher_db_key"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_REQUIRE_PIN_AFTER_BIOMETRIC = "require_pin_after_biometric"
        private const val KEY_AUTO_LOCK_ENABLED = "auto_lock_enabled"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_WALL_MS = "lockout_until_ms"
        private const val KEY_LOCKOUT_UNTIL_ELAPSED_MS = "lockout_until_elapsed_ms"
        private const val MAX_LOCKOUT_MS = 5 * 60_000L
        private const val SQLCIPHER_KEY_BYTES = 32
    }

    fun isPinConfigured(): Boolean = prefs.contains(KEY_PIN_BLOB)

    /**
     * Returns true when a legacy user authenticated with a 4-5 digit PIN and should see
     * a gentle non-blocking migration prompt to upgrade to 6-8 digits.
     */
    fun isPinUpgradeRecommended(): Boolean = prefs.getBoolean(KEY_PIN_NEEDS_UPGRADE, false)

    fun savePin(pinChars: CharArray) {
        val hashed = PinHasher.hashPin(pinChars)
        val serialized = "${hashed.iterations}:${hashed.saltBase64}:${hashed.hashBase64}"
        val serializedBytes = serialized.toByteArray(Charsets.UTF_8)
        val encrypted = try {
            cryptoManager.encryptBytes(
                plaintext = serializedBytes,
                associatedData = KEY_PIN_BLOB.toByteArray(Charsets.UTF_8)
            )
        } finally {
            serializedBytes.fill(0)
        }
        prefs.edit()
            .putString(KEY_PIN_BLOB, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putBoolean(KEY_PIN_NEEDS_UPGRADE, false)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_WALL_MS, 0L)
            .putLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, 0L)
            .commit()
    }

    fun verifyPin(pinChars: CharArray): Boolean {
        if (getRemainingLockoutSeconds() > 0L) {
            return false
        }
        val encoded = prefs.getString(KEY_PIN_BLOB, null) ?: return false
        return try {
            val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
            val decryptedBytes = cryptoManager.decryptBytes(
                encrypted,
                KEY_PIN_BLOB.toByteArray(Charsets.UTF_8)
            )
            val decrypted = try {
                String(decryptedBytes, Charsets.UTF_8)
            } finally {
                decryptedBytes.fill(0)
            }
            val parts = decrypted.split(":")
            if (parts.size != 3) return false
            val stored = PinHasher.HashedPin(
                iterations = parts[0].toInt(),
                saltBase64 = parts[1],
                hashBase64 = parts[2]
            )
            val valid = PinHasher.verifyPin(pinChars, stored)
            if (valid) {
                val isLegacyShortPin = pinChars.size < PinHasher.MIN_NEW_PIN_LENGTH
                prefs.edit()
                    .putBoolean(KEY_PIN_NEEDS_UPGRADE, isLegacyShortPin)
                    .putInt(KEY_FAILED_ATTEMPTS, 0)
                    .putLong(KEY_LOCKOUT_UNTIL_WALL_MS, 0L)
                    .putLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, 0L)
                    .commit()
            } else {
                recordFailedAttempt()
            }
            valid
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Retrieves or generates a random 32-byte SQLCipher key wrapped by AndroidKeyStore
     * AES-256-GCM (which enforces unlocked-device requirement on Android 9+).
     * Caller MUST zero the returned [ByteArray] immediately after use.
     */
    @Synchronized
    fun getOrCreateDatabasePassphrase(): ByteArray {
        val aad = KEY_SQLCIPHER_KEY_BLOB.toByteArray(Charsets.UTF_8)
        val existingEncoded = prefs.getString(KEY_SQLCIPHER_KEY_BLOB, null)
        if (existingEncoded != null) {
            val encrypted = Base64.decode(existingEncoded, Base64.NO_WRAP)
            val decrypted = cryptoManager.decryptBytes(encrypted, aad)
            require(decrypted.size == SQLCIPHER_KEY_BYTES) {
                "Saiz kunci pangkalan data SQLCipher tidak sah."
            }
            return decrypted
        }

        val freshKey = ByteArray(SQLCIPHER_KEY_BYTES)
        SecureRandom().nextBytes(freshKey)
        val encrypted = cryptoManager.encryptBytes(freshKey, aad)
        val saved = prefs.edit()
            .putString(KEY_SQLCIPHER_KEY_BLOB, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .commit()
        if (!saved) {
            freshKey.fill(0)
            throw IllegalStateException("Gagal menyimpan kunci pangkalan data tersulit.")
        }
        return freshKey
    }

    private fun recordFailedAttempt() {
        val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val lockoutMs = when {
            attempts >= 10 -> MAX_LOCKOUT_MS
            attempts >= 5 -> 30_000L
            else -> 0L
        }
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, attempts)
            .putLong(KEY_LOCKOUT_UNTIL_WALL_MS, if (lockoutMs > 0) nowWall + lockoutMs else 0L)
            .putLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, if (lockoutMs > 0) nowElapsed + lockoutMs else 0L)
            .commit()
    }

    /**
     * Computes remaining lockout using monotonic elapsedRealtime when within the same boot
     * session to defeat Android system-clock forward jumps, while capping to MAX_LOCKOUT_MS
     * so backward clock tampering cannot cause a permanent lockout.
     */
    fun getRemainingLockoutSeconds(): Long {
        val elapsedUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, 0L)
        val wallUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_WALL_MS, 0L)
        if (elapsedUntil <= 0L && wallUntil <= 0L) return 0L

        val nowElapsed = SystemClock.elapsedRealtime()
        val elapsedDiff = elapsedUntil - nowElapsed
        if (elapsedUntil > 0L && elapsedDiff in 1L..MAX_LOCKOUT_MS) {
            return (elapsedDiff + 999L) / 1000L
        }

        // After device reboot, elapsedRealtime resets; fall back to bounded wall clock
        val wallDiff = wallUntil - System.currentTimeMillis()
        if (wallUntil > 0L && wallDiff > 0L) {
            val bounded = min(wallDiff, MAX_LOCKOUT_MS)
            return (bounded + 999L) / 1000L
        }
        return 0L
    }

    fun isBiometricEnabled(): Boolean = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, true)

    fun setBiometricEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).commit()
    }

    fun isPinRequiredAfterBiometric(): Boolean =
        prefs.getBoolean(KEY_REQUIRE_PIN_AFTER_BIOMETRIC, true)

    fun setPinRequiredAfterBiometric(required: Boolean) {
        prefs.edit().putBoolean(KEY_REQUIRE_PIN_AFTER_BIOMETRIC, required).commit()
    }

    fun isAutoLockEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_LOCK_ENABLED, true)

    fun setAutoLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_LOCK_ENABLED, enabled).commit()
    }
}
