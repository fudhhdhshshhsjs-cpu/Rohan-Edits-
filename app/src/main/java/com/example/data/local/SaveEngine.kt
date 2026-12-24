package com.example.data.local

import com.example.util.CrashLogHelper
import com.example.util.DEFAULT_JOURNEY_START_DATE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDate

/**
 * Observable save state shown unobtrusively to users during mutations, auto-saves, and backups.
 */
sealed interface SaveStatus {
    data object Idle : SaveStatus
    data class Saving(val label: String, val startedAtMillis: Long = System.currentTimeMillis()) : SaveStatus
    data class Saved(val label: String, val timestampMillis: Long = System.currentTimeMillis()) : SaveStatus
    data class Failed(
        val label: String,
        val message: String,
        val timestampMillis: Long = System.currentTimeMillis()
    ) : SaveStatus
}

/**
 * Central coordinator that serializes overlapping write operations (preventing duplicate inserts,
 * out-of-order overwrites, and backup/write races) and tracks live save status.
 */
class SaveCoordinator {
    val writeMutex: Mutex = Mutex()

    private val _status = MutableStateFlow<SaveStatus>(SaveStatus.Idle)
    val status: StateFlow<SaveStatus> = _status.asStateFlow()

    private val _dataRevision = MutableStateFlow(0L)
    val dataRevision: StateFlow<Long> = _dataRevision.asStateFlow()

    suspend fun <T> withSerializedWrite(
        label: String,
        markDataChanged: Boolean = true,
        block: suspend () -> T
    ): T {
        return writeMutex.withLock {
            _status.value = SaveStatus.Saving(label)
            try {
                val result = block()
                if (markDataChanged) {
                    _dataRevision.value += 1L
                }
                _status.value = SaveStatus.Saved(label)
                result
            } catch (ce: CancellationException) {
                if (currentCoroutineContext().isActive) {
                    _status.value = SaveStatus.Failed(
                        label = label,
                        message = ce.localizedMessage ?: "Storage connection interrupted."
                    )
                } else if (_status.value is SaveStatus.Saving) {
                    _status.value = SaveStatus.Idle
                }
                throw ce
            } catch (t: Throwable) {
                _status.value = SaveStatus.Failed(
                    label = label,
                    message = t.localizedMessage ?: t.javaClass.simpleName
                )
                throw t
            }
        }
    }

    fun reportSaved(label: String) {
        _status.value = SaveStatus.Saved(label)
    }

    fun reportFailed(label: String, message: String) {
        _status.value = SaveStatus.Failed(label = label, message = message)
    }

    fun clearStatusIfSavedOrFailed() {
        if (_status.value is SaveStatus.Saved || _status.value is SaveStatus.Failed) {
            _status.value = SaveStatus.Idle
        }
    }

    fun bumpDataRevision() {
        _dataRevision.value += 1L
    }
}

/**
 * Validation helpers ensuring NaN, Infinity, invalid dates, negative money values,
 * and out-of-range ratings are rejected cleanly before hitting SQLite.
 */
object SaveValidators {
    private val MIN_EPOCH_DAY = LocalDate.of(1970, 1, 1).toEpochDay() - 36_500L // ~1870
    private val MAX_EPOCH_DAY = LocalDate.of(2200, 12, 31).toEpochDay()
    private const val MAX_REASONABLE_AMOUNT = 1_000_000_000_000.0 // 1 trillion cap to avoid Double overflow

    fun safeFiniteDouble(value: Double, fallback: Double = 0.0): Double =
        if (value.isFinite()) value else fallback

    fun requireFiniteNonNegative(value: Double, fieldName: String): Double {
        require(value.isFinite()) { "$fieldName must be a valid finite number." }
        require(value >= 0.0) { "$fieldName cannot be negative." }
        require(value <= MAX_REASONABLE_AMOUNT) { "$fieldName exceeds the maximum supported value." }
        return value
    }

    fun requireFinitePositive(value: Double, fieldName: String): Double {
        require(value.isFinite()) { "$fieldName must be a valid finite number." }
        require(value > 0.0) { "$fieldName must be greater than zero." }
        require(value <= MAX_REASONABLE_AMOUNT) { "$fieldName exceeds the maximum supported value." }
        return value
    }

    fun requireValidEpochDay(epochDay: Long, fieldName: String): Long {
        require(epochDay in MIN_EPOCH_DAY..MAX_EPOCH_DAY) {
            "$fieldName is outside the supported calendar range."
        }
        return epochDay
    }

    fun isValidEpochDay(epochDay: Long): Boolean =
        epochDay in MIN_EPOCH_DAY..MAX_EPOCH_DAY

    fun safeLocalDate(epochDay: Long, fallback: LocalDate = DEFAULT_JOURNEY_START_DATE): LocalDate {
        if (epochDay < LocalDate.MIN.toEpochDay() || epochDay > LocalDate.MAX.toEpochDay()) return fallback
        return try {
            LocalDate.ofEpochDay(epochDay)
        } catch (_: Exception) {
            fallback
        }
    }

    fun requireValidRating(rating: Int?): Int? {
        if (rating == null) return null
        require(rating in 1..10) { "Client rating must be between 1 and 10." }
        return rating
    }
}

/**
 * Atomic file writer with fsync, SHA-256 verification, and rolling `.bak` protection.
 * Guarantees an existing valid file is never overwritten by a truncated or corrupted write.
 */
object AtomicFileWriter {

    data class WriteReceipt(
        val file: File,
        val byteCount: Long,
        val sha256Hex: String
    )

    fun writeTextAtomically(
        target: File,
        text: String,
        createBackup: Boolean = true
    ): WriteReceipt {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return writeBytesAtomically(target, bytes, createBackup)
    }

    fun writeBytesAtomically(
        target: File,
        bytes: ByteArray,
        createBackup: Boolean = true
    ): WriteReceipt {
        val parent = target.parentFile ?: throw IOException("Target file has no parent directory: ${target.path}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create directory: ${parent.path}")
        }

        val tmp = File(parent, "${target.name}.${System.nanoTime()}.tmp")
        val backup = File(parent, "${target.name}.bak")
        val expectedHash = sha256Hex(bytes)

        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }

            // Verify written bytes on disk before touching existing valid target
            if (!tmp.exists() || tmp.length() != bytes.size.toLong()) {
                throw IOException("Atomic write size verification failed for ${target.name}")
            }
            val actualHash = sha256Hex(tmp)
            if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                throw IOException("Atomic write checksum mismatch for ${target.name}")
            }

            promoteTempFile(tmp, target, backup, createBackup)
            return WriteReceipt(target, bytes.size.toLong(), actualHash)
        } catch (t: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw t
        }
    }

    fun promoteTempFile(
        tmp: File,
        target: File,
        backup: File = File(target.parentFile, "${target.name}.bak"),
        createBackup: Boolean = true
    ) {
        if (!tmp.exists() || tmp.length() <= 0L) {
            throw IOException("Refusing to promote empty temp file to ${target.name}")
        }

        val hadExisting = target.exists() && target.length() > 0L
        if (createBackup && hadExisting) {
            // Preserve the last known valid file in `.bak`
            runCatching {
                if (backup.exists()) backup.delete()
                if (!target.renameTo(backup)) {
                    target.copyTo(backup, overwrite = true)
                }
            }
        } else if (hadExisting) {
            // On POSIX/Android renameTo replaces atomically; only delete if rename fallback needed
        }

        if (!tmp.renameTo(target)) {
            // Fallback: replace target safely while `.bak` holds the prior valid copy
            if (target.exists() && !target.delete()) {
                // Attempt rollback from backup before throwing
                if (createBackup && backup.exists() && !target.exists()) {
                    backup.renameTo(target)
                }
                throw IOException("Could not replace target file ${target.name}")
            }
            if (!tmp.renameTo(target)) {
                // Last resort copy into target, keeping backup intact
                try {
                    FileInputStream(tmp).use { ins ->
                        FileOutputStream(target).use { fos ->
                            ins.copyTo(fos)
                            fos.flush()
                            fos.fd.sync()
                        }
                    }
                    tmp.delete()
                } catch (copyErr: Throwable) {
                    if (createBackup && backup.exists()) {
                        runCatching { backup.copyTo(target, overwrite = true) }
                    }
                    throw copyErr
                }
            }
        }
    }

    fun readTextWithBackupFallback(
        target: File,
        validator: (String) -> Boolean = { it.isNotBlank() }
    ): Pair<String, Boolean>? {
        val backup = File(target.parentFile, "${target.name}.bak")
        if (target.exists() && target.length() > 0L) {
            val primary = runCatching { target.readText(Charsets.UTF_8) }.getOrNull()
            if (primary != null && validator(primary)) {
                return primary to false
            }
            CrashLogHelper.recordError(
                category = "ATOMIC_READ_CORRUPT",
                message = "Primary file ${target.name} failed validation; attempting backup recovery."
            )
        }
        if (backup.exists() && backup.length() > 0L) {
            val recovered = runCatching { backup.readText(Charsets.UTF_8) }.getOrNull()
            if (recovered != null && validator(recovered)) {
                return recovered to true
            }
        }
        return null
    }

    fun cleanupStaleTempFiles(dir: File, maxAgeMillis: Long = 60 * 60 * 1000L) {
        if (!dir.exists()) return
        val cutoff = System.currentTimeMillis() - maxAgeMillis
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".tmp") && file.lastModified() < cutoff) {
                    file.delete()
                }
            }
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.toHexStringCompat()
    }

    fun sha256Hex(file: File): String {
        FileInputStream(file).use { fis ->
            return sha256Hex(fis)
        }
    }

    fun sha256Hex(inputStream: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        DigestInputStream(inputStream, md).use { dis ->
            while (dis.read(buffer) != -1) {
                // streaming digest
            }
        }
        return md.digest().toHexStringCompat()
    }

    private fun ByteArray.toHexStringCompat(): String {
        val chars = CharArray(size * 2)
        val hex = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }
}

/**
 * Helper so coroutine CancellationException is NEVER swallowed by runCatching or broad catches.
 */
inline fun <T> runSuspendSafe(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
