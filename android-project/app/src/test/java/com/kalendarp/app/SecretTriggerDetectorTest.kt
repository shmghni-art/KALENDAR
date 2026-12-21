package com.kalendarp.app

import com.kalendarp.app.security.SecretTriggerDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretTriggerDetectorTest {

    @Test
    fun fiveConsecutiveTapsOnAnyDateContainingFive_triggersOnFifthTap() {
        var now = 1_000L
        val detector = SecretTriggerDetector(targetDigit = '5', requiredTaps = 5, windowMs = 4_000L) { now }

        assertFalse(detector.onDayTapped(5))
        now += 300L
        assertFalse(detector.onDayTapped(15))
        now += 300L
        assertFalse(detector.onDayTapped(25))
        now += 300L
        assertFalse(detector.onDayTapped(15))
        now += 300L
        assertTrue(detector.onDayTapped(5))
        // Immediately resets after triggering
        now += 300L
        assertFalse(detector.onDayTapped(25))
    }

    @Test
    fun fiveConsecutiveTapsOnDayTwentyFive_triggersOnFifthTap() {
        var now = 1_000L
        val detector = SecretTriggerDetector(targetDigit = '5', requiredTaps = 5, windowMs = 4_000L) { now }

        repeat(4) {
            assertFalse(detector.onDayTapped(25))
            now += 250L
        }
        assertTrue(detector.onDayTapped(25))
    }

    @Test
    fun tappingOtherDayBetweenFives_resetsSequence() {
        var now = 1_000L
        val detector = SecretTriggerDetector(targetDigit = '5', requiredTaps = 5, windowMs = 4_000L) { now }

        assertFalse(detector.onDayTapped(5))
        assertFalse(detector.onDayTapped(15))
        assertFalse(detector.onDayTapped(12)) // Resets counter
        assertFalse(detector.onDayTapped(25))
        assertFalse(detector.onDayTapped(5))
        assertFalse(detector.onDayTapped(15))
    }

    @Test
    fun timeoutBetweenTaps_resetsSequence() {
        var now = 1_000L
        val detector = SecretTriggerDetector(targetDigit = '5', requiredTaps = 5, windowMs = 4_000L) { now }

        assertFalse(detector.onDayTapped(5))
        assertFalse(detector.onDayTapped(15))
        assertFalse(detector.onDayTapped(25))
        assertFalse(detector.onDayTapped(5))
        now += 5_000L // Exceeds 4s window
        assertFalse(detector.onDayTapped(5))
    }
}
