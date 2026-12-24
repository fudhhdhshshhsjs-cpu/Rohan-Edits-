package com.example.data.backup

import android.content.Context
import com.example.data.local.AppDatabase
import com.example.data.local.AtomicFileWriter
import com.example.data.local.runSuspendSafe
import com.example.data.model.RestoreMode
import com.example.data.repository.CareerRepository
import com.example.util.CrashLogHelper
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

@JsonClass(generateAdapter = true)
data class AutoBackupSnapshot(
    val id: String,
    val fileName: String,
    val createdAtMillis: Long,
    val reason: String,
    val schemaVersion: Int,
    val byteSize: Long,
    val sha256Hex: String,
    val totalRecords: Long,
    val clientCount: Long = 0L,
    val projectCount: Long = 0L,
    val incomeCount: Long = 0L,
    val expenseCount: Long = 0L,
    val isIntegrityValid: Boolean = true
)

@JsonClass(generateAdapter = true)
data class AutoBackupManifest(
    val version: Int = 1,
    val snapshots: List<AutoBackupSnapshot> = emptyList(),
    val lastUpdatedMillis: Long = System.currentTimeMillis()
)

/**
 * Automatic rolling local safety-backup vault under `filesDir/auto_backups/`.
 *
 * - Keeps up to [MAX_SNAPSHOTS] verified JSON snapshots with SHA-256 checksums.
 * - Uses atomic temp-file writes with `fsync()` + checksum verification + `.bak` manifest fallback.
 * - Never overwrites an existing valid snapshot when a write is interrupted or storage is full.
 * - Runs debounced background snapshots after mutations (skips automatic runs when DB exceeds
 *   [MAX_AUTO_BACKUP_RECORDS] so very large 100k-1M+ databases stay fast; manual backups still work).
 */
class AutoBackupVault(
    context: Context,
    private val backupManager: BackupExportManager = BackupExportManager(),
    private val vaultDirOverride: File? = null
) {
    private val appContext = context.applicationContext
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val manifestAdapter = moshi.adapter(AutoBackupManifest::class.java)

    private val vaultDir: File by lazy {
        (vaultDirOverride ?: File(appContext.filesDir, "auto_backups")).apply { mkdirs() }
    }
    private val manifestFile: File by lazy { File(vaultDir, "manifest.json") }

    private val vaultMutex = Mutex()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var debounceJob: Job? = null

    @Volatile
    private var lastAutoBackupMillis: Long = 0L

    companion object {
        const val MAX_SNAPSHOTS = 5
        const val MAX_AUTO_BACKUP_RECORDS = 25_000L
        const val MIN_FREE_SPACE_BUFFER_BYTES = 2L * 1024L * 1024L // 2 MB minimum headroom
        const val AUTO_BACKUP_DEBOUNCE_MS = 12_000L
        const val AUTO_BACKUP_MIN_COOLDOWN_MS = 45_000L
    }

    /**
     * Schedules a low-impact debounced automatic safety backup after user data mutations.
     */
    fun scheduleAutoBackup(
        repository: CareerRepository,
        reason: String = "Auto-save snapshot"
    ) {
        debounceJob?.cancel()
        debounceJob = backgroundScope.launch {
            delay(AUTO_BACKUP_DEBOUNCE_MS)
            val now = System.currentTimeMillis()
            val elapsed = now - lastAutoBackupMillis
            if (elapsed < AUTO_BACKUP_MIN_COOLDOWN_MS) {
                delay(AUTO_BACKUP_MIN_COOLDOWN_MS - elapsed)
            }
            val result = createSnapshot(
                repository = repository,
                reason = reason,
                isAutomatic = true
            )
            if (result.isFailure) {
                val err = result.exceptionOrNull()
                CrashLogHelper.recordError(
                    context = appContext,
                    category = "AUTO_BACKUP",
                    message = "Background safety backup skipped/failed ($reason): ${err?.message}",
                    throwable = err
                )
            }
        }
    }

    fun cancelScheduledAutoBackup() {
        debounceJob?.cancel()
        debounceJob = null
    }

    /**
     * Creates a verified, atomic backup snapshot inside the local vault.
     * Never deletes or corrupts prior snapshots if disk space runs out or write fails.
     */
    suspend fun createSnapshot(
        repository: CareerRepository,
        reason: String = "Manual safety backup",
        isAutomatic: Boolean = false
    ): Result<AutoBackupSnapshot> = withContext(Dispatchers.IO) {
        vaultMutex.withLock {
            runSuspendSafe {
                AtomicFileWriter.cleanupStaleTempFiles(vaultDir)

                val counts = repository.db.dashboardAggregateDao().getStorageRecordCounts()
                if (isAutomatic && counts.totalRecords > MAX_AUTO_BACKUP_RECORDS) {
                    throw IllegalStateException(
                        "Automatic snapshot skipped for very large database (${counts.totalRecords} records). Use manual backup."
                    )
                }

                // Check free storage space before attempting write
                val dbBytes = AppDatabase.getDatabaseTotalSizeBytes(appContext)
                val requiredBytes = maxOf(MIN_FREE_SPACE_BUFFER_BYTES, dbBytes * 2L)
                val availableBytes = AppDatabase.getAvailableStorageBytes(appContext)
                if (availableBytes in 1 until requiredBytes) {
                    throw IOException(
                        "Insufficient free storage for safety backup (need ~${requiredBytes / (1024 * 1024)} MB)."
                    )
                }

                val now = System.currentTimeMillis()
                val snapshotId = "snap_$now"
                val fileName = "rohan_safety_$now.json"
                val tmpFile = File(vaultDir, "$fileName.tmp")
                val targetFile = File(vaultDir, fileName)

                try {
                    FileOutputStream(tmpFile).use { fos ->
                        backupManager.writeBackupJsonStreaming(
                            outputStream = fos,
                            repository = repository,
                            compact = true
                        )
                        fos.flush()
                        fos.fd.sync()
                    }

                    if (!tmpFile.exists() || tmpFile.length() <= 10L) {
                        throw IOException("Safety backup file was empty after writing.")
                    }

                    // Validate written JSON structurally before accepting it as a valid version
                    val inspection = FileInputStream(tmpFile).use { ins ->
                        backupManager.inspectBackupStreaming(ins).getOrThrow()
                    }
                    val sha256 = AtomicFileWriter.sha256Hex(tmpFile)
                    val byteSize = tmpFile.length()

                    AtomicFileWriter.promoteTempFile(
                        tmp = tmpFile,
                        target = targetFile,
                        createBackup = false
                    )

                    val snapshot = AutoBackupSnapshot(
                        id = snapshotId,
                        fileName = fileName,
                        createdAtMillis = now,
                        reason = reason.take(100),
                        schemaVersion = inspection.schemaVersion,
                        byteSize = byteSize,
                        sha256Hex = sha256,
                        totalRecords = counts.totalRecords,
                        clientCount = counts.clients,
                        projectCount = counts.projects,
                        incomeCount = counts.incomeTransactions,
                        expenseCount = counts.expenseTransactions,
                        isIntegrityValid = true
                    )

                    val currentManifest = loadManifestLocked()
                    val combined = (listOf(snapshot) + currentManifest.snapshots)
                        .distinctBy { it.id }
                    val kept = combined.take(MAX_SNAPSHOTS)
                    val pruned = combined.drop(MAX_SNAPSHOTS)

                    saveManifestLocked(
                        AutoBackupManifest(
                            version = 1,
                            snapshots = kept,
                            lastUpdatedMillis = now
                        )
                    )

                    pruned.forEach { old ->
                        runCatching {
                            val oldFile = File(vaultDir, old.fileName)
                            if (oldFile.exists()) oldFile.delete()
                        }
                    }

                    if (isAutomatic) {
                        lastAutoBackupMillis = now
                    }
                    snapshot
                } catch (t: Throwable) {
                    runCatching { if (tmpFile.exists()) tmpFile.delete() }
                    throw t
                }
            }
        }
    }

    /**
     * Lists all recorded snapshots, verifying each file's SHA-256 checksum on disk.
     * Corrupted or missing files are flagged (`isIntegrityValid = false`) rather than silently deleted.
     */
    suspend fun listVerifiedSnapshots(): List<AutoBackupSnapshot> = withContext(Dispatchers.IO) {
        vaultMutex.withLock {
            val manifest = loadManifestLocked()
            manifest.snapshots.map { snap ->
                val file = File(vaultDir, snap.fileName)
                val valid = runCatching {
                    file.exists() &&
                        file.length() == snap.byteSize &&
                        AtomicFileWriter.sha256Hex(file).equals(snap.sha256Hex, ignoreCase = true)
                }.getOrDefault(false)
                snap.copy(isIntegrityValid = valid)
            }
        }
    }

    suspend fun getLatestValidSnapshot(): AutoBackupSnapshot? {
        return listVerifiedSnapshots().firstOrNull { it.isIntegrityValid }
    }

    /**
     * Restores a verified local snapshot into the database.
     * Always verifies SHA-256 before modifying any DB rows, and takes a pre-restore safety snapshot
     * first (when current DB has data and is healthy) so the user can always undo a restore!
     */
    suspend fun restoreSnapshot(
        snapshotId: String,
        repository: CareerRepository,
        mode: RestoreMode = RestoreMode.REPLACE_ALL
    ): Result<RestoreSummary> = withContext(Dispatchers.IO) {
        runSuspendSafe {
            val targetSnap = vaultMutex.withLock {
                val manifest = loadManifestLocked()
                manifest.snapshots.firstOrNull { it.id == snapshotId }
                    ?: throw IllegalArgumentException("Selected safety backup was not found.")
            }

            val file = File(vaultDir, targetSnap.fileName)
            if (!file.exists()) {
                throw IOException("Safety backup file is missing from disk.")
            }
            val actualHash = AtomicFileWriter.sha256Hex(file)
            if (!actualHash.equals(targetSnap.sha256Hex, ignoreCase = true)) {
                throw IllegalStateException("Safety backup checksum failed (file may be corrupted). Restore aborted.")
            }

            // Pre-restore safety snapshot so the user's current state is recoverable
            val currentCounts = runCatching {
                repository.db.dashboardAggregateDao().getStorageRecordCounts()
            }.getOrNull()
            if (currentCounts != null && currentCounts.totalRecords > 0L && currentCounts.totalRecords <= MAX_AUTO_BACKUP_RECORDS) {
                val health = repository.db.runIntegrityCheck()
                if (health.first) {
                    runCatching { createSnapshot(repository, reason = "Pre-restore safety copy", isAutomatic = false) }
                }
            }

            FileInputStream(file).use { ins ->
                backupManager.restoreBackupStreaming(ins, repository, mode)
            }
        }
    }

    suspend fun deleteSnapshot(snapshotId: String) = withContext(Dispatchers.IO) {
        vaultMutex.withLock {
            val manifest = loadManifestLocked()
            val target = manifest.snapshots.firstOrNull { it.id == snapshotId }
            val updated = manifest.snapshots.filterNot { it.id == snapshotId }
            saveManifestLocked(manifest.copy(snapshots = updated, lastUpdatedMillis = System.currentTimeMillis()))
            if (target != null) {
                runCatching { File(vaultDir, target.fileName).delete() }
            }
        }
    }

    fun getVaultSizeBytes(): Long = AppDatabase.getDirectorySizeBytes(vaultDir)

    suspend fun clearVaultForFullReset() = withContext(Dispatchers.IO) {
        cancelScheduledAutoBackup()
        vaultMutex.withLock {
            runCatching {
                vaultDir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    private fun loadManifestLocked(): AutoBackupManifest {
        val loaded = AtomicFileWriter.readTextWithBackupFallback(manifestFile) { json ->
            runCatching { manifestAdapter.fromJson(json) != null }.getOrDefault(false)
        } ?: return AutoBackupManifest()
        return runCatching {
            manifestAdapter.fromJson(loaded.first) ?: AutoBackupManifest()
        }.getOrDefault(AutoBackupManifest())
    }

    private fun saveManifestLocked(manifest: AutoBackupManifest) {
        val json = manifestAdapter.toJson(manifest)
        AtomicFileWriter.writeTextAtomically(manifestFile, json, createBackup = true)
    }
}
