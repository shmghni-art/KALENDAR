package com.kalendarp.app.security

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

data class DeviceIntegrityReport(
    val isCompromised: Boolean,
    val signals: List<String>
)

/**
 * Non-blocking heuristic detector for rooted devices and unlocked bootloaders.
 * Reports transparent risk signals so KALENDAR P can display a clear security warning
 * before/inside Private Space without locking out legitimate testing environments.
 *
 * Note: User-space root checks are advisory only and cannot replace Play Integrity API
 * hardware attestation if strict enterprise enforcement is required later.
 */
object DeviceIntegrityChecker {

    private val SUSPICIOUS_SU_PATHS = listOf(
        "/system/app/Superuser.apk",
        "/sbin/su",
        "/system/bin/su",
        "/system/xbin/su",
        "/data/local/xbin/su",
        "/data/local/bin/su",
        "/system/sd/xbin/su",
        "/system/bin/failsafe/su",
        "/data/local/su",
        "/su/bin/su",
        "/sbin/magisk",
        "/system/bin/magisk",
        "/data/adb/magisk"
    )

    private val ROOT_MANAGER_PACKAGES = listOf(
        "com.topjohnwu.magisk",
        "eu.chainfire.supersu",
        "com.koushikdutta.superuser",
        "me.phh.superuser",
        "com.noshufou.android.su",
        "com.kingroot.kinguser",
        "io.github.vvb2060.magisk"
    )

    fun inspect(context: Context): DeviceIntegrityReport {
        val signals = mutableListOf<String>()

        val tags = Build.TAGS
        if (!tags.isNullOrBlank() && tags.contains("test-keys", ignoreCase = true)) {
            signals += "Binaan sistem menggunakan kunci ujian (test-keys)"
        }

        if (SUSPICIOUS_SU_PATHS.any { path -> File(path).exists() }) {
            signals += "Binari su / Magisk dikesan pada sistem fail"
        }

        if (hasRootManagerPackage(context)) {
            signals += "Aplikasi pengurus akses root dikesan pada peranti"
        }

        val verifiedBootState = readSystemProperty("ro.boot.verifiedbootstate")
        if (verifiedBootState.equals("orange", ignoreCase = true) ||
            verifiedBootState.equals("red", ignoreCase = true)
        ) {
            signals += "Bootloader terbuka atau Verified Boot tidak disahkan ($verifiedBootState)"
        }

        val flashLocked = readSystemProperty("ro.boot.flash.locked")
        if (flashLocked == "0") {
            signals += "Status bootloader tidak dikunci (ro.boot.flash.locked=0)"
        }

        val roDebuggable = readSystemProperty("ro.debuggable")
        val roSecure = readSystemProperty("ro.secure")
        if (roDebuggable == "1" && roSecure == "0") {
            signals += "Konfigurasi kernel tidak selamat (ro.debuggable=1, ro.secure=0)"
        }

        return DeviceIntegrityReport(
            isCompromised = signals.isNotEmpty(),
            signals = signals
        )
    }

    private fun hasRootManagerPackage(context: Context): Boolean {
        val pm = context.packageManager
        return ROOT_MANAGER_PACKAGES.any { pkg ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun readSystemProperty(key: String): String {
        return try {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java, String::class.java)
            (method.invoke(null, key, "") as? String).orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
    }
}
