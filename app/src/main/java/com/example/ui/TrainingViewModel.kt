package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BackendCredentials
import com.example.data.ClinicalAiAdvisor
import com.example.data.ClinicalCsvPreview
import com.example.data.DatasetLocalInspector
import com.example.data.DatasetValidationSummary
import com.example.data.ExperimentReport
import com.example.data.HealthResponse
import com.example.data.JupyterConnectionState
import com.example.data.JupyterConnectionStatus
import com.example.data.JupyterRemoteClient
import com.example.data.JupyterServerConfig
import com.example.data.KeystoreCredentialStore
import com.example.data.NotebookCell
import com.example.data.NotebookCellType
import com.example.data.NotebookEngine
import com.example.data.NovartisApiClient
import com.example.data.RemoteDataset
import com.example.data.RunStatusResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AppDestination { TRAIN, DATASET, RESULTS, NOTEBOOKS, BACKEND }

enum class RunPhase(val label: String) {
    IDLE("Ready"),
    QUEUED("Queued"),
    RUNNING("Training"),
    PAUSED("Paused"),
    CANCELLING("Cancelling"),
    COMPLETED("Completed"),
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
    val cvFolds: Int = 5,
    val seed: Int = 42,
    val horizonDaysText: String = "90,180,365",
    val selectedModels: Set<String> = setOf("CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"),
    val runPhase: RunPhase = RunPhase.IDLE,
    val runProgress: Float = 0f,
    val activeRunId: String? = null,
    val runError: String? = null,
    val runHistory: List<RunStatusResponse> = emptyList(),
    val statusLog: List<String> = listOf(
        "Novartis ML Control Plane ready (real backend execution only — zero simulated scores).",
    ),
    val latestReport: ExperimentReport? = null,
    val notebooks: List<String> = emptyList(),
    val activeNotebookName: String? = null,
    val activeNotebookJson: String? = null,
    val toastMessage: String? = null,
    val showAiSheet: Boolean = false,
    val aiQueryDraft: String = "",
    val aiState: AiAuditUiState = AiAuditUiState.Idle,
)

class TrainingViewModel(app: Application) : AndroidViewModel(app) {

    private val credStore = KeystoreCredentialStore(app)
    private val apiClient = NovartisApiClient()
    private val jupyterClient = JupyterRemoteClient()
    private val aiAdvisor = ClinicalAiAdvisor()
    private val notebooksDir = File(app.filesDir, "research_notebooks").apply { mkdirs() }

    private val _uiState = MutableStateFlow(TrainingUiState())
    val uiState: StateFlow<TrainingUiState> = _uiState.asStateFlow()
    val jupyterState: StateFlow<JupyterConnectionState> = jupyterClient.state

    private var pollJob: Job? = null
    private var aiJob: Job? = null

    init {
        val loaded = credStore.load()
        val nbFiles = listLocalNotebooks()
        val initialName: String?
        val initialJson: String?
        if (nbFiles.isEmpty()) {
            val defaultName = "pfs_landmark_audit.ipynb"
            val json = NotebookEngine.serialize(NotebookEngine.createProgressionAuditNotebook())
            writeLocalNotebook(defaultName, json)
            initialName = defaultName
            initialJson = json
        } else {
            initialName = nbFiles.first()
            initialJson = readLocalNotebook(initialName)
        }
        _uiState.update {
            it.copy(
                creds = loaded,
                notebooks = listLocalNotebooks(),
                activeNotebookName = initialName,
                activeNotebookJson = initialJson,
                latestReport = null, // Never seed fabricated reports
            )
        }
    }

    fun selectDestination(dest: AppDestination) {
        _uiState.update { it.copy(destination = dest) }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun setOverwriteExistingDataset(enabled: Boolean) {
        _uiState.update { it.copy(overwriteExistingDataset = enabled) }
    }

    fun saveBackendCredentials(serverUrl: String, apiToken: String, allowLocalhostHttp: Boolean) {
        val validation = apiClient.validateBaseUrl(serverUrl, allowLocalhostHttp)
        if (validation.isFailure) {
            _uiState.update { it.copy(toastMessage = validation.exceptionOrNull()?.message ?: "Invalid URL") }
            return
        }
        val clean = BackendCredentials(validation.getOrThrow(), apiToken.trim(), allowLocalhostHttp)
        credStore.save(clean).onSuccess {
            _uiState.update {
                it.copy(
                    creds = clean,
                    backendStatusText = "Credentials encrypted in AndroidKeyStore",
                    toastMessage = "Saved securely",
                )
            }
            appendLog("Saved backend URL (${clean.serverUrl}) with Keystore AES-256-GCM token.")
        }.onFailure { err ->
            _uiState.update { it.copy(toastMessage = err.message ?: "Keystore save failed") }
        }
    }

    fun clearBackendToken() {
        credStore.clearToken()
        pollJob?.cancel()
        _uiState.update {
            it.copy(
                creds = it.creds.copy(apiToken = ""),
                backendOnline = false,
                backendHealth = null,
                backendStatusText = "Token cleared",
                toastMessage = "API token removed from Keystore",
            )
        }
        appendLog("Cleared encrypted backend API token.")
    }

    fun checkBackendHealth() {
        val creds = _uiState.value.creds
        if (creds.serverUrl.isBlank()) {
            _uiState.update { it.copy(toastMessage = "Enter a backend HTTPS URL first.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(backendBusy = true) }
            val health = apiClient.checkHealth(creds)
            if (health.isSuccess) {
                val h = health.getOrThrow()
                val datasets = apiClient.listDatasets(creds).getOrDefault(emptyList())
                val runs = apiClient.listRuns(creds).getOrDefault(emptyList())
                val currentSel = _uiState.value.selectedDataset
                val nextSel = if (currentSel.isNotBlank() && datasets.any { it.filename == currentSel }) {
                    currentSel
                } else {
                    datasets.firstOrNull()?.filename.orEmpty()
                }
                _uiState.update {
                    it.copy(
                        backendBusy = false,
                        backendOnline = true,
                        backendHealth = h,
                        backendStatusText = "Online • ${h.service} v${h.version} (engine ${h.engineVersion})",
                        remoteDatasets = datasets,
                        runHistory = runs,
                        selectedDataset = nextSel,
                        toastMessage = "Connected to backend",
                    )
                }
                appendLog(
                    "Connected: ${h.service} v${h.version} | lifelines=${h.lifelinesAvailable} | xgboost=${h.xgboostAvailable} | datasets=${datasets.size} | runs=${runs.size}.",
                )
            } else {
                val msg = health.exceptionOrNull()?.message ?: "Connection failed"
                _uiState.update {
                    it.copy(
                        backendBusy = false,
                        backendOnline = false,
                        backendHealth = null,
                        backendStatusText = "Offline • $msg",
                        toastMessage = msg,
                    )
                }
                appendLog("Health check failed: $msg")
            }
        }
    }

    fun refreshRuns() {
        val creds = _uiState.value.creds
        if (!_uiState.value.backendOnline) return
        viewModelScope.launch {
            apiClient.listRuns(creds).onSuccess { runs ->
                _uiState.update { it.copy(runHistory = runs) }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Failed to refresh runs: ${err.message}") }
            }
        }
    }

    fun inspectAndOptionallyUploadCsv(uri: Uri, filename: String, uploadAfterPreview: Boolean) {
        val resolver = getApplication<Application>().contentResolver
        viewModelScope.launch {
            val previewRes = withContext(Dispatchers.IO) {
                DatasetLocalInspector.inspectSafCsv(resolver, uri, filename)
            }
            previewRes.onSuccess { preview ->
                _uiState.update {
                    it.copy(
                        localCsvPreview = preview,
                        toastMessage = "Inspected ${preview.previewedRowCount} rows locally",
                    )
                }
                appendLog(
                    "Local preview '$filename': ${preview.previewedRowCount} row(s), " +
                        "patient_col=${preview.patientIdCol ?: "MISSING"}, ecg_cols=${preview.ecgColumnsCount}, " +
                        "temporal_flags=${preview.temporalFlagCount}.",
                )
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Preview failed: ${err.message}") }
                return@launch
            }

            if (uploadAfterPreview) {
                val s = _uiState.value
                if (!s.backendOnline || s.creds.serverUrl.isBlank()) {
                    _uiState.update { it.copy(toastMessage = "Connect the FastAPI backend before uploading.") }
                    return@launch
                }
                _uiState.update { it.copy(uploading = true, uploadProgressBytes = 0L) }
                val res = apiClient.uploadDataset(
                    creds = s.creds,
                    contentResolver = resolver,
                    uri = uri,
                    filename = filename,
                    overwrite = s.overwriteExistingDataset,
                    onProgress = { bytes -> _uiState.update { it.copy(uploadProgressBytes = bytes) } },
                )
                res.onSuccess { up ->
                    val refreshed = apiClient.listDatasets(s.creds).getOrDefault(s.remoteDatasets)
                    _uiState.update {
                        it.copy(
                            uploading = false,
                            remoteDatasets = refreshed,
                            selectedDataset = up.filename,
                            serverValidation = null,
                            toastMessage = "Uploaded ${up.filename} (v${up.version})",
                        )
                    }
                    appendLog("Uploaded ${up.filename} v${up.version} (${up.sizeBytes} bytes, sha256=${up.sha256.take(12)}…).")
                    validateRemoteDataset(up.filename)
                }.onFailure { err ->
                    _uiState.update { it.copy(uploading = false, toastMessage = err.message ?: "Upload failed") }
                    appendLog("Upload error: ${err.message}")
                }
            }
        }
    }

    fun validateRemoteDataset(filename: String = _uiState.value.selectedDataset) {
        val creds = _uiState.value.creds
        if (!_uiState.value.backendOnline || filename.isBlank()) {
            _uiState.update { it.copy(toastMessage = "Connect backend and select an uploaded dataset.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(validatingRemote = true) }
            apiClient.validateDataset(creds, filename).onSuccess { summary ->
                _uiState.update {
                    it.copy(
                        validatingRemote = false,
                        serverValidation = summary,
                        toastMessage = if (summary.valid) "Backend validation passed" else "Validation found errors",
                    )
                }
                appendLog(
                    "Backend validation '$filename': valid=${summary.valid}, rows=${summary.rowCount}, " +
                        "patients=${summary.uniquePatients}, events=${summary.progressionEvents}, split=${summary.splitResolution}.",
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(validatingRemote = false, toastMessage = "Validation error: ${err.message}")
                }
            }
        }
    }

    fun selectDataset(name: String) {
        _uiState.update { it.copy(selectedDataset = name, serverValidation = null) }
    }

    fun updateCvFolds(folds: Int) {
        _uiState.update { it.copy(cvFolds = folds.coerceIn(2, 10)) }
    }

    fun updateSeed(seedText: String) {
        val parsed = seedText.filter { it.isDigit() }.take(6).toIntOrNull() ?: return
        _uiState.update { it.copy(seed = parsed) }
    }

    fun updateHorizons(text: String) {
        _uiState.update { it.copy(horizonDaysText = text) }
    }

    fun toggleModel(name: String) {
        _uiState.update { state ->
            val next = state.selectedModels.toMutableSet()
            if (name in next && next.size > 1) next.remove(name) else next.add(name)
            state.copy(selectedModels = next)
        }
    }

    /**
     * Submits a GENUINE survival training job to the FastAPI backend and polls real progress/logs.
     * Zero simulated progress loops and zero synthetic fallback scores.
     */
    fun startTraining() {
        val state = _uiState.value
        if (!state.backendOnline || state.creds.serverUrl.isBlank()) {
            _uiState.update {
                it.copy(
                    runError = "Backend offline. Connect to a secured FastAPI backend in the Backend tab before training.",
                    toastMessage = "Connect backend to start real training",
                )
            }
            appendLog("Blocked startTraining(): backend is offline (simulated fallback disabled).")
            return
        }
        if (state.selectedDataset.isBlank()) {
            _uiState.update { it.copy(toastMessage = "Upload and select a cohort dataset first.") }
            return
        }
        if (state.runPhase == RunPhase.RUNNING || state.runPhase == RunPhase.QUEUED) return

        val horizons = state.horizonDaysText
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
            .ifEmpty { listOf(90, 180, 365) }

        pollJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(runPhase = RunPhase.QUEUED, runProgress = 0f, runError = null) }
            val startRes = apiClient.startTrainingRun(
                creds = state.creds,
                datasetName = state.selectedDataset,
                cvFolds = state.cvFolds,
                horizons = horizons,
                models = state.selectedModels.toList(),
                seed = state.seed,
            )
            startRes.onSuccess { initial ->
                _uiState.update {
                    it.copy(
                        activeRunId = initial.runId,
                        runPhase = mapBackendStatus(initial.status),
                        runProgress = initial.progress,
                        toastMessage = "Submitted real job ${initial.runId}",
                    )
                }
                appendLog("Submitted backend job ${initial.runId} for '${state.selectedDataset}'.")
                beginPollingRun(initial.runId)
            }.onFailure { err ->
                val msg = err.message ?: "Failed to submit training job"
                _uiState.update {
                    it.copy(runPhase = RunPhase.FAILED, runError = msg, toastMessage = msg)
                }
                appendLog("Job submission failed: $msg")
            }
        }
    }

    private fun beginPollingRun(runId: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (true) {
                val creds = _uiState.value.creds
                val statusRes = apiClient.getRunStatus(creds, runId)
                if (statusRes.isFailure) {
                    val msg = statusRes.exceptionOrNull()?.message ?: "Polling error"
                    appendLog("Polling warning for $runId: $msg")
                    delay(2000)
                    continue
                }
                val st = statusRes.getOrThrow()
                val phase = mapBackendStatus(st.status)
                val logsRes = apiClient.getRunLogs(creds, runId)
                val formattedLogs = logsRes.getOrNull()
                    ?.reversed()
                    ?.map { "[${it.level}] ${it.message}" }

                _uiState.update { s ->
                    s.copy(
                        runPhase = phase,
                        runProgress = st.progress,
                        runError = st.error,
                        statusLog = formattedLogs ?: s.statusLog,
                    )
                }

                if (phase == RunPhase.COMPLETED && st.hasReport) {
                    loadRunReport(runId)
                    refreshRuns()
                    _uiState.update { it.copy(toastMessage = "Training completed — real report loaded") }
                    break
                }
                if (phase in setOf(RunPhase.FAILED, RunPhase.CANCELLED, RunPhase.INTERRUPTED)) {
                    refreshRuns()
                    _uiState.update {
                        it.copy(toastMessage = st.error ?: "Run ended with status ${st.status}")
                    }
                    break
                }
                delay(1200)
            }
        }
    }

    fun loadRunReport(runId: String) {
        val creds = _uiState.value.creds
        if (!_uiState.value.backendOnline) return
        viewModelScope.launch {
            apiClient.fetchReport(creds, runId).onSuccess { report ->
                _uiState.update {
                    it.copy(
                        latestReport = report,
                        activeRunId = report.runId,
                        toastMessage = "Loaded report ${report.runId}",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Report fetch failed: ${err.message}") }
            }
        }
    }

    fun togglePauseTraining() {
        val s = _uiState.value
        val rid = s.activeRunId ?: return
        val action = when (s.runPhase) {
            RunPhase.RUNNING, RunPhase.QUEUED -> "pause"
            RunPhase.PAUSED -> "resume"
            else -> return
        }
        viewModelScope.launch {
            apiClient.controlRun(s.creds, rid, action).onSuccess { st ->
                _uiState.update { it.copy(runPhase = mapBackendStatus(st.status)) }
                appendLog("Requested backend $action on $rid.")
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = err.message ?: "$action failed") }
            }
        }
    }

    fun stopTraining() {
        val s = _uiState.value
        val rid = s.activeRunId ?: return
        viewModelScope.launch {
            apiClient.controlRun(s.creds, rid, "cancel").onSuccess { st ->
                _uiState.update { it.copy(runPhase = mapBackendStatus(st.status), toastMessage = "Cancellation sent") }
                appendLog("Requested cancellation on $rid.")
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = err.message ?: "Cancel failed") }
            }
        }
    }

    fun downloadReportToSaf(uri: Uri) {
        val raw = _uiState.value.latestReport?.rawJson
        if (raw.isNullOrBlank()) {
            _uiState.update { it.copy(toastMessage = "No real report loaded to export.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                    it.write(raw.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                _uiState.update { it.copy(toastMessage = "Saved training report JSON") }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Report save failed: ${err.message}") }
            }
        }
    }

    fun downloadModelToSaf(uri: Uri) {
        val s = _uiState.value
        val rid = s.latestReport?.runId ?: s.activeRunId
        if (!s.backendOnline || rid.isNullOrBlank()) {
            _uiState.update { it.copy(toastMessage = "Connect backend with a completed run to download model.") }
            return
        }
        viewModelScope.launch {
            apiClient.fetchModelJson(s.creds, rid).onSuccess { json ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                            it.write(json.toByteArray(Charsets.UTF_8))
                        }
                    }.onSuccess {
                        _uiState.update { it.copy(toastMessage = "Saved model artifact model_$rid.json") }
                    }.onFailure { err ->
                        _uiState.update { it.copy(toastMessage = "Model save failed: ${err.message}") }
                    }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Model download failed: ${err.message}") }
            }
        }
    }

    // --- Research Notebooks (confined to filesDir/research_notebooks, 10 MiB import cap) ---

    fun createAuditNotebook() {
        val stamp = SimpleDateFormat("MMdd_HHmm", Locale.US).format(Date())
        val name = "pfs_audit_$stamp.ipynb"
        val json = NotebookEngine.serialize(NotebookEngine.createProgressionAuditNotebook())
        writeLocalNotebook(name, json)
        _uiState.update {
            it.copy(
                notebooks = listLocalNotebooks(),
                activeNotebookName = name,
                activeNotebookJson = json,
                toastMessage = "Created $name",
            )
        }
    }

    fun openNotebook(name: String) {
        val json = readLocalNotebook(name) ?: return
        _uiState.update { it.copy(activeNotebookName = name, activeNotebookJson = json) }
    }

    fun importNotebookFromUri(uri: Uri, displayName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val bytesResult = runCatching {
                val input = getApplication<Application>().contentResolver.openInputStream(uri)
                    ?: error("Unable to open notebook stream.")
                input.use { readBoundedBytes(it, MAX_NOTEBOOK_BYTES) }
            }
            if (bytesResult.isFailure) {
                _uiState.update {
                    it.copy(toastMessage = bytesResult.exceptionOrNull()?.message ?: "Failed to read .ipynb")
                }
                return@launch
            }
            val content = String(bytesResult.getOrThrow(), Charsets.UTF_8)
            val parsed = NotebookEngine.parse(content)
            if (parsed.isFailure) {
                _uiState.update { it.copy(toastMessage = "Invalid .ipynb JSON structure") }
                return@launch
            }
            val safeName = sanitizeNotebookFilename(displayName)
            writeLocalNotebook(safeName, content)
            _uiState.update {
                it.copy(
                    notebooks = listLocalNotebooks(),
                    activeNotebookName = safeName,
                    activeNotebookJson = content,
                    toastMessage = "Imported $safeName",
                )
            }
        }
    }

    fun updateActiveNotebookJson(nextJson: String) {
        val name = _uiState.value.activeNotebookName
        _uiState.update { it.copy(activeNotebookJson = nextJson) }
        if (name != null) writeLocalNotebook(name, nextJson)
    }

    fun saveActiveNotebookToSaf(uri: Uri) {
        val json = _uiState.value.activeNotebookJson ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                _uiState.update { it.copy(toastMessage = "Notebook exported (.ipynb)") }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Export failed: ${err.message}") }
            }
        }
    }

    fun exportActiveNotebookAsPython(uri: Uri) {
        val json = _uiState.value.activeNotebookJson ?: return
        val nb = NotebookEngine.parse(json).getOrNull() ?: return
        val script = NotebookEngine.toPythonScript(nb)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                    it.write(script.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                _uiState.update { it.copy(toastMessage = "Exported Python script (.py)") }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Export failed: ${err.message}") }
            }
        }
    }

    fun connectRemoteJupyter(url: String, token: String) {
        viewModelScope.launch {
            val res = jupyterClient.connect(JupyterServerConfig(url, token.trim()))
            if (res.isSuccess) {
                appendLog("Connected to remote Jupyter kernel ${res.getOrThrow().take(8)}.")
                _uiState.update { it.copy(toastMessage = "Remote Jupyter connected") }
            } else {
                _uiState.update { it.copy(toastMessage = res.exceptionOrNull()?.message ?: "Jupyter connection failed") }
            }
        }
    }

    fun disconnectRemoteJupyter() {
        viewModelScope.launch {
            jupyterClient.disconnect()
            appendLog("Disconnected remote Jupyter Server and cleaned up kernel.")
        }
    }

    fun interruptRemoteJupyter() {
        viewModelScope.launch { jupyterClient.interruptKernel() }
    }

    fun runNotebookCell(cell: NotebookCell) {
        if (cell.type != NotebookCellType.CODE) return
        if (jupyterState.value.status != JupyterConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(toastMessage = "Connect an HTTPS/WSS Jupyter Server first") }
            return
        }
        val currentJson = _uiState.value.activeNotebookJson ?: return
        val nb = NotebookEngine.parse(currentJson).getOrNull() ?: return
        val nextCount = (nb.cells.mapNotNull { it.executionCount }.maxOrNull() ?: 0) + 1
        viewModelScope.launch {
            val res = jupyterClient.executeCell(cell.source, nextCount)
            val updated = NotebookEngine.updateCellExecution(nb, cell.id, res.executionCount, res.outputs)
            updateActiveNotebookJson(NotebookEngine.serialize(updated))
        }
    }

    fun runAllNotebookCells() {
        val currentJson = _uiState.value.activeNotebookJson ?: return
        val nb = NotebookEngine.parse(currentJson).getOrNull() ?: return
        if (jupyterState.value.status != JupyterConnectionStatus.CONNECTED) {
            _uiState.update { it.copy(toastMessage = "Connect an HTTPS/WSS Jupyter Server first") }
            return
        }
        viewModelScope.launch {
            var working = nb
            for (cell in nb.cells) {
                if (cell.type != NotebookCellType.CODE) continue
                val nextCount = (working.cells.mapNotNull { it.executionCount }.maxOrNull() ?: 0) + 1
                val res = jupyterClient.executeCell(cell.source, nextCount)
                working = NotebookEngine.updateCellExecution(working, cell.id, res.executionCount, res.outputs)
                updateActiveNotebookJson(NotebookEngine.serialize(working))
                if (!res.ok) break
            }
        }
    }

    // --- High-Thinking Clinical ML Advisor (gemini-4-carbon, ThinkingLevel.HIGH, no maxOutputTokens) ---

    fun openAiAuditSheet(initialPrompt: String? = null) {
        _uiState.update { it.copy(showAiSheet = true, aiQueryDraft = initialPrompt ?: it.aiQueryDraft) }
        if (!initialPrompt.isNullOrBlank()) runHighThinkingAudit(initialPrompt)
    }

    fun closeAiAuditSheet() {
        _uiState.update { it.copy(showAiSheet = false) }
    }

    fun updateAiQueryDraft(text: String) {
        _uiState.update { it.copy(aiQueryDraft = text) }
    }

    fun runHighThinkingAudit(promptOverride: String? = null) {
        val query = (promptOverride ?: _uiState.value.aiQueryDraft).trim()
        if (query.isEmpty()) return
        val fullPrompt = "${buildDeidentifiedContextForAi()}\n\nResearcher Question:\n$query"
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _uiState.update { it.copy(aiState = AiAuditUiState.Thinking, aiQueryDraft = query) }
            try {
                val acc = StringBuilder()
                aiAdvisor.streamAudit(fullPrompt).collect { delta ->
                    acc.append(delta)
                    _uiState.update { it.copy(aiState = AiAuditUiState.Streaming(acc.toString())) }
                }
                if (acc.isNotBlank()) {
                    _uiState.update { it.copy(aiState = AiAuditUiState.Success(acc.toString())) }
                } else {
                    _uiState.update { it.copy(aiState = AiAuditUiState.Error("Model returned an empty response.")) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ClinicalAiAdvisor", "High-thinking audit failed", e)
                _uiState.update {
                    it.copy(
                        aiState = AiAuditUiState.Error(
                            e.localizedMessage ?: "Audit failed. Verify Firebase App Check configuration.",
                        ),
                    )
                }
            }
        }
    }

    fun cancelAiAudit() {
        aiJob?.cancel()
        _uiState.update { it.copy(aiState = AiAuditUiState.Idle) }
    }

    private fun buildDeidentifiedContextForAi(): String {
        val s = _uiState.value
        val valSum = s.serverValidation
        val rep = s.latestReport
        return buildString {
            appendLine("=== Aggregate De-identified Experiment Metadata (No PHI, No Raw Rows, No Patient IDs) ===")
            appendLine("CV Folds: ${s.cvFolds} | Seed: ${s.seed} | Horizons (days): ${s.horizonDaysText}")
            appendLine("Selected models: ${s.selectedModels.joinToString(", ")}")
            if (valSum != null) {
                appendLine(
                    "Backend Validation: valid=${valSum.valid}, rows=${valSum.rowCount}, " +
                        "patients=${valSum.uniquePatients}, events=${valSum.progressionEvents}, " +
                        "censored=${valSum.censoredRows}, ecgCols=${valSum.ecgFeaturesCount}, " +
                        "split=${valSum.splitResolution}",
                )
            }
            if (rep != null) {
                appendLine(
                    "Trained Report (${rep.runId}, engine=${rep.engineVersion}): " +
                        "split=${rep.splitStrategy}, overlap=${rep.patientOverlapVerified}, " +
                        "patients=${rep.uniquePatients}, rows=${rep.totalRows}, events=${rep.progressionEvents}, " +
                        "censored=${rep.censoredRows}, phMethod=${rep.phMethod}, phStatus=${rep.phStatus}",
                )
                rep.modelMetrics.forEach { m ->
                    appendLine(
                        "  - ${m.modelName} [${m.backend}]: rowC=${m.harrellC}, patC=${m.patientLevelC}, " +
                            "CI95=[${m.ci95Low},${m.ci95High}], ipcwC=${m.ipcwC}, tdAUC=${m.tdAuc}, " +
                            "brier=${m.ipcwBrier}, IBS=${m.ibs}, kmIBS=${m.kmBaselineIbs}",
                    )
                }
            }
        }
    }

    private fun mapBackendStatus(raw: String): RunPhase = when (raw.lowercase()) {
        "queued" -> RunPhase.QUEUED
        "running" -> RunPhase.RUNNING
        "paused" -> RunPhase.PAUSED
        "cancelling" -> RunPhase.CANCELLING
        "completed" -> RunPhase.COMPLETED
        "cancelled" -> RunPhase.CANCELLED
        "interrupted" -> RunPhase.INTERRUPTED
        "failed" -> RunPhase.FAILED
        else -> RunPhase.IDLE
    }

    private fun appendLog(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _uiState.update { state ->
            state.copy(statusLog = (listOf("[$ts] $msg") + state.statusLog).take(40))
        }
    }

    private fun sanitizeNotebookFilename(raw: String): String {
        val base = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return if (base.lowercase().endsWith(".ipynb")) base else "$base.ipynb"
    }

    private fun resolveSafeNotebookFile(name: String): File? {
        val safe = sanitizeNotebookFilename(name)
        val f = File(notebooksDir, safe).canonicalFile
        return if (f.path.startsWith(notebooksDir.canonicalPath + File.separator)) f else null
    }

    private fun listLocalNotebooks(): List<String> =
        notebooksDir.listFiles { f -> f.isFile && f.name.endsWith(".ipynb") }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()

    private fun readLocalNotebook(name: String): String? =
        resolveSafeNotebookFile(name)?.takeIf { it.exists() }?.readText(Charsets.UTF_8)

    private fun writeLocalNotebook(name: String, json: String) {
        resolveSafeNotebookFile(name)?.writeText(json, Charsets.UTF_8)
    }

    override fun onCleared() {
        pollJob?.cancel()
        aiJob?.cancel()
        runBlocking { jupyterClient.disconnect() }
        super.onCleared()
    }

    companion object {
        const val MAX_NOTEBOOK_BYTES = 10 * 1024 * 1024 // 10 MiB

        internal fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int = MAX_NOTEBOOK_BYTES): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) {
                    throw IllegalArgumentException("Notebook file exceeds ${maxBytes / (1024 * 1024)} MiB safety limit.")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
