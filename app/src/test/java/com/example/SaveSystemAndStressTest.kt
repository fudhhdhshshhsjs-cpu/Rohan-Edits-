package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.AutoBackupVault
import com.example.data.backup.BackupExportManager
import com.example.data.local.AppDatabase
import com.example.data.local.AtomicFileWriter
import com.example.data.local.ClientFormDraft
import com.example.data.local.DraftManager
import com.example.data.local.NoteFormDraft
import com.example.data.local.PreferencesDataStore
import com.example.data.local.ProjectFormDraft
import com.example.data.local.SaveCoordinator
import com.example.data.local.SaveStatus
import com.example.data.local.SaveValidators
import com.example.data.local.entity.CareerGoalEntity
import com.example.data.local.entity.ClientEntity
import com.example.data.local.entity.EditorProfileEntity
import com.example.data.local.entity.ExpenseTransactionEntity
import com.example.data.local.entity.FormDraftEntity
import com.example.data.local.entity.IncomeTransactionEntity
import com.example.data.local.entity.NoteEntity
import com.example.data.local.entity.ProjectEntity
import com.example.data.model.CalendarStatus
import com.example.data.model.ClientSortOption
import com.example.data.model.ClientType
import com.example.data.model.ExpenseCategory
import com.example.data.model.GoalMetric
import com.example.data.model.NoteCategory
import com.example.data.model.PaymentMethod
import com.example.data.model.PaymentStatus
import com.example.data.model.PlatformType
import com.example.data.model.ProjectPriority
import com.example.data.model.ProjectSortOption
import com.example.data.model.ProjectStatus
import com.example.data.model.ProjectType
import com.example.data.model.RestoreMode
import com.example.data.model.VideoCategory
import com.example.data.repository.CareerRepository
import com.example.ui.viewmodel.MainViewModel
import com.example.util.CrashLogHelper
import com.example.util.DateProvider
import com.example.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import kotlin.system.measureTimeMillis

/**
 * Comprehensive 10-scenario stress, data-integrity, crash-prevention, and save-system overhaul tests.
 * Runs against real disk-backed SQLite/Room databases, AtomicFileWriter, DraftManager, AutoBackupVault,
 * BackupExportManager, SaveCoordinator, CareerRepository, and MainViewModel on Robolectric SDK 36.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaveSystemAndStressTest {

    private lateinit var context: Context
    private lateinit var prefs: PreferencesDataStore
    private lateinit var backupManager: BackupExportManager
    private val fixedToday = LocalDate.of(2026, 12, 24)
    private val fixedDateProvider = object : DateProvider {
        override fun today(): LocalDate = fixedToday
    }
    private val createdDbNames = mutableListOf<String>()
    private val createdDirs = mutableListOf<File>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferencesDataStore(context)
        backupManager = BackupExportManager()
    }

    @After
    fun tearDown() {
        createdDirs.forEach { runCatching { it.deleteRecursively() } }
        createdDbNames.forEach { runCatching { context.deleteDatabase(it) } }
    }

    private fun newTempDir(prefix: String): File {
        val dir = File(context.cacheDir, "${prefix}_${System.nanoTime()}").apply { mkdirs() }
        createdDirs.add(dir)
        return dir
    }

    private fun openDiskDb(name: String): AppDatabase {
        createdDbNames.add(name)
        return Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()
    }

    private fun clientEntity(
        id: Long = 0L,
        name: String,
        price: Double = 0.0,
        instructions: String = "",
        notes: String = ""
    ) = ClientEntity(
        id = id,
        name = name,
        platform = PlatformType.YOUTUBE.name,
        clientType = ClientType.NEW.name,
        perVideoPrice = price,
        instructions = instructions,
        additionalNotes = notes
    )

    private fun projectEntity(
        id: Long = 0L,
        clientId: Long? = null,
        title: String,
        dateEpochDay: Long = fixedToday.toEpochDay(),
        amount: Double = 0.0
    ) = ProjectEntity(
        id = id,
        clientId = clientId,
        category = VideoCategory.CLIENT_VIDEO.name,
        title = title,
        projectType = ProjectType.MOTION_GRAPHICS.name,
        priority = ProjectPriority.NORMAL.name,
        projectDateEpochDay = dateEpochDay,
        projectAmount = amount,
        paymentStatus = PaymentStatus.UNPAID.name,
        projectStatus = ProjectStatus.PENDING.name
    )

    private fun usedHeapMb(): Double {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()).toDouble() / (1024.0 * 1024.0)
    }

    private fun seedBulkDataset(
        db: AppDatabase,
        clients: Int,
        projects: Int,
        income: Int,
        expenses: Int
    ): Pair<Double, Double> {
        var totalIncome = 0.0
        var totalExpenses = 0.0
        val startEpoch = fixedToday.minusDays(365).toEpochDay()
        val now = System.currentTimeMillis()
        val chunk = 500

        var cIdx = 1
        while (cIdx <= clients) {
            val batch = ArrayList<ClientEntity>(minOf(chunk, clients - cIdx + 1))
            val end = minOf(clients, cIdx + chunk - 1)
            for (i in cIdx..end) {
                batch.add(
                    ClientEntity(
                        id = i.toLong(),
                        name = "Client $i",
                        platform = PlatformType.entries[i % PlatformType.entries.size].name,
                        clientType = ClientType.entries[i % ClientType.entries.size].name,
                        perVideoPrice = 1000.0 + (i % 50) * 100.0,
                        preferredEditingStyle = "Dynamic Cuts",
                        instructions = "Brief instructions for client $i",
                        additionalNotes = "Notes for client $i",
                        createdAtMillis = now,
                        updatedAtMillis = now
                    )
                )
            }
            runBlocking { db.clientDao().insertAllClients(batch) }
            cIdx = end + 1
        }

        var pIdx = 1
        while (pIdx <= projects) {
            val batch = ArrayList<ProjectEntity>(minOf(chunk, projects - pIdx + 1))
            val end = minOf(projects, pIdx + chunk - 1)
            for (i in pIdx..end) {
                val cid = if (clients > 0) ((i % clients) + 1).toLong() else null
                batch.add(
                    ProjectEntity(
                        id = i.toLong(),
                        clientId = cid,
                        category = VideoCategory.CLIENT_VIDEO.name,
                        title = "Project $i",
                        projectType = ProjectType.entries[i % ProjectType.entries.size].name,
                        priority = ProjectPriority.NORMAL.name,
                        projectDateEpochDay = startEpoch + (i % 360),
                        deadlineEpochDay = startEpoch + (i % 360) + 5,
                        projectAmount = 2500.0 + (i % 20) * 250.0,
                        paymentStatus = PaymentStatus.UNPAID.name,
                        projectStatus = ProjectStatus.entries[i % ProjectStatus.entries.size].name,
                        createdAtMillis = now,
                        updatedAtMillis = now
                    )
                )
            }
            runBlocking { db.projectDao().insertAllProjects(batch) }
            pIdx = end + 1
        }

        var iIdx = 1
        while (iIdx <= income) {
            val batch = ArrayList<IncomeTransactionEntity>(minOf(chunk, income - iIdx + 1))
            val end = minOf(income, iIdx + chunk - 1)
            for (i in iIdx..end) {
                val amt = 500.0 + (i % 100) * 25.0
                totalIncome += amt
                val cid = if (clients > 0) ((i % clients) + 1).toLong() else null
                val pid = if (projects > 0) ((i % projects) + 1).toLong() else null
                batch.add(
                    IncomeTransactionEntity(
                        id = i.toLong(),
                        source = "Payment $i",
                        clientId = cid,
                        projectId = pid,
                        clientNameSnapshot = cid?.let { "Client $it" }.orEmpty(),
                        projectTitleSnapshot = pid?.let { "Project $it" }.orEmpty(),
                        amount = amt,
                        dateEpochDay = startEpoch + (i % 360),
                        paymentMethod = PaymentMethod.UPI.name,
                        createdAtMillis = now
                    )
                )
            }
            runBlocking { db.incomeDao().insertAllIncome(batch) }
            iIdx = end + 1
        }

        var eIdx = 1
        while (eIdx <= expenses) {
            val batch = ArrayList<ExpenseTransactionEntity>(minOf(chunk, expenses - eIdx + 1))
            val end = minOf(expenses, eIdx + chunk - 1)
            for (i in eIdx..end) {
                val amt = 100.0 + (i % 40) * 15.0
                totalExpenses += amt
                batch.add(
                    ExpenseTransactionEntity(
                        id = i.toLong(),
                        category = ExpenseCategory.SOFTWARE.name,
                        description = "Expense $i",
                        amount = amt,
                        dateEpochDay = startEpoch + (i % 360),
                        createdAtMillis = now
                    )
                )
            }
            runBlocking { db.expenseDao().insertAllExpenses(batch) }
            eIdx = end + 1
        }

        return totalIncome to totalExpenses
    }

    // Scenario 1: Small dataset save / load / update
    @Test
    fun scenario01_small_dataset_save_load_update() = runBlocking {
        val db = openDiskDb("stress_s1_${System.nanoTime()}.db")
        val coord = SaveCoordinator()
        val repo = CareerRepository(db, prefs, saveCoordinator = coord)
        repo.ensureDefaultsExist()

        val heapBefore = usedHeapMb()
        val elapsed = measureTimeMillis {
            val cid = repo.saveClient(clientEntity(name = "Aarav", price = 3000.0))
            val pid = repo.saveProject(projectEntity(clientId = cid, title = "Launch Reel", amount = 5000.0))
            repo.recordProjectPayment(pid, 2000.0, fixedToday.toEpochDay(), PaymentMethod.UPI, "Advance")
            repo.saveExpense(
                ExpenseTransactionEntity(
                    category = ExpenseCategory.SOFTWARE.name,
                    description = "Stock Audio",
                    amount = 500.0,
                    dateEpochDay = fixedToday.toEpochDay()
                )
            )
            repo.saveNote(NoteEntity(title = "Script", content = "Hook -> Body -> CTA", clientId = cid, projectId = pid))
            repo.saveGoal(CareerGoalEntity(title = "Hit 100k", targetMetric = GoalMetric.INCOME.name, targetValue = 100000.0))
            repo.setCalendarDayStatus(fixedToday.toEpochDay(), CalendarStatus.DONE, "Edited launch reel")

            val loaded = repo.getClientFullSafe(cid)!!
            repo.saveClient(loaded.copy(name = "Aarav Studios", perVideoPrice = 3500.0))
            assertEquals("Aarav Studios", repo.getClientHeaderSafe(cid)?.name)
            assertEquals(3500.0, repo.getClientHeaderSafe(cid)?.perVideoPrice ?: 0.0, 0.001)

            val proj = repo.getProjectFullSafe(pid)!!
            assertEquals(2000.0, proj.amountPaid, 0.001)
            assertEquals("PARTIAL", proj.paymentStatus)
            assertTrue(coord.status.value is SaveStatus.Saved)
        }
        val heapAfter = usedHeapMb()
        println("[STRESS_S1_SMALL] time=${elapsed}ms heapDelta=${String.format("%.2f", heapAfter - heapBefore)}MB")
        db.close()
    }

    // Scenario 2: Medium dataset (100 clients, 1,000 projects, 2,000 transactions)
    @Test
    fun scenario02_medium_dataset_benchmark() = runBlocking {
        val db = openDiskDb("stress_s2_${System.nanoTime()}.db")
        val repo = CareerRepository(db, prefs)
        repo.ensureDefaultsExist()

        val heapBefore = usedHeapMb()
        val seedMs = measureTimeMillis { seedBulkDataset(db, clients = 100, projects = 1_000, income = 1_500, expenses = 500) }
        val queryMs = measureTimeMillis {
            val cPage = repo.getClientsPage("", null, ClientSortOption.NAME, limit = 50, offset = 0)
            val pPage = repo.getProjectsPage("", todayEpoch = fixedToday.toEpochDay(), sortOption = ProjectSortOption.DATE_DESC, limit = 50, offset = 0)
            val incPage = repo.getIncomePage(query = "", startEpoch = null, endEpoch = null, limit = 50, offset = 0)
            assertEquals(50, cPage.items.size)
            assertEquals(100, cPage.totalCount)
            assertEquals(50, pPage.items.size)
            assertEquals(1_000, pPage.totalCount)
            assertEquals(1_500, incPage.totalCount)
        }
        val heapAfter = usedHeapMb()
        println("[STRESS_S2_MEDIUM] seed=${seedMs}ms query=${queryMs}ms heapDelta=${String.format("%.2f", heapAfter - heapBefore)}MB")
        db.close()
    }

    // Scenario 3: Large dataset (500 clients, 10,000 projects, 25,000 transactions)
    @Test
    fun scenario03_large_dataset_pagination_and_aggregates() = runBlocking {
        val db = openDiskDb("stress_s3_${System.nanoTime()}.db")
        val repo = CareerRepository(db, prefs)
        repo.ensureDefaultsExist()

        val heapBefore = usedHeapMb()
        val (expectedInc, expectedExp) = seedBulkDataset(db, clients = 500, projects = 10_000, income = 15_000, expenses = 10_000)
        val aggMs = measureTimeMillis {
            val metrics = repo.observeHomeMetrics(fixedToday, fixedToday.minusDays(365)).first()
            assertEquals(500, metrics.totalClients)
            assertEquals(10_000, metrics.totalProjects)
            assertEquals(expectedInc, metrics.totalEarnings, 0.01)
            assertEquals(expectedExp, metrics.totalExpenses, 0.01)
            val pPage = repo.getProjectsPage("Project 99", todayEpoch = fixedToday.toEpochDay(), limit = 50, offset = 0)
            assertTrue(pPage.items.isNotEmpty())
        }
        val heapAfter = usedHeapMb()
        println("[STRESS_S3_LARGE] 35.5k rows agg+search=${aggMs}ms heapDelta=${String.format("%.2f", heapAfter - heapBefore)}MB")
        db.close()
    }

    // Scenario 4: Very large dataset + >2.5 MB drafts, notes & editor profile (chunked reads avoid CursorWindow crash)
    @Test
    fun scenario04_very_large_blobs_and_chunked_drafts() = runBlocking {
        val db = openDiskDb("stress_s4_${System.nanoTime()}.db")
        val repo = CareerRepository(db, prefs)
        val draftManager = DraftManager(context, db.formDraftDao())
        repo.ensureDefaultsExist()

        val hugeInstructions = "INST_BLOCK_0123456789_".repeat(120_000) // ~2.64 MB
        val hugeNotes = "NOTE_CONTENT_ABCDEFGH_".repeat(120_000) // ~2.64 MB
        val hugeProfileNotes = "PROFILE_EXP_XYZ123456_".repeat(115_000) // ~2.53 MB

        val saveMs = measureTimeMillis {
            val cid = repo.saveClient(clientEntity(name = "HugeClient", instructions = hugeInstructions, notes = hugeNotes))
            repo.saveEditorProfile(EditorProfileEntity(id = 1, name = "Rohan", brandName = "Rohan Edits", personalNotes = hugeProfileNotes))
            val nid = repo.saveNote(NoteEntity(title = "Mega Script", content = hugeNotes, category = NoteCategory.SCRIPT.name))
            val draftRes = draftManager.saveClientDraft(ClientFormDraft(targetClientId = cid, name = "HugeDraft", instructions = hugeInstructions))
            assertTrue(draftRes.isSuccess)
            val noteDraftRes = draftManager.saveNoteDraft(NoteFormDraft(targetNoteId = nid, title = "HugeNoteDraft", content = hugeNotes))
            assertTrue(noteDraftRes.isSuccess)

            val loadedClient = repo.getClientFullSafe(cid)
            assertEquals(hugeInstructions.length, loadedClient?.instructions?.length)
            val headerOnly = repo.getClientHeaderSafe(cid)
            assertEquals("", headerOnly?.instructions)
            val loadedProfile = repo.getEditorProfileFullSafe()
            assertEquals(hugeProfileNotes.length, loadedProfile.personalNotes.length)
            val loadedDraft = draftManager.getClientDraft(cid)
            assertEquals(hugeInstructions.length, loadedDraft?.instructions?.length)
            val loadedNoteDraft = draftManager.getNoteDraft(nid)
            assertEquals(hugeNotes.length, loadedNoteDraft?.content?.length)
        }
        println("[STRESS_S4_HUGE_BLOBS] 3x >2.5MB save+read+drafts=${saveMs}ms heap=${String.format("%.2f", usedHeapMb())}MB")
        db.close()
    }

    // Scenario 5: Rapid concurrent writes, double-tap saves & concurrent drafts (Mutex ordering, zero duplicates)
    @Test
    fun scenario05_concurrent_writes_and_double_tap_guards() = runBlocking {
        val db = openDiskDb("stress_s5_${System.nanoTime()}.db")
        val coord = SaveCoordinator()
        val repo = CareerRepository(db, prefs, saveCoordinator = coord)
        val dm = DraftManager(context, db.formDraftDao())
        repo.ensureDefaultsExist()

        val elapsed = measureTimeMillis {
            coroutineScope {
                val jobs = (1..40).map { i ->
                    async(Dispatchers.IO) {
                        repo.saveClient(clientEntity(name = "Concurrent Client $i", price = i * 100.0))
                    }
                }
                val draftJobs = (1..25).map { i ->
                    async(Dispatchers.IO) {
                        dm.saveProjectDraft(ProjectFormDraft(title = "Draft v$i", notes = "Iteration $i"))
                    }
                }
                jobs.awaitAll()
                draftJobs.awaitAll()
            }
        }
        val count = db.clientDao().countFilteredClients("", null)
        assertEquals(40, count)
        val latestDraft = dm.getProjectDraft(null)
        assertNotNull(latestDraft)
        assertTrue(latestDraft!!.title.startsWith("Draft v"))

        val vm = MainViewModel(repo, backupManager, fixedDateProvider, dm, null, coord)
        val duplicateTitle = "DoubleTap Unique Client"
        vm.saveClient(clientEntity(name = duplicateTitle))
        vm.saveClient(clientEntity(name = duplicateTitle))
        vm.saveClient(clientEntity(name = duplicateTitle))
        var waited = 0
        while (coord.status.value is SaveStatus.Saving && waited < 50) {
            delay(50)
            waited++
        }
        delay(350)
        val matched = db.clientDao().countFilteredClients(duplicateTitle, null)
        assertEquals("Double-tap guard must prevent duplicate client inserts", 1, matched)
        println("[STRESS_S5_CONCURRENCY] 40 clients + 25 drafts=${elapsed}ms doubleTapCount=$matched")
        db.close()
    }

    // Scenario 6: Save & restore large dataset via AutoBackupVault + streaming JSON (no deadlock, checksum verified!)
    @Test
    fun scenario06_backup_and_restore_large_dataset_no_deadlock() = runBlocking {
        val dbName = "stress_s6_${System.nanoTime()}.db"
        val db = openDiskDb(dbName)
        val vaultDir = newTempDir("s6_vault")
        val coord = SaveCoordinator()
        val vault = AutoBackupVault(context, backupManager, vaultDirOverride = vaultDir)
        val repo = CareerRepository(db, prefs, saveCoordinator = coord, autoBackupVault = vault)
        repo.ensureDefaultsExist()

        val (expectedInc, expectedExp) = seedBulkDataset(db, clients = 150, projects = 2_000, income = 2_500, expenses = 800)

        val snapMs = measureTimeMillis {
            val snapRes = vault.createSnapshot(repo, reason = "Pre-wipe safety copy")
            assertTrue("Snapshot failed: ${snapRes.exceptionOrNull()}", snapRes.isSuccess)
            val snap = snapRes.getOrThrow()
            assertTrue(snap.isIntegrityValid)
            assertEquals(64, snap.sha256Hex.length)
        }

        val latestSnap = vault.getLatestValidSnapshot()!!
        // Simulate DB wipe/loss while keeping the safety backup vault intact
        db.clearAllTables()
        assertEquals(0, db.clientDao().countFilteredClients("", null))

        // Restore INSIDE writeCoordinator lock — proves the writeMutex reentrancy deadlock is FIXED!
        val restoreMs = measureTimeMillis {
            val res = coord.withSerializedWrite("Restoring verified safety backup") {
                vault.restoreSnapshot(latestSnap.id, repo, RestoreMode.REPLACE_ALL)
            }
            assertTrue("Restore failed: ${res.exceptionOrNull()}", res.isSuccess)
        }

        val metrics = repo.observeHomeMetrics(fixedToday, fixedToday.minusDays(365)).first()
        assertEquals(150, metrics.totalClients)
        assertEquals(2_000, metrics.totalProjects)
        assertEquals(expectedInc, metrics.totalEarnings, 0.01)
        assertEquals(expectedExp, metrics.totalExpenses, 0.01)
        assertTrue(db.runIntegrityCheck().first)
        println("[STRESS_S6_BACKUP_RESTORE] 5.45k rows snap=${snapMs}ms restore=${restoreMs}ms checksum=OK")
        db.close()
    }

    // Scenario 7: Simulated app restart after save (close DB, reopen fresh instances from disk)
    @Test
    fun scenario07_app_restart_after_save_persists_all_data() = runBlocking {
        val dbName = "stress_s7_restart_${System.nanoTime()}.db"
        val vaultDir = newTempDir("s7_vault")

        val db1 = openDiskDb(dbName)
        val vault1 = AutoBackupVault(context, backupManager, vaultDirOverride = vaultDir)
        val dm1 = DraftManager(context, db1.formDraftDao())
        val repo1 = CareerRepository(db1, prefs, autoBackupVault = vault1)
        repo1.ensureDefaultsExist()
        val cid = repo1.saveClient(clientEntity(name = "Persist Client", price = 4200.0))
        val pid = repo1.saveProject(projectEntity(clientId = cid, title = "Persist Project", amount = 8400.0))
        repo1.recordProjectPayment(pid, 4200.0, fixedToday.toEpochDay(), PaymentMethod.BANK_TRANSFER, "Half")
        dm1.saveClientDraft(ClientFormDraft(name = "Unfinished Draft", instructions = "Save before exit"))
        assertTrue(vault1.createSnapshot(repo1, "Before restart").isSuccess)
        db1.close()

        val db2 = openDiskDb(dbName)
        val vault2 = AutoBackupVault(context, backupManager, vaultDirOverride = vaultDir)
        val dm2 = DraftManager(context, db2.formDraftDao())
        val repo2 = CareerRepository(db2, prefs, autoBackupVault = vault2)
        assertEquals("Persist Client", repo2.getClientHeaderSafe(cid)?.name)
        assertEquals(4200.0, repo2.getProjectFullSafe(pid)?.amountPaid ?: 0.0, 0.001)
        assertEquals("Unfinished Draft", dm2.getClientDraft(null)?.name)
        assertEquals(1, vault2.listVerifiedSnapshots().count { it.isIntegrityValid })
        assertTrue(db2.runIntegrityCheck().first)
        db2.close()
    }

    // Scenario 8: Interrupted / failed saves preserve valid existing files & DB rows
    @Test
    fun scenario08_interrupted_and_failed_saves_preserve_valid_data() = runBlocking {
        val db = openDiskDb("stress_s8_${System.nanoTime()}.db")
        val testDir = newTempDir("s8_atomic")
        val repo = CareerRepository(db, prefs)
        repo.ensureDefaultsExist()

        // 1. AtomicFileWriter keeps valid file & .bak when promoting empty/interrupted temp file fails
        val target = File(testDir, "save.json")
        AtomicFileWriter.writeTextAtomically(target, """{"valid":true,"version":1}""", createBackup = true)
        val emptyTmp = File(testDir, "save.json.partial.tmp").apply { createNewFile() }
        val promoteFail = runCatching { AtomicFileWriter.promoteTempFile(emptyTmp, target) }
        assertTrue(promoteFail.isFailure)
        assertEquals("""{"valid":true,"version":1}""", target.readText())
        emptyTmp.delete()

        // 2. Mid-restore truncated stream rolls back transaction cleanly
        val cid = repo.saveClient(clientEntity(name = "Original Intact Client", price = 9999.0))
        val validJsonOut = ByteArrayOutputStream()
        backupManager.writeBackupJsonStreaming(validJsonOut, repo, compact = true)
        val truncatedBytes = validJsonOut.toByteArray().copyOf(validJsonOut.size() / 2)

        val restoreAttempt = runCatching {
            backupManager.restoreBackupStreaming(ByteArrayInputStream(truncatedBytes), repo, RestoreMode.REPLACE_ALL)
        }
        assertTrue("Truncated backup must fail", restoreAttempt.isFailure)
        assertEquals("Original Intact Client", repo.getClientHeaderSafe(cid)?.name)
        assertEquals(1, db.clientDao().countFilteredClients("", null))

        // 3. Stale .tmp cleanup removes orphaned temp files (>1h old) without touching real files
        val orphanTmp = File(testDir, "orphan.json.tmp").apply {
            writeText("garbage")
            setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)
        }
        AtomicFileWriter.cleanupStaleTempFiles(testDir)
        assertFalse(orphanTmp.exists())
        assertTrue(target.exists())

        // 4. Rolling backup fails gracefully if stream writer errors (simulated ENOSPC disk full)
        val badOut = object : OutputStream() {
            var written = 0
            override fun write(b: Int) {
                if (++written > 128) throw IOException("Simulated ENOSPC disk full")
            }
        }
        val exportAttempt = runCatching { backupManager.writeBackupJsonStreaming(badOut, repo) }
        assertTrue(exportAttempt.isFailure)
        assertEquals("Original Intact Client", repo.getClientHeaderSafe(cid)?.name)
        db.close()
    }

    // Scenario 9: Invalid & corrupted data handling + backup/draft fallback recovery
    @Test
    fun scenario09_invalid_and_corrupted_data_recovery() = runBlocking {
        val db = openDiskDb("stress_s9_${System.nanoTime()}.db")
        val vaultDir = newTempDir("s9_vault")
        val repo = CareerRepository(db, prefs)
        val dm = DraftManager(context, db.formDraftDao())
        val vault = AutoBackupVault(context, backupManager, vaultDirOverride = vaultDir)
        repo.ensureDefaultsExist()

        // 1. Validators reject NaN, Infinity, negative values, bad epochDay, bad rating
        assertEquals(0.0, SaveValidators.safeFiniteDouble(Double.NaN), 0.0)
        assertEquals(0.0, SaveValidators.safeFiniteDouble(Double.POSITIVE_INFINITY), 0.0)
        assertTrue(runCatching { SaveValidators.requireFiniteNonNegative(Double.NaN, "Price") }.isFailure)
        assertTrue(runCatching { SaveValidators.requireFinitePositive(Double.POSITIVE_INFINITY, "Amount") }.isFailure)
        assertTrue(runCatching { SaveValidators.requireValidEpochDay(Long.MAX_VALUE, "Date") }.isFailure)
        assertTrue(runCatching { SaveValidators.requireValidRating(99) }.isFailure)
        assertEquals(fixedToday, Formatters.safeLocalDate(Long.MAX_VALUE, fixedToday))
        assertEquals("0%", Formatters.formatPercent(Double.NaN))

        // 2. Repository rejects invalid client price / project rating / NaN payment
        assertTrue(runCatching { repo.saveClient(clientEntity(name = "Bad", price = -50.0)) }.isFailure)
        assertTrue(runCatching { repo.saveClient(clientEntity(name = "Bad2", price = Double.NaN)) }.isFailure)
        assertTrue(
            runCatching {
                repo.saveExpense(
                    ExpenseTransactionEntity(
                        category = ExpenseCategory.SOFTWARE.name,
                        description = "Bad",
                        amount = Double.POSITIVE_INFINITY,
                        dateEpochDay = fixedToday.toEpochDay()
                    )
                )
            }.isFailure
        )
        assertTrue(runCatching { repo.saveGoal(CareerGoalEntity(title = "Bad", targetValue = Double.NaN)) }.isFailure)

        // 3. Corrupted SQLite draft JSON falls back to valid .bak file mirror automatically
        dm.saveClientDraft(ClientFormDraft(name = "Good Draft", instructions = "Safe copy"))
        db.formDraftDao().saveDraft(FormDraftEntity("client_new", "{corrupted sqlite json!!!"))
        val draftPrimary = File(context.filesDir, "form_drafts/client_new.json")
        val draftBackup = File(context.filesDir, "form_drafts/client_new.json.bak")
        if (draftPrimary.exists()) {
            draftPrimary.copyTo(draftBackup, overwrite = true)
            draftPrimary.writeText("{corrupted primary file json!!!")
        }
        val recoveredDraft = dm.getClientDraft(null)
        assertNotNull("Draft should recover from .bak mirror", recoveredDraft)
        assertEquals("Good Draft", recoveredDraft?.name)

        // 4. Tampered AutoBackupVault snapshot is flagged invalid and restore is aborted
        repo.saveClient(clientEntity(name = "Verified Client"))
        val snap = vault.createSnapshot(repo, "Clean snapshot").getOrThrow()
        val snapFile = File(vaultDir, snap.fileName)
        snapFile.writeText(snapFile.readText() + " ")
        val checked = vault.listVerifiedSnapshots().first()
        assertFalse("Tampered file must fail SHA-256 verification", checked.isIntegrityValid)
        val tamperRestore = vault.restoreSnapshot(snap.id, repo, RestoreMode.REPLACE_ALL)
        assertTrue(tamperRestore.isFailure)

        // 5. Unsupported schemaVersion & malformed JSON rejected by inspectBackupStreaming
        val badSchema = """{"schemaVersion":99,"exportedAtMillis":1,"editorProfile":{"id":1,"name":"X","brandName":"Y","officialStartDateEpochDay":20000}}"""
        assertTrue(backupManager.inspectBackupStreaming(ByteArrayInputStream(badSchema.toByteArray())).isFailure)
        assertTrue(backupManager.inspectBackupStreaming(ByteArrayInputStream("NOT JSON".toByteArray())).isFailure)

        // 6. Orphan FK IDs inside backup restore do not crash with SQLiteConstraintException
        val orphanBackup = """
            {
              "schemaVersion": 2,
              "exportedAtMillis": 1700000000000,
              "editorProfile": {"id":1,"name":"Rohan","brandName":"Rohan Edits","profession":"Video Editor","officialStartDateEpochDay":20640},
              "clients": [],
              "projects": [{"id":1,"clientId":999,"category":"CLIENT_VIDEO","title":"Orphan Link","projectType":"YOUTUBE_LONG","priority":"NORMAL","projectDateEpochDay":20640,"projectAmount":1000.0,"paymentStatus":"PENDING","projectStatus":"PENDING"}],
              "incomeTransactions": [{"id":1,"source":"Orphan Inc","clientId":999,"projectId":888,"amount":500.0,"dateEpochDay":20640,"paymentMethod":"UPI"}],
              "notes": [{"id":1,"title":"Orphan Note","content":"Safe","clientId":999,"projectId":888}]
            }
        """.trimIndent()
        val orphanRestore = backupManager.restoreBackupStreaming(ByteArrayInputStream(orphanBackup.toByteArray()), repo, RestoreMode.REPLACE_ALL)
        assertEquals(3, orphanRestore.insertedCount)
        assertNull(repo.getProjectFullSafe(1)?.clientId)
        assertNull(repo.getNoteFullSafe(1)?.clientId)
        db.close()
    }

    // Scenario 10: Storage/memory pressure resilience + bounded diagnostic log cap
    @Test
    fun scenario10_memory_pressure_and_bounded_crash_logs() = runBlocking {
        val db = openDiskDb("stress_s10_${System.nanoTime()}.db")
        val repo = CareerRepository(db, prefs)
        repo.ensureDefaultsExist()

        CrashLogHelper.clearLogs(context)
        repeat(600) { idx ->
            CrashLogHelper.recordError(context, "STRESS", "Simulated diagnostic event #$idx " + "X".repeat(120))
        }
        val logText = CrashLogHelper.readRecentLogs(context)
        assertTrue("Log file must remain bounded (was ${logText.length} chars)", logText.length <= 70_000)
        assertTrue(logText.contains("#599"))

        val coord = SaveCoordinator()
        val guardedRepo = CareerRepository(db, prefs, saveCoordinator = coord)
        guardedRepo.saveClient(clientEntity(name = "Safe Before Close"))
        db.close()

        val closedWrite = runCatching {
            guardedRepo.saveClient(clientEntity(name = "After Close"))
        }
        assertTrue("Write to closed DB should return failure", closedWrite.isFailure)
        val status = coord.status.value
        assertTrue(
            "SaveStatus should reflect Failed, not hang in Saving (was $status, err=${closedWrite.exceptionOrNull()})",
            status is SaveStatus.Failed
        )
        assertNotNull(guardedRepo.lastStorageError.value)
        println("[STRESS_S10_RESILIENCE] logBytes=${logText.length} closedDbStatus=$status err=${closedWrite.exceptionOrNull()?.javaClass?.simpleName}")
    }
}
