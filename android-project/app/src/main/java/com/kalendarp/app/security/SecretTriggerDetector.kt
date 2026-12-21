package com.kalendarp.app.security

/**
 * Pure state machine detecting 5 consecutive taps on any calendar date containing digit 5
 * (i.e. 5, 15, or 25) within [windowMs].
 * Tapping any other day or waiting longer than [windowMs] silently resets the counter.
 */
class SecretTriggerDetector(
    private val targetDigit: Char = '5',
    private val requiredTaps: Int = 5,
    private val windowMs: Long = 4_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var tapCount: Int = 0
    private var lastTapMs: Long = 0L

    /**
     * Records a tap on [dayOfMonth]. Returns true ONLY on the exact 5th consecutive tap
     * across any calendar date containing [targetDigit] (5, 15, or 25).
     */
    fun onDayTapped(dayOfMonth: Int): Boolean {
        val now = clockMs()
        if (!dayOfMonth.toString().contains(targetDigit)) {
            reset()
            return false
        }

        if (tapCount > 0 && (now - lastTapMs) > windowMs) {
            tapCount = 0
        }

        tapCount += 1
        lastTapMs = now

        if (tapCount >= requiredTaps) {
            reset()
            return true
        }
        return false
    }

    fun reset() {
        tapCount = 0
        lastTapMs = 0L
    }
}
