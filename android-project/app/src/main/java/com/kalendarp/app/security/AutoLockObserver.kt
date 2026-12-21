package com.kalendarp.app.security

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Observes ProcessLifecycleOwner AND user inactivity so that whenever KALENDAR P enters
 * the background OR remains idle inside Private Space for 2 minutes, Private Space is
 * locked automatically, active previews close, sensitive clipboard is cleared, and
 * decrypted temporary buffers are wiped.
 */
class AutoLockObserver(
    private val isAutoLockEnabled: () -> Boolean,
    private val onAutoLockTriggered: () -> Unit,
    private val inactivityTimeoutMs: Long = DEFAULT_INACTIVITY_TIMEOUT_MS
) : DefaultLifecycleObserver {

    companion object {
        const val DEFAULT_INACTIVITY_TIMEOUT_MS = 2 * 60_000L // 2 minutes
    }

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var lastActivityElapsedMs: Long = 0L

    @Volatile
    private var awaitingSystemPickerResult: Boolean = false

    private val inactivityLockRunnable: Runnable = object : Runnable {
        override fun run() {
            if (_isUnlocked.value && isAutoLockEnabled()) {
                val elapsedIdle = SystemClock.elapsedRealtime() - lastActivityElapsedMs
                if (elapsedIdle >= inactivityTimeoutMs) {
                    lockSession()
                } else {
                    val remaining = (inactivityTimeoutMs - elapsedIdle).coerceAtLeast(1_000L)
                    handler.postDelayed(this, remaining)
                }
            }
        }
    }

    fun unlockSession() {
        awaitingSystemPickerResult = false
        _isUnlocked.value = true
        lastActivityElapsedMs = SystemClock.elapsedRealtime()
        scheduleInactivityTimeout()
    }

    /**
     * Temporarily defers background lock ONLY while an explicit Android SAF or MediaStore
     * system dialog launched from an authenticated Private Space session is on screen.
     * The 2-minute inactivity timer remains active at all times.
     */
    fun markSystemPickerLaunched() {
        if (_isUnlocked.value) {
            awaitingSystemPickerResult = true
            lastActivityElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    fun clearSystemPickerState() {
        awaitingSystemPickerResult = false
        recordUserActivity()
    }

    /**
     * Called on every touch/key interaction inside MainActivity while Private Space is open.
     * Resets the 2-minute monotonic inactivity timer.
     */
    fun recordUserActivity() {
        if (!_isUnlocked.value) return
        lastActivityElapsedMs = SystemClock.elapsedRealtime()
        scheduleInactivityTimeout()
    }

    fun lockSession() {
        handler.removeCallbacks(inactivityLockRunnable)
        lastActivityElapsedMs = 0L
        awaitingSystemPickerResult = false
        if (_isUnlocked.value) {
            _isUnlocked.value = false
            onAutoLockTriggered()
        }
    }

    private fun scheduleInactivityTimeout() {
        handler.removeCallbacks(inactivityLockRunnable)
        if (_isUnlocked.value && isAutoLockEnabled()) {
            handler.postDelayed(inactivityLockRunnable, inactivityTimeoutMs)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        if (_isUnlocked.value && isAutoLockEnabled() && lastActivityElapsedMs > 0L) {
            val idle = SystemClock.elapsedRealtime() - lastActivityElapsedMs
            if (idle >= inactivityTimeoutMs) {
                lockSession()
            } else {
                scheduleInactivityTimeout()
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        if (isAutoLockEnabled() && !awaitingSystemPickerResult) {
            lockSession()
        }
    }
}
