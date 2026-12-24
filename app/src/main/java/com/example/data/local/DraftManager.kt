package com.example.data.local

import android.content.Context
import com.example.data.local.dao.FormDraftDao
import com.example.data.local.entity.FormDraftEntity
import com.example.util.CrashLogHelper
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@JsonClass(generateAdapter = true)
data class ClientFormDraft(
    val targetClientId: Long? = null,
    val name: String = "",
    val platform: String = "",
    val clientType: String = "",
    val mobileNumber: String = "",
    val firstProjectDateEpochDay: Long? = null,
    val instructions: String = "",
    val preferredEditingStyle: String = "",
    val perVideoPrice: String = "",
    val additionalNotes: String = ""
)

@JsonClass(generateAdapter = true)
data class ProjectFormDraft(
    val targetProjectId: Long? = null,
    val category: String = "",
    val clientId: Long? = null,
    val title: String = "",
    val projectType: String = "",
    val priority: String = "",
    val duration: String = "",
    val projectDateEpochDay: Long = 0L,
    val deadlineEpochDay: Long? = null,
    val amount: String = "",
    val projectStatus: String = "",
    val rating: String = "",
    val feedback: String = "",
    val notes: String = ""
)

@JsonClass(generateAdapter = true)
data class NoteFormDraft(
    val targetNoteId: Long? = null,
    val title: String = "",
    val content: String = "",
    val category: String = "",
    val clientId: Long? = null,
    val projectId: Long? = null,
    val isPinned: Boolean = false
)

/**
 * Crash-resistant, serialized draft persistence layer:
 * - Per-key [Mutex] prevents out-of-order writes and races with `clear*Draft`.
 * - Chunked SQLite `SUBSTR`/`LENGTH` reads prevent `SQLiteBlobTooBigException` on >2 MB drafts.
 * - Atomic `.tmp` + `fsync()` + SHA-256 verification + `.bak` fallback protects file-backed drafts
 *   and acts as a verified safety mirror if a SQLite draft read ever encounters corruption/limits.
 * - Logs and surfaces draft save failures instead of silently swallowing them.
 */
class DraftManager(
    private val context: Context,
    private val formDraftDao: FormDraftDao? = null
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val clientAdapter = moshi.adapter(ClientFormDraft::class.java)
    private val projectAdapter = moshi.adapter(ProjectFormDraft::class.java)
    private val noteAdapter = moshi.adapter(NoteFormDraft::class.java)

    private val keyMutexes = ConcurrentHashMap<String, Mutex>()
    private val _lastDraftError = MutableStateFlow<String?>(null)
    val lastDraftError: StateFlow<String?> = _lastDraftError.asStateFlow()

    private val draftsDir: File by lazy {
        File(context.applicationContext.filesDir, "form_drafts").apply { mkdirs() }
    }

    private companion object {
        const val SQLITE_CHUNK_SIZE = 250_000
    }

    private fun mutexFor(key: String): Mutex = keyMutexes.computeIfAbsent(key) { Mutex() }

    private fun clientKey(clientId: Long?) = "draft_client_${clientId ?: "new"}"
    private fun projectKey(projectId: Long?) = "draft_project_${projectId ?: "new"}"
    private fun noteKey(noteId: Long?) = "draft_note_${noteId ?: "new"}"

    private suspend fun writeRawDraft(key: String, json: String) = withContext(Dispatchers.IO) {
        require(json.isNotBlank()) { "Refusing to write empty draft payload." }
        val targetFile = File(draftsDir, "$key.json")
        if (formDraftDao != null) {
            try {
                formDraftDao.saveDraft(
                    FormDraftEntity(
                        draftKey = key,
                        payloadJson = json,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                )
                // Clean up any stale fallback file after SQLite succeeds
                runCatching { if (targetFile.exists()) targetFile.delete() }
                runCatching { File(draftsDir, "$key.json.bak").delete() }
            } catch (sqliteErr: Exception) {
                // Fall back to atomic verified disk file so unsaved user text is never lost
                CrashLogHelper.recordError(
                    context = context,
                    category = "DRAFT_SQLITE_FALLBACK",
                    message = "SQLite draft save failed for $key; writing atomic disk fallback.",
                    throwable = sqliteErr
                )
                AtomicFileWriter.writeTextAtomically(targetFile, json, createBackup = true)
            }
        } else {
            AtomicFileWriter.writeTextAtomically(targetFile, json, createBackup = true)
        }
        _lastDraftError.value = null
    }

    private suspend fun readRawDraftChunkedFromSqlite(key: String): String? {
        val dao = formDraftDao ?: return null
        return runSuspendSafe {
            val totalLen = dao.getDraftLength(key) ?: return@runSuspendSafe null
            if (totalLen <= 0) return@runSuspendSafe null
            if (totalLen <= SQLITE_CHUNK_SIZE) {
                dao.getDraft(key)?.payloadJson
            } else {
                val sb = StringBuilder(totalLen)
                var pos1Based = 1
                while (pos1Based <= totalLen) {
                    val sliceLen = minOf(SQLITE_CHUNK_SIZE, totalLen - pos1Based + 1)
                    val chunk = dao.getDraftChunk(key, pos1Based, sliceLen)
                        ?: break
                    sb.append(chunk)
                    pos1Based += sliceLen
                }
                if (sb.isEmpty()) null else sb.toString()
            }
        }.getOrElse { err ->
            CrashLogHelper.recordError(
                context = context,
                category = "DRAFT_SQLITE_READ",
                message = "Chunked SQLite draft read failed for $key.",
                throwable = err
            )
            null
        }
    }

    private suspend fun <T> readDraftValidated(
        key: String,
        parser: (String) -> T?
    ): T? = withContext(Dispatchers.IO) {
        val validator: (String) -> Boolean = { json ->
            runCatching { parser(json) != null }.getOrDefault(false)
        }

        // 1. Try SQLite chunked read first when available
        val sqliteJson = readRawDraftChunkedFromSqlite(key)
        if (sqliteJson != null) {
            val parsed = runCatching { parser(sqliteJson) }.getOrNull()
            if (parsed != null) return@withContext parsed
            CrashLogHelper.recordError(
                context = context,
                category = "DRAFT_CORRUPT_SQLITE",
                message = "Corrupted JSON draft in SQLite for $key; trying file backup recovery."
            )
        }

        // 2. Fallback to atomic file + `.bak` recovery
        val targetFile = File(draftsDir, "$key.json")
        val recovered = AtomicFileWriter.readTextWithBackupFallback(targetFile, validator)
        if (recovered != null) {
            val parsed = runCatching { parser(recovered.first) }.getOrNull()
            if (parsed != null) return@withContext parsed
        }
        null
    }

    private suspend fun deleteRawDraft(key: String) = withContext(Dispatchers.IO) {
        runSuspendSafe { formDraftDao?.deleteDraft(key) }
        runCatching { File(draftsDir, "$key.json").delete() }
        runCatching { File(draftsDir, "$key.json.bak").delete() }
        runCatching { File(draftsDir, "$key.json.tmp").delete() }
    }

    suspend fun clearAllDrafts() = withContext(Dispatchers.IO) {
        runSuspendSafe { formDraftDao?.deleteAllDrafts() }
        runCatching {
            if (draftsDir.exists()) {
                draftsDir.listFiles()?.forEach { it.delete() }
            }
        }
        _lastDraftError.value = null
        Unit
    }

    fun clearDraftError() {
        _lastDraftError.value = null
    }

    suspend fun saveClientDraft(draft: ClientFormDraft): Result<Unit> {
        val key = clientKey(draft.targetClientId)
        return mutexFor(key).withLock {
            runSuspendSafe {
                writeRawDraft(key, clientAdapter.toJson(draft))
            }.onFailure { err ->
                val msg = "Could not save client draft: ${err.localizedMessage ?: "Storage error"}"
                _lastDraftError.value = msg
                CrashLogHelper.recordError(context, "DRAFT_SAVE", msg, err)
            }
        }
    }

    suspend fun getClientDraft(clientId: Long?): ClientFormDraft? {
        val key = clientKey(clientId)
        return mutexFor(key).withLock {
            readDraftValidated(key) { clientAdapter.fromJson(it) }
        }
    }

    suspend fun clearClientDraft(clientId: Long?) {
        val key = clientKey(clientId)
        mutexFor(key).withLock {
            deleteRawDraft(key)
        }
    }

    suspend fun saveProjectDraft(draft: ProjectFormDraft): Result<Unit> {
        val key = projectKey(draft.targetProjectId)
        return mutexFor(key).withLock {
            runSuspendSafe {
                writeRawDraft(key, projectAdapter.toJson(draft))
            }.onFailure { err ->
                val msg = "Could not save project draft: ${err.localizedMessage ?: "Storage error"}"
                _lastDraftError.value = msg
                CrashLogHelper.recordError(context, "DRAFT_SAVE", msg, err)
            }
        }
    }

    suspend fun getProjectDraft(projectId: Long?): ProjectFormDraft? {
        val key = projectKey(projectId)
        return mutexFor(key).withLock {
            readDraftValidated(key) { projectAdapter.fromJson(it) }
        }
    }

    suspend fun clearProjectDraft(projectId: Long?) {
        val key = projectKey(projectId)
        mutexFor(key).withLock {
            deleteRawDraft(key)
        }
    }

    suspend fun saveNoteDraft(draft: NoteFormDraft): Result<Unit> {
        val key = noteKey(draft.targetNoteId)
        return mutexFor(key).withLock {
            runSuspendSafe {
                writeRawDraft(key, noteAdapter.toJson(draft))
            }.onFailure { err ->
                val msg = "Could not save note draft: ${err.localizedMessage ?: "Storage error"}"
                _lastDraftError.value = msg
                CrashLogHelper.recordError(context, "DRAFT_SAVE", msg, err)
            }
        }
    }

    suspend fun getNoteDraft(noteId: Long?): NoteFormDraft? {
        val key = noteKey(noteId)
        return mutexFor(key).withLock {
            readDraftValidated(key) { noteAdapter.fromJson(it) }
        }
    }

    suspend fun clearNoteDraft(noteId: Long?) {
        val key = noteKey(noteId)
        mutexFor(key).withLock {
            deleteRawDraft(key)
        }
    }
}
