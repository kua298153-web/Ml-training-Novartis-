package com.example.ui

import com.example.data.BackendCredentials
import com.example.data.CohortComparisonResult
import com.example.data.DatasetValidationSummary
import com.example.data.DriftReport
import com.example.data.EstimatorCapability
import com.example.data.ExperimentReport
import com.example.data.GitCommitEntry
import com.example.data.GitRepoStatus
import com.example.data.HealthResponse
import com.example.data.RegistryModelEntry
import com.example.data.RemoteDataset
import com.example.data.RunStatusResponse
import com.example.data.ClinicalCsvPreview

enum class AppDestination { TRAIN, DATASET, RESULTS, NOTEBOOKS, BACKEND }

enum class RunPhase(val label: String) {
    IDLE("Ready"),
    QUEUED("Queued"),
    RUNNING("Training"),
    PAUSE_REQUESTED("Pausing…"),
    PAUSED("Paused"),
    RESUME_REQUESTED("Resuming…"),
    CANCELLING("Cancelling"),
    SUCCEEDED("Succeeded"),
    CANCELLED("Cancelled"),
    FAILED("Failed"),
    INTERRUPTED("Interrupted"),
}

sealed interface AiAuditUiState {
    data object Idle : AiAuditUiState
    data object Thinking : AiAuditUiState
    data class Streaming(val text: String) : AiAuditUiState
    data class Success(val text: String) : AiAuditUiState
    data class Error(val message: String) : AiAuditUiState
}

data class TrainingUiState(
    val destination: AppDestination = AppDestination.TRAIN,
    val creds: BackendCredentials = BackendCredentials(),
    val backendOnline: Boolean = false,
    val backendHealth: HealthResponse? = null,
    val capabilities: List<EstimatorCapability> = emptyList(),
    val backendStatusText: String = "Not connected — configure FastAPI backend to train",
    val backendBusy: Boolean = false,
    val remoteDatasets: List<RemoteDataset> = emptyList(),
    val selectedDataset: String = "",
    val overwriteExistingDataset: Boolean = false,
    val localCsvPreview: ClinicalCsvPreview? = null,
    val serverValidation: DatasetValidationSummary? = null,
    val validatingRemote: Boolean = false,
    val uploadProgressBytes: Long = 0L,
    val uploading: Boolean = false,
    // Schema mapping & explicit time-origin confirmation gate
    val mapPatientIdCol: String = "USUBJID",
    val mapEventCol: String = "PROGRESS",
    val mapDayCol: String = "PROGRESSDAY",
    val mapLandmarkCol: String = "LANDMARK_DAY",
    val mapSiteCol: String = "",
    val selectedOriginMode: String = "",
    val originRationale: String = "",
    val confirmingOrigin: Boolean = false,
    // Drift comparison
    val driftRefDataset: String = "",
    val driftReport: DriftReport? = null,
    val runningDrift: Boolean = false,
    // Training config
    val cvFolds: Int = 5,
    val seed: Int = 42,
    val horizonDaysText: String = "90,180,365",
    val primaryMetricName: String = "ipcw_c",
    val selectedEstimatorIds: Set<String> = emptySet(),
    val runSearchQuery: String = "",
    val runPhase: RunPhase = RunPhase.IDLE,
    val runProgress: Float = 0f,
    val runInterruptible: Boolean = true,
    val activeRunId: String? = null,
    val runError: String? = null,
    val runHistory: List<RunStatusResponse> = emptyList(),
    val statusLog: List<String> = listOf(
        "Novartis ML Control Plane ready (real backend execution only — zero simulated scores).",
    ),
    // Results, registry & comparison
    val latestReport: ExperimentReport? = null,
    val registryModels: List<RegistryModelEntry> = emptyList(),
    val compareRunA: String = "",
    val compareRunB: String = "",
    val comparisonResult: CohortComparisonResult? = null,
    // Research notebooks & guarded Git workbench
    val notebooks: List<String> = emptyList(),
    val activeNotebookName: String? = null,
    val activeNotebookJson: String? = null,
    val gitStatus: GitRepoStatus? = null,
    val gitDiff: String = "",
    val gitHistory: List<GitCommitEntry> = emptyList(),
    val gitBusy: Boolean = false,
    // UI feedback & AI Advisor
    val toastMessage: String? = null,
    val showAiSheet: Boolean = false,
    val aiQueryDraft: String = "",
    val aiState: AiAuditUiState = AiAuditUiState.Idle,
)
