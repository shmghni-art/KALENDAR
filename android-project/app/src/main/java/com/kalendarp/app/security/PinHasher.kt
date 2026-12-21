package com.kalendarp.app.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Secure PIN hashing using PBKDF2WithHmacSHA256 with a per-PIN random 16-byte salt
 * and constant-time comparison. Plaintext PINs are never persisted.
 *
 * - New / rotated PINs require 6 to 8 digits ([MIN_NEW_PIN_LENGTH]..[MAX_PIN_LENGTH]).
 * - [verifyPin] continues to accept legacy 4–5 digit PINs so existing users are never locked out
 *   and can migrate smoothly via the soft upgrade prompt.
 */
object PinHasher {

    const val MIN_LEGACY_PIN_LENGTH = 4
    const val MIN_NEW_PIN_LENGTH = 6
    const val MAX_PIN_LENGTH = 8

    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val ITERATIONS = 120_000
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16

    data class HashedPin(
        val hashBase64: String,
        val saltBase64: String,
        val iterations: Int
    )

    fun hashPin(pinChars: CharArray, allowLegacyShort: Boolean = false): HashedPin {
        val minLen = if (allowLegacyShort) MIN_LEGACY_PIN_LENGTH else MIN_NEW_PIN_LENGTH
        require(pinChars.size in minLen..MAX_PIN_LENGTH && pinChars.all { it.isDigit() }) {
            "PIN baharu mesti mengandungi antara $minLen hingga $MAX_PIN_LENGTH digit."
        }

        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)

        val derived = deriveKey(pinChars, salt, ITERATIONS)
        return HashedPin(
            hashBase64 = Base64.getEncoder().encodeToString(derived),
            saltBase64 = Base64.getEncoder().encodeToString(salt),
            iterations = ITERATIONS
        )
    }

    fun verifyPin(pinChars: CharArray, stored: HashedPin): Boolean {
        if (pinChars.size !in MIN_LEGACY_PIN_LENGTH..MAX_PIN_LENGTH) return false
        return try {
            val salt = Base64.getDecoder().decode(stored.saltBase64)
            val expectedHash = Base64.getDecoder().decode(stored.hashBase64)
            val candidateHash = deriveKey(pinChars, salt, stored.iterations)
            MessageDigest.isEqual(candidateHash, expectedHash)
        } catch (_: Exception) {
            false
        }
    }

    private fun deriveKey(pinChars: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pinChars, salt, iterations, KEY_LENGTH_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
