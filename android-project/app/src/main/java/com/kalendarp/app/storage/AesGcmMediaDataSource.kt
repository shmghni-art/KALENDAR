package com.kalendarp.app.storage

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.kalendarp.app.security.CryptoManager
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.min

/**
 * Custom Media3 ExoPlayer DataSource that plays AES-256-GCM encrypted videos inside
 * KALENDAR P without writing decrypted media to public storage or MediaStore.
 *
 * Uses an app-private ephemeral buffer inside cacheDir that is securely deleted immediately
 * on close() or whenever AutoLockObserver fires.
 */
@OptIn(UnstableApi::class)
class PrivateEncryptedVideoDataSource(
    private val encryptedBlobFile: File,
    private val ephemeralCacheDir: File,
    private val cryptoManager: CryptoManager
) : BaseDataSource(/* isNetwork = */ false) {

    private var tempFile: File? = null
    private var raf: RandomAccessFile? = null
    private var bytesRemaining: Long = 0L
    private var currentUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)

        val scratch = File.createTempFile("vid_", ".tmp", ephemeralCacheDir)
        try {
            cryptoManager.decryptFileToPrivateTemp(encryptedBlobFile, scratch)
            tempFile = scratch

            val accessFile = RandomAccessFile(scratch, "r")
            raf = accessFile
            accessFile.seek(dataSpec.position)

            val fileLength = accessFile.length()
            bytesRemaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                fileLength - dataSpec.position
            } else {
                dataSpec.length
            }

            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: Exception) {
            secureDelete(scratch)
            tempFile = null
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val toRead = min(bytesRemaining, length.toLong()).toInt()
        val read = raf?.read(buffer, offset, toRead) ?: C.RESULT_END_OF_INPUT
        if (read == -1) return C.RESULT_END_OF_INPUT

        bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        try {
            raf?.close()
        } finally {
            raf = null
            tempFile?.let { secureDelete(it) }
            tempFile = null
            transferEnded()
        }
    }

    private fun secureDelete(file: File) {
        if (!file.exists()) return
        try {
            RandomAccessFile(file, "rw").use { out ->
                val len = out.length()
                val zeros = ByteArray(8192)
                var pos = 0L
                out.seek(0L)
                while (pos < len) {
                    val toWrite = min(zeros.size.toLong(), len - pos).toInt()
                    out.write(zeros, 0, toWrite)
                    pos += toWrite
                }
            }
        } catch (_: Exception) {
            // Best-effort overwrite before unlink
        } finally {
            file.delete()
        }
    }

    class Factory(
        private val encryptedBlobFile: File,
        private val ephemeralCacheDir: File,
        private val cryptoManager: CryptoManager
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return PrivateEncryptedVideoDataSource(encryptedBlobFile, ephemeralCacheDir, cryptoManager)
        }
    }
}
