package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BackendCredentials
import com.example.data.ClinicalAiAdvisor
import com.example.data.DatasetLocalInspector
import com.example.data.JupyterConnectionState
import com.example.data.JupyterConnectionStatus
import com.example.data.JupyterRemoteClient
import com.example.data.JupyterServerConfig
import com.example.data.KeystoreCredentialStore
import com.example.data.NotebookCell
import com.example.data.NotebookCellType
import com.example.data.NotebookEngine
import com.example.data.NovartisApiClient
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
import java.util.UUID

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
                capabilities = emptyList(),
                selectedEstimatorIds = emptySet(),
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
                val caps = apiClient.fetchCapabilities(creds).getOrDefault(h.estimators)
                val datasets = apiClient.listDatasets(creds).getOrDefault(emptyList())
                val runs = apiClient.listRuns(creds).getOrDefault(emptyList())
                val reg = apiClient.listRegistry(creds).getOrDefault(emptyList())
                val enabledIds = caps.filter { it.available }.map { it.estimatorId }.toSet()
                val currentSel = _uiState.value.selectedDataset
                val nextSel = if (currentSel.isNotBlank() && datasets.any { it.filename == currentSel }) {
                    currentSel
                } else {
                    datasets.firstOrNull()?.filename.orEmpty()
                }
                val currentEst = _uiState.value.selectedEstimatorIds.intersect(enabledIds)
                val nextEst = currentEst.ifEmpty {
                    enabledIds.firstOrNull()?.let { setOf(it) } ?: emptySet()
                }
                _uiState.update {
                    it.copy(
                        backendBusy = false,
                        backendOnline = true,
                        backendHealth = h,
                        capabilities = caps,
                        selectedEstimatorIds = nextEst,
                        backendStatusText = "Online • ${h.service} v${h.version} (engine ${h.engineVersion})",
                        remoteDatasets = datasets,
                        runHistory = runs,
                        registryModels = reg,
                        selectedDataset = nextSel,
                        driftRefDataset = it.driftRefDataset.ifBlank { datasets.firstOrNull()?.filename.orEmpty() },
                        toastMessage = "Connected • ${enabledIds.size}/${caps.size} estimators verified",
                    )
                }
                appendLog(
                    "Connected: ${h.service} v${h.version} | verified estimators=${enabledIds.size}/${caps.size} | datasets=${datasets.size} | runs=${runs.size}.",
                )
            } else {
                val msg = health.exceptionOrNull()?.message ?: "Connection failed"
                _uiState.update {
                    it.copy(
                        backendBusy = false,
                        backendOnline = false,
                        backendHealth = null,
                        capabilities = emptyList(),
                        backendStatusText = "Offline • $msg",
                        toastMessage = msg,
                    )
                }
                appendLog("Health check failed: $msg")
            }
        }
    }

    fun refreshRuns(search: String = _uiState.value.runSearchQuery) {
        val creds = _uiState.value.creds
        if (!_uiState.value.backendOnline) return
        viewModelScope.launch {
            apiClient.listRuns(creds, search).onSuccess { runs ->
                _uiState.update { it.copy(runHistory = runs) }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Failed to refresh runs: ${err.message}") }
            }
        }
    }

    fun updateRunSearchQuery(query: String) {
        _uiState.update { it.copy(runSearchQuery = query) }
        refreshRuns(query)
    }

    fun refreshRegistry() {
        val creds = _uiState.value.creds
        if (!_uiState.value.backendOnline) return
        viewModelScope.launch {
            apiClient.listRegistry(creds).onSuccess { reg ->
                _uiState.update { it.copy(registryModels = reg) }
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
                        mapPatientIdCol = preview.patientIdCol ?: it.mapPatientIdCol,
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
                            selectedOriginMode = "",
                            originRationale = "",
                            driftReport = null,
                            toastMessage = "Uploaded ${up.filename} (v${up.version}) — confirm time origin",
                        )
                    }
                    appendLog("Uploaded ${up.filename} v${up.version} (${up.sizeBytes} bytes, sha256=${up.sha256.take(12)}…). Time-origin confirmation required.")
                    validateRemoteDataset(up.filename)
                }.onFailure { err ->
                    _uiState.update { it.copy(uploading = false, toastMessage = err.message ?: "Upload failed") }
                    appendLog("Upload error: ${err.message}")
                }
            }
        }
    }

    fun updateSchemaMapping(
        patientIdCol: String? = null,
        eventCol: String? = null,
        dayCol: String? = null,
        landmarkCol: String? = null,
        siteCol: String? = null,
    ) {
        _uiState.update {
            it.copy(
                mapPatientIdCol = patientIdCol ?: it.mapPatientIdCol,
                mapEventCol = eventCol ?: it.mapEventCol,
                mapDayCol = dayCol ?: it.mapDayCol,
                mapLandmarkCol = landmarkCol ?: it.mapLandmarkCol,
                mapSiteCol = siteCol ?: it.mapSiteCol,
            )
        }
    }

    fun updateOriginSelection(mode: String) {
        _uiState.update { it.copy(selectedOriginMode = mode) }
    }

    fun updateOriginRationale(text: String) {
        _uiState.update { it.copy(originRationale = text) }
    }

    fun validateRemoteDataset(filename: String = _uiState.value.selectedDataset) {
        val s = _uiState.value
        if (!s.backendOnline || filename.isBlank()) {
            _uiState.update { it.copy(toastMessage = "Connect backend and select an uploaded dataset.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(validatingRemote = true) }
            apiClient.validateDataset(s.creds, filename, s.mapEventCol, s.mapDayCol).onSuccess { summary ->
                val rec = summary.timeOriginRecommendation?.recommendedOrigin.orEmpty()
                val suggestedMode = if (rec in setOf("baseline_relative", "landmark_relative")) rec else ""
                _uiState.update {
                    it.copy(
                        validatingRemote = false,
                        serverValidation = summary,
                        mapPatientIdCol = summary.patientIdCol ?: it.mapPatientIdCol,
                        mapEventCol = summary.eventCol ?: it.mapEventCol,
                        mapDayCol = summary.dayCol ?: it.mapDayCol,
                        mapLandmarkCol = summary.landmarkCol.orEmpty(),
                        mapSiteCol = summary.siteCol.orEmpty(),
                        selectedOriginMode = it.selectedOriginMode.ifBlank { suggestedMode },
                        toastMessage = if (summary.valid) "Validation complete (score ${summary.dataQualityScore}/100)" else "Validation found blocking errors",
                    )
                }
                appendLog(
                    "Validated '$filename': valid=${summary.valid}, techScore=${summary.dataQualityScore}, " +
                        "rows=${summary.rowCount}, patients=${summary.uniquePatients}, recOrigin=${rec.ifBlank { "none" }}.",
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(validatingRemote = false, toastMessage = "Validation error: ${err.message}")
                }
            }
        }
    }

    fun confirmTimeOrigin() {
        val s = _uiState.value
        if (!s.backendOnline || s.selectedDataset.isBlank()) return
        if (s.selectedOriginMode !in setOf("baseline_relative", "landmark_relative")) {
            _uiState.update { it.copy(toastMessage = "Select baseline_relative or landmark_relative first.") }
            return
        }
        if (s.originRationale.trim().length < 8) {
            _uiState.update { it.copy(toastMessage = "Enter a documented protocol rationale (8+ chars).") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(confirmingOrigin = true) }
            val res = apiClient.confirmTimeOrigin(
                creds = s.creds,
                filename = s.selectedDataset,
                originMode = s.selectedOriginMode,
                rationale = s.originRationale,
                confirmedBy = "researcher",
                patientIdCol = s.mapPatientIdCol.trim(),
                eventCol = s.mapEventCol.trim(),
                dayCol = s.mapDayCol.trim(),
                landmarkCol = s.mapLandmarkCol.trim().takeIf { it.isNotBlank() },
                siteCol = s.mapSiteCol.trim().takeIf { it.isNotBlank() },
            )
            res.onSuccess { att ->
                val refreshed = apiClient.listDatasets(s.creds).getOrDefault(s.remoteDatasets)
                _uiState.update {
                    it.copy(
                        confirmingOrigin = false,
                        remoteDatasets = refreshed,
                        toastMessage = "Confirmed ${att.originMode} (${att.attestationFingerprint.take(8)}…)",
                    )
                }
                appendLog("Confirmed time origin '${att.originMode}' for ${att.filename} (fp=${att.attestationFingerprint.take(10)}…).")
            }.onFailure { err ->
                _uiState.update { it.copy(confirmingOrigin = false, toastMessage = err.message ?: "Confirmation rejected") }
                appendLog("Time-origin confirmation rejected: ${err.message}")
            }
        }
    }

    fun selectDriftRefDataset(name: String) {
        _uiState.update { it.copy(driftRefDataset = name, driftReport = null) }
    }

    fun runDriftAnalysis() {
        val s = _uiState.value
        if (!s.backendOnline || s.driftRefDataset.isBlank() || s.selectedDataset.isBlank()) {
            _uiState.update { it.copy(toastMessage = "Select both reference and active datasets.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(runningDrift = true) }
            apiClient.computeDrift(s.creds, s.driftRefDataset, s.selectedDataset).onSuccess { dr ->
                _uiState.update {
                    it.copy(
                        runningDrift = false,
                        driftReport = dr,
                        toastMessage = "Computed drift across ${dr.comparedFeaturesCount} feature(s)",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(runningDrift = false, toastMessage = "Drift error: ${err.message}") }
            }
        }
    }

    fun selectDataset(name: String) {
        _uiState.update {
            it.copy(
                selectedDataset = name,
                serverValidation = null,
                selectedOriginMode = "",
                originRationale = "",
                driftReport = null,
            )
        }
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

    fun updatePrimaryMetric(metric: String) {
        _uiState.update { it.copy(primaryMetricName = metric) }
    }

    fun toggleEstimator(estimatorId: String) {
        val cap = _uiState.value.capabilities.firstOrNull { it.estimatorId == estimatorId }
        if (cap == null || !cap.available) return
        _uiState.update { state ->
            val next = state.selectedEstimatorIds.toMutableSet()
            if (estimatorId in next && next.size > 1) next.remove(estimatorId) else next.add(estimatorId)
            state.copy(selectedEstimatorIds = next)
        }
    }

    fun startTraining() {
        val state = _uiState.value
        if (!state.backendOnline || state.creds.serverUrl.isBlank()) {
            _uiState.update {
                it.copy(
                    runError = "Backend offline. Connect to a secured FastAPI backend in the Backend tab before training.",
                    toastMessage = "Connect backend to start real training",
                )
            }
            return
        }
        val activeDs = state.remoteDatasets.firstOrNull { it.filename == state.selectedDataset }
        if (state.selectedDataset.isBlank() || activeDs == null) {
            _uiState.update { it.copy(toastMessage = "Upload and select a cohort dataset first.") }
            return
        }
        if (!activeDs.timeOriginConfirmed) {
            _uiState.update {
                it.copy(
                    runError = "Time origin is NOT confirmed for '${activeDs.filename}'. Open Dataset tab and explicitly confirm baseline_relative or landmark_relative first.",
                    toastMessage = "Confirm time origin in Dataset tab",
                )
            }
            return
        }
        if (state.selectedEstimatorIds.isEmpty()) {
            _uiState.update { it.copy(toastMessage = "Select at least one verified available estimator.") }
            return
        }
        if (state.runPhase in setOf(RunPhase.RUNNING, RunPhase.QUEUED, RunPhase.PAUSE_REQUESTED, RunPhase.RESUME_REQUESTED)) return

        val horizons = state.horizonDaysText
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
            .ifEmpty { listOf(90, 180, 365) }
        val idemKey = "android-${UUID.randomUUID().toString().take(16)}"

        pollJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(runPhase = RunPhase.QUEUED, runProgress = 0f, runError = null) }
            val startRes = apiClient.startTrainingRun(
                creds = state.creds,
                datasetName = state.selectedDataset,
                estimatorIds = state.selectedEstimatorIds.toList(),
                cvFolds = state.cvFolds,
                horizons = horizons,
                seed = state.seed,
                primaryMetricName = state.primaryMetricName,
                idempotencyKey = idemKey,
            )
            startRes.onSuccess { initial ->
                _uiState.update {
                    it.copy(
                        activeRunId = initial.runId,
                        runPhase = mapBackendStatus(initial.status),
                        runProgress = initial.progress,
                        runInterruptible = initial.interruptible,
                        toastMessage = "Submitted real job ${initial.runId}",
                    )
                }
                appendLog("Submitted durable job ${initial.runId} (idem=$idemKey, estimators=${state.selectedEstimatorIds}).")
                beginPollingRun(initial.runId)
            }.onFailure { err ->
                val msg = err.message ?: "Failed to submit training job"
                _uiState.update { it.copy(runPhase = RunPhase.FAILED, runError = msg, toastMessage = msg) }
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
                    delay(2000)
                    continue
                }
                val st = statusRes.getOrThrow()
                val phase = mapBackendStatus(st.status)
                val formattedLogs = apiClient.getRunLogs(creds, runId).getOrNull()
                    ?.reversed()
                    ?.map { "[${it.level}] ${it.message}" }
                _uiState.update { s ->
                    s.copy(
                        runPhase = phase,
                        runProgress = st.progress,
                        runInterruptible = st.interruptible,
                        runError = st.error,
                        statusLog = formattedLogs ?: s.statusLog,
                    )
                }
                if (phase == RunPhase.SUCCEEDED && st.hasReport) {
                    loadRunReport(runId)
                    refreshRuns()
                    refreshRegistry()
                    _uiState.update { it.copy(toastMessage = "Training succeeded — real report loaded") }
                    break
                }
                if (phase in setOf(RunPhase.FAILED, RunPhase.CANCELLED, RunPhase.INTERRUPTED)) {
                    refreshRuns()
                    _uiState.update { it.copy(toastMessage = st.error ?: "Run ended: ${st.status}") }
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
                        compareRunA = it.compareRunA.ifBlank { report.runId },
                        toastMessage = "Loaded report ${report.runId}",
                    )
                }
                refreshRegistry()
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Report fetch failed: ${err.message}") }
            }
        }
    }

    fun selectCompareRuns(runA: String? = null, runB: String? = null) {
        _uiState.update {
            it.copy(
                compareRunA = runA ?: it.compareRunA,
                compareRunB = runB ?: it.compareRunB,
                comparisonResult = null,
            )
        }
    }

    fun compareSelectedRuns() {
        val s = _uiState.value
        if (!s.backendOnline || s.compareRunA.isBlank() || s.compareRunB.isBlank()) {
            _uiState.update { it.copy(toastMessage = "Choose two completed runs to compare.") }
            return
        }
        viewModelScope.launch {
            apiClient.compareRuns(s.creds, s.compareRunA, s.compareRunB).onSuccess { cmp ->
                _uiState.update { it.copy(comparisonResult = cmp) }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Compare error: ${err.message}") }
            }
        }
    }

    fun togglePauseTraining() {
        val s = _uiState.value
        val rid = s.activeRunId ?: return
        val action = when (s.runPhase) {
            RunPhase.RUNNING, RunPhase.QUEUED, RunPhase.RESUME_REQUESTED -> "pause"
            RunPhase.PAUSED, RunPhase.PAUSE_REQUESTED -> "resume"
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

    fun downloadReportToSaf(uri: Uri, format: String = "json") {
        val s = _uiState.value
        val rid = s.latestReport?.runId ?: s.activeRunId
        if (rid.isNullOrBlank()) {
            _uiState.update { it.copy(toastMessage = "No report loaded to export.") }
            return
        }
        if (format == "json" && s.latestReport?.rawJson != null) {
            writeBytesToSaf(uri, s.latestReport.rawJson.toByteArray(Charsets.UTF_8), "Saved JSON report")
            return
        }
        if (!s.backendOnline) {
            _uiState.update { it.copy(toastMessage = "Connect backend to export $format.") }
            return
        }
        viewModelScope.launch {
            apiClient.fetchReportBytes(s.creds, rid, format).onSuccess { bytes ->
                writeBytesToSaf(uri, bytes, "Saved ${format.uppercase()} export")
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Export failed: ${err.message}") }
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
                writeBytesToSaf(uri, json.toByteArray(Charsets.UTF_8), "Saved model_$rid.json")
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Model download failed: ${err.message}") }
            }
        }
    }

    fun generateAuditNotebookFromRun() {
        val s = _uiState.value
        val rid = s.latestReport?.runId ?: return
        if (!s.backendOnline) {
            _uiState.update { it.copy(toastMessage = "Connect backend to generate reproducible audit notebook.") }
            return
        }
        viewModelScope.launch {
            apiClient.fetchReportBytes(s.creds, rid, "notebook").onSuccess { bytes ->
                val name = sanitizeNotebookFilename("audit_run_$rid.ipynb")
                val json = String(bytes, Charsets.UTF_8)
                writeLocalNotebook(name, json)
                _uiState.update {
                    it.copy(
                        notebooks = listLocalNotebooks(),
                        activeNotebookName = name,
                        activeNotebookJson = json,
                        destination = AppDestination.NOTEBOOKS,
                        toastMessage = "Generated $name from run $rid",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Audit notebook error: ${err.message}") }
            }
        }
    }

    private fun writeBytesToSaf(uri: Uri, bytes: ByteArray, successMsg: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            }.onSuccess {
                _uiState.update { it.copy(toastMessage = successMsg) }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Save failed: ${err.message}") }
            }
        }
    }

    // --- Research Notebooks & Guarded Git ---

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
            if (NotebookEngine.parse(content).isFailure) {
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
        writeBytesToSaf(uri, json.toByteArray(Charsets.UTF_8), "Notebook exported (.ipynb)")
    }

    fun exportActiveNotebookAsPython(uri: Uri) {
        val json = _uiState.value.activeNotebookJson ?: return
        val nb = NotebookEngine.parse(json).getOrNull() ?: return
        writeBytesToSaf(uri, NotebookEngine.toPythonScript(nb).toByteArray(Charsets.UTF_8), "Exported Python script (.py)")
    }

    fun refreshGitStatus() {
        val s = _uiState.value
        if (!s.backendOnline) return
        viewModelScope.launch {
            _uiState.update { it.copy(gitBusy = true) }
            val st = apiClient.gitStatus(s.creds).getOrNull()
            val diff = apiClient.gitDiff(s.creds).getOrDefault("")
            val hist = apiClient.gitHistory(s.creds).getOrDefault(emptyList())
            _uiState.update { it.copy(gitBusy = false, gitStatus = st, gitDiff = diff, gitHistory = hist) }
        }
    }

    fun snapshotActiveNotebookToGit() {
        val s = _uiState.value
        val name = s.activeNotebookName ?: return
        val json = s.activeNotebookJson ?: return
        if (!s.backendOnline) {
            _uiState.update { it.copy(toastMessage = "Connect backend to snapshot into guarded Git repo.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(gitBusy = true) }
            apiClient.gitSnapshot(s.creds, "notebooks/$name", json).onSuccess {
                _uiState.update { it.copy(toastMessage = "Snapshotted notebooks/$name (secret-scanned)") }
                refreshGitStatus()
            }.onFailure { err ->
                _uiState.update { it.copy(gitBusy = false, toastMessage = err.message ?: "Blocked by Git guard") }
            }
        }
    }

    fun commitGuardedGit(message: String) {
        val s = _uiState.value
        if (!s.backendOnline || message.trim().length < 3) {
            _uiState.update { it.copy(toastMessage = "Enter a commit message (3+ chars).") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(gitBusy = true) }
            apiClient.gitCommit(s.creds, message.trim()).onSuccess { sha ->
                _uiState.update { it.copy(toastMessage = "Committed ${sha.take(8)}") }
                refreshGitStatus()
            }.onFailure { err ->
                _uiState.update { it.copy(gitBusy = false, toastMessage = err.message ?: "Commit blocked") }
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
        val nb = NotebookEngine.parse(_uiState.value.activeNotebookJson ?: return).getOrNull() ?: return
        val nextCount = (nb.cells.mapNotNull { it.executionCount }.maxOrNull() ?: 0) + 1
        viewModelScope.launch {
            val res = jupyterClient.executeCell(cell.source, nextCount)
            val updated = NotebookEngine.updateCellExecution(nb, cell.id, res.executionCount, res.outputs)
            updateActiveNotebookJson(NotebookEngine.serialize(updated))
        }
    }

    fun runAllNotebookCells() {
        val nb = NotebookEngine.parse(_uiState.value.activeNotebookJson ?: return).getOrNull() ?: return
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
                    it.copy(aiState = AiAuditUiState.Error(e.localizedMessage ?: "Audit failed. Verify Firebase App Check."))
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
            appendLine("CV Folds: ${s.cvFolds} | Seed: ${s.seed} | Horizons (days): ${s.horizonDaysText} | Primary metric: ${s.primaryMetricName}")
            appendLine("Selected estimators: ${s.selectedEstimatorIds.joinToString(", ")}")
            if (valSum != null) {
                appendLine(
                    "Backend Validation: valid=${valSum.valid}, techScore=${valSum.dataQualityScore}, rows=${valSum.rowCount}, " +
                        "patients=${valSum.uniquePatients}, events=${valSum.progressionEvents}, " +
                        "recOrigin=${valSum.timeOriginRecommendation?.recommendedOrigin ?: "n/a"}, split=${valSum.splitResolution}",
                )
            }
            if (rep != null) {
                appendLine(
                    "Report (${rep.runId}, engine=${rep.engineVersion}, origin=${rep.timeOriginMode}, strategy=${rep.landmarkStrategy}): " +
                        "overlap=${rep.patientOverlapVerified}, patients=${rep.uniquePatients}, episodes=${rep.totalRows}, " +
                        "events=${rep.progressionEvents}, phFormal=${rep.phFormalTestPerformed}, phStatus=${rep.phStatus}",
                )
                rep.modelMetrics.forEach { m ->
                    appendLine(
                        "  - ${m.modelName} [${m.backend} v${m.libraryVersion}, exp=${m.experimental}]: " +
                            "cvC=${m.cvHarrellC}, testC=${m.harrellC}, ipcwC=${m.ipcwC}, tdAUC=${m.tdAuc}, IBS=${m.ibs}, kmIBS=${m.kmBaselineIbs}",
                    )
                }
            }
        }
    }

    private fun mapBackendStatus(raw: String): RunPhase = when (raw.lowercase()) {
        "queued" -> RunPhase.QUEUED
        "running" -> RunPhase.RUNNING
        "pause_requested" -> RunPhase.PAUSE_REQUESTED
        "paused" -> RunPhase.PAUSED
        "resume_requested" -> RunPhase.RESUME_REQUESTED
        "cancelling" -> RunPhase.CANCELLING
        "succeeded", "completed" -> RunPhase.SUCCEEDED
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
        const val MAX_NOTEBOOK_BYTES = 10 * 1024 * 1024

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
