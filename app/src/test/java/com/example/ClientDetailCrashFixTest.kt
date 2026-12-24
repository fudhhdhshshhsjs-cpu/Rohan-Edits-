package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupExportManager
import com.example.data.local.AppDatabase
import com.example.data.local.DraftManager
import com.example.data.local.PreferencesDataStore
import com.example.data.local.entity.ClientEntity
import com.example.data.local.entity.IncomeTransactionEntity
import com.example.data.local.entity.ProjectEntity
import com.example.data.model.ClientType
import com.example.data.model.PaymentMethod
import com.example.data.model.PaymentStatus
import com.example.data.model.PlatformType
import com.example.data.model.ProjectPriority
import com.example.data.model.ProjectStatus
import com.example.data.model.ProjectType
import com.example.data.model.VideoCategory
import com.example.data.repository.CareerRepository
import com.example.ui.navigation.RohanEditsAppShell
import com.example.ui.screens.ClientDetailScreen
import com.example.ui.theme.RohanEditsTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.util.DateProvider
import com.example.util.Formatters
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClientDetailCrashFixTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var prefs: PreferencesDataStore
    private lateinit var draftManager: DraftManager
    private lateinit var repository: CareerRepository
    private lateinit var backupManager: BackupExportManager
    private lateinit var viewModel: MainViewModel

    private val fixedToday = LocalDate.of(2026, 11, 20)
    private val fixedDateProvider = object : DateProvider {
        override fun today(): LocalDate = fixedToday
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = AppDatabase.createInMemory(context)
        prefs = PreferencesDataStore(context)
        draftManager = DraftManager(context)
        repository = CareerRepository(db, prefs)
        backupManager = BackupExportManager()
        runBlocking { repository.ensureDefaultsExist() }
        viewModel = MainViewModel(repository, backupManager, fixedDateProvider, draftManager)
    }

    @After
    fun tearDown() {
        if (db.isOpen) {
            db.close()
        }
    }

    @Test
    fun exactBugReproducer_clickMoinInClientsTab_withCollidingProjectAndPaymentIds_opensClientDetailWithoutCrash() {
        val moinId = runBlocking {
            val cid = repository.saveClient(
                ClientEntity(
                    name = "Moin",
                    platform = PlatformType.YOUTUBE.name,
                    clientType = ClientType.REGULAR.name,
                    mobileNumber = "+91 9876543210",
                    firstProjectDateEpochDay = fixedToday.minusDays(30).toEpochDay(),
                    preferredEditingStyle = "Fast Cuts + SFX",
                    perVideoPrice = 1500.0,
                    instructions = "Use punchy captions and 60fps export.",
                    additionalNotes = "Reliable repeat client."
                )
            )
            // Create multiple projects & payments so SQLite auto-increment IDs collide (project id=1,2 and income id=1,2)
            val proj1Id = repository.saveProject(
                ProjectEntity(
                    clientId = cid,
                    category = VideoCategory.CLIENT_VIDEO.name,
                    title = "Moin Tech Review Ep 1",
                    projectType = ProjectType.VLOGS.name,
                    priority = ProjectPriority.HIGH.name,
                    videoDuration = "12:30",
                    projectDateEpochDay = fixedToday.minusDays(5).toEpochDay(),
                    projectAmount = 1500.0,
                    paymentStatus = PaymentStatus.UNPAID.name,
                    projectStatus = ProjectStatus.COMPLETED.name
                )
            )
            val proj2Id = repository.saveProject(
                ProjectEntity(
                    clientId = cid,
                    category = VideoCategory.CLIENT_VIDEO.name,
                    title = "Moin Shorts Pack",
                    projectType = ProjectType.REELS_SHORTS.name,
                    priority = ProjectPriority.NORMAL.name,
                    videoDuration = "01:00",
                    projectDateEpochDay = fixedToday.toEpochDay(),
                    projectAmount = 2000.0,
                    paymentStatus = PaymentStatus.UNPAID.name,
                    projectStatus = ProjectStatus.IN_PROGRESS.name
                )
            )
            val pay1Id = repository.recordProjectPayment(
                projectId = proj1Id,
                amount = 1500.0,
                dateEpochDay = fixedToday.minusDays(2).toEpochDay(),
                paymentMethod = PaymentMethod.UPI,
                notes = "Full payment for Ep 1"
            )
            val pay2Id = repository.recordProjectPayment(
                projectId = proj2Id,
                amount = 1000.0,
                dateEpochDay = fixedToday.toEpochDay(),
                paymentMethod = PaymentMethod.BANK_TRANSFER,
                notes = "50% advance"
            )
            // Confirm IDs genuinely collide (previously threw IllegalArgumentException: Key "1" was already used)
            assertEquals(proj1Id, pay1Id)
            assertEquals(proj2Id, pay2Id)
            cid
        }
        viewModel.reloadAllPagedLists()

        composeTestRule.setContent {
            RohanEditsAppShell(viewModel = viewModel)
        }
        composeTestRule.waitForIdle()

        // Step 1: Open Clients section
        composeTestRule.onNodeWithTag("nav_clients").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clients_screen").assertIsDisplayed()
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Moin").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        // Step 2 & 3: Find client "Moin" and click on Moin's card/name
        composeTestRule.onNodeWithTag("clients_screen")
            .performScrollToNode(hasTestTag("client_card_$moinId"))
        composeTestRule.onNodeWithTag("client_card_$moinId").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.waitUntil(5_000) {
            try {
                composeTestRule.onNodeWithTag("client_detail_screen").assertExists()
                true
            } catch (_: Throwable) {
                false
            }
        }
        composeTestRule.waitForIdle()

        // Step 4: Verify Client Detail opens cleanly with Moin's info, projects, and payments
        composeTestRule.onNodeWithTag("client_detail_screen").assertIsDisplayed()
        composeTestRule.onNodeWithText("Moin").assertIsDisplayed()

        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Project History (2)"))
        composeTestRule.onNodeWithText("Project History (2)").assertIsDisplayed()

        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Moin Tech Review Ep 1"))
        composeTestRule.onNodeWithText("Moin Tech Review Ep 1").assertIsDisplayed()

        // Scroll down to Recent Payments section inside the same LazyColumn (previously crashed here too)
        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Recent Payments (2)"))
        composeTestRule.onNodeWithText("Recent Payments (2)").assertIsDisplayed()

        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Payment: Moin Shorts Pack"))
        composeTestRule.onNodeWithText("Payment: Moin Shorts Pack").assertIsDisplayed()
    }

    @Test
    fun clientDetail_manyProjectsAndManyPayments_paginatesCleanlyWithoutCrash() {
        val moinId = runBlocking {
            val cid = repository.saveClient(
                ClientEntity(
                    name = "Moin High Volume",
                    platform = PlatformType.INSTAGRAM.name,
                    clientType = ClientType.REGULAR.name,
                    perVideoPrice = 1000.0
                )
            )
            val projects = (1..125).map { idx ->
                ProjectEntity(
                    clientId = cid,
                    category = VideoCategory.CLIENT_VIDEO.name,
                    title = "Reel Batch #$idx",
                    projectType = ProjectType.REELS_SHORTS.name,
                    priority = ProjectPriority.NORMAL.name,
                    projectDateEpochDay = fixedToday.minusDays(idx.toLong()).toEpochDay(),
                    projectAmount = 1000.0,
                    amountPaid = 1000.0,
                    paymentStatus = PaymentStatus.PAID.name,
                    projectStatus = ProjectStatus.COMPLETED.name
                )
            }
            db.projectDao().insertAllProjects(projects)

            val payments = (1..85).map { idx ->
                IncomeTransactionEntity(
                    source = "Batch Payment #$idx",
                    clientId = cid,
                    clientNameSnapshot = "Moin High Volume",
                    amount = 1000.0,
                    dateEpochDay = fixedToday.minusDays(idx.toLong()).toEpochDay(),
                    paymentMethod = PaymentMethod.UPI.name
                )
            }
            db.incomeDao().insertAllIncome(payments)
            cid
        }

        // Verify ViewModel paged loader directly
        runBlocking {
            val page1 = viewModel.loadClientDetail(moinId)
            assertFalse(page1.isLoading)
            assertNull(page1.errorMessage)
            assertEquals(125, page1.totalProjects)
            assertEquals(50, page1.projects.size)
            assertTrue(page1.hasMoreProjects)
            assertEquals(85, page1.totalPaymentsCount)
            assertEquals(50, page1.payments.size)
            assertTrue(page1.hasMorePayments)

            val page2 = viewModel.loadMoreClientProjects(page1)
            assertEquals(100, page2.projects.size)
            assertTrue(page2.hasMoreProjects)

            val page3 = viewModel.loadMoreClientProjects(page2)
            assertEquals(125, page3.projects.size)
            assertFalse(page3.hasMoreProjects)

            val payPage2 = viewModel.loadMoreClientPayments(page3)
            assertEquals(85, payPage2.payments.size)
            assertFalse(payPage2.hasMorePayments)
        }

        // Verify UI renders and Load More works inside LazyColumn
        composeTestRule.setContent {
            RohanEditsTheme {
                val state = viewModel.uiState.value
                ClientDetailScreen(
                    clientId = moinId,
                    uiState = state,
                    viewModel = viewModel,
                    onEditClient = {},
                    onAddProjectForClient = {},
                    onViewAllClientProjects = {},
                    onOpenProject = {},
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Moin High Volume").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Project History (125)"))
        composeTestRule.onNodeWithText("Project History (125)").assertIsDisplayed()

        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasTestTag("client_projects_load_more"))
        composeTestRule.onNodeWithTag("client_projects_load_more").performClick()
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Load More Projects (75 remaining)").fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Load More Projects (25 remaining)"))
        composeTestRule.onNodeWithText("Load More Projects (25 remaining)").assertIsDisplayed()

        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasTestTag("client_payments_load_more"))
        composeTestRule.onNodeWithTag("client_payments_load_more").performClick()
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Load More Payments (35 remaining)").fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Batch Payment #85"))
        composeTestRule.onNodeWithText("Batch Payment #85").assertIsDisplayed()
    }

    @Test
    fun clientDetail_withHugeOver2MbNotesAndInstructions_loadsWithoutCursorWindowOrOomCrash() {
        val hugeInstructions = buildString(2_600_000) {
            repeat(26_000) { append("Instruction line 0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ\n") }
        }
        val hugeNotes = buildString(2_650_000) {
            repeat(27_000) { append("Client note line 0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ\n") }
        }
        val hugeProjectFeedback = buildString(2_400_000) {
            repeat(24_000) { append("Feedback block 0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ\n") }
        }

        val moinId = runBlocking {
            val cid = repository.saveClient(
                ClientEntity(
                    name = "Moin Massive Blobs",
                    platform = PlatformType.YOUTUBE.name,
                    clientType = ClientType.REGULAR.name,
                    instructions = hugeInstructions,
                    additionalNotes = hugeNotes
                )
            )
            repository.saveProject(
                ProjectEntity(
                    clientId = cid,
                    category = VideoCategory.CLIENT_VIDEO.name,
                    title = "Feature Documentary Edit",
                    projectType = ProjectType.MOTION_GRAPHICS.name,
                    priority = ProjectPriority.HIGH.name,
                    projectDateEpochDay = fixedToday.toEpochDay(),
                    projectAmount = 25000.0,
                    paymentStatus = PaymentStatus.UNPAID.name,
                    projectStatus = ProjectStatus.IN_PROGRESS.name,
                    clientFeedback = hugeProjectFeedback,
                    additionalNotes = hugeProjectFeedback
                )
            )
            cid
        }

        runBlocking {
            val detail = viewModel.loadClientDetail(moinId)
            assertFalse(detail.isLoading)
            assertNull(detail.errorMessage)
            assertNotNull(detail.client)
            // Preview in detail state is bounded cleanly so RAM never spikes
            assertTrue((detail.client?.instructions?.length ?: 0) <= 4001)
            assertTrue((detail.client?.additionalNotes?.length ?: 0) <= 4001)
            // Exact stored char count is still preserved & surfaced to the user
            assertEquals(hugeInstructions.length, detail.instructionsCharCount)
            assertEquals(hugeNotes.length, detail.notesCharCount)
            assertEquals(1, detail.projects.size)

            // Full reader still recovers the complete >2.6 MB record for editing
            val fullClient = viewModel.getClientFullSafe(moinId)
            assertNotNull(fullClient)
            assertEquals(hugeInstructions.length, fullClient?.instructions?.length)
            assertEquals(hugeNotes.length, fullClient?.additionalNotes?.length)
        }

        composeTestRule.setContent {
            RohanEditsTheme {
                ClientDetailScreen(
                    clientId = moinId,
                    uiState = viewModel.uiState.value,
                    viewModel = viewModel,
                    onEditClient = {},
                    onAddProjectForClient = {},
                    onViewAllClientProjects = {},
                    onOpenProject = {},
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Moin Massive Blobs").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Read more (${hugeInstructions.length} chars)"))
        composeTestRule.onNodeWithText("Read more (${hugeInstructions.length} chars)").assertIsDisplayed()

        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Feature Documentary Edit"))
        composeTestRule.onNodeWithText("Feature Documentary Edit").assertIsDisplayed()
    }

    @Test
    fun clientDetail_emptyClientNoProjectsNoPayments_rendersEmptyStatesGracefully() {
        val emptyClientId = runBlocking {
            repository.saveClient(
                ClientEntity(
                    name = "Empty Client",
                    platform = PlatformType.OTHER.name,
                    clientType = ClientType.NEW.name
                )
            )
        }

        composeTestRule.setContent {
            RohanEditsTheme {
                ClientDetailScreen(
                    clientId = emptyClientId,
                    uiState = viewModel.uiState.value,
                    viewModel = viewModel,
                    onEditClient = {},
                    onAddProjectForClient = {},
                    onViewAllClientProjects = {},
                    onOpenProject = {},
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Empty Client").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("No projects for Empty Client"))
        composeTestRule.onNodeWithText("No projects for Empty Client").assertIsDisplayed()

        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("No payments recorded for this client yet."))
        composeTestRule.onNodeWithText("No payments recorded for this client yet.").assertIsDisplayed()
    }

    @Test
    fun clientDetail_invalidIdsCorruptedDatesAndDbErrors_handledGracefullyWithoutCrash() {
        // Test out-of-range epochDay and NaN currency formatters
        assertEquals("Invalid date", Formatters.formatDate(999_999_999_999L))
        assertEquals("Invalid date", Formatters.formatDate(-999_999_999_999L))
        assertEquals("₹0", Formatters.formatCurrency(Double.NaN, "₹"))

        // Invalid & nonexistent IDs return clean empty ClientDetailState
        runBlocking {
            val negativeState = viewModel.loadClientDetail(-1L)
            assertFalse(negativeState.isLoading)
            assertNull(negativeState.client)
            assertNull(negativeState.errorMessage)

            val missingState = viewModel.loadClientDetail(999_999L)
            assertFalse(missingState.isLoading)
            assertNull(missingState.client)
            assertNull(missingState.errorMessage)
        }

        // Corrupted DB row (extreme epochDay & 0 price) already on disk renders safely in Compose
        val weirdClientId = runBlocking {
            val cid = db.clientDao().insertClient(
                ClientEntity(
                    name = "Moin Corrupted Dates",
                    platform = PlatformType.YOUTUBE.name,
                    clientType = ClientType.OLD.name,
                    firstProjectDateEpochDay = 999_999_999_999L,
                    perVideoPrice = 0.0
                )
            )
            db.projectDao().insertProject(
                ProjectEntity(
                    clientId = cid,
                    category = VideoCategory.CLIENT_VIDEO.name,
                    title = "Weird Date Project",
                    projectType = ProjectType.OTHER.name,
                    priority = ProjectPriority.LOW.name,
                    projectDateEpochDay = -999_999_999_999L,
                    projectAmount = 500.0,
                    paymentStatus = PaymentStatus.UNPAID.name,
                    projectStatus = ProjectStatus.PENDING.name
                )
            )
            cid
        }

        composeTestRule.setContent {
            RohanEditsTheme {
                ClientDetailScreen(
                    clientId = weirdClientId,
                    uiState = viewModel.uiState.value,
                    viewModel = viewModel,
                    onEditClient = {},
                    onAddProjectForClient = {},
                    onViewAllClientProjects = {},
                    onOpenProject = {},
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Moin Corrupted Dates").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("client_detail_screen")
            .performScrollToNode(hasText("Weird Date Project"))
        composeTestRule.onNodeWithText("Weird Date Project").assertIsDisplayed()

        // Closed database triggers graceful error state instead of uncaught coroutine exception
        db.close()
        runBlocking {
            val errorState = viewModel.loadClientDetail(weirdClientId)
            assertFalse(errorState.isLoading)
            assertNull(errorState.client)
            assertNotNull(errorState.errorMessage)
        }
    }

    @Test
    fun existingBusinessDataPreservedAcrossAppRestart_clientMoinOpensAfterReopen() {
        val dbFile = File(context.cacheDir, "test_moin_restart_persistence.db")
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()

        var savedMoinId = 0L
        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val repo1 = CareerRepository(db1, prefs)
            runBlocking {
                repo1.ensureDefaultsExist()
                savedMoinId = repo1.saveClient(
                    ClientEntity(
                        name = "Moin",
                        platform = PlatformType.YOUTUBE.name,
                        clientType = ClientType.REGULAR.name,
                        perVideoPrice = 3000.0,
                        instructions = "Color grade with Rec709 LUT"
                    )
                )
                val pid = repo1.saveProject(
                    ProjectEntity(
                        clientId = savedMoinId,
                        category = VideoCategory.CLIENT_VIDEO.name,
                        title = "Moin Vlog #42",
                        projectType = ProjectType.VLOGS.name,
                        priority = ProjectPriority.NORMAL.name,
                        projectDateEpochDay = fixedToday.toEpochDay(),
                        projectAmount = 3000.0,
                        paymentStatus = PaymentStatus.UNPAID.name,
                        projectStatus = ProjectStatus.COMPLETED.name
                    )
                )
                repo1.recordProjectPayment(pid, 3000.0, fixedToday.toEpochDay(), PaymentMethod.UPI)
            }
        } finally {
            db1.close()
        }

        // Simulate full app restart by opening the same database file with fresh instances
        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val repo2 = CareerRepository(db2, prefs)
            val vm2 = MainViewModel(repo2, backupManager, fixedDateProvider, draftManager)

            val detail = runBlocking { vm2.loadClientDetail(savedMoinId) }
            assertFalse(detail.isLoading)
            assertNull(detail.errorMessage)
            assertEquals("Moin", detail.client?.name)
            assertEquals("Color grade with Rec709 LUT", detail.client?.instructions)
            assertEquals(1, detail.totalProjects)
            assertEquals(3000.0, detail.totalEarningsReceived, 0.01)
            assertEquals(1, detail.payments.size)

            composeTestRule.setContent {
                RohanEditsTheme {
                    ClientDetailScreen(
                        clientId = savedMoinId,
                        uiState = vm2.uiState.value,
                        viewModel = vm2,
                        onEditClient = {},
                        onAddProjectForClient = {},
                        onViewAllClientProjects = {},
                        onOpenProject = {},
                        onNavigateBack = {}
                    )
                }
            }
            composeTestRule.waitUntil(5_000) {
                composeTestRule.onAllNodesWithText("Moin").fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("client_detail_screen")
                .performScrollToNode(hasText("Moin Vlog #42"))
            composeTestRule.onNodeWithText("Moin Vlog #42").assertIsDisplayed()
        } finally {
            db2.close()
            dbFile.delete()
            File("${dbFile.path}-wal").delete()
            File("${dbFile.path}-shm").delete()
        }
    }
}
