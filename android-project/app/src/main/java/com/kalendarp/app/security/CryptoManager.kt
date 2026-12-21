package com.kalendarp.app.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-256-GCM cryptographic manager.
 *
 * - Generates and stores a non-exportable 256-bit AES key inside AndroidKeyStore.
 * - Supports single-shot AES-256-GCM for small payloads (config/thumbnails).
 * - Supports authenticated chunked AES-256-GCM streaming for large files (photos, videos, PDFs)
 *   so memory usage stays bounded (~128 KB) while binding every chunk index via AAD to prevent
 *   reordering, truncation, or tampering.
 */
class CryptoManager(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "kalendar_p_vault_master_aes256_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val IV_LENGTH_BYTES = 12
        private const val STREAM_MAGIC = 0x4B505631 // "KPV1"
        private const val CHUNK_SIZE_BYTES = 64 * 1024 // 64 KiB
    }

    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply {
        load(null)
    }

    @Synchronized
    private fun getOrCreateMasterKey(): SecretKey {
        val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val specBuilder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            specBuilder.setUnlockedDeviceRequired(true)
        }

        keyGenerator.init(specBuilder.build())
        return keyGenerator.generateKey()
    }

    /**
     * Encrypts a small byte array with AES-256-GCM.
     * Output format: [12-byte IV][ciphertext + 16-byte GCM authentication tag]
     */
    fun encryptBytes(plaintext: ByteArray, associatedData: ByteArray? = null): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        if (associatedData != null) {
            cipher.updateAAD(associatedData)
        }
        val iv = cipher.iv
        require(iv.size == IV_LENGTH_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
        val ciphertext = cipher.doFinal(plaintext)

        return ByteArray(iv.size + ciphertext.size).apply {
            System.arraycopy(iv, 0, this, 0, iv.size)
            System.arraycopy(ciphertext, 0, this, iv.size, ciphertext.size)
        }
    }

    /**
     * Decrypts a small byte array previously produced by [encryptBytes].
     */
    fun decryptBytes(payload: ByteArray, associatedData: ByteArray? = null): ByteArray {
        require(payload.size > IV_LENGTH_BYTES + (GCM_TAG_BITS / 8)) {
            "Encrypted payload is corrupted or truncated."
        }
        val iv = payload.copyOfRange(0, IV_LENGTH_BYTES)
        val ciphertext = payload.copyOfRange(IV_LENGTH_BYTES, payload.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(GCM_TAG_BITS, iv)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), spec)
        if (associatedData != null) {
            cipher.updateAAD(associatedData)
        }
        return cipher.doFinal(ciphertext)
    }

    /**
     * Result of encrypting a stream, returning exact plaintext byte count and SHA-256 digest
     * so MOVE operations can strictly verify integrity before deleting any original file.
     */
    data class StreamEncryptionReport(
        val plaintextBytes: Long,
        val sha256Hex: String,
        val chunkCount: Int
    )

    /**
     * Encrypts an [InputStream] into an [OutputStream] using authenticated chunked AES-256-GCM.
     * Each chunk receives a fresh Keystore-generated IV and binds (magic + chunkIndex + isFinal) as AAD.
     */
    fun encryptStream(input: InputStream, output: OutputStream): StreamEncryptionReport {
        val masterKey = getOrCreateMasterKey()
        val digest = MessageDigest.getInstance("SHA-256")
        val bufferedIn = BufferedInputStream(input, CHUNK_SIZE_BYTES)
        val dataOut = DataOutputStream(BufferedOutputStream(output, CHUNK_SIZE_BYTES))

        dataOut.writeInt(STREAM_MAGIC)
        dataOut.writeInt(CHUNK_SIZE_BYTES)

        val buffer = ByteArray(CHUNK_SIZE_BYTES)
        var chunkIndex = 0
        var totalPlaintextBytes = 0L

        try {
            while (true) {
                val bytesRead = readFullyUpTo(bufferedIn, buffer)
                if (bytesRead <= 0) {
                    if (chunkIndex == 0) {
                        // Empty file still gets 1 authenticated final chunk
                        writeEncryptedChunk(dataOut, masterKey, ByteArray(0), 0, isFinal = true)
                        chunkIndex = 1
                    }
                    break
                }

                // Peek 1 byte to know whether this chunk is final
                bufferedIn.mark(1)
                val nextByte = bufferedIn.read()
                val isFinal = nextByte == -1
                if (!isFinal) {
                    bufferedIn.reset()
                }

                val slice = if (bytesRead == buffer.size) buffer else buffer.copyOf(bytesRead)
                try {
                    digest.update(slice)
                    totalPlaintextBytes += bytesRead
                    writeEncryptedChunk(dataOut, masterKey, slice, chunkIndex, isFinal)
                } finally {
                    if (slice !== buffer) slice.fill(0)
                }
                chunkIndex++
                if (isFinal) break
            }
        } finally {
            buffer.fill(0)
        }

        dataOut.flush()
        val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
        return StreamEncryptionReport(
            plaintextBytes = totalPlaintextBytes,
            sha256Hex = shaHex,
            chunkCount = chunkIndex
        )
    }

    /**
     * Decrypts a chunked AES-256-GCM file into [output], validating every GCM authentication tag
     * and final-chunk marker. Throws [javax.crypto.AEADBadTagException] if tampered or truncated.
     */
    fun decryptStream(input: InputStream, output: OutputStream): Long {
        val masterKey = getOrCreateMasterKey()
        val dataIn = DataInputStream(BufferedInputStream(input, CHUNK_SIZE_BYTES))
        val bufferedOut = BufferedOutputStream(output, CHUNK_SIZE_BYTES)

        val magic = dataIn.readInt()
        require(magic == STREAM_MAGIC) { "Invalid encrypted vault container header." }
        val configuredChunkSize = dataIn.readInt()
        require(configuredChunkSize in 1024..(1024 * 1024)) { "Unsupported chunk size." }

        var expectedChunkIndex = 0
        var totalDecrypted = 0L

        val maxAllowedCipherLen = configuredChunkSize + (GCM_TAG_BITS / 8)

        while (true) {
            val isFinal = dataIn.readBoolean()
            val iv = ByteArray(IV_LENGTH_BYTES)
            dataIn.readFully(iv)
            val cipherLen = dataIn.readInt()
            require(cipherLen in (GCM_TAG_BITS / 8)..maxAllowedCipherLen) {
                "Corrupted or oversized encrypted chunk length."
            }

            val ciphertext = ByteArray(cipherLen)
            dataIn.readFully(ciphertext)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(buildChunkAad(expectedChunkIndex, isFinal))
            val plaintext = cipher.doFinal(ciphertext)
            try {
                bufferedOut.write(plaintext)
                totalDecrypted += plaintext.size
            } finally {
                plaintext.fill(0)
            }
            expectedChunkIndex++

            if (isFinal) break
        }

        bufferedOut.flush()
        return totalDecrypted
    }

    /**
     * Decrypts an encrypted file into memory for small files (photos, thumbnails, small PDFs).
     */
    fun decryptFileToByteArray(encryptedFile: File): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        FileInputStream(encryptedFile).use { input ->
            decryptStream(input, output)
        }
        return output.toByteArray()
    }

    /**
     * Verifies an encrypted file by decrypting all chunks in a streaming discard sink and
     * checking both GCM authentication tags AND exact SHA-256 digest match against [expectedSha256Hex].
     */
    fun verifyEncryptedFileIntegrity(
        encryptedFile: File,
        expectedPlaintextBytes: Long,
        expectedSha256Hex: String
    ): Boolean {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val digestSink = object : OutputStream() {
                override fun write(b: Int) {
                    digest.update(b.toByte())
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    digest.update(b, off, len)
                }
            }
            val decryptedBytes = FileInputStream(encryptedFile).use { input ->
                decryptStream(input, digestSink)
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            decryptedBytes == expectedPlaintextBytes &&
                MessageDigest.isEqual(
                    actualSha.toByteArray(Charsets.UTF_8),
                    expectedSha256Hex.toByteArray(Charsets.UTF_8)
                )
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Decrypts an encrypted file directly into a private temporary file (app cacheDir only)
     * when needed for sandboxed Android viewers like PdfRenderer, which require a seekable FileDescriptor.
     */
    fun decryptFileToPrivateTemp(encryptedFile: File, targetTempFile: File) {
        FileInputStream(encryptedFile).use { input ->
            FileOutputStream(targetTempFile).use { output ->
                decryptStream(input, output)
            }
        }
    }

    private fun writeEncryptedChunk(
        dataOut: DataOutputStream,
        key: SecretKey,
        plaintext: ByteArray,
        chunkIndex: Int,
        isFinal: Boolean
    ) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(buildChunkAad(chunkIndex, isFinal))
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)

        dataOut.writeBoolean(isFinal)
        dataOut.write(iv)
        dataOut.writeInt(ciphertext.size)
        dataOut.write(ciphertext)
    }

    private fun buildChunkAad(chunkIndex: Int, isFinal: Boolean): ByteArray {
        return ByteBuffer.allocate(9)
            .putInt(STREAM_MAGIC)
            .putInt(chunkIndex)
            .put(if (isFinal) 1.toByte() else 0.toByte())
            .array()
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
