package com.kalendarp.app.data.vault

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.kalendarp.app.security.SecurityConfigStore
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.io.FileInputStream
import java.io.IOException

enum class VaultMediaType {
    IMAGE,
    VIDEO,
    DOCUMENT
}

@Entity(tableName = "private_folders")
data class PrivateFolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "private_files",
    foreignKeys = [
        ForeignKey(
            entity = PrivateFolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("folderId"), Index("mediaType")]
)
data class PrivateFileEntity(
    @PrimaryKey val id: String,
    val folderId: String?,
    val displayName: String,
    val mimeType: String,
    val mediaType: String, // VaultMediaType.name
    val encryptedBlobName: String, // Opaque UUID file inside filesDir/vault_blobs/
    val originalSizeBytes: Long,
    val sha256Hex: String,
    val importedAtEpochMs: Long
)

@Dao
interface PrivateVaultDao {
    @Query("SELECT * FROM private_folders ORDER BY createdAtEpochMs DESC")
    fun observeFolders(): Flow<List<PrivateFolderEntity>>

    @Query("SELECT * FROM private_folders ORDER BY createdAtEpochMs ASC")
    suspend fun getAllFoldersOnce(): List<PrivateFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: PrivateFolderEntity)

    @Query("UPDATE private_folders SET name = :newName WHERE id = :folderId")
    suspend fun renameFolder(folderId: String, newName: String)

    @Delete
    suspend fun deleteFolder(folder: PrivateFolderEntity)

    @Query("SELECT * FROM private_files ORDER BY importedAtEpochMs DESC")
    fun observeAllFiles(): Flow<List<PrivateFileEntity>>

    @Query("SELECT * FROM private_files ORDER BY importedAtEpochMs ASC")
    suspend fun getAllFilesOnce(): List<PrivateFileEntity>

    @Query("SELECT * FROM private_files WHERE mediaType = :mediaType ORDER BY importedAtEpochMs DESC")
    fun observeFilesByType(mediaType: String): Flow<List<PrivateFileEntity>>

    @Query("SELECT * FROM private_files WHERE folderId = :folderId ORDER BY importedAtEpochMs DESC")
    fun observeFilesInFolder(folderId: String): Flow<List<PrivateFileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFile(file: PrivateFileEntity)

    @Query("UPDATE private_files SET folderId = :folderId WHERE id = :fileId")
    suspend fun moveFileToFolder(fileId: String, folderId: String?)

    @Delete
    suspend fun deleteFile(file: PrivateFileEntity)
}

/**
 * Isolated Room database exclusively for KALENDAR P Private Space metadata.
 * Encrypted at rest using SQLCipher (AES-256) with a random 32-byte key wrapped by
 * AndroidKeyStore (enforcing unlocked-device protection on Android 9+).
 * Stored inside internal app sandbox and excluded from Android Auto Backup.
 */
@Database(
    entities = [PrivateFolderEntity::class, PrivateFileEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PrivateVaultDatabase : RoomDatabase() {
    abstract fun vaultDao(): PrivateVaultDao

    companion object {
        private const val DB_NAME = "private_vault.db"
        private val SQLITE_PLAINTEXT_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        fun create(
            context: Context,
            securityConfigStore: SecurityConfigStore
        ): PrivateVaultDatabase {
            val appContext = context.applicationContext
            System.loadLibrary("sqlcipher")

            val rawKey = securityConfigStore.getOrCreateDatabasePassphrase()
            val hexPassphrase = rawKey.joinToString("") { "%02x".format(it) }
            rawKey.fill(0)

            val passphraseBytes = hexPassphrase.toByteArray(Charsets.US_ASCII)
            try {
                val dbFile = appContext.getDatabasePath(DB_NAME)
                migratePlaintextDatabaseIfNeeded(dbFile, hexPassphrase, passphraseBytes)

                val factoryPassphrase = passphraseBytes.copyOf()
                val supportFactory = SupportOpenHelperFactory(factoryPassphrase)

                return Room.databaseBuilder(
                    appContext,
                    PrivateVaultDatabase::class.java,
                    DB_NAME
                )
                    .openHelperFactory(supportFactory)
                    .build()
            } finally {
                passphraseBytes.fill(0)
            }
        }

        /**
         * Safely upgrades a legacy unencrypted Room `private_vault.db` to an encrypted SQLCipher
         * database via `sqlcipher_export` without touching `filesDir/vault_blobs/`.
         * Verifies the newly encrypted copy before atomically replacing the original database file.
         */
        private fun migratePlaintextDatabaseIfNeeded(
            dbFile: File,
            hexPassphrase: String,
            passphraseBytes: ByteArray
        ) {
            if (!dbFile.exists() || dbFile.length() < SQLITE_PLAINTEXT_MAGIC.size) {
                return
            }
            if (!isPlaintextSqliteHeader(dbFile)) {
                return
            }

            val parentDir = dbFile.parentFile ?: return
            val tempEncryptedFile = File(parentDir, "${DB_NAME}.sqlcipher.tmp")
            val backupLegacyFile = File(parentDir, "${DB_NAME}.legacy.bak")
            if (tempEncryptedFile.exists()) tempEncryptedFile.delete()

            val escapedTempPath = tempEncryptedFile.absolutePath.replace("'", "''")

            // 1. Export all tables, indexes, and Room metadata from legacy plaintext DB into encrypted temp DB
            var plainDb: SQLiteDatabase? = null
            try {
                plainDb = SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    byteArrayOf(),
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                    null
                )
                // Flush any legacy WAL frames into the main DB before export
                plainDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { it.moveToFirst() }
                plainDb.execSQL("ATTACH DATABASE '$escapedTempPath' AS encrypted KEY '$hexPassphrase';")
                plainDb.rawQuery("SELECT sqlcipher_export('encrypted');", null).use { it.moveToFirst() }
                plainDb.execSQL("DETACH DATABASE encrypted;")
            } catch (e: Exception) {
                if (tempEncryptedFile.exists()) tempEncryptedFile.delete()
                throw IllegalStateException("Migrasi pangkalan data ke SQLCipher gagal; data asal kekal selamat.", e)
            } finally {
                plainDb?.close()
            }

            // 2. Verify the new encrypted database opens cleanly with the Keystore-protected passphrase
            var verifyDb: SQLiteDatabase? = null
            val verifyPassphrase = passphraseBytes.copyOf()
            try {
                verifyDb = SQLiteDatabase.openDatabase(
                    tempEncryptedFile.absolutePath,
                    verifyPassphrase,
                    null,
                    SQLiteDatabase.OPEN_READONLY,
                    null
                )
                verifyDb.rawQuery("SELECT count(*) FROM sqlite_master;", null).use { cursor ->
                    require(cursor.moveToFirst()) { "Verifikasi skema SQLCipher gagal." }
                }
            } catch (e: Exception) {
                tempEncryptedFile.delete()
                throw IllegalStateException("Verifikasi pangkalan data SQLCipher baharu gagal.", e)
            } finally {
                verifyPassphrase.fill(0)
                verifyDb?.close()
            }

            // 3. Atomically swap the encrypted database into place and remove legacy plaintext artifacts
            if (backupLegacyFile.exists()) backupLegacyFile.delete()
            if (!dbFile.renameTo(backupLegacyFile)) {
                tempEncryptedFile.delete()
                throw IOException("Tidak dapat membuat salinan keselamatan sementara semasa migrasi SQLCipher.")
            }

            if (!tempEncryptedFile.renameTo(dbFile)) {
                // Roll back cleanly if rename fails
                backupLegacyFile.renameTo(dbFile)
                tempEncryptedFile.delete()
                throw IOException("Gagal menggantikan pangkalan data dengan versi SQLCipher tersulit.")
            }

            secureDelete(File(parentDir, "${DB_NAME}-wal"))
            secureDelete(File(parentDir, "${DB_NAME}-shm"))
            secureDelete(File(parentDir, "${DB_NAME}-journal"))
            secureDelete(backupLegacyFile)
        }

        private fun secureDelete(file: File) {
            if (!file.exists()) return
            try {
                if (file.isFile && file.length() > 0L) {
                    java.io.RandomAccessFile(file, "rw").use { raf ->
                        val zeros = ByteArray(16 * 1024)
                        var remaining = file.length()
                        raf.seek(0)
                        while (remaining > 0L) {
                            val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
                            raf.write(zeros, 0, toWrite)
                            remaining -= toWrite
                        }
                        raf.fd.sync()
                    }
                }
            } catch (_: Exception) {
                // Fall through to standard delete
            } finally {
                file.delete()
            }
        }

        private fun isPlaintextSqliteHeader(file: File): Boolean {
            val header = ByteArray(SQLITE_PLAINTEXT_MAGIC.size)
            FileInputStream(file).use { input ->
                val read = input.read(header)
                if (read != SQLITE_PLAINTEXT_MAGIC.size) return false
            }
            return header.contentEquals(SQLITE_PLAINTEXT_MAGIC)
        }
    }
}
