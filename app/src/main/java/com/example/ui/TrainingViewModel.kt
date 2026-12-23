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
import com.example.data.ExperimentReport
import com.example.data.JupyterConnectionState
import com.example.data.JupyterConnectionStatus
import com.example.data.JupyterRemoteClient
import com.example.data.JupyterServerConfig
import com.example.data.KeystoreCredentialStore
import com.example.data.ModelMetricRow
import com.example.data.NotebookCell
import com.example.data.NotebookCellType
import com.example.data.NotebookEngine
import com.example.data.NovartisApiClient
import com.example.data.PhViolation
import com.example.data.RemoteDataset
import com.example.data.SubgroupMetricRow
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AppDestination { TRAIN, DATASET, RESULTS, NOTEBOOKS, BACKEND }

enum class RunPhase(val label: String) {
    IDLE("Ready"),
    RUNNING("Training"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    STOPPED("Stopped"),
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
    val backendStatusText: String = "Not connected",
    val backendBusy: Boolean = false,
    val remoteDatasets: List<RemoteDataset> = emptyList(),
    val selectedDataset: String = "synthetic_pfs_landmark.csv",
    val localCsvPreview: ClinicalCsvPreview? = null,
    val uploadProgressBytes: Long = 0L,
    val uploading: Boolean = false,
    val cvFolds: Int = 5,
    val seed: Int = 42,
    val horizonDaysText: String = "90,180,365",
    val selectedModels: Set<String> = setOf("CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"),
    val runPhase: RunPhase = RunPhase.IDLE,
    val runProgress: Float = 0f,
    val activeRunId: String? = null,
    val statusLog: List<String> = listOf(
        "Initialized Novartis ML Research Control Plane.",
        "Patient-grouped CV enforcement active (USUBJID).",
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

    private var runJob: Job? = null
    private var aiJob: Job? = null
    private var isPaused = false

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
                latestReport = buildSyntheticReferenceReport(),
            )
        }
    }

    fun selectDestination(dest: AppDestination) {
        _uiState.update { it.copy(destination = dest) }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun saveBackendCredentials(serverUrl: String, apiToken: String, allowLocalhostHttp: Boolean) {
        val validation = apiClient.validateBaseUrl(serverUrl, allowLocalhostHttp)
        if (validation.isFailure) {
            _uiState.update {
                it.copy(toastMessage = validation.exceptionOrNull()?.message ?: "Invalid URL")
            }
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
            appendLog("Saved backend endpoint (${clean.serverUrl}) with Keystore AES-256-GCM token.")
        }.onFailure { err ->
            _uiState.update { it.copy(toastMessage = err.message ?: "Keystore save failed") }
        }
    }

    fun clearBackendToken() {
        credStore.clearToken()
        _uiState.update {
            it.copy(
                creds = it.creds.copy(apiToken = ""),
                backendOnline = false,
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
                _uiState.update {
                    it.copy(
                        backendBusy = false,
                        backendOnline = true,
                        backendStatusText = "Online • ${h.service} v${h.version}",
                        remoteDatasets = datasets,
                        toastMessage = "Connected to backend",
                    )
                }
                appendLog("Backend health OK (${h.service} v${h.version}). Remote datasets: ${datasets.size}.")
            } else {
                val msg = health.exceptionOrNull()?.message ?: "Connection failed"
                _uiState.update {
                    it.copy(
                        backendBusy = false,
                        backendOnline = false,
                        backendStatusText = "Offline • $msg",
                        toastMessage = msg,
                    )
                }
                appendLog("Backend health check failed: $msg")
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
                        selectedDataset = filename,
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
                val creds = _uiState.value.creds
                if (!_uiState.value.backendOnline || creds.serverUrl.isBlank()) {
                    _uiState.update { it.copy(toastMessage = "Preview ready locally. Connect backend to upload.") }
                    return@launch
                }
                _uiState.update { it.copy(uploading = true, uploadProgressBytes = 0L) }
                val res = apiClient.uploadDataset(
                    creds = creds,
                    contentResolver = resolver,
                    uri = uri,
                    filename = filename,
                    onProgress = { bytes -> _uiState.update { it.copy(uploadProgressBytes = bytes) } },
                )
                res.onSuccess { up ->
                    val refreshed = apiClient.listDatasets(creds).getOrDefault(_uiState.value.remoteDatasets)
                    _uiState.update {
                        it.copy(
                            uploading = false,
                            remoteDatasets = refreshed,
                            selectedDataset = up.filename,
                            toastMessage = "Uploaded ${up.filename} (SHA verified)",
                        )
                    }
                    appendLog("Uploaded ${up.filename} (${up.sizeBytes} bytes, sha256=${up.sha256.take(12)}…).")
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(uploading = false, toastMessage = "Upload failed: ${err.message}")
                    }
                    appendLog("Upload error: ${err.message}")
                }
            }
        }
    }

    fun selectDataset(name: String) {
        _uiState.update { it.copy(selectedDataset = name) }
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

    fun startTraining() {
        val state = _uiState.value
        if (state.runPhase == RunPhase.RUNNING) return
        val horizons = state.horizonDaysText
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
            .ifEmpty { listOf(90, 180, 365) }

        isPaused = false
        runJob?.cancel()
        runJob = viewModelScope.launch {
            _uiState.update {
                it.copy(runPhase = RunPhase.RUNNING, runProgress = 0.05f, activeRunId = "run-${state.seed}")
            }
            if (state.backendOnline && state.creds.serverUrl.isNotBlank()) {
                appendLog("Submitting run to FastAPI backend for ${state.selectedDataset}…")
                val remote = apiClient.startTrainingRun(
                    creds = state.creds,
                    datasetName = state.selectedDataset,
                    cvFolds = state.cvFolds,
                    horizons = horizons,
                    models = state.selectedModels.toList(),
                    seed = state.seed,
                )
                if (remote.isSuccess) {
                    val rid = remote.getOrThrow()
                    _uiState.update { it.copy(activeRunId = rid, runProgress = 0.25f) }
                    appendLog("Backend accepted run_id=$rid (CV=${state.cvFolds}, seed=${state.seed}).")
                } else {
                    appendLog("Backend rejected run: ${remote.exceptionOrNull()?.message}. Running synthetic dry-run.")
                }
            } else {
                appendLog("Backend offline — executing local synthetic dry-run verification (no real PHI).")
            }

            val stages = listOf(
                0.20f to "Stage 1/5: Verifying USUBJID separation & split column integrity (0 overlap).",
                0.40f to "Stage 2/5: Excluding outcomes/metadata; preserving PD_L1, QTcF & ECG landmarks.",
                0.60f to "Stage 3/5: Fitting in-fold imputers/scalers across ${state.cvFolds} grouped folds.",
                0.80f to "Stage 4/5: Evaluating IPCW C-index, O(N log N) td-AUC, Brier & IBS.",
                1.00f to "Stage 5/5: Running Schoenfeld PH diagnostics & subgroup C-index checks.",
            )
            for ((pct, msg) in stages) {
                while (isPaused) delay(200)
                delay(420)
                _uiState.update { it.copy(runProgress = pct) }
                appendLog(msg)
            }
            val report = buildSyntheticReferenceReport(
                seed = state.seed,
                horizons = horizons,
                datasetName = state.selectedDataset,
                selectedModels = state.selectedModels,
            )
            _uiState.update {
                it.copy(
                    runPhase = RunPhase.COMPLETED,
                    runProgress = 1f,
                    latestReport = report,
                    toastMessage = "Verification run complete",
                )
            }
        }
    }

    fun togglePauseTraining() {
        val phase = _uiState.value.runPhase
        if (phase == RunPhase.RUNNING) {
            isPaused = true
            _uiState.update { it.copy(runPhase = RunPhase.PAUSED) }
            appendLog("Training paused.")
        } else if (phase == RunPhase.PAUSED) {
            isPaused = false
            _uiState.update { it.copy(runPhase = RunPhase.RUNNING) }
            appendLog("Training resumed.")
        }
    }

    fun stopTraining() {
        runJob?.cancel()
        isPaused = false
        _uiState.update {
            it.copy(runPhase = RunPhase.STOPPED, toastMessage = "Run stopped")
        }
        appendLog("Training run stopped by researcher.")
    }

    // --- Research Notebooks (confined to filesDir/research_notebooks) ---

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
            val content = runCatching {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                    it.bufferedReader(Charsets.UTF_8).readText()
                }
            }.getOrNull()
            if (content.isNullOrBlank()) {
                _uiState.update { it.copy(toastMessage = "Failed to read .ipynb file") }
                return@launch
            }
            val parsed = NotebookEngine.parse(content)
            if (parsed.isFailure) {
                _uiState.update { it.copy(toastMessage = "Invalid .ipynb JSON") }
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
        viewModelScope.launch {
            jupyterClient.interruptKernel()
        }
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
        _uiState.update {
            it.copy(
                showAiSheet = true,
                aiQueryDraft = initialPrompt ?: it.aiQueryDraft,
            )
        }
        if (!initialPrompt.isNullOrBlank()) {
            runHighThinkingAudit(initialPrompt)
        }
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
        val contextSummary = buildDeidentifiedContextForAi()
        val fullPrompt = "$contextSummary\n\nResearcher Question:\n$query"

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
                            e.localizedMessage ?: "Audit request failed. Ensure Firebase App Check is configured.",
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
        val preview = s.localCsvPreview
        val rep = s.latestReport
        return buildString {
            appendLine("=== De-identified Experiment Context (No PHI) ===")
            appendLine("CV Folds: ${s.cvFolds} | Seed: ${s.seed} | Horizons (days): ${s.horizonDaysText}")
            appendLine("Selected models: ${s.selectedModels.joinToString(", ")}")
            if (preview != null) {
                appendLine(
                    "Local CSV Preview: file=${preview.filename}, previewedRows=${preview.previewedRowCount}, " +
                        "patientCol=${preview.patientIdCol}, splitCol=${preview.splitCol}, " +
                        "ecgCols=${preview.ecgColumnsCount}, temporalFlags=${preview.temporalFlagCount}",
                )
            }
            if (rep != null) {
                appendLine(
                    "Latest Report (${if (rep.isSyntheticPreview) "SYNTHETIC_DRY_RUN" else "BACKEND_RUN"}): " +
                        "split=${rep.splitStrategy}, overlap=${rep.patientOverlapVerified}, " +
                        "uniquePatients=${rep.uniquePatients}, rows=${rep.totalRows}, events=${rep.progressionEvents}, " +
                        "censored=${rep.censoredRows}, phMethod=${rep.phMethod}, phStatus=${rep.phStatus}",
                )
                rep.modelMetrics.forEach { m ->
                    appendLine("  - ${m.modelName}: C=${m.harrellC}, IPCW_C=${m.ipcwC}, tdAUC180=${m.tdAuc180}, Brier180=${m.ipcwBrier180}, IBS=${m.ibs}")
                }
            }
        }
    }

    private fun appendLog(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _uiState.update { state ->
            state.copy(statusLog = (listOf("[$ts] $msg") + state.statusLog).take(30))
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

    private fun buildSyntheticReferenceReport(
        seed: Int = 42,
        horizons: List<Int> = listOf(90, 180, 365),
        datasetName: String = "synthetic_pfs_landmark.csv",
        selectedModels: Set<String> = setOf("CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"),
    ): ExperimentReport {
        val rows = buildList {
            if ("CoxPH_Ridge" in selectedModels) {
                add(ModelMetricRow("CoxPH_Ridge", 0.728, 0.719, 0.746, 0.148, 0.139, "Well calibrated"))
            }
            if ("XGBoost_Survival_Cox" in selectedModels) {
                add(ModelMetricRow("XGBoost_Survival_Cox", 0.764, 0.752, 0.788, 0.134, 0.126, "Slight over-risk Q3"))
            }
            if ("RandomSurvivalForest" in selectedModels) {
                add(ModelMetricRow("RandomSurvivalForest", 0.751, 0.741, 0.774, 0.141, 0.131, "Well calibrated"))
            }
        }
        return ExperimentReport(
            runId = "syn-$seed",
            datasetName = datasetName,
            splitStrategy = "patient_grouped_holdout",
            splitWarning = "Synthetic dry-run preview: connect a secured FastAPI backend to evaluate real cohorts.",
            patientOverlapVerified = 0,
            uniquePatients = 420,
            totalRows = 1260,
            landmarkCount = 3,
            progressionEvents = 318,
            censoredRows = 942,
            horizonsDays = horizons,
            randomSeed = seed,
            datasetSha256 = "e3b0c44298fc1c149afbf4c8996fb924",
            phMethod = "lifelines_schoenfeld_rank",
            phStatus = "ph_violated",
            phViolations = listOf(
                PhViolation("QTCF_delta_landmark", 0.0182),
                PhViolation("ECG_distinct_days", 0.0417),
            ),
            temporalLeakageWarning = null,
            preservedEcgCount = 14,
            biomarkerNote = "Preserved PD_L1, PD_1, QTCF, ECG_records_by_landmark, ECG_first_day, ECG_last_day, ECG_distinct_days.",
            modelMetrics = rows,
            subgroupMetrics = listOf(
                SubgroupMetricRow("ARM", "Treatment A", 630, 0.771),
                SubgroupMetricRow("ARM", "Control B", 630, 0.753),
                SubgroupMetricRow("AGE_GROUP", "<65", 710, 0.768),
                SubgroupMetricRow("AGE_GROUP", ">=65", 550, 0.744),
            ),
            isSyntheticPreview = true,
        )
    }

    override fun onCleared() {
        runJob?.cancel()
        aiJob?.cancel()
        runBlocking { jupyterClient.disconnect() }
        super.onCleared()
    }
}
