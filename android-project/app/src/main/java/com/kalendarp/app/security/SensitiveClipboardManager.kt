package com.kalendarp.app.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.security.MessageDigest

/**
 * Copies sensitive text from Private Space with Android 13+ EXTRA_IS_SENSITIVE flag
 * (hiding content from the system clipboard preview overlay) and schedules automatic
 * clipboard clearing after 60 seconds or immediately upon Private Space auto-lock.
 */
class SensitiveClipboardManager(context: Context) {

    companion object {
        const val DEFAULT_CLEAR_DELAY_MS = 60_000L
    }

    private val clipboardManager =
        context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastSensitiveDigest: ByteArray? = null

    private val clearRunnable = Runnable {
        clearIfSensitive()
    }

    fun copySensitiveText(
        label: String,
        text: String,
        autoClearDelayMs: Long = DEFAULT_CLEAR_DELAY_MS
    ) {
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboardManager.setPrimaryClip(clip)
        lastSensitiveDigest = sha256(text)

        handler.removeCallbacks(clearRunnable)
        handler.postDelayed(clearRunnable, autoClearDelayMs)
    }

    /**
     * Clears the clipboard if it still contains the sensitive text copied from Private Space.
     * Safe to invoke repeatedly (e.g., on 60s timeout or immediately when locking Private Space).
     */
    fun clearIfSensitive() {
        handler.removeCallbacks(clearRunnable)
        val expectedDigest = lastSensitiveDigest ?: return
        lastSensitiveDigest = null

        try {
            val currentClip = clipboardManager.primaryClip
            val currentText = if (currentClip != null && currentClip.itemCount > 0) {
                currentClip.getItemAt(0).text?.toString()
            } else {
                null
            }

            // Clear if the clipboard still holds our sensitive text (or if text couldn't be read in background)
            val stillMatches = currentText == null || MessageDigest.isEqual(sha256(currentText), expectedDigest)
            if (stillMatches) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboardManager.clearPrimaryClip()
                } else {
                    clipboardManager.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        } catch (_: Exception) {
            // Best-effort clear when process loses clipboard focus on newer Android versions
        }
    }

    private fun sha256(value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        return try {
            MessageDigest.getInstance("SHA-256").digest(bytes)
        } finally {
            bytes.fill(0)
        }
    }
}
