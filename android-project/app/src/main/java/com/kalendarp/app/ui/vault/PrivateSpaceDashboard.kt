package com.kalendarp.app.ui.vault

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kalendarp.app.data.vault.PrivateFileEntity
import com.kalendarp.app.data.vault.PrivateVaultDao
import com.kalendarp.app.data.vault.VaultMediaType
import com.kalendarp.app.security.DeviceIntegrityReport
import com.kalendarp.app.security.PinHasher
import com.kalendarp.app.security.SecurityConfigStore
import com.kalendarp.app.security.SensitiveClipboardManager
import com.kalendarp.app.storage.ImportMode
import com.kalendarp.app.storage.PrivateStorageManager
import com.kalendarp.app.storage.VaultBackupManager
import kotlinx.coroutines.launch

private enum class VaultTab(val label: String) {
    PHOTOS("Gambar"),
    VIDEOS("Video"),
    DOCUMENTS("Dokumen"),
    FOLDERS("Folder"),
    SETTINGS("Tetapan")
}

private enum class BackupDialogMode {
    EXPORT,
    IMPORT
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateSpaceDashboard(
    vaultDao: PrivateVaultDao,
    storageManager: PrivateStorageManager,
    securityConfigStore: SecurityConfigStore,
    sensitiveClipboardManager: SensitiveClipboardManager,
    deviceIntegrityReport: DeviceIntegrityReport,
    biometricAvailable: Boolean,
    statusMessage: String?,
    onDismissStatus: () -> Unit,
    onRequestImport: (ImportMode, String?, Array<String>) -> Unit,
    onRequestExportBackup: (CharArray) -> Unit,
    onRequestImportBackup: (CharArray) -> Unit,
    onLockNow: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(VaultTab.PHOTOS) }
    var selectedFolderId by remember { mutableStateOf<String?>(null) }
    var previewFile by remember { mutableStateOf<PrivateFileEntity?>(null) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var backupDialogMode by remember { mutableStateOf<BackupDialogMode?>(null) }
    var localNotice by remember { mutableStateOf<String?>(null) }
    var dismissRootWarning by remember { mutableStateOf(false) }
    var dismissPinUpgradeBanner by remember { mutableStateOf(false) }
    var pinUpgradeRecommended by remember { mutableStateOf(securityConfigStore.isPinUpgradeRecommended()) }

    val allFiles by vaultDao.observeAllFiles().collectAsState(initial = emptyList())
    val folders by vaultDao.observeFolders().collectAsState(initial = emptyList())

    val filteredFiles = remember(allFiles, activeTab, selectedFolderId) {
        when (activeTab) {
            VaultTab.PHOTOS -> allFiles.filter { it.mediaType == VaultMediaType.IMAGE.name }
            VaultTab.VIDEOS -> allFiles.filter { it.mediaType == VaultMediaType.VIDEO.name }
            VaultTab.DOCUMENTS -> allFiles.filter { it.mediaType == VaultMediaType.DOCUMENT.name }
            VaultTab.FOLDERS -> if (selectedFolderId != null) {
                allFiles.filter { it.folderId == selectedFolderId }
            } else {
                emptyList()
            }
            VaultTab.SETTINGS -> emptyList()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Private Space", fontWeight = FontWeight.Bold)
                        Text(
                            text = "AES-256-GCM · SQLCipher · Auto-Lock 2m",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onLockNow) {
                        Icon(Icons.Default.Lock, contentDescription = "Kunci Private Space")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activeTab == VaultTab.PHOTOS,
                    onClick = { activeTab = VaultTab.PHOTOS; selectedFolderId = null },
                    icon = { Icon(Icons.Default.Image, null) },
                    label = { Text(VaultTab.PHOTOS.label) }
                )
                NavigationBarItem(
                    selected = activeTab == VaultTab.VIDEOS,
                    onClick = { activeTab = VaultTab.VIDEOS; selectedFolderId = null },
                    icon = { Icon(Icons.Default.VideoLibrary, null) },
                    label = { Text(VaultTab.VIDEOS.label) }
                )
                NavigationBarItem(
                    selected = activeTab == VaultTab.DOCUMENTS,
                    onClick = { activeTab = VaultTab.DOCUMENTS; selectedFolderId = null },
                    icon = { Icon(Icons.Default.Description, null) },
                    label = { Text(VaultTab.DOCUMENTS.label) }
                )
                NavigationBarItem(
                    selected = activeTab == VaultTab.FOLDERS,
                    onClick = { activeTab = VaultTab.FOLDERS },
                    icon = { Icon(Icons.Default.Folder, null) },
                    label = { Text(VaultTab.FOLDERS.label) }
                )
                NavigationBarItem(
                    selected = activeTab == VaultTab.SETTINGS,
                    onClick = { activeTab = VaultTab.SETTINGS; selectedFolderId = null },
                    icon = { Icon(Icons.Default.Settings, null) },
                    label = { Text(VaultTab.SETTINGS.label) }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            if (deviceIntegrityReport.isCompromised && !dismissRootWarning) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFFFF4E5))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = null,
                        tint = Color(0xFFB45309)
                    )
                    Text(
                        text = "Amaran Root/Bootloader: ${deviceIntegrityReport.signals.joinToString("; ")}.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF78350F)
                    )
                    TextButton(onClick = { dismissRootWarning = true }) { Text("Faham") }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (pinUpgradeRecommended && !dismissPinUpgradeBanner) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFE0F2FE))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Saranan Keselamatan: Anda masih menggunakan PIN 4-5 digit lama. Sila naik taraf ke 6-8 digit dalam Tetapan.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF0C4A6E)
                    )
                    TextButton(onClick = { activeTab = VaultTab.SETTINGS }) { Text("Naik Taraf") }
                    TextButton(onClick = { dismissPinUpgradeBanner = true }) { Text("Nanti") }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            val activeNotice = statusMessage ?: localNotice
            if (activeNotice != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeNotice,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(onClick = {
                        if (statusMessage != null) onDismissStatus() else localNotice = null
                    }) { Text("Tutup") }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (activeTab in listOf(VaultTab.PHOTOS, VaultTab.VIDEOS, VaultTab.DOCUMENTS)) {
                val mimeFilter = when (activeTab) {
                    VaultTab.PHOTOS -> arrayOf("image/*")
                    VaultTab.VIDEOS -> arrayOf("video/*")
                    else -> arrayOf("application/pdf", "text/*", "application/*")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = { onRequestImport(ImportMode.COPY_TO_PRIVATE_SPACE, selectedFolderId, mimeFilter) }
                    ) {
                        Text("COPY TO PRIVATE SPACE")
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = { onRequestImport(ImportMode.MOVE_TO_PRIVATE_SPACE, selectedFolderId, mimeFilter) }
                    ) {
                        Text("MOVE TO PRIVATE SPACE")
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            when (activeTab) {
                VaultTab.PHOTOS, VaultTab.VIDEOS, VaultTab.DOCUMENTS -> {
                    if (filteredFiles.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Tiada fail tersulit dalam bahagian ini. Pilih COPY atau MOVE untuk mengimport.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(filteredFiles, key = { it.id }) { file ->
                                VaultFileRow(
                                    file = file,
                                    onOpen = { previewFile = file },
                                    onCopyHash = {
                                        sensitiveClipboardManager.copySensitiveText(
                                            label = "SHA-256 ${file.displayName}",
                                            text = file.sha256Hex
                                        )
                                        localNotice = "Cap jari SHA-256 disalin dengan mod sensitif. Papan klip akan dikosongkan automatik selepas 60 saat."
                                    },
                                    onDelete = {
                                        scope.launch { storageManager.deletePrivateFile(file) }
                                    }
                                )
                            }
                        }
                    }
                }

                VaultTab.FOLDERS -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Folder Peribadi", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = { showCreateFolderDialog = true }) {
                            Text("+ Folder Baru")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(folders, key = { it.id }) { folder ->
                            val count = allFiles.count { it.folderId == folder.id }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { selectedFolderId = folder.id }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Folder, contentDescription = null)
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 12.dp)
                                ) {
                                    Text(folder.name, fontWeight = FontWeight.Medium)
                                    Text(
                                        "$count fail tersulit",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = {
                                    scope.launch { vaultDao.deleteFolder(folder) }
                                }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Padam folder")
                                }
                            }
                        }
                    }
                }

                VaultTab.SETTINGS -> {
                    SecuritySettingsPane(
                        securityConfigStore = securityConfigStore,
                        biometricAvailable = biometricAvailable,
                        onPinUpgraded = {
                            pinUpgradeRecommended = securityConfigStore.isPinUpgradeRecommended()
                        },
                        onOpenExportBackup = { backupDialogMode = BackupDialogMode.EXPORT },
                        onOpenImportBackup = { backupDialogMode = BackupDialogMode.IMPORT }
                    )
                }
            }
        }
    }

    if (previewFile != null) {
        EncryptedFilePreviewDialog(
            file = previewFile!!,
            storageManager = storageManager,
            onDismiss = { previewFile = null }
        )
    }

    if (backupDialogMode != null) {
        BackupPasswordDialog(
            mode = backupDialogMode!!,
            onConfirm = { passwordChars ->
                val mode = backupDialogMode!!
                backupDialogMode = null
                if (mode == BackupDialogMode.EXPORT) {
                    onRequestExportBackup(passwordChars)
                } else {
                    onRequestImportBackup(passwordChars)
                }
            },
            onDismiss = { backupDialogMode = null }
        )
    }

    if (showCreateFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("Cipta Folder Peribadi") },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Nama folder") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = folderName.isNotBlank(),
                    onClick = {
                        scope.launch {
                            storageManager.createFolder(folderName)
                            showCreateFolderDialog = false
                        }
                    }
                ) { Text("Cipta") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun VaultFileRow(
    file: PrivateFileEntity,
    onOpen: () -> Unit,
    onCopyHash: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onOpen)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(file.displayName, fontWeight = FontWeight.Medium)
            Text(
                text = "${formatBytes(file.originalSizeBytes)} · AES-256-GCM · SHA256 ${file.sha256Hex.take(10)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onCopyHash) {
            Icon(Icons.Default.ContentCopy, contentDescription = "Salin SHA-256 (auto-padam 60s)")
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Default.DeleteOutline, contentDescription = "Padam fail")
        }
    }
}

@Composable
private fun BackupPasswordDialog(
    mode: BackupDialogMode,
    onConfirm: (CharArray) -> Unit,
    onDismiss: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (mode == BackupDialogMode.EXPORT) {
                    "Eksport Sandaran Tersulit (SAF)"
                } else {
                    "Import Sandaran Tersulit (SAF)"
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (mode == BackupDialogMode.EXPORT) {
                        "Tetapkan kata laluan berasingan (min ${VaultBackupManager.MIN_BACKUP_PASSWORD_LENGTH} aksara) untuk menyulitkan arkib tunggal AES-256-GCM + SHA-256."
                    } else {
                        "Masukkan kata laluan arkib sandaran. Integriti AES-256-GCM dan SHA-256 akan disahkan sepenuhnya sebelum pemulihan."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; error = null },
                    label = { Text("Kata laluan sandaran") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (mode == BackupDialogMode.EXPORT) {
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it; error = null },
                        label = { Text("Sahkan kata laluan sandaran") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (error != null) {
                    Text(
                        text = error!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (password.length < VaultBackupManager.MIN_BACKUP_PASSWORD_LENGTH) {
                        error = "Kata laluan mesti sekurang-kurangnya ${VaultBackupManager.MIN_BACKUP_PASSWORD_LENGTH} aksara."
                    } else if (mode == BackupDialogMode.EXPORT && password != confirmPassword) {
                        error = "Kata laluan pengesahan tidak sepadan."
                    } else {
                        onConfirm(password.toCharArray())
                    }
                }
            ) {
                Text(if (mode == BackupDialogMode.EXPORT) "Pilih Lokasi Simpan" else "Pilih Fail Sandaran")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}

@Composable
private fun EncryptedFilePreviewDialog(
    file: PrivateFileEntity,
    storageManager: PrivateStorageManager,
    onDismiss: () -> Unit
) {
    var decryptedBytes by remember(file.id) { mutableStateOf<ByteArray?>(null) }
    var error by remember(file.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(file.id) {
        if (file.mediaType == VaultMediaType.IMAGE.name) {
            storageManager.decryptToMemory(file)
                .onSuccess { decryptedBytes = it }
                .onFailure { error = it.message }
        }
    }

    DisposableEffect(file.id) {
        onDispose {
            decryptedBytes?.fill(0)
            decryptedBytes = null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(file.displayName) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (file.mediaType == VaultMediaType.IMAGE.name && decryptedBytes != null) {
                    val bitmap = remember(decryptedBytes) {
                        BitmapFactory.decodeByteArray(decryptedBytes, 0, decryptedBytes!!.size)
                    }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = file.displayName,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                    }
                } else if (error != null) {
                    Text(error!!, color = MaterialTheme.colorScheme.error)
                } else {
                    Text("Fail disulitkan menggunakan AES-256-GCM dalam storan peribadi aplikasi (filesDir/vault_blobs/${file.encryptedBlobName}).")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        }
    )
}

@Composable
private fun SecuritySettingsPane(
    securityConfigStore: SecurityConfigStore,
    biometricAvailable: Boolean,
    onPinUpgraded: () -> Unit,
    onOpenExportBackup: () -> Unit,
    onOpenImportBackup: () -> Unit
) {
    var biometricEnabled by remember { mutableStateOf(securityConfigStore.isBiometricEnabled()) }
    var requirePinAfterBio by remember { mutableStateOf(securityConfigStore.isPinRequiredAfterBiometric()) }
    var autoLock by remember { mutableStateOf(securityConfigStore.isAutoLockEnabled()) }
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmNewPin by remember { mutableStateOf("") }
    var pinChangeMessage by remember { mutableStateOf<String?>(null) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Konfigurasi Keselamatan", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Pengesahan Cap Jari (BiometricPrompt)", fontWeight = FontWeight.Medium)
                    Text(
                        if (biometricAvailable) "Perkakasan biometrik tersedia." else "Tiada biometrik didaftarkan pada peranti.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = biometricEnabled && biometricAvailable,
                    enabled = biometricAvailable,
                    onCheckedChange = {
                        biometricEnabled = it
                        securityConfigStore.setBiometricEnabled(it)
                    }
                )
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Wajibkan PIN selepas Cap Jari", fontWeight = FontWeight.Medium)
                    Text(
                        "Pengesahan dua faktor (Biometrik + PIN).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = requirePinAfterBio,
                    onCheckedChange = {
                        requirePinAfterBio = it
                        securityConfigStore.setPinRequiredAfterBiometric(it)
                    }
                )
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Lock (Latar Belakang & 2 Minit Tidak Aktif)", fontWeight = FontWeight.Medium)
                    Text(
                        "Kunci serta-merta apabila keluar aplikasi atau selepas 2 minit tanpa sentuhan, padam cache sementara & papan klip sensitif.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoLock,
                    onCheckedChange = {
                        autoLock = it
                        securityConfigStore.setAutoLockEnabled(it)
                    }
                )
            }
        }
        item { HorizontalDivider() }
        item {
            Text("Sandaran Tersulit Tempatan (SAF)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Kerana allowBackup=\"false\" aktif, anda boleh mengeksport atau memulihkan arkib tunggal tersulit AES-256-GCM + SHA-256 yang dilindungi kata laluan berasingan melalui Storage Access Framework.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    onClick = onOpenExportBackup
                ) {
                    Text("Eksport Sandaran")
                }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = onOpenImportBackup
                ) {
                    Text("Import Sandaran")
                }
            }
        }
        item { HorizontalDivider() }
        item {
            Text("Tukar PIN Keselamatan", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = currentPin,
                onValueChange = { if (it.all(Char::isDigit) && it.length <= PinHasher.MAX_PIN_LENGTH) currentPin = it },
                label = { Text("PIN Semasa") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = newPin,
                onValueChange = { if (it.all(Char::isDigit) && it.length <= PinHasher.MAX_PIN_LENGTH) newPin = it },
                label = { Text("PIN Baharu (6-8 digit)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = confirmNewPin,
                onValueChange = { if (it.all(Char::isDigit) && it.length <= PinHasher.MAX_PIN_LENGTH) confirmNewPin = it },
                label = { Text("Sahkan PIN Baharu") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (pinChangeMessage != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(pinChangeMessage!!, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val curChars = currentPin.toCharArray()
                    val validCurrent = securityConfigStore.verifyPin(curChars)
                    curChars.fill('\u0000')
                    when {
                        !validCurrent -> pinChangeMessage = "PIN semasa tidak sah."
                        newPin.length < PinHasher.MIN_NEW_PIN_LENGTH -> pinChangeMessage =
                            "PIN baharu mesti antara ${PinHasher.MIN_NEW_PIN_LENGTH} hingga ${PinHasher.MAX_PIN_LENGTH} digit."
                        newPin != confirmNewPin -> pinChangeMessage = "PIN pengesahan tidak sepadan."
                        else -> {
                            val newChars = newPin.toCharArray()
                            securityConfigStore.savePin(newChars)
                            newChars.fill('\u0000')
                            currentPin = ""
                            newPin = ""
                            confirmNewPin = ""
                            onPinUpgraded()
                            pinChangeMessage = "PIN keselamatan 6-8 digit berjaya dikemas kini dengan hash PBKDF2-SHA256 baharu."
                        }
                    }
                }
            ) {
                Text("Kemas Kini PIN")
            }
        }
        item { HorizontalDivider() }
        item {
            Text("Had Teknikal Android (Telus)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "KALENDAR P ialah aplikasi ruang pengguna (user-space) standard Android. Pengasingan dilakukan menggunakan Android Application Sandbox (filesDir), AES-256-GCM, Android Keystore, SQLCipher (penyulitan metadata private_vault.db), FLAG_SECURE, dan pemasa auto-lock 2 minit. Aplikasi biasa TIDAK mempunyai keistimewaan sistem OEM/OS seperti Samsung Knox Secure Folder atau Android 15 system Private Space, maka ia tidak boleh mencipta profil Android kedua, mengasingkan aplikasi pihak ketiga lain, atau mengunci aplikasi lain secara sistem.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    return "%.2f MB".format(kb / 1024.0)
}
