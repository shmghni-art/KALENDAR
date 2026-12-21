package com.kalendarp.app

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.fragment.app.FragmentActivity
import com.kalendarp.app.security.BiometricAuthManager
import com.kalendarp.app.security.SecretTriggerDetector
import com.kalendarp.app.storage.ImportMode
import com.kalendarp.app.storage.MoveDeleteOutcome
import com.kalendarp.app.ui.auth.AuthGateScreen
import com.kalendarp.app.ui.calendar.CalendarScreen
import com.kalendarp.app.ui.vault.PrivateSpaceDashboard
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AppScreenState {
    PUBLIC_CALENDAR,
    AUTH_GATE,
    PRIVATE_SPACE
}

class MainActivity : FragmentActivity() {

    private lateinit var app: KalendarPApp
    private lateinit var biometricAuthManager: BiometricAuthManager

    private var onActivityStopped: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as KalendarPApp
        biometricAuthManager = BiometricAuthManager(this)

        setContent {
            KalendarPTheme {
                Surface {
                    KalendarPRoot(
                        activity = this,
                        app = app,
                        biometricAuthManager = biometricAuthManager,
                        onSetSecureWindow = { secure -> applyFlagSecure(secure) },
                        onRegisterStopHandler = { handler -> onActivityStopped = handler }
                    )
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (::app.isInitialized) {
            app.autoLockObserver.recordUserActivity()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (::app.isInitialized) {
            app.autoLockObserver.recordUserActivity()
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        onActivityStopped?.invoke()
    }

    private fun applyFlagSecure(enabled: Boolean) {
        if (enabled) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

@Composable
private fun KalendarPRoot(
    activity: FragmentActivity,
    app: KalendarPApp,
    biometricAuthManager: BiometricAuthManager,
    onSetSecureWindow: (Boolean) -> Unit,
    onRegisterStopHandler: (() -> Unit) -> Unit
) {
    val scope = rememberCoroutineScope()
    val isUnlocked by app.autoLockObserver.isUnlocked.collectAsState()
    var screenState by remember { mutableStateOf(AppScreenState.PUBLIC_CALENDAR) }
    var pendingImportMode by remember { mutableStateOf(ImportMode.COPY_TO_PRIVATE_SPACE) }
    var pendingFolderId by remember { mutableStateOf<String?>(null) }
    var pendingBackupPassword by remember { mutableStateOf<CharArray?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val secretTrigger = remember { SecretTriggerDetector(targetDigit = '5', requiredTaps = 5) }

    fun clearPendingBackupPassword() {
        pendingBackupPassword?.fill('\u0000')
        pendingBackupPassword = null
    }

    // Immediately collapse AUTH_GATE back to public calendar when backgrounded so Private Space is never exposed
    LaunchedEffect(Unit) {
        onRegisterStopHandler {
            if (app.securityConfigStore.isAutoLockEnabled() && screenState == AppScreenState.AUTH_GATE) {
                screenState = AppScreenState.PUBLIC_CALENDAR
            }
        }
    }

    // Synchronize auto-lock (background or 2-min inactivity) back to the innocent public calendar screen
    LaunchedEffect(isUnlocked) {
        if (!isUnlocked && screenState == AppScreenState.PRIVATE_SPACE) {
            clearPendingBackupPassword()
            screenState = AppScreenState.PUBLIC_CALENDAR
        }
    }

    // Apply FLAG_SECURE strictly on sensitive screens (AuthGate & PrivateSpace)
    LaunchedEffect(screenState) {
        onSetSecureWindow(screenState != AppScreenState.PUBLIC_CALENDAR)
    }

    // Android 11+ MediaStore deletion confirmation launcher for MOVE_TO_PRIVATE_SPACE
    val deleteRequestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        app.autoLockObserver.clearSystemPickerState()
        statusMessage = if (result.resultCode == Activity.RESULT_OK) {
            "Fail berjaya disulitkan (AES-256-GCM) dan fail asal telah dipadam selepas kebenaran anda."
        } else {
            "Salinan tersulit selamat disimpan dalam Private Space. Fail asal dikekalkan dalam storan biasa."
        }
    }

    // Storage Access Framework picker for importing photos, videos, or documents
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        app.autoLockObserver.clearSystemPickerState()
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var successCount = 0
            for (uri in uris) {
                val res = app.privateStorageManager.importUri(
                    sourceUri = uri,
                    mode = pendingImportMode,
                    folderId = pendingFolderId
                )
                res.onSuccess { imported ->
                    successCount++
                    when (val del = imported.moveDeleteOutcome) {
                        is MoveDeleteOutcome.RequiresUserConfirmation -> {
                            app.autoLockObserver.markSystemPickerLaunched()
                            deleteRequestLauncher.launch(
                                IntentSenderRequest.Builder(del.deleteRequestIntent.intentSender).build()
                            )
                        }
                        is MoveDeleteOutcome.DeletedDirectly -> {
                            statusMessage = "MOVE berjaya: ${imported.entity.displayName} disulitkan & fail asal dipadam."
                        }
                        is MoveDeleteOutcome.ManualRemovalRequired -> {
                            statusMessage = del.reason
                        }
                        MoveDeleteOutcome.NotRequired -> {
                            statusMessage = "COPY berjaya: $successCount fail disulitkan ke Private Space."
                        }
                    }
                }.onFailure { err ->
                    statusMessage = "Gagal mengimport fail: ${err.message}"
                }
            }
        }
    }

    // SAF CreateDocument launcher for exporting a single password-encrypted local backup archive
    val backupExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        app.autoLockObserver.clearSystemPickerState()
        val password = pendingBackupPassword
        pendingBackupPassword = null
        if (uri == null || password == null || !isUnlocked) {
            password?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val res = app.vaultBackupManager.exportEncryptedBackup(uri, password)
            res.onSuccess { report ->
                statusMessage = "Sandaran tersulit berjaya dieksport (${report.fileCount} fail, ${report.folderCount} folder · SHA-256 ${report.archiveSha256Hex.take(10)})."
            }.onFailure { err ->
                statusMessage = "Eksport sandaran tersulit gagal: ${err.message}"
            }
        }
    }

    // SAF OpenDocument launcher for importing and verifying a password-encrypted local backup archive
    val backupImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        app.autoLockObserver.clearSystemPickerState()
        val password = pendingBackupPassword
        pendingBackupPassword = null
        if (uri == null || password == null || !isUnlocked) {
            password?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val res = app.vaultBackupManager.importEncryptedBackup(uri, password)
            res.onSuccess { report ->
                statusMessage = "Sandaran tersulit disahkan (AES-256-GCM & SHA-256) dan dipulihkan: ${report.fileCount} fail, ${report.folderCount} folder."
            }.onFailure { err ->
                statusMessage = "Import sandaran gagal (kata laluan salah atau fail rosak): ${err.message}"
            }
        }
    }

    when (screenState) {
        AppScreenState.PUBLIC_CALENDAR -> {
            CalendarScreen(
                calendarDao = app.publicCalendarDb.calendarEventDao(),
                onDayTapped = { dayOfMonth ->
                    if (secretTrigger.onDayTapped(dayOfMonth)) {
                        onSetSecureWindow(true)
                        screenState = AppScreenState.AUTH_GATE
                    }
                }
            )
        }

        AppScreenState.AUTH_GATE -> {
            AuthGateScreen(
                activity = activity,
                securityConfigStore = app.securityConfigStore,
                biometricAuthManager = biometricAuthManager,
                deviceIntegrityReport = app.deviceIntegrityReport,
                onAuthenticated = {
                    app.autoLockObserver.unlockSession()
                    screenState = AppScreenState.PRIVATE_SPACE
                },
                onCancel = {
                    screenState = AppScreenState.PUBLIC_CALENDAR
                }
            )
        }

        AppScreenState.PRIVATE_SPACE -> {
            PrivateSpaceDashboard(
                vaultDao = app.privateVaultDb.vaultDao(),
                storageManager = app.privateStorageManager,
                securityConfigStore = app.securityConfigStore,
                sensitiveClipboardManager = app.sensitiveClipboardManager,
                deviceIntegrityReport = app.deviceIntegrityReport,
                biometricAvailable = biometricAuthManager.isBiometricAvailable(),
                statusMessage = statusMessage,
                onDismissStatus = { statusMessage = null },
                onRequestImport = { mode, folderId, mimeTypes ->
                    pendingImportMode = mode
                    pendingFolderId = folderId
                    app.autoLockObserver.markSystemPickerLaunched()
                    filePickerLauncher.launch(mimeTypes)
                },
                onRequestExportBackup = { passwordChars ->
                    clearPendingBackupPassword()
                    pendingBackupPassword = passwordChars
                    app.autoLockObserver.markSystemPickerLaunched()
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                    backupExportLauncher.launch("kalendar_p_backup_${stamp}.kpvault")
                },
                onRequestImportBackup = { passwordChars ->
                    clearPendingBackupPassword()
                    pendingBackupPassword = passwordChars
                    app.autoLockObserver.markSystemPickerLaunched()
                    backupImportLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                },
                onLockNow = {
                    clearPendingBackupPassword()
                    app.autoLockObserver.lockSession()
                    screenState = AppScreenState.PUBLIC_CALENDAR
                }
            )
        }
    }
}

@Composable
private fun KalendarPTheme(content: @Composable () -> Unit) {
    val scheme = lightColorScheme(
        primary = Color(0xFF1E3A5F),
        onPrimary = Color.White,
        surface = Color(0xFFF8F9FA),
        onSurface = Color(0xFF111827),
        surfaceVariant = Color(0xFFEFF2F6),
        onSurfaceVariant = Color(0xFF4B5563)
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
