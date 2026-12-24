package com.example.ui.navigation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.local.SaveStatus
import com.example.data.model.ThemeMode
import kotlinx.coroutines.delay
import com.example.ui.screens.AboutAppScreen
import com.example.ui.screens.AnalyticsScreen
import com.example.ui.screens.AppSettingsScreen
import com.example.ui.screens.BackupRestoreScreen
import com.example.ui.screens.BudgetScreen
import com.example.ui.screens.CalendarScreen
import com.example.ui.screens.CareerGoalsScreen
import com.example.ui.screens.ClientDetailScreen
import com.example.ui.screens.ClientFormScreen
import com.example.ui.screens.ClientsHubScreen
import com.example.ui.screens.EditorInfoScreen
import com.example.ui.screens.ExportDataScreen
import com.example.ui.screens.GlobalSearchScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.MoreMenuScreen
import com.example.ui.screens.NotesScreen
import com.example.ui.screens.ProjectDetailScreen
import com.example.ui.screens.ProjectFormScreen
import com.example.ui.theme.RohanEditsTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.UiEvent
import com.example.util.DeadlineNotificationHelper

object Routes {
    const val HOME = "home"
    const val CLIENTS = "clients"
    const val CALENDAR = "calendar"
    const val BUDGET = "budget"
    const val MORE = "more"

    const val CLIENT_DETAIL = "client_detail/{clientId}"
    const val CLIENT_FORM = "client_form?clientId={clientId}"
    const val PROJECT_DETAIL = "project_detail/{projectId}"
    const val PROJECT_FORM = "project_form?projectId={projectId}&clientId={clientId}"

    const val ANALYTICS = "analytics"
    const val NOTES = "notes"
    const val CAREER_GOALS = "career_goals"
    const val EDITOR_INFO = "editor_info"
    const val SETTINGS = "settings"
    const val BACKUP_RESTORE = "backup_restore"
    const val EXPORT_DATA = "export_data"
    const val ABOUT_APP = "about_app"
    const val GLOBAL_SEARCH = "global_search"

    fun clientDetail(clientId: Long) = "client_detail/$clientId"
    fun clientForm(clientId: Long? = null) = if (clientId != null) "client_form?clientId=$clientId" else "client_form"
    fun projectDetail(projectId: Long) = "project_detail/$projectId"
    fun projectForm(projectId: Long? = null, clientId: Long? = null): String {
        val params = buildList {
            if (projectId != null) add("projectId=$projectId")
            if (clientId != null) add("clientId=$clientId")
        }
        return if (params.isEmpty()) "project_form" else "project_form?${params.joinToString("&")}"
    }
}

data class TopLevelTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val topLevelTabs = listOf(
    TopLevelTab(Routes.HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
    TopLevelTab(Routes.CLIENTS, "Clients", Icons.Filled.Group, Icons.Outlined.Group, "nav_clients"),
    TopLevelTab(Routes.CALENDAR, "Calendar", Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth, "nav_calendar"),
    TopLevelTab(Routes.BUDGET, "Budget", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet, "nav_budget"),
    TopLevelTab(Routes.MORE, "More", Icons.Filled.GridView, Icons.Outlined.GridView, "nav_more")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RohanEditsAppShell(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val storageError by viewModel.storageError.collectAsStateWithLifecycle()
    val saveStatus by viewModel.saveStatus.collectAsStateWithLifecycle()
    val dbHealthIssue by viewModel.dbHealthIssue.collectAsStateWithLifecycle()
    val themeMode = ThemeMode.fromName(uiState.settings.themeMode)
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(saveStatus) {
        if (saveStatus is SaveStatus.Saved) {
            delay(2200L)
            viewModel.clearSaveStatus()
        }
    }

    // Shared cross-tab intents for Clients/Projects hub & Budget quick actions
    var showProjectsInHub by remember { mutableStateOf(false) }
    var hubClientFilterId by remember { mutableStateOf<Long?>(null) }
    var pendingBudgetDialog by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDate()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(uiState.settings.deadlineRemindersEnabled, uiState.home.totalProjects, uiState.today) {
        if (uiState.settings.deadlineRemindersEnabled && uiState.home.totalProjects > 0) {
            val dueProjects = viewModel.getDueOrOverdueProjectsForReminder(uiState.today)
            if (dueProjects.isNotEmpty()) {
                DeadlineNotificationHelper.notifyUpcomingDeadlines(
                    context = context,
                    projects = dueProjects,
                    today = uiState.today
                )
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is UiEvent.ShowSnackbar -> {
                    launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(event.message)
                    }
                }
            }
        }
    }

    fun safeNavigate(route: String) {
        val currentEntry = navController.currentBackStackEntry
        if (currentEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED) {
            navController.navigate(route) {
                launchSingleTop = true
            }
        }
    }

    fun safePopBackStack() {
        val currentEntry = navController.currentBackStackEntry
        if (currentEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED &&
            navController.previousBackStackEntry != null
        ) {
            navController.popBackStack()
        }
    }

    fun navigateTopLevel(route: String) {
        val currentRoute = navController.currentBackStackEntry?.destination?.route
        if (currentRoute == route) return
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    RohanEditsTheme(themeMode = themeMode) {
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentDestination = navBackStackEntry?.destination
        val currentRoute = currentDestination?.route

        val isTopLevel = topLevelTabs.any { it.route == currentRoute }

        val topBarTitle = when {
            currentRoute == Routes.HOME -> "Rohan Edits"
            currentRoute == Routes.CLIENTS -> if (showProjectsInHub) "Projects" else "Clients"
            currentRoute == Routes.CALENDAR -> "Editing Calendar"
            currentRoute == Routes.BUDGET -> "Budget & Ledger"
            currentRoute == Routes.MORE -> "More"
            currentRoute?.startsWith("client_detail") == true -> "Client Profile"
            currentRoute?.startsWith("client_form") == true -> {
                val cid = navBackStackEntry?.arguments?.getLong("clientId") ?: -1L
                if (cid > 0L) "Edit Client" else "Add Client"
            }
            currentRoute?.startsWith("project_detail") == true -> "Project Details"
            currentRoute?.startsWith("project_form") == true -> {
                val pid = navBackStackEntry?.arguments?.getLong("projectId") ?: -1L
                if (pid > 0L) "Edit Project" else "Add Project"
            }
            currentRoute == Routes.ANALYTICS -> "Analytics Dashboard"
            currentRoute == Routes.NOTES -> "Notes & Scripts"
            currentRoute == Routes.CAREER_GOALS -> "Career Goals"
            currentRoute == Routes.EDITOR_INFO -> "Editor Info"
            currentRoute == Routes.SETTINGS -> "App Settings"
            currentRoute == Routes.BACKUP_RESTORE -> "Backup & Storage"
            currentRoute == Routes.EXPORT_DATA -> "Export Data"
            currentRoute == Routes.ABOUT_APP -> "About App"
            currentRoute == Routes.GLOBAL_SEARCH -> "Search"
            else -> "Rohan Edits"
        }

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                Column {
                    TopAppBar(
                        title = {
                            Text(
                                text = topBarTitle,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        navigationIcon = {
                            if (!isTopLevel) {
                                IconButton(
                                    onClick = { safePopBackStack() },
                                    modifier = Modifier.testTag("topbar_back_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            }
                        },
                        actions = {
                            if (isTopLevel) {
                                IconButton(
                                    onClick = { safeNavigate(Routes.GLOBAL_SEARCH) },
                                    modifier = Modifier.testTag("topbar_search_button")
                                ) {
                                    Icon(Icons.Default.Search, contentDescription = "Global Search")
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                    if (!dbHealthIssue.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("db_health_banner")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = dbHealthIssue!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { safeNavigate(Routes.BACKUP_RESTORE) }) {
                                    Text("Recover")
                                }
                                TextButton(onClick = { viewModel.dismissDbHealthIssue() }) {
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                    when (val status = saveStatus) {
                        is SaveStatus.Saving -> {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("save_status_banner")
                            ) {
                                Text(
                                    text = "Saving ${status.label}…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                            }
                        }
                        is SaveStatus.Saved -> {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("save_status_banner")
                            ) {
                                Text(
                                    text = "All changes saved safely",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                            }
                        }
                        is SaveStatus.Failed -> {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("save_status_banner")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Save failed (${status.label}): ${status.message}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { viewModel.clearSaveStatus() }) {
                                        Text("OK")
                                    }
                                }
                            }
                        }
                        SaveStatus.Idle -> Unit
                    }
                    if (!storageError.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = storageError!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { viewModel.clearStorageError() }) {
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                }
            },
            bottomBar = {
                if (isTopLevel) {
                    Column {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp
                        ) {
                            topLevelTabs.forEach { tab ->
                                val selected = currentDestination?.hierarchy?.any { it.route == tab.route } == true
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = {
                                        if (tab.route == Routes.CLIENTS) {
                                            showProjectsInHub = false
                                        }
                                        navigateTopLevel(tab.route)
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                NavHost(
                    navController = navController,
                    startDestination = Routes.HOME,
                    modifier = Modifier.widthIn(max = 840.dp),
                    enterTransition = { fadeIn(animationSpec = tween(150, easing = FastOutSlowInEasing)) },
                    exitTransition = { fadeOut(animationSpec = tween(110, easing = FastOutSlowInEasing)) },
                    popEnterTransition = { fadeIn(animationSpec = tween(150, easing = FastOutSlowInEasing)) },
                    popExitTransition = { fadeOut(animationSpec = tween(110, easing = FastOutSlowInEasing)) }
                ) {
                    composable(Routes.HOME) {
                        HomeScreen(
                            uiState = uiState,
                            onAddClient = { safeNavigate(Routes.clientForm()) },
                            onAddProject = { safeNavigate(Routes.projectForm()) },
                            onAddIncome = {
                                pendingBudgetDialog = "income"
                                navigateTopLevel(Routes.BUDGET)
                            },
                            onAddExpense = {
                                pendingBudgetDialog = "expense"
                                navigateTopLevel(Routes.BUDGET)
                            },
                            onOpenCalendar = { navigateTopLevel(Routes.CALENDAR) },
                            onViewAllProjects = {
                                showProjectsInHub = true
                                hubClientFilterId = null
                                navigateTopLevel(Routes.CLIENTS)
                            },
                            onOpenProject = { projectId ->
                                safeNavigate(Routes.projectDetail(projectId))
                            }
                        )
                    }

                    composable(Routes.CLIENTS) {
                        ClientsHubScreen(
                            uiState = uiState,
                            viewModel = viewModel,
                            showProjectsTab = showProjectsInHub,
                            onTabChange = { showProjectsInHub = it },
                            onAddClient = { safeNavigate(Routes.clientForm()) },
                            onOpenClient = { clientId ->
                                safeNavigate(Routes.clientDetail(clientId))
                            },
                            onAddProject = { safeNavigate(Routes.projectForm()) },
                            onOpenProject = { projectId ->
                                safeNavigate(Routes.projectDetail(projectId))
                            },
                            initialClientFilterId = hubClientFilterId,
                            onClearClientFilter = { hubClientFilterId = null }
                        )
                    }

                    composable(Routes.CALENDAR) {
                        CalendarScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.BUDGET) {
                        BudgetScreen(
                            uiState = uiState,
                            viewModel = viewModel,
                            initialDialogType = pendingBudgetDialog,
                            onConsumeInitialDialog = { pendingBudgetDialog = null }
                        )
                    }

                    composable(Routes.MORE) {
                        MoreMenuScreen(
                            uiState = uiState,
                            onOpenAnalytics = { safeNavigate(Routes.ANALYTICS) },
                            onOpenNotes = { safeNavigate(Routes.NOTES) },
                            onOpenGoals = { safeNavigate(Routes.CAREER_GOALS) },
                            onOpenEditorInfo = { safeNavigate(Routes.EDITOR_INFO) },
                            onOpenSettings = { safeNavigate(Routes.SETTINGS) },
                            onOpenBackupRestore = { safeNavigate(Routes.BACKUP_RESTORE) },
                            onOpenExportData = { safeNavigate(Routes.EXPORT_DATA) },
                            onOpenAboutApp = { safeNavigate(Routes.ABOUT_APP) }
                        )
                    }

                    composable(
                        route = Routes.CLIENT_DETAIL,
                        arguments = listOf(navArgument("clientId") { type = NavType.LongType })
                    ) { entry ->
                        val clientId = entry.arguments?.getLong("clientId") ?: 0L
                        ClientDetailScreen(
                            clientId = clientId,
                            uiState = uiState,
                            viewModel = viewModel,
                            onEditClient = { id -> safeNavigate(Routes.clientForm(id)) },
                            onAddProjectForClient = { id -> safeNavigate(Routes.projectForm(clientId = id)) },
                            onViewAllClientProjects = { id ->
                                hubClientFilterId = id
                                showProjectsInHub = true
                                navigateTopLevel(Routes.CLIENTS)
                            },
                            onOpenProject = { pid -> safeNavigate(Routes.projectDetail(pid)) },
                            onNavigateBack = { safePopBackStack() }
                        )
                    }

                    composable(
                        route = Routes.CLIENT_FORM,
                        arguments = listOf(
                            navArgument("clientId") {
                                type = NavType.LongType
                                defaultValue = -1L
                            }
                        )
                    ) { entry ->
                        val cid = entry.arguments?.getLong("clientId")?.takeIf { it > 0L }
                        ClientFormScreen(
                            clientId = cid,
                            uiState = uiState,
                            viewModel = viewModel,
                            onSaved = { safePopBackStack() }
                        )
                    }

                    composable(
                        route = Routes.PROJECT_DETAIL,
                        arguments = listOf(navArgument("projectId") { type = NavType.LongType })
                    ) { entry ->
                        val projectId = entry.arguments?.getLong("projectId") ?: 0L
                        ProjectDetailScreen(
                            projectId = projectId,
                            uiState = uiState,
                            viewModel = viewModel,
                            onEditProject = { id -> safeNavigate(Routes.projectForm(projectId = id)) },
                            onOpenClient = { cid -> safeNavigate(Routes.clientDetail(cid)) },
                            onNavigateBack = { safePopBackStack() }
                        )
                    }

                    composable(
                        route = Routes.PROJECT_FORM,
                        arguments = listOf(
                            navArgument("projectId") {
                                type = NavType.LongType
                                defaultValue = -1L
                            },
                            navArgument("clientId") {
                                type = NavType.LongType
                                defaultValue = -1L
                            }
                        )
                    ) { entry ->
                        val pid = entry.arguments?.getLong("projectId")?.takeIf { it > 0L }
                        val cid = entry.arguments?.getLong("clientId")?.takeIf { it > 0L }
                        ProjectFormScreen(
                            projectId = pid,
                            preselectedClientId = cid,
                            uiState = uiState,
                            viewModel = viewModel,
                            onSaved = { safePopBackStack() }
                        )
                    }

                    composable(Routes.ANALYTICS) {
                        AnalyticsScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.NOTES) {
                        NotesScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.CAREER_GOALS) {
                        CareerGoalsScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.EDITOR_INFO) {
                        EditorInfoScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.SETTINGS) {
                        AppSettingsScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.BACKUP_RESTORE) {
                        BackupRestoreScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.EXPORT_DATA) {
                        ExportDataScreen(uiState = uiState, viewModel = viewModel)
                    }

                    composable(Routes.ABOUT_APP) {
                        AboutAppScreen(uiState = uiState)
                    }

                    composable(Routes.GLOBAL_SEARCH) {
                        GlobalSearchScreen(
                            uiState = uiState,
                            viewModel = viewModel,
                            onOpenClient = { cid -> safeNavigate(Routes.clientDetail(cid)) },
                            onOpenProject = { pid -> safeNavigate(Routes.projectDetail(pid)) },
                            onOpenBudget = { navigateTopLevel(Routes.BUDGET) },
                            onOpenNotes = { safeNavigate(Routes.NOTES) },
                            onOpenGoals = { safeNavigate(Routes.CAREER_GOALS) }
                        )
                    }
                }
            }
        }
    }
}
