package com.kalendarp.app

import com.kalendarp.app.security.PinHasher
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinHasherTest {

    @Test
    fun hashAndVerifyValidSixToEightDigitPin_returnsTrue() {
        val sixDigit = PinHasher.hashPin("559012".toCharArray())
        assertTrue(PinHasher.verifyPin("559012".toCharArray(), sixDigit))

        val eightDigit = PinHasher.hashPin("55901234".toCharArray())
        assertTrue(PinHasher.verifyPin("55901234".toCharArray(), eightDigit))
    }

    @Test(expected = IllegalArgumentException::class)
    fun newShortFourDigitPin_isRejectedByDefaultPolicy() {
        PinHasher.hashPin("1234".toCharArray())
    }

    @Test
    fun legacyFourDigitPinHash_remainsVerifiableForSoftMigration() {
        val legacy = PinHasher.hashPin("1234".toCharArray(), allowLegacyShort = true)
        assertTrue(PinHasher.verifyPin("1234".toCharArray(), legacy))
        assertFalse(PinHasher.verifyPin("1235".toCharArray(), legacy))
    }

    @Test
    fun verifyWrongPin_returnsFalse() {
        val hashed = PinHasher.hashPin("559012".toCharArray())
        assertFalse(PinHasher.verifyPin("559013".toCharArray(), hashed))
    }

    @Test
    fun samePinProducesUniqueSaltedHashes() {
        val first = PinHasher.hashPin("123456".toCharArray())
        val second = PinHasher.hashPin("123456".toCharArray())
        assertNotEquals(first.saltBase64, second.saltBase64)
        assertNotEquals(first.hashBase64, second.hashBase64)
    }
}
