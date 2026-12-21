package com.kalendarp.app.storage

import android.content.Context
import android.net.Uri
import com.kalendarp.app.data.vault.PrivateFolderEntity
import com.kalendarp.app.data.vault.PrivateVaultDao
import com.kalendarp.app.data.vault.VaultMediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupReport(
    val folderCount: Int,
    val fileCount: Int,
    val totalPlaintextBytes: Long,
    val archiveSha256Hex: String
)

/**
 * Exports and imports a single self-contained, password-protected encrypted backup archive
 * via Android Storage Access Framework (SAF) because `android:allowBackup="false"` intentionally
 * excludes Private Space from cloud/ADB backups.
 *
 * Archive wire format:
 *   [4B MAGIC "KPB1"]
 *   [4B VERSION = 1]
 *   [4B PBKDF2_ITERATIONS]
 *   [16B RANDOM SALT]
 *   [32B SHA-256 DIGEST OF PLAINTEXT ZIP]
 *   [4B CHUNK_SIZE = 65536]
 *   Repeated chunks until isFinal == true:
 *     [1B isFinal][12B RANDOM IV][4B cipherLen][ciphertext + 16B GCM tag]
 *     AAD per chunk = [4B MAGIC][4B VERSION][4B chunkIndex][1B isFinal]
 */
class VaultBackupManager(
    private val context: Context,
    private val vaultDao: PrivateVaultDao,
    private val storageManager: PrivateStorageManager
) {
    companion object {
        const val MIN_BACKUP_PASSWORD_LENGTH = 8
        private const val BACKUP_MAGIC = 0x4B504231 // "KPB1"
        private const val BACKUP_VERSION = 1
        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val PBKDF2_ITERATIONS = 200_000
        private const val MIN_ALLOWED_ITERATIONS = 100_000
        private const val MAX_ALLOWED_ITERATIONS = 1_000_000
        private const val KEY_LENGTH_BITS = 256
        private const val SALT_BYTES = 16
        private const val SHA256_BYTES = 32
        private const val IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val CHUNK_SIZE_BYTES = 64 * 1024
        private const val MAX_ZIP_ENTRIES = 10_000
        private const val MANIFEST_ENTRY_NAME = "manifest.json"
    }

    private val backupWorkDir: File = File(context.cacheDir, "vault_backup_tmp").apply {
        if (!exists()) mkdirs()
    }

    fun wipeStaleBackupTempFiles() {
        backupWorkDir.listFiles()?.forEach { file ->
            storageManager.secureDeleteFile(file)
        }
    }

    suspend fun exportEncryptedBackup(
        targetUri: Uri,
        passwordChars: CharArray
    ): Result<BackupReport> = withContext(Dispatchers.IO) {
        if (passwordChars.size < MIN_BACKUP_PASSWORD_LENGTH) {
            passwordChars.fill('\u0000')
            return@withContext Result.failure(
                IllegalArgumentException("Kata laluan sandaran mesti sekurang-kurangnya $MIN_BACKUP_PASSWORD_LENGTH aksara.")
            )
        }

        val tempZip = File(backupWorkDir, "export_${UUID.randomUUID()}.tmp")
        val salt = ByteArray(SALT_BYTES)
        var derivedKeyBytes: ByteArray? = null

        try {
            val folders = vaultDao.getAllFoldersOnce()
            val files = vaultDao.getAllFilesOnce()

            // 1. Pack manifest + decrypted file streams into an app-private temporary ZIP
            var totalBytes = 0L
            val manifest = JSONObject().apply {
                put("formatVersion", BACKUP_VERSION)
                put("exportedAtEpochMs", System.currentTimeMillis())
                put(
                    "folders",
                    JSONArray().apply {
                        for (folder in folders) {
                            put(
                                JSONObject().apply {
                                    put("id", folder.id)
                                    put("name", folder.name)
                                    put("createdAtEpochMs", folder.createdAtEpochMs)
                                }
                            )
                        }
                    }
                )
                put(
                    "files",
                    JSONArray().apply {
                        for (file in files) {
                            put(
                                JSONObject().apply {
                                    put("id", file.id)
                                    put("folderId", file.folderId ?: JSONObject.NULL)
                                    put("displayName", file.displayName)
                                    put("mimeType", file.mimeType)
                                    put("mediaType", file.mediaType)
                                    put("originalSizeBytes", file.originalSizeBytes)
                                    put("sha256Hex", file.sha256Hex)
                                    put("importedAtEpochMs", file.importedAtEpochMs)
                                    put("entryPath", "blobs/${file.id}")
                                }
                            )
                        }
                    }
                )
            }

            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempZip), CHUNK_SIZE_BYTES)).use { zipOut ->
                zipOut.putNextEntry(ZipEntry(MANIFEST_ENTRY_NAME))
                zipOut.write(manifest.toString().toByteArray(Charsets.UTF_8))
                zipOut.closeEntry()

                for (file in files) {
                    zipOut.putNextEntry(ZipEntry("blobs/${file.id}"))
                    totalBytes += storageManager.decryptBlobToStream(file, zipOut)
                    zipOut.closeEntry()
                }
            }

            // 2. Compute exact SHA-256 of the plaintext archive for dual integrity verification
            val zipSha256 = computeFileSha256(tempZip)
            val zipShaHex = zipSha256.joinToString("") { "%02x".format(it) }

            // 3. Derive password-based AES-256 key and encrypt chunk-by-chunk to user SAF URI
            val random = SecureRandom()
            random.nextBytes(salt)
            derivedKeyBytes = deriveKeyBytes(passwordChars, salt, PBKDF2_ITERATIONS)
            val secretKey: SecretKey = SecretKeySpec(derivedKeyBytes, "AES")

            val outStream = context.contentResolver.openOutputStream(targetUri)
                ?: return@withContext Result.failure(
                    IllegalStateException("Tidak dapat membuka fail destinasi SAF untuk eksport sandaran.")
                )

            outStream.use { rawOut ->
                DataOutputStream(BufferedOutputStream(rawOut, CHUNK_SIZE_BYTES)).use { dataOut ->
                    dataOut.writeInt(BACKUP_MAGIC)
                    dataOut.writeInt(BACKUP_VERSION)
                    dataOut.writeInt(PBKDF2_ITERATIONS)
                    dataOut.write(salt)
                    dataOut.write(zipSha256)
                    dataOut.writeInt(CHUNK_SIZE_BYTES)

                    BufferedInputStream(FileInputStream(tempZip), CHUNK_SIZE_BYTES).use { zipIn ->
                        val buffer = ByteArray(CHUNK_SIZE_BYTES)
                        var chunkIndex = 0
                        try {
                            while (true) {
                                val read = readFullyUpTo(zipIn, buffer)
                                if (read <= 0) {
                                    if (chunkIndex == 0) {
                                        writeBackupChunk(dataOut, secretKey, random, ByteArray(0), 0, isFinal = true)
                                    }
                                    break
                                }
                                zipIn.mark(1)
                                val next = zipIn.read()
                                val isFinal = next == -1
                                if (!isFinal) zipIn.reset()

                                val slice = if (read == buffer.size) buffer else buffer.copyOf(read)
                                try {
                                    writeBackupChunk(dataOut, secretKey, random, slice, chunkIndex, isFinal)
                                } finally {
                                    if (slice !== buffer) slice.fill(0)
                                }
                                chunkIndex++
                                if (isFinal) break
                            }
                        } finally {
                            buffer.fill(0)
                        }
                    }
                    dataOut.flush()
                }
            }

            Result.success(
                BackupReport(
                    folderCount = folders.size,
                    fileCount = files.size,
                    totalPlaintextBytes = totalBytes,
                    archiveSha256Hex = zipShaHex
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            passwordChars.fill('\u0000')
            derivedKeyBytes?.fill(0)
            salt.fill(0)
            storageManager.secureDeleteFile(tempZip)
        }
    }

    suspend fun importEncryptedBackup(
        sourceUri: Uri,
        passwordChars: CharArray
    ): Result<BackupReport> = withContext(Dispatchers.IO) {
        if (passwordChars.size < MIN_BACKUP_PASSWORD_LENGTH) {
            passwordChars.fill('\u0000')
            return@withContext Result.failure(
                IllegalArgumentException("Kata laluan sandaran tidak sah (minimum $MIN_BACKUP_PASSWORD_LENGTH aksara).")
            )
        }

        val tempZip = File(backupWorkDir, "import_${UUID.randomUUID()}.tmp")
        var derivedKeyBytes: ByteArray? = null

        try {
            val inStream = context.contentResolver.openInputStream(sourceUri)
                ?: return@withContext Result.failure(
                    IllegalStateException("Tidak dapat membuka fail sandaran yang dipilih.")
                )

            // 1. Decrypt & authenticate entire archive (GCM tag per chunk + full SHA-256) BEFORE restoring anything
            val verifiedZipShaHex: String = inStream.use { rawIn ->
                DataInputStream(BufferedInputStream(rawIn, CHUNK_SIZE_BYTES)).use { dataIn ->
                    val magic = dataIn.readInt()
                    require(magic == BACKUP_MAGIC) { "Format fail sandaran KALENDAR P tidak sah." }
                    val version = dataIn.readInt()
                    require(version == BACKUP_VERSION) { "Versi arkib sandaran tidak disokong ($version)." }
                    val iterations = dataIn.readInt()
                    require(iterations in MIN_ALLOWED_ITERATIONS..MAX_ALLOWED_ITERATIONS) {
                        "Parameter PBKDF2 sandaran di luar julat selamat."
                    }

                    val salt = ByteArray(SALT_BYTES)
                    dataIn.readFully(salt)
                    val expectedZipSha256 = ByteArray(SHA256_BYTES)
                    dataIn.readFully(expectedZipSha256)
                    val chunkSize = dataIn.readInt()
                    require(chunkSize in 1024..(1024 * 1024)) { "Saiz blok sandaran tidak sah." }

                    derivedKeyBytes = deriveKeyBytes(passwordChars, salt, iterations)
                    val secretKey: SecretKey = SecretKeySpec(derivedKeyBytes, "AES")
                    val digest = MessageDigest.getInstance("SHA-256")
                    val maxAllowedCipherLen = chunkSize + (GCM_TAG_BITS / 8)

                    BufferedOutputStream(FileOutputStream(tempZip), CHUNK_SIZE_BYTES).use { zipOut ->
                        var expectedChunkIndex = 0
                        while (true) {
                            val isFinal = dataIn.readBoolean()
                            val iv = ByteArray(IV_BYTES)
                            dataIn.readFully(iv)
                            val cipherLen = dataIn.readInt()
                            require(cipherLen in (GCM_TAG_BITS / 8)..maxAllowedCipherLen) {
                                "Panjang blok tersulit sandaran rosak atau terlalu besar."
                            }
                            val ciphertext = ByteArray(cipherLen)
                            dataIn.readFully(ciphertext)

                            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                            cipher.updateAAD(buildBackupChunkAad(expectedChunkIndex, isFinal))
                            val plaintext = cipher.doFinal(ciphertext)
                            try {
                                digest.update(plaintext)
                                zipOut.write(plaintext)
                            } finally {
                                plaintext.fill(0)
                            }
                            expectedChunkIndex++
                            if (isFinal) break
                        }
                        zipOut.flush()
                    }

                    val actualSha = digest.digest()
                    if (!MessageDigest.isEqual(actualSha, expectedZipSha256)) {
                        throw SecurityException("Pengesahan integriti SHA-256 gagal. Fail sandaran mungkin rosak atau diubah suai.")
                    }
                    actualSha.joinToString("") { "%02x".format(it) }
                }
            }

            // 2. Inspect ZIP entries safely (Zip-Slip validation) and restore into local AndroidKeyStore vault
            var restoredFolders = 0
            var restoredFiles = 0
            var restoredBytes = 0L

            ZipFile(tempZip).use { zipFile ->
                val entriesEnum = zipFile.entries()
                var entryCount = 0
                while (entriesEnum.hasMoreElements()) {
                    val entry = entriesEnum.nextElement()
                    entryCount++
                    require(entryCount <= MAX_ZIP_ENTRIES) { "Bilangan entri arkib melebihi had selamat." }
                    validateSafeZipEntryName(entry.name)
                }

                val manifestEntry = zipFile.getEntry(MANIFEST_ENTRY_NAME)
                    ?: throw IllegalStateException("Arkib sandaran tidak mengandungi manifest.json.")
                val manifestJsonText = zipFile.getInputStream(manifestEntry).use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
                val manifest = JSONObject(manifestJsonText)

                // Map old folder IDs to newly created local folder IDs to avoid collisions
                val folderIdMap = mutableMapOf<String, String>()
                val foldersArr = manifest.optJSONArray("folders") ?: JSONArray()
                for (i in 0 until foldersArr.length()) {
                    val fObj = foldersArr.getJSONObject(i)
                    val oldId = fObj.optString("id")
                    val name = fObj.optString("name", "Folder Sandaran").trim().ifBlank { "Folder Sandaran" }
                    val createdAt = fObj.optLong("createdAtEpochMs", System.currentTimeMillis())
                    val newId = UUID.randomUUID().toString()
                    vaultDao.insertFolder(
                        PrivateFolderEntity(
                            id = newId,
                            name = name,
                            createdAtEpochMs = createdAt
                        )
                    )
                    if (oldId.isNotBlank()) {
                        folderIdMap[oldId] = newId
                    }
                    restoredFolders++
                }

                val filesArr = manifest.optJSONArray("files") ?: JSONArray()
                for (i in 0 until filesArr.length()) {
                    val fileObj = filesArr.getJSONObject(i)
                    val entryPath = fileObj.optString("entryPath")
                    validateSafeZipEntryName(entryPath)
                    require(entryPath.startsWith("blobs/")) { "Laluan blok tidak sah dalam manifest: $entryPath" }

                    val blobEntry = zipFile.getEntry(entryPath) ?: continue
                    val displayName = fileObj.optString("displayName", "Fail_${System.currentTimeMillis()}")
                    val mimeType = fileObj.optString("mimeType", "application/octet-stream")
                    val mediaTypeStr = fileObj.optString("mediaType", VaultMediaType.DOCUMENT.name)
                    val mediaType = runCatching { VaultMediaType.valueOf(mediaTypeStr) }
                        .getOrDefault(VaultMediaType.DOCUMENT)
                    val oldFolderId = if (fileObj.isNull("folderId")) null else fileObj.optString("folderId")
                    val mappedFolderId = oldFolderId?.let { folderIdMap[it] }
                    val expectedFileSha = fileObj.optString("sha256Hex").ifBlank { null }

                    zipFile.getInputStream(blobEntry).use { entryStream ->
                        val imported = storageManager.importDecryptedStreamAsNewPrivateFile(
                            inputStream = entryStream,
                            displayName = displayName,
                            mimeType = mimeType,
                            mediaType = mediaType,
                            folderId = mappedFolderId,
                            expectedSha256Hex = expectedFileSha
                        ).getOrThrow()
                        restoredFiles++
                        restoredBytes += imported.originalSizeBytes
                    }
                }
            }

            Result.success(
                BackupReport(
                    folderCount = restoredFolders,
                    fileCount = restoredFiles,
                    totalPlaintextBytes = restoredBytes,
                    archiveSha256Hex = verifiedZipShaHex
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            passwordChars.fill('\u0000')
            derivedKeyBytes?.fill(0)
            storageManager.secureDeleteFile(tempZip)
        }
    }

    private fun validateSafeZipEntryName(name: String) {
        require(name.isNotBlank()) { "Nama entri ZIP kosong." }
        require(!name.startsWith("/") && !name.startsWith("\\")) { "Laluan mutlak dalam arkib disekat." }
        require(!name.contains("..") && !name.contains("\\") && !name.contains('\u0000')) {
            "Laluan entri arkib tidak selamat dikesan: $name"
        }
    }

    private fun deriveKeyBytes(passwordChars: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passwordChars, salt, iterations, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun writeBackupChunk(
        dataOut: DataOutputStream,
        key: SecretKey,
        random: SecureRandom,
        plaintext: ByteArray,
        chunkIndex: Int,
        isFinal: Boolean
    ) {
        val iv = ByteArray(IV_BYTES)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(buildBackupChunkAad(chunkIndex, isFinal))
        val ciphertext = cipher.doFinal(plaintext)

        dataOut.writeBoolean(isFinal)
        dataOut.write(iv)
        dataOut.writeInt(ciphertext.size)
        dataOut.write(ciphertext)
    }

    private fun buildBackupChunkAad(chunkIndex: Int, isFinal: Boolean): ByteArray {
        return ByteBuffer.allocate(13)
            .putInt(BACKUP_MAGIC)
            .putInt(BACKUP_VERSION)
            .putInt(chunkIndex)
            .put(if (isFinal) 1.toByte() else 0.toByte())
            .array()
    }

    private fun computeFileSha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK_SIZE_BYTES)
        BufferedInputStream(FileInputStream(file), CHUNK_SIZE_BYTES).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        buffer.fill(0)
        return digest.digest()
    }

    private fun readFullyUpTo(input: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = try {
                input.read(buffer, offset, buffer.size - offset)
            } catch (_: EOFException) {
                -1
            }
            if (read == -1) break
            offset += read
        }
        return offset
    }
}
