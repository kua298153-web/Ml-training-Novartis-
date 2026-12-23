package com.example

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.Dataset
import androidx.compose.material.icons.outlined.ModelTraining
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.SettingsEthernet
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Dataset
import androidx.compose.material.icons.rounded.ModelTraining
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.configureAppCheck
import com.example.ui.AppDestination
import com.example.ui.TrainingViewModel
import com.example.ui.components.AiAuditBottomSheet
import com.example.ui.screens.BackendScreen
import com.example.ui.screens.DatasetScreen
import com.example.ui.screens.ResearchScreen
import com.example.ui.screens.ResultsScreen
import com.example.ui.screens.TrainScreen
import com.example.ui.theme.LocalStatusColors
import com.example.ui.theme.NovartisMLTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // CRITICAL: Configure Firebase App Check with launch intent before UI or ViewModel init.
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            NovartisMLTheme {
                NovartisMLApp()
            }
        }
    }
}

private data class NavItem(
    val dest: AppDestination,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String,
)

private val navItems = listOf(
    NavItem(AppDestination.TRAIN, R.string.nav_train, Icons.Rounded.ModelTraining, Icons.Outlined.ModelTraining, "nav_train"),
    NavItem(AppDestination.DATASET, R.string.nav_dataset, Icons.Rounded.Dataset, Icons.Outlined.Dataset, "nav_dataset"),
    NavItem(AppDestination.RESULTS, R.string.nav_results, Icons.Rounded.Assessment, Icons.Outlined.Assessment, "nav_results"),
    NavItem(AppDestination.NOTEBOOKS, R.string.nav_notebooks, Icons.Rounded.Science, Icons.Outlined.Science, "nav_notebooks"),
    NavItem(AppDestination.BACKEND, R.string.nav_backend, Icons.Rounded.SettingsEthernet, Icons.Outlined.SettingsEthernet, "nav_backend"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovartisMLApp(vm: TrainingViewModel = viewModel()) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val jupyterState by vm.jupyterState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.toastMessage) {
        val msg = uiState.toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearToast()
    }

    if (uiState.destination != AppDestination.TRAIN) {
        BackHandler { vm.selectDestination(AppDestination.TRAIN) }
    }

    val inspectCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.inspectAndOptionallyUploadCsv(uri, resolveDisplayName(context, uri, "dataset.csv"), uploadAfterPreview = false)
    }
    val uploadCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.inspectAndOptionallyUploadCsv(uri, resolveDisplayName(context, uri, "dataset.csv"), uploadAfterPreview = true)
    }
    val importIpynbLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importNotebookFromUri(uri, resolveDisplayName(context, uri, "imported.ipynb"))
    }
    val exportIpynbLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-ipynb+json")) { uri ->
        if (uri != null) vm.saveActiveNotebookToSaf(uri)
    }
    val exportPyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-python")) { uri ->
        if (uri != null) vm.exportActiveNotebookAsPython(uri)
    }
    val exportJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.downloadReportToSaf(uri, "json")
    }
    val exportCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.downloadReportToSaf(uri, "csv")
    }
    val exportPdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) vm.downloadReportToSaf(uri, "pdf")
    }
    val exportModelLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.downloadModelToSaf(uri)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 720.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    actions = {
                        IconButton(onClick = { vm.openAiAuditSheet(null) }, modifier = Modifier.testTag("open_high_thinking_ai_button")) {
                            Icon(Icons.Rounded.Psychology, contentDescription = stringResource(R.string.ai_advisor_title), tint = LocalStatusColors.current.thinkingFg)
                        }
                    },
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        navItems.forEach { item ->
                            val selected = uiState.destination == item.dest
                            NavigationBarItem(
                                selected = selected,
                                onClick = { vm.selectDestination(item.dest) },
                                icon = { Icon(if (selected) item.selectedIcon else item.unselectedIcon, contentDescription = stringResource(item.labelRes)) },
                                label = { Text(stringResource(item.labelRes)) },
                                modifier = Modifier.testTag(item.tag),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                if (useRail) {
                    NavigationRail {
                        navItems.forEach { item ->
                            val selected = uiState.destination == item.dest
                            NavigationRailItem(
                                selected = selected,
                                onClick = { vm.selectDestination(item.dest) },
                                icon = { Icon(if (selected) item.selectedIcon else item.unselectedIcon, contentDescription = stringResource(item.labelRes)) },
                                label = { Text(stringResource(item.labelRes)) },
                                modifier = Modifier.testTag(item.tag),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Box(modifier = Modifier.fillMaxSize().widthIn(max = 840.dp)) {
                        when (uiState.destination) {
                            AppDestination.TRAIN -> TrainScreen(
                                uiState = uiState,
                                onCvFoldsChange = vm::updateCvFolds,
                                onSeedChange = vm::updateSeed,
                                onHorizonsChange = vm::updateHorizons,
                                onPrimaryMetricChange = vm::updatePrimaryMetric,
                                onToggleEstimator = vm::toggleEstimator,
                                onRunSearchChange = vm::updateRunSearchQuery,
                                onStartTraining = vm::startTraining,
                                onTogglePause = vm::togglePauseTraining,
                                onStopTraining = vm::stopTraining,
                                onRefreshRuns = { vm.refreshRuns() },
                                onLoadRunReport = vm::loadRunReport,
                                onOpenAiAudit = vm::openAiAuditSheet,
                            )
                            AppDestination.DATASET -> DatasetScreen(
                                uiState = uiState,
                                onPickInspectCsv = { inspectCsvLauncher.launch(arrayOf("text/*", "application/octet-stream")) },
                                onPickUploadCsv = { uploadCsvLauncher.launch(arrayOf("text/*", "application/zip", "application/octet-stream")) },
                                onOverwriteToggle = vm::setOverwriteExistingDataset,
                                onValidateRemote = { vm.validateRemoteDataset() },
                                onSelectDataset = vm::selectDataset,
                                onSchemaChange = vm::updateSchemaMapping,
                                onOriginModeChange = vm::updateOriginSelection,
                                onOriginRationaleChange = vm::updateOriginRationale,
                                onConfirmTimeOrigin = vm::confirmTimeOrigin,
                                onSelectDriftRef = vm::selectDriftRefDataset,
                                onRunDrift = vm::runDriftAnalysis,
                                onOpenAiAudit = vm::openAiAuditSheet,
                            )
                            AppDestination.RESULTS -> ResultsScreen(
                                uiState = uiState,
                                onExportJson = {
                                    val rid = uiState.latestReport?.runId ?: "latest"
                                    exportJsonLauncher.launch("training_report_$rid.json")
                                },
                                onExportCsv = {
                                    val rid = uiState.latestReport?.runId ?: "latest"
                                    exportCsvLauncher.launch("training_report_$rid.csv")
                                },
                                onExportPdf = {
                                    val rid = uiState.latestReport?.runId ?: "latest"
                                    exportPdfLauncher.launch("training_report_$rid.pdf")
                                },
                                onDownloadModel = {
                                    val rid = uiState.latestReport?.runId ?: uiState.activeRunId ?: "latest"
                                    exportModelLauncher.launch("model_$rid.json")
                                },
                                onGenerateAuditNotebook = vm::generateAuditNotebookFromRun,
                                onSelectCompareRuns = vm::selectCompareRuns,
                                onCompareRuns = vm::compareSelectedRuns,
                                onOpenAiAudit = vm::openAiAuditSheet,
                            )
                            AppDestination.NOTEBOOKS -> ResearchScreen(
                                notebooks = uiState.notebooks,
                                activeNotebookName = uiState.activeNotebookName,
                                activeNotebookJson = uiState.activeNotebookJson,
                                jupyterState = jupyterState,
                                backendOnline = uiState.backendOnline,
                                gitStatus = uiState.gitStatus,
                                gitDiff = uiState.gitDiff,
                                gitHistory = uiState.gitHistory,
                                gitBusy = uiState.gitBusy,
                                onCreateNotebook = vm::createAuditNotebook,
                                onOpenNotebook = vm::openNotebook,
                                onImportIpynb = { importIpynbLauncher.launch(arrayOf("*/*")) },
                                onSaveIpynbToSaf = { exportIpynbLauncher.launch(uiState.activeNotebookName ?: "notebook.ipynb") },
                                onNotebookJsonChange = vm::updateActiveNotebookJson,
                                onRunCell = vm::runNotebookCell,
                                onRunAllCells = vm::runAllNotebookCells,
                                onExportPython = {
                                    val pyName = (uiState.activeNotebookName ?: "audit.ipynb").replace(".ipynb", ".py")
                                    exportPyLauncher.launch(pyName)
                                },
                                onReviewCellWithAi = { cell ->
                                    vm.openAiAuditSheet(
                                        "Review this Python clinical ML notebook cell for statistical correctness, patient-level/temporal leakage, and survival best practices:\n\n```python\n${cell.source}\n```",
                                    )
                                },
                                onConnectJupyter = vm::connectRemoteJupyter,
                                onDisconnectJupyter = vm::disconnectRemoteJupyter,
                                onInterruptJupyter = vm::interruptRemoteJupyter,
                                onRefreshGit = vm::refreshGitStatus,
                                onSnapshotNotebookToGit = vm::snapshotActiveNotebookToGit,
                                onCommitGit = vm::commitGuardedGit,
                            )
                            AppDestination.BACKEND -> BackendScreen(
                                uiState = uiState,
                                onSaveCredentials = vm::saveBackendCredentials,
                                onClearToken = vm::clearBackendToken,
                                onCheckHealth = vm::checkBackendHealth,
                            )
                        }
                    }
                }
            }
        }
    }

    if (uiState.showAiSheet) {
        AiAuditBottomSheet(
            queryDraft = uiState.aiQueryDraft,
            aiState = uiState.aiState,
            onQueryChange = vm::updateAiQueryDraft,
            onRunAudit = vm::runHighThinkingAudit,
            onCancel = vm::cancelAiAudit,
            onDismiss = vm::closeAiAuditSheet,
        )
    }
}

private fun resolveDisplayName(context: Context, uri: Uri, fallback: String): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull() ?: fallback
