package com.kalendarp.app

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import com.kalendarp.app.data.calendar.PublicCalendarDatabase
import com.kalendarp.app.data.vault.PrivateVaultDatabase
import com.kalendarp.app.security.AutoLockObserver
import com.kalendarp.app.security.CryptoManager
import com.kalendarp.app.security.DeviceIntegrityChecker
import com.kalendarp.app.security.DeviceIntegrityReport
import com.kalendarp.app.security.SecurityConfigStore
import com.kalendarp.app.security.SensitiveClipboardManager
import com.kalendarp.app.storage.PrivateStorageManager
import com.kalendarp.app.storage.VaultBackupManager

class KalendarPApp : Application() {

    lateinit var cryptoManager: CryptoManager
        private set

    lateinit var securityConfigStore: SecurityConfigStore
        private set

    lateinit var publicCalendarDb: PublicCalendarDatabase
        private set

    lateinit var privateVaultDb: PrivateVaultDatabase
        private set

    lateinit var privateStorageManager: PrivateStorageManager
        private set

    lateinit var vaultBackupManager: VaultBackupManager
        private set

    lateinit var sensitiveClipboardManager: SensitiveClipboardManager
        private set

    lateinit var deviceIntegrityReport: DeviceIntegrityReport
        private set

    lateinit var autoLockObserver: AutoLockObserver
        private set

    override fun onCreate() {
        super.onCreate()

        cryptoManager = CryptoManager()
        securityConfigStore = SecurityConfigStore(this, cryptoManager)
        deviceIntegrityReport = DeviceIntegrityChecker.inspect(this)
        sensitiveClipboardManager = SensitiveClipboardManager(this)

        // Strictly separated SQLite databases inside internal app sandbox:
        // private_vault.db is additionally encrypted with SQLCipher using a Keystore-wrapped key
        publicCalendarDb = PublicCalendarDatabase.create(this)
        privateVaultDb = PrivateVaultDatabase.create(this, securityConfigStore)

        privateStorageManager = PrivateStorageManager(
            context = this,
            cryptoManager = cryptoManager,
            vaultDao = privateVaultDb.vaultDao()
        )
        vaultBackupManager = VaultBackupManager(
            context = this,
            vaultDao = privateVaultDb.vaultDao(),
            storageManager = privateStorageManager
        )

        // Wipe any leftover ephemeral decrypted buffers or interrupted backup temp files
        privateStorageManager.wipeTemporaryDecryptedCache()
        vaultBackupManager.wipeStaleBackupTempFiles()

        autoLockObserver = AutoLockObserver(
            isAutoLockEnabled = { securityConfigStore.isAutoLockEnabled() },
            onAutoLockTriggered = {
                privateStorageManager.wipeTemporaryDecryptedCache()
                vaultBackupManager.wipeStaleBackupTempFiles()
                sensitiveClipboardManager.clearIfSensitive()
            }
        )

        ProcessLifecycleOwner.get().lifecycle.addObserver(autoLockObserver)
    }
}
