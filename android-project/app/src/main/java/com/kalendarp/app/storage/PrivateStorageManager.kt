package com.kalendarp.app.storage

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.kalendarp.app.data.vault.PrivateFileEntity
import com.kalendarp.app.data.vault.PrivateFolderEntity
import com.kalendarp.app.data.vault.PrivateVaultDao
import com.kalendarp.app.data.vault.VaultMediaType
import com.kalendarp.app.security.CryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

enum class ImportMode {
    COPY_TO_PRIVATE_SPACE,
    MOVE_TO_PRIVATE_SPACE
}

sealed class MoveDeleteOutcome {
    data object NotRequired : MoveDeleteOutcome()
    data object DeletedDirectly : MoveDeleteOutcome()
    data class RequiresUserConfirmation(val deleteRequestIntent: PendingIntent) : MoveDeleteOutcome()
    data class ManualRemovalRequired(val reason: String) : MoveDeleteOutcome()
}

data class ImportResult(
    val entity: PrivateFileEntity,
    val verifiedIntegrity: Boolean,
    val moveDeleteOutcome: MoveDeleteOutcome
)

/**
 * Manages KALENDAR P's strictly isolated internal app-private storage:
 * - Writes ONLY to context.filesDir/vault_blobs/<uuid>.enc
 * - Drops a .nomedia marker as defense-in-depth
 * - NEVER writes to DCIM, Pictures, Movies, Documents, or registers in MediaStore
 * - For MOVE_TO_PRIVATE_SPACE: encrypts, verifies GCM authentication tags + SHA-256 digest first,
 *   and ONLY THEN requests Android deletion permission for the original file.
 */
class PrivateStorageManager(
    private val context: Context,
    private val cryptoManager: CryptoManager,
    private val vaultDao: PrivateVaultDao
) {
    private val vaultDir: File = File(context.filesDir, "vault_blobs").apply {
        if (!exists()) mkdirs()
        val noMedia = File(this, ".nomedia")
        if (!noMedia.exists()) noMedia.createNewFile()
    }

    private val tempViewDir: File = File(context.cacheDir, "vault_ephemeral_view").apply {
        if (!exists()) mkdirs()
    }

    private fun resolveConfinedBlob(blobName: String): File {
        require(!blobName.contains('/') && !blobName.contains('\\') && !blobName.contains("..")) {
            "Nama blok fail tersulit tidak sah."
        }
        val candidate = File(vaultDir, blobName).canonicalFile
        val baseDir = vaultDir.canonicalFile
        if (candidate.parentFile != baseDir) {
            throw SecurityException("Akses fail di luar direktori sandbox Private Space disekat.")
        }
        return candidate
    }

    private fun resolveConfinedTemp(id: String): File {
        val safeId = id.replace(Regex("[^a-zA-Z0-9_-]"), "")
        require(safeId.isNotEmpty()) { "ID sementara tidak sah." }
        val candidate = File(tempViewDir, "tmp_$safeId").canonicalFile
        val baseDir = tempViewDir.canonicalFile
        if (candidate.parentFile != baseDir) {
            throw SecurityException("Akses fail sementara di luar cache aplikasi disekat.")
        }
        return candidate
    }

    suspend fun importUri(
        sourceUri: Uri,
        mode: ImportMode,
        folderId: String? = null
    ): Result<ImportResult> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val displayName = queryDisplayName(resolver, sourceUri) ?: "Fail_${System.currentTimeMillis()}"
        val mimeType = resolver.getType(sourceUri) ?: "application/octet-stream"
        val mediaType = classifyMediaType(mimeType, displayName)

        val fileId = UUID.randomUUID().toString()
        val blobName = "${UUID.randomUUID()}.enc"
        val destinationFile = File(vaultDir, blobName)

        try {
            val report = resolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(destinationFile).use { output ->
                    cryptoManager.encryptStream(input, output)
                }
            } ?: return@withContext Result.failure(
                IllegalStateException("Tidak dapat membaca fail asal daripada pembekal storan.")
            )

            // Mandatory integrity verification: decrypt-verify GCM tags + exact SHA-256 digest
            val verified = cryptoManager.verifyEncryptedFileIntegrity(
                encryptedFile = destinationFile,
                expectedPlaintextBytes = report.plaintextBytes,
                expectedSha256Hex = report.sha256Hex
            )

            if (!verified) {
                destinationFile.delete()
                return@withContext Result.failure(
                    SecurityException("Pengesahan integriti penyulitan AES-256-GCM gagal. Fail asal tidak disentuh.")
                )
            }

            val entity = PrivateFileEntity(
                id = fileId,
                folderId = folderId,
                displayName = displayName,
                mimeType = mimeType,
                mediaType = mediaType.name,
                encryptedBlobName = blobName,
                originalSizeBytes = report.plaintextBytes,
                sha256Hex = report.sha256Hex,
                importedAtEpochMs = System.currentTimeMillis()
            )
            vaultDao.insertFile(entity)

            val deleteOutcome = when (mode) {
                ImportMode.COPY_TO_PRIVATE_SPACE -> MoveDeleteOutcome.NotRequired
                ImportMode.MOVE_TO_PRIVATE_SPACE -> attemptOriginalDeletionAfterVerification(resolver, sourceUri)
            }

            Result.success(
                ImportResult(
                    entity = entity,
                    verifiedIntegrity = true,
                    moveDeleteOutcome = deleteOutcome
                )
            )
        } catch (e: Exception) {
            if (destinationFile.exists()) {
                destinationFile.delete()
            }
            Result.failure(e)
        }
    }

    /**
     * Deletes the original file ONLY after encrypted copy verification succeeds.
     * Respects Android Scoped Storage by using MediaStore.createDeleteRequest on API 30+
     * or DocumentsContract.deleteDocument for SAF URIs with write grants.
     */
    private fun attemptOriginalDeletionAfterVerification(
        resolver: ContentResolver,
        sourceUri: Uri
    ): MoveDeleteOutcome {
        // 1. If MediaStore URI on Android 11+, request explicit OS user confirmation dialog
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isMediaStoreUri(sourceUri)) {
            return try {
                val pendingIntent = MediaStore.createDeleteRequest(resolver, listOf(sourceUri))
                MoveDeleteOutcome.RequiresUserConfirmation(pendingIntent)
            } catch (_: Exception) {
                MoveDeleteOutcome.ManualRemovalRequired(
                    "Salinan tersulit berjaya disahkan. Sila padam fail asal secara manual dalam Gallery/File Manager."
                )
            }
        }

        // 2. If SAF document URI supports deletion
        if (DocumentsContract.isDocumentUri(context, sourceUri)) {
            return try {
                val deleted = DocumentsContract.deleteDocument(resolver, sourceUri)
                if (deleted) {
                    MoveDeleteOutcome.DeletedDirectly
                } else {
                    MoveDeleteOutcome.ManualRemovalRequired(
                        "Pembekal fail tidak membenarkan pemadaman automatik. Salinan tersulit selamat dalam Private Space."
                    )
                }
            } catch (_: SecurityException) {
                MoveDeleteOutcome.ManualRemovalRequired(
                    "Kebenaran pemadaman Android tidak diberikan oleh pembekal fail. Salinan tersulit selamat disimpan."
                )
            }
        }

        return MoveDeleteOutcome.ManualRemovalRequired(
            "Salinan tersulit disahkan selamat. Sila padam fail asal dalam storan biasa jika dikehendaki."
        )
    }

    suspend fun decryptToMemory(entity: PrivateFileEntity): Result<ByteArray> = withContext(Dispatchers.IO) {
        val blob = resolveConfinedBlob(entity.encryptedBlobName)
        if (!blob.exists()) {
            return@withContext Result.failure(IllegalStateException("Blok fail tersulit tidak dijumpai."))
        }
        try {
            Result.success(cryptoManager.decryptFileToByteArray(blob))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Prepares an app-private ephemeral cache file solely for in-app seekable viewers (e.g. PdfRenderer),
     * automatically wiped on viewer close and on background auto-lock. Never stored in public storage.
     */
    suspend fun decryptToEphemeralAppCache(entity: PrivateFileEntity): Result<File> = withContext(Dispatchers.IO) {
        val blob = resolveConfinedBlob(entity.encryptedBlobName)
        if (!blob.exists()) {
            return@withContext Result.failure(IllegalStateException("Blok fail tersulit tidak dijumpai."))
        }
        val ephemeral = resolveConfinedTemp(entity.id)
        try {
            cryptoManager.decryptFileToPrivateTemp(blob, ephemeral)
            Result.success(ephemeral)
        } catch (e: Exception) {
            if (ephemeral.exists()) ephemeral.delete()
            Result.failure(e)
        }
    }

    fun getEncryptedBlobFile(entity: PrivateFileEntity): File =
        resolveConfinedBlob(entity.encryptedBlobName)

    /**
     * Streams decrypted plaintext of an existing vault item into [outputStream] without
     * loading large media files into memory (used by encrypted SAF backup export).
     */
    suspend fun decryptBlobToStream(
        entity: PrivateFileEntity,
        outputStream: java.io.OutputStream
    ): Long = withContext(Dispatchers.IO) {
        val blob = resolveConfinedBlob(entity.encryptedBlobName)
        if (!blob.exists()) {
            throw IllegalStateException("Blok fail tersulit tidak dijumpai untuk ${entity.displayName}.")
        }
        java.io.FileInputStream(blob).use { input ->
            cryptoManager.decryptStream(input, outputStream)
        }
    }

    /**
     * Re-encrypts a decrypted stream (e.g., from a verified encrypted SAF backup archive)
     * into the local device's AndroidKeyStore-backed vault storage, verifying GCM tags and SHA-256.
     */
    suspend fun importDecryptedStreamAsNewPrivateFile(
        inputStream: java.io.InputStream,
        displayName: String,
        mimeType: String,
        mediaType: VaultMediaType,
        folderId: String?,
        expectedSha256Hex: String? = null
    ): Result<PrivateFileEntity> = withContext(Dispatchers.IO) {
        val safeName = displayName.replace(Regex("[/\\\\\\u0000]"), "_").ifBlank {
            "Fail_${System.currentTimeMillis()}"
        }
        val fileId = UUID.randomUUID().toString()
        val blobName = "${UUID.randomUUID()}.enc"
        val destinationFile = resolveConfinedBlob(blobName)

        try {
            val report = FileOutputStream(destinationFile).use { output ->
                cryptoManager.encryptStream(inputStream, output)
            }

            if (expectedSha256Hex != null && !report.sha256Hex.equals(expectedSha256Hex, ignoreCase = true)) {
                destinationFile.delete()
                return@withContext Result.failure(
                    SecurityException("Integriti SHA-256 fail '$safeName' dalam sandaran tidak sepadan.")
                )
            }

            val verified = cryptoManager.verifyEncryptedFileIntegrity(
                encryptedFile = destinationFile,
                expectedPlaintextBytes = report.plaintextBytes,
                expectedSha256Hex = report.sha256Hex
            )
            if (!verified) {
                destinationFile.delete()
                return@withContext Result.failure(
                    SecurityException("Pengesahan penyulitan semula AES-256-GCM gagal bagi '$safeName'.")
                )
            }

            val entity = PrivateFileEntity(
                id = fileId,
                folderId = folderId,
                displayName = safeName,
                mimeType = mimeType.ifBlank { "application/octet-stream" },
                mediaType = mediaType.name,
                encryptedBlobName = blobName,
                originalSizeBytes = report.plaintextBytes,
                sha256Hex = report.sha256Hex,
                importedAtEpochMs = System.currentTimeMillis()
            )
            vaultDao.insertFile(entity)
            Result.success(entity)
        } catch (e: Exception) {
            if (destinationFile.exists()) destinationFile.delete()
            Result.failure(e)
        }
    }

    suspend fun deletePrivateFile(entity: PrivateFileEntity) = withContext(Dispatchers.IO) {
        val blob = resolveConfinedBlob(entity.encryptedBlobName)
        if (blob.exists()) {
            blob.delete()
        }
        vaultDao.deleteFile(entity)
    }

    suspend fun createFolder(name: String): PrivateFolderEntity = withContext(Dispatchers.IO) {
        val folder = PrivateFolderEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            createdAtEpochMs = System.currentTimeMillis()
        )
        vaultDao.insertFolder(folder)
        folder
    }

    fun wipeTemporaryDecryptedCache() {
        tempViewDir.listFiles()?.forEach { file ->
            secureDeleteFile(file)
        }
    }

    fun secureDeleteFile(file: File) {
        if (!file.exists()) return
        try {
            if (file.isFile) {
                val len = file.length()
                if (len > 0L) {
                    java.io.RandomAccessFile(file, "rw").use { raf ->
                        val zeros = ByteArray(16 * 1024)
                        var remaining = len
                        raf.seek(0)
                        while (remaining > 0L) {
                            val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
                            raf.write(zeros, 0, toWrite)
                            remaining -= toWrite
                        }
                        raf.fd.sync()
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to standard delete
        } finally {
            file.delete()
        }
    }

    private fun isMediaStoreUri(uri: Uri): Boolean =
        uri.authority == MediaStore.AUTHORITY

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return null
    }

    private fun classifyMediaType(mimeType: String, fileName: String): VaultMediaType {
        val lowerMime = mimeType.lowercase()
        val lowerName = fileName.lowercase()
        return when {
            lowerMime.startsWith("image/") ||
                lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ||
                lowerName.endsWith(".png") || lowerName.endsWith(".webp") -> VaultMediaType.IMAGE
            lowerMime.startsWith("video/") ||
                lowerName.endsWith(".mp4") || lowerName.endsWith(".mkv") ||
                lowerName.endsWith(".mov") || lowerName.endsWith(".webm") -> VaultMediaType.VIDEO
            else -> VaultMediaType.DOCUMENT
        }
    }
}
