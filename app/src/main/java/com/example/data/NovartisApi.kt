package com.example.data

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class EstimatorCapability(
    val estimatorId: String,
    val displayName: String,
    val implementation: String,
    val packageName: String,
    val version: String,
    val available: Boolean,
    val experimental: Boolean,
    val interruptible: Boolean,
    val selfTestStatus: String,
    val disabledReason: String?,
    val installHint: String,
    val limitations: String,
)

data class RemoteDataset(
    val filename: String,
    val sizeBytes: Long,
    val sha256: String = "",
    val version: Int = 1,
    val uploadedAt: String = "",
    val timeOriginConfirmed: Boolean = false,
    val confirmedOriginMode: String? = null,
    val attestationFingerprint: String? = null,
)

data class HealthResponse(
    val status: String,
    val service: String,
    val version: String,
    val engineVersion: String = "",
    val lifelinesAvailable: Boolean = false,
    val xgboostAvailable: Boolean = false,
    val sksurvAvailable: Boolean = false,
    val estimators: List<EstimatorCapability> = emptyList(),
)

data class UploadResult(
    val filename: String,
    val sizeBytes: Long,
    val sha256: String,
    val version: Int = 1,
)

data class DataQualityFinding(
    val severity: String,
    val code: String,
    val message: String,
)

data class FeatureProvenanceEntry(
    val column: String,
    val status: String,
    val reason: String,
    val included: Boolean,
    val postLandmarkCount: Int = 0,
)

data class TimeOriginRecommendation(
    val recommendedOrigin: String,
    val confidence: String,
    val requiresConfirmation: Boolean,
    val evidence: List<String>,
    val nRowsWithLandmark: Int = 0,
    val nYLeLandmark: Int = 0,
    val nYNonPositive: Int = 0,
    val distinctLandmarks: List<Double> = emptyList(),
)

data class TimeOriginAttestationResult(
    val filename: String,
    val originMode: String,
    val units: String,
    val confirmedBy: String,
    val confirmedAt: String,
    val rationale: String,
    val attestationFingerprint: String,
)

data class DriftFeatureRow(
    val feature: String,
    val type: String,
    val psi: Double?,
    val ksStat: Double?,
    val refMissingRate: Double,
    val curMissingRate: Double,
    val missingDelta: Double,
    val shiftLevel: String,
)

data class DriftReport(
    val referenceRows: Int,
    val currentRows: Int,
    val comparedFeaturesCount: Int,
    val features: List<DriftFeatureRow>,
    val caveat: String,
)

data class DatasetValidationSummary(
    val valid: Boolean,
    val errors: List<String>,
    val warnings: List<String>,
    val findings: List<DataQualityFinding> = emptyList(),
    val dataQualityScore: Int = 0,
    val dataQualityNote: String = "",
    val rowCount: Int,
    val uniquePatients: Int,
    val distinctLandmarks: Int,
    val duplicateRows: Int,
    val progressionEvents: Int,
    val censoredRows: Int,
    val splitResolution: String,
    val ecgFeaturesCount: Int,
    val excludedFeaturesCount: Int,
    val temporalWarning: String?,
    val patientIdCol: String? = null,
    val eventCol: String? = null,
    val dayCol: String? = null,
    val landmarkCol: String? = null,
    val siteCol: String? = null,
    val columns: List<String> = emptyList(),
    val featureProvenance: List<FeatureProvenanceEntry> = emptyList(),
    val timeOriginRecommendation: TimeOriginRecommendation? = null,
)

data class RunStatusResponse(
    val runId: String,
    val datasetName: String,
    val status: String,
    val progress: Float,
    val message: String,
    val error: String?,
    val interruptible: Boolean = true,
    val hasReport: Boolean,
    val hasModel: Boolean,
    val reportSha256: String?,
    val modelSha256: String?,
    val updatedAt: String = "",
)

data class RunLogEntry(
    val ts: String,
    val level: String,
    val message: String,
)

data class ModelMetricRow(
    val estimatorId: String = "",
    val modelName: String,
    val backend: String,
    val libraryVersion: String = "",
    val experimental: Boolean = false,
    val cvHarrellC: Double?,
    val cvPatientC: Double?,
    val harrellC: Double?,
    val patientLevelC: Double?,
    val ci95Low: Double?,
    val ci95High: Double?,
    val ipcwC: Double?,
    val evalHorizonDays: Int,
    val tdAuc: Double?,
    val ipcwBrier: Double?,
    val ibs: Double?,
    val kmBaselineIbs: Double?,
    val brierSkillVsKm: Double?,
    val calibrationStatus: String,
)

data class LandmarkModelRow(
    val estimatorId: String,
    val modelName: String,
    val implementation: String,
    val libraryVersion: String,
    val experimental: Boolean,
    val harrellC: Double?,
    val ipcwC: Double?,
    val ci95Low: Double?,
    val ci95High: Double?,
    val ciValidResamples: Int,
    val ciTotalResamples: Int,
    val evalHorizonDays: Int,
    val tdAuc: Double?,
    val ipcwBrier: Double?,
    val ibs: Double?,
    val kmBaselineIbs: Double?,
    val brierSkillVsKm: Double?,
    val calibrationStatus: String,
)

data class LandmarkEvaluation(
    val landmarkDay: Double,
    val timeOrigin: String,
    val eligibleEpisodes: Int,
    val eligibleUniquePatients: Int,
    val excludedPreLandmarkEvents: Int,
    val excludedPreLandmarkCensored: Int,
    val testEpisodes: Int,
    val testUniquePatients: Int,
    val testEvents: Int,
    val evalHorizonDays: Int,
    val models: List<LandmarkModelRow>,
)

data class CalibrationBin(
    val bin: String,
    val landmarkDay: Double,
    val horizonDays: Int,
    val nRows: Int,
    val nEvents: Int,
    val meanPredicted: Double,
    val observedKm: Double,
    val absError: Double,
)

data class FeatureAttributionRow(
    val modelName: String,
    val landmarkDay: Double,
    val feature: String,
    val method: String,
    val value: Double,
    val causal: Boolean,
)

data class SubgroupMetricRow(
    val group: String,
    val stratum: String,
    val nRows: Int,
    val nUniquePatients: Int = 0,
    val nEvents: Int = 0,
    val cIndex: Double,
)

data class PhViolation(
    val feature: String,
    val pValue: Double,
)

data class SurvivalCurves(
    val low: List<Pair<Float, Float>>,
    val mid: List<Pair<Float, Float>>,
    val high: List<Pair<Float, Float>>,
)

data class ExperimentReport(
    val runId: String,
    val engineVersion: String,
    val datasetName: String,
    val timeOriginMode: String = "unspecified",
    val landmarkStrategy: String = "landmark_specific",
    val primaryMetricName: String = "ipcw_c",
    val primaryMetricValue: Double? = null,
    val validationStatus: String = "research_internal_only",
    val splitStrategy: String,
    val splitFingerprint: String,
    val splitWarning: String?,
    val patientOverlapVerified: Int,
    val uniquePatients: Int,
    val trainPatients: Int,
    val testPatients: Int,
    val totalRows: Int,
    val landmarkCount: Int,
    val duplicateRows: Int,
    val progressionEvents: Int,
    val censoredRows: Int,
    val horizonsDays: List<Int>,
    val evalHorizonDays: Int,
    val randomSeed: Int,
    val bestModel: String,
    val datasetSha256: String,
    val phFormalTestPerformed: Boolean = false,
    val phMethod: String,
    val phStatus: String,
    val phNote: String = "",
    val phViolations: List<PhViolation>,
    val temporalLeakageWarning: String?,
    val preservedEcgCount: Int,
    val excludedFeatureCount: Int,
    val biomarkerNote: String,
    val modelMetrics: List<ModelMetricRow>,
    val landmarkEvaluations: List<LandmarkEvaluation> = emptyList(),
    val calibrationBins: List<CalibrationBin> = emptyList(),
    val featureAttribution: List<FeatureAttributionRow> = emptyList(),
    val attributionCaveat: String = "Model attribution reflects statistical association only, NOT causal effects.",
    val subgroupMetrics: List<SubgroupMetricRow>,
    val survivalCurves: SurvivalCurves?,
    val durationSeconds: Double,
    val warnings: List<String>,
    val rawJson: String,
)

data class RegistryModelEntry(
    val registryId: String,
    val runId: String,
    val modelName: String,
    val estimatorId: String,
    val implementation: String,
    val libraryVersion: String,
    val datasetName: String,
    val splitFingerprint: String,
    val timeOrigin: String,
    val validationStatus: String,
    val primaryMetricName: String,
    val primaryMetricValue: Double?,
    val notes: String,
    val registeredAt: String,
)

data class CohortComparisonResult(
    val runAId: String,
    val runAModel: String,
    val runAMetric: Double?,
    val runBId: String,
    val runBModel: String,
    val runBMetric: Double?,
    val metricName: String,
    val compatible: Boolean,
    val mismatches: List<String>,
    val message: String,
    val deltaBMinusA: Double?,
)

data class GitStatusEntry(val path: String, val detail: String)
data class GitCommitEntry(val sha: String, val shortSha: String, val date: String, val message: String)
data class GitRepoStatus(
    val branch: String,
    val eligible: List<GitStatusEntry>,
    val rejected: List<GitStatusEntry>,
)

/**
 * Bounded 64 KiB streaming RequestBody for clinical CSV/ZIP uploads (max 250 MiB).
 */
class StreamingUriRequestBody(
    private val contentResolver: ContentResolver,
    private val uri: Uri,
    private val contentType: MediaType?,
    private val maxBytes: Long = 250L * 1024L * 1024L,
    private val onProgress: (bytesSent: Long) -> Unit = {},
) : RequestBody() {
    override fun contentType(): MediaType? = contentType

    override fun writeTo(sink: BufferedSink) {
        val input = contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open selected document stream.")
        input.use { stream ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IOException("Selected file exceeds 250 MiB upload limit.")
                }
                sink.write(buf, 0, read)
                onProgress(total)
            }
        }
    }
}

class NovartisApiClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build(),
) {
    private val localHosts = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")

    fun validateBaseUrl(rawUrl: String, allowLocalhostHttp: Boolean): Result<String> = runCatching {
        val cleaned = rawUrl.trim().trimEnd('/')
        require(cleaned.isNotEmpty()) { "Backend URL cannot be empty." }
        val parsed = cleaned.toHttpUrlOrNull()
            ?: error("Enter a valid URL starting with https://")
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "Do not embed credentials inside the backend URL."
        }
        require(parsed.query.isNullOrEmpty() && parsed.fragment.isNullOrEmpty()) {
            "Backend URL must not include query parameters or fragments."
        }
        if (parsed.scheme == "http") {
            require(allowLocalhostHttp && parsed.host in localHosts) {
                "Remote backends must use HTTPS (HTTP allowed only for localhost/127.0.0.1/10.0.2.2)."
            }
        }
        cleaned
    }

    private fun authBuilder(url: String, creds: BackendCredentials): Request.Builder =
        Request.Builder().url(url).apply {
            if (creds.apiToken.isNotBlank()) header("Authorization", "Bearer ${creds.apiToken}")
        }

    private fun extractErrorDetail(code: Int, body: String?): String {
        val trimmed = body?.trim().orEmpty()
        val detail = runCatching { JSONObject(trimmed).optString("detail") }.getOrNull()
        return if (!detail.isNullOrBlank()) "HTTP $code: $detail" else "HTTP $code: ${trimmed.take(180)}"
    }

    suspend fun checkHealth(creds: BackendCredentials): Result<HealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = Request.Builder().url("$base/health").get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Health check HTTP ${resp.code}" }
                val json = JSONObject(resp.body?.string().orEmpty())
                val stack = json.optJSONObject("scientific_stack") ?: JSONObject()
                val ests = parseCapabilitiesList(json.optJSONArray("estimators"))
                HealthResponse(
                    status = json.optString("status", "ok"),
                    service = json.optString("service", "novartis-ml-backend"),
                    version = json.optString("version", "unknown"),
                    engineVersion = json.optString("engine_version", ""),
                    lifelinesAvailable = stack.optBoolean("lifelines", false),
                    xgboostAvailable = stack.optBoolean("xgboost", false),
                    sksurvAvailable = stack.optBoolean("scikit_survival", false),
                    estimators = ests,
                )
            }
        }
    }

    suspend fun fetchCapabilities(creds: BackendCredentials): Result<List<EstimatorCapability>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = authBuilder("$base/capabilities", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                val json = JSONObject(resp.body?.string().orEmpty())
                parseCapabilitiesList(json.optJSONArray("estimators"))
            }
        }
    }

    suspend fun listDatasets(creds: BackendCredentials): Result<List<RemoteDataset>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = authBuilder("$base/datasets", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("datasets") ?: JSONArray()
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    RemoteDataset(
                        filename = o.getString("filename"),
                        sizeBytes = o.optLong("size_bytes", 0L),
                        sha256 = o.optString("sha256", ""),
                        version = o.optInt("version", 1),
                        uploadedAt = o.optString("uploaded_at", ""),
                        timeOriginConfirmed = o.optBoolean("time_origin_confirmed", false),
                        confirmedOriginMode = o.optString("confirmed_origin_mode", "").takeIf { it.isNotBlank() && it != "null" },
                        attestationFingerprint = o.optString("attestation_fingerprint", "").takeIf { it.isNotBlank() && it != "null" },
                    )
                }
            }
        }
    }

    suspend fun uploadDataset(
        creds: BackendCredentials,
        contentResolver: ContentResolver,
        uri: Uri,
        filename: String,
        overwrite: Boolean = false,
        onProgress: (Long) -> Unit,
    ): Result<UploadResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val mime = (if (filename.lowercase().endsWith(".zip")) "application/zip" else "text/csv").toMediaTypeOrNull()
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    filename,
                    StreamingUriRequestBody(contentResolver, uri, mime, onProgress = onProgress),
                )
                .build()
            val req = authBuilder("$base/datasets/upload?overwrite=$overwrite", creds).post(body).build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 409) {
                    error("Dataset '$filename' already exists on backend. Rename file or enable Overwrite.")
                }
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                val json = JSONObject(resp.body?.string().orEmpty())
                UploadResult(
                    filename = json.optString("filename", filename),
                    sizeBytes = json.optLong("size_bytes", 0L),
                    sha256 = json.optString("sha256", ""),
                    version = json.optInt("version", 1),
                )
            }
        }
    }

    suspend fun validateDataset(
        creds: BackendCredentials,
        filename: String,
        eventCol: String = "PROGRESS",
        dayCol: String = "PROGRESSDAY",
    ): Result<DatasetValidationSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val enc = URLEncoder.encode(filename, "UTF-8")
            val evEnc = URLEncoder.encode(eventCol.ifBlank { "PROGRESS" }, "UTF-8")
            val dyEnc = URLEncoder.encode(dayCol.ifBlank { "PROGRESSDAY" }, "UTF-8")
            val req = authBuilder("$base/datasets/$enc/validate?event_col=$evEnc&day_col=$dyEnc", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                parseValidationSummary(JSONObject(resp.body?.string().orEmpty()))
            }
        }
    }

    suspend fun confirmTimeOrigin(
        creds: BackendCredentials,
        filename: String,
        originMode: String,
        rationale: String,
        confirmedBy: String,
        patientIdCol: String,
        eventCol: String,
        dayCol: String,
        landmarkCol: String?,
        siteCol: String?,
        allowedUnknownFeatures: List<String> = emptyList(),
    ): Result<TimeOriginAttestationResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val enc = URLEncoder.encode(filename, "UTF-8")
            val mapping = JSONObject()
                .put("patient_id_col", patientIdCol)
                .put("event_col", eventCol)
                .put("day_col", dayCol)
            if (!landmarkCol.isNullOrBlank()) mapping.put("landmark_col", landmarkCol)
            if (!siteCol.isNullOrBlank()) mapping.put("site_col", siteCol)
            val payload = JSONObject()
                .put("origin_mode", originMode)
                .put("units", "days")
                .put("confirmed_by", confirmedBy.ifBlank { "researcher" })
                .put("rationale", rationale.trim())
                .put("column_mapping", mapping)
                .put("allowed_unknown_features", JSONArray(allowedUnknownFeatures))
                .toString()
            val req = authBuilder("$base/datasets/$enc/time-origin/confirm", creds)
                .post(payload.toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                val j = JSONObject(resp.body?.string().orEmpty())
                TimeOriginAttestationResult(
                    filename = j.optString("filename", filename),
                    originMode = j.optString("origin_mode", originMode),
                    units = j.optString("units", "days"),
                    confirmedBy = j.optString("confirmed_by", confirmedBy),
                    confirmedAt = j.optString("confirmed_at", ""),
                    rationale = j.optString("rationale", rationale),
                    attestationFingerprint = j.optString("attestation_fingerprint", ""),
                )
            }
        }
    }

    suspend fun computeDrift(
        creds: BackendCredentials,
        referenceDataset: String,
        currentDataset: String,
    ): Result<DriftReport> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val refEnc = URLEncoder.encode(referenceDataset, "UTF-8")
            val curEnc = URLEncoder.encode(currentDataset, "UTF-8")
            val req = authBuilder("$base/drift?reference_dataset=$refEnc&current_dataset=$curEnc", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                parseDriftReport(JSONObject(resp.body?.string().orEmpty()))
            }
        }
    }

    suspend fun startTrainingRun(
        creds: BackendCredentials,
        datasetName: String,
        estimatorIds: List<String>,
        cvFolds: Int,
        horizons: List<Int>,
        seed: Int,
        primaryMetricName: String = "ipcw_c",
        idempotencyKey: String? = null,
    ): Result<RunStatusResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val payload = JSONObject()
                .put("dataset_name", datasetName)
                .put("estimator_ids", JSONArray(estimatorIds))
                .put("cv_folds", cvFolds)
                .put("horizons", JSONArray(horizons))
                .put("seed", seed)
                .put("primary_metric_name", primaryMetricName)
            if (!idempotencyKey.isNullOrBlank()) payload.put("idempotency_key", idempotencyKey)
            val req = authBuilder("$base/runs/start", creds)
                .post(payload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                parseRunStatus(JSONObject(resp.body?.string().orEmpty()))
            }
        }
    }

    suspend fun listRuns(creds: BackendCredentials, search: String = ""): Result<List<RunStatusResponse>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val qs = if (search.isNotBlank()) "?search=${URLEncoder.encode(search, "UTF-8")}" else ""
                val req = authBuilder("$base/runs$qs", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("runs") ?: JSONArray()
                    (0 until arr.length()).map { parseRunStatus(arr.getJSONObject(it)) }
                }
            }
        }

    suspend fun getRunStatus(creds: BackendCredentials, runId: String): Result<RunStatusResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/runs/$runId", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    parseRunStatus(JSONObject(resp.body?.string().orEmpty()))
                }
            }
        }

    suspend fun getRunLogs(creds: BackendCredentials, runId: String): Result<List<RunLogEntry>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/runs/$runId/logs?limit=120", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("logs") ?: JSONArray()
                    (0 until arr.length()).map {
                        val o = arr.getJSONObject(it)
                        RunLogEntry(o.optString("ts"), o.optString("level", "INFO"), o.optString("message"))
                    }
                }
            }
        }

    suspend fun controlRun(creds: BackendCredentials, runId: String, action: String): Result<RunStatusResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/runs/$runId/$action", creds)
                    .post("{}".toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    parseRunStatus(JSONObject(resp.body?.string().orEmpty()))
                }
            }
        }

    suspend fun fetchReport(creds: BackendCredentials, runId: String): Result<ExperimentReport> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/runs/$runId/report", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    parseReportJson(resp.body?.string().orEmpty())
                }
            }
        }

    suspend fun fetchReportBytes(creds: BackendCredentials, runId: String, format: String): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val suffix = when (format.lowercase()) {
                    "csv" -> "report/csv"
                    "pdf" -> "report/pdf"
                    "notebook" -> "audit-notebook"
                    else -> "report"
                }
                val req = authBuilder("$base/runs/$runId/$suffix", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    resp.body?.bytes() ?: error("Empty response body")
                }
            }
        }

    suspend fun fetchModelJson(creds: BackendCredentials, runId: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/runs/$runId/model", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    resp.body?.string().orEmpty()
                }
            }
        }

    suspend fun listRegistry(creds: BackendCredentials): Result<List<RegistryModelEntry>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/registry", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("models") ?: JSONArray()
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        RegistryModelEntry(
                            registryId = o.optString("registry_id"),
                            runId = o.optString("run_id"),
                            modelName = o.optString("model_name"),
                            estimatorId = o.optString("estimator_id"),
                            implementation = o.optString("implementation"),
                            libraryVersion = o.optString("library_version"),
                            datasetName = o.optString("dataset_name"),
                            splitFingerprint = o.optString("split_fingerprint"),
                            timeOrigin = o.optString("time_origin"),
                            validationStatus = o.optString("validation_status", "research_internal_only"),
                            primaryMetricName = o.optString("primary_metric_name", "ipcw_c"),
                            primaryMetricValue = o.optNullableDouble("primary_metric_value"),
                            notes = o.optString("notes", ""),
                            registeredAt = o.optString("registered_at", ""),
                        )
                    }
                }
            }
        }

    suspend fun compareRuns(creds: BackendCredentials, runA: String, runB: String): Result<CohortComparisonResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/compare?run_a=$runA&run_b=$runB", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    parseComparisonJson(JSONObject(resp.body?.string().orEmpty()))
                }
            }
        }

    suspend fun gitStatus(creds: BackendCredentials): Result<GitRepoStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = authBuilder("$base/git/status", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                val j = JSONObject(resp.body?.string().orEmpty())
                val elig = j.optJSONArray("eligible")?.let { a ->
                    (0 until a.length()).map {
                        val o = a.getJSONObject(it)
                        GitStatusEntry(o.optString("path"), o.optString("status", "modified"))
                    }
                }.orEmpty()
                val rej = j.optJSONArray("rejected")?.let { a ->
                    (0 until a.length()).map {
                        val o = a.getJSONObject(it)
                        GitStatusEntry(o.optString("path"), o.optString("reason", "blocked"))
                    }
                }.orEmpty()
                GitRepoStatus(j.optString("branch", "main"), elig, rej)
            }
        }
    }

    suspend fun gitDiff(creds: BackendCredentials): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = authBuilder("$base/git/diff", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                JSONObject(resp.body?.string().orEmpty()).optString("diff", "")
            }
        }
    }

    suspend fun gitHistory(creds: BackendCredentials): Result<List<GitCommitEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = authBuilder("$base/git/history?limit=15", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("commits") ?: JSONArray()
                (0 until arr.length()).map {
                    val o = arr.getJSONObject(it)
                    GitCommitEntry(
                        sha = o.optString("sha"),
                        shortSha = o.optString("short_sha"),
                        date = o.optString("date"),
                        message = o.optString("message"),
                    )
                }
            }
        }
    }

    suspend fun gitSnapshot(creds: BackendCredentials, path: String, content: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val payload = JSONObject().put("path", path).put("content", content).toString()
                val req = authBuilder("$base/git/snapshot", creds)
                    .post(payload.toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                }
            }
        }

    suspend fun gitCommit(creds: BackendCredentials, message: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val payload = JSONObject().put("message", message).toString()
                val req = authBuilder("$base/git/commit", creds)
                    .post(payload.toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { extractErrorDetail(resp.code, resp.body?.string()) }
                    JSONObject(resp.body?.string().orEmpty()).optString("commit_sha", "")
                }
            }
        }

    companion object {
        private fun JSONObject.optNullableDouble(key: String): Double? =
            if (!has(key) || isNull(key)) null else optDouble(key).takeIf { it.isFinite() }

        internal fun parseCapabilitiesList(arr: JSONArray?): List<EstimatorCapability> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                EstimatorCapability(
                    estimatorId = o.optString("estimator_id"),
                    displayName = o.optString("display_name", o.optString("estimator_id")),
                    implementation = o.optString("implementation", ""),
                    packageName = o.optString("package", ""),
                    version = o.optString("version", ""),
                    available = o.optBoolean("available", false),
                    experimental = o.optBoolean("experimental", false),
                    interruptible = o.optBoolean("interruptible", false),
                    selfTestStatus = o.optString("self_test_status", "unknown"),
                    disabledReason = o.optString("disabled_reason", "").takeIf { it.isNotBlank() && it != "null" },
                    installHint = o.optString("install_hint", ""),
                    limitations = o.optString("limitations", ""),
                )
            }
        }

        internal fun parseValidationSummary(j: JSONObject): DatasetValidationSummary {
            val errs = j.optJSONArray("errors")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val warns = j.optJSONArray("warnings")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val findings = j.optJSONArray("findings")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    DataQualityFinding(o.optString("severity"), o.optString("code"), o.optString("message"))
                }
            }.orEmpty()
            val prov = j.optJSONArray("feature_provenance")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    FeatureProvenanceEntry(
                        column = o.optString("feature", o.optString("column")),
                        status = o.optString("status"),
                        reason = o.optString("detail", o.optString("reason")),
                        included = if (o.has("used")) o.optBoolean("used", false) else o.optBoolean("included", false),
                        postLandmarkCount = o.optInt("post_landmark_violations", 0),
                    )
                }
            }.orEmpty()
            val recObj = j.optJSONObject("time_origin_recommendation")
            val originRec = recObj?.let { ro ->
                TimeOriginRecommendation(
                    recommendedOrigin = ro.optString("recommended_origin", "ambiguous"),
                    confidence = ro.optString("confidence", "low"),
                    requiresConfirmation = ro.optBoolean("requires_confirmation", true),
                    evidence = ro.optJSONArray("evidence")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
                    nRowsWithLandmark = ro.optInt("n_rows_with_landmark", 0),
                    nYLeLandmark = ro.optInt("n_y_le_landmark", 0),
                    nYNonPositive = ro.optInt("n_y_non_positive", 0),
                    distinctLandmarks = ro.optJSONArray("distinct_landmarks")?.let { a -> (0 until a.length()).map { a.optDouble(it) } }.orEmpty(),
                )
            }
            val temp = j.optJSONObject("temporal_leakage")
            val tWarn = temp?.optString("warning", "")?.takeIf { it.isNotBlank() && it != "null" }
            val cols = j.optJSONArray("columns")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            return DatasetValidationSummary(
                valid = j.optBoolean("valid", false),
                errors = errs,
                warnings = warns,
                findings = findings,
                dataQualityScore = j.optInt("data_quality_score", 0),
                dataQualityNote = j.optString("data_quality_note", ""),
                rowCount = j.optInt("row_count", 0),
                uniquePatients = j.optInt("unique_patients", 0),
                distinctLandmarks = j.optInt("distinct_landmarks", 1),
                duplicateRows = j.optInt("duplicate_rows", 0),
                progressionEvents = j.optInt("progression_events", 0),
                censoredRows = j.optInt("censored_rows", 0),
                splitResolution = j.optString("split_resolution", "unknown"),
                ecgFeaturesCount = j.optJSONArray("ecg_features_preserved")?.length() ?: 0,
                excludedFeaturesCount = j.optJSONObject("excluded_features")?.length() ?: 0,
                temporalWarning = tWarn,
                patientIdCol = j.optString("patient_id_col", "").takeIf { it.isNotBlank() && it != "null" },
                eventCol = j.optString("event_col", "").takeIf { it.isNotBlank() && it != "null" },
                dayCol = j.optString("day_col", "").takeIf { it.isNotBlank() && it != "null" },
                landmarkCol = j.optString("landmark_col", "").takeIf { it.isNotBlank() && it != "null" },
                siteCol = j.optString("site_col", "").takeIf { it.isNotBlank() && it != "null" },
                columns = cols,
                featureProvenance = prov,
                timeOriginRecommendation = originRec,
            )
        }

        internal fun parseDriftReport(j: JSONObject): DriftReport {
            val feats = j.optJSONArray("features")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    DriftFeatureRow(
                        feature = o.optString("feature"),
                        type = o.optString("type"),
                        psi = o.optNullableDouble("psi"),
                        ksStat = o.optNullableDouble("ks_stat"),
                        refMissingRate = o.optDouble("ref_missing_rate", 0.0),
                        curMissingRate = o.optDouble("cur_missing_rate", 0.0),
                        missingDelta = o.optDouble("missing_delta", 0.0),
                        shiftLevel = o.optString("shift_level", "unknown"),
                    )
                }
            }.orEmpty()
            return DriftReport(
                referenceRows = j.optInt("reference_rows", 0),
                currentRows = j.optInt("current_rows", 0),
                comparedFeaturesCount = j.optInt("compared_features_count", 0),
                features = feats,
                caveat = j.optString("caveat", ""),
            )
        }

        internal fun parseComparisonJson(j: JSONObject): CohortComparisonResult {
            val a = j.optJSONObject("run_a") ?: JSONObject()
            val b = j.optJSONObject("run_b") ?: JSONObject()
            val c = j.optJSONObject("compatibility") ?: JSONObject()
            val mm = c.optJSONArray("mismatches")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }.orEmpty()
            return CohortComparisonResult(
                runAId = a.optString("run_id"),
                runAModel = a.optString("best_model"),
                runAMetric = a.optNullableDouble("primary_metric_value"),
                runBId = b.optString("run_id"),
                runBModel = b.optString("best_model"),
                runBMetric = b.optNullableDouble("primary_metric_value"),
                metricName = a.optString("primary_metric_name", "ipcw_c"),
                compatible = c.optBoolean("compatible", false),
                mismatches = mm,
                message = c.optString("message", ""),
                deltaBMinusA = j.optNullableDouble("primary_metric_delta_b_minus_a"),
            )
        }

        internal fun parseRunStatus(j: JSONObject): RunStatusResponse = RunStatusResponse(
            runId = j.getString("run_id"),
            datasetName = j.optString("dataset_name", ""),
            status = j.optString("status", "unknown"),
            progress = j.optDouble("progress", 0.0).toFloat(),
            message = j.optString("message", ""),
            error = j.optString("error", "").takeIf { it.isNotBlank() && it != "null" },
            interruptible = j.optBoolean("interruptible", true),
            hasReport = j.optBoolean("has_report", false),
            hasModel = j.optBoolean("has_model", false),
            reportSha256 = j.optString("report_sha256", "").takeIf { it.isNotBlank() && it != "null" },
            modelSha256 = j.optString("model_sha256", "").takeIf { it.isNotBlank() && it != "null" },
            updatedAt = j.optString("updated_at", ""),
        )

        internal fun parseReportJson(raw: String): ExperimentReport {
            val j = JSONObject(raw)
            val horizons = j.optJSONArray("horizons_days")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty()
            val warns = j.optJSONArray("warnings")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val phViols = j.optJSONArray("ph_violations")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    PhViolation(o.optString("feature"), o.optDouble("p_value", 1.0))
                }
            }.orEmpty()
            val models = j.optJSONArray("model_metrics")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    ModelMetricRow(
                        estimatorId = o.optString("estimator_id", ""),
                        modelName = o.optString("model_name"),
                        backend = o.optString("implementation", o.optString("backend", "")),
                        libraryVersion = o.optString("library_version", ""),
                        experimental = o.optBoolean("experimental", false),
                        cvHarrellC = o.optNullableDouble("cv_harrell_c_mean"),
                        cvPatientC = o.optNullableDouble("cv_patient_c_mean"),
                        harrellC = o.optNullableDouble("harrell_c"),
                        patientLevelC = o.optNullableDouble("patient_level_c"),
                        ci95Low = o.optNullableDouble("ci_95_low"),
                        ci95High = o.optNullableDouble("ci_95_high"),
                        ipcwC = o.optNullableDouble("ipcw_c"),
                        evalHorizonDays = o.optInt("eval_horizon_days", 180),
                        tdAuc = o.optNullableDouble("td_auc"),
                        ipcwBrier = o.optNullableDouble("ipcw_brier"),
                        ibs = o.optNullableDouble("ibs"),
                        kmBaselineIbs = o.optNullableDouble("km_baseline_ibs"),
                        brierSkillVsKm = o.optNullableDouble("brier_skill_vs_km"),
                        calibrationStatus = o.optString("calibration_status", "Unknown"),
                    )
                }
            }.orEmpty()
            val landmarkEvals = j.optJSONArray("landmark_evaluations")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    val lmModels = o.optJSONArray("models")?.let { ma ->
                        (0 until ma.length()).map { mi ->
                            val m = ma.getJSONObject(mi)
                            LandmarkModelRow(
                                estimatorId = m.optString("estimator_id"),
                                modelName = m.optString("model_name"),
                                implementation = m.optString("implementation"),
                                libraryVersion = m.optString("library_version"),
                                experimental = m.optBoolean("experimental", false),
                                harrellC = m.optNullableDouble("harrell_c"),
                                ipcwC = m.optNullableDouble("ipcw_c"),
                                ci95Low = m.optNullableDouble("ci_95_low"),
                                ci95High = m.optNullableDouble("ci_95_high"),
                                ciValidResamples = m.optInt("ci_valid_resamples", 0),
                                ciTotalResamples = m.optInt("ci_total_resamples", 0),
                                evalHorizonDays = m.optInt("eval_horizon_days", 180),
                                tdAuc = m.optNullableDouble("td_auc"),
                                ipcwBrier = m.optNullableDouble("ipcw_brier"),
                                ibs = m.optNullableDouble("ibs"),
                                kmBaselineIbs = m.optNullableDouble("km_baseline_ibs"),
                                brierSkillVsKm = m.optNullableDouble("brier_skill_vs_km"),
                                calibrationStatus = m.optString("calibration_status", "n/a"),
                            )
                        }
                    }.orEmpty()
                    LandmarkEvaluation(
                        landmarkDay = o.optDouble("landmark_day", 0.0),
                        timeOrigin = o.optString("time_origin", ""),
                        eligibleEpisodes = o.optInt("eligible_episodes", 0),
                        eligibleUniquePatients = o.optInt("eligible_unique_patients", 0),
                        excludedPreLandmarkEvents = o.optInt("excluded_pre_landmark_events", 0),
                        excludedPreLandmarkCensored = o.optInt("excluded_pre_landmark_censored", 0),
                        testEpisodes = o.optInt("test_episodes", 0),
                        testUniquePatients = o.optInt("test_unique_patients", 0),
                        testEvents = o.optInt("test_events", 0),
                        evalHorizonDays = o.optInt("eval_horizon_days", 180),
                        models = lmModels,
                    )
                }
            }.orEmpty()
            val calBins = j.optJSONArray("calibration_bins")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    CalibrationBin(
                        bin = o.optString("bin"),
                        landmarkDay = o.optDouble("landmark_day", 0.0),
                        horizonDays = o.optInt("horizon_days", 180),
                        nRows = o.optInt("n_rows", 0),
                        nEvents = o.optInt("n_events", 0),
                        meanPredicted = o.optDouble("mean_predicted", 0.0),
                        observedKm = o.optDouble("observed_km", 0.0),
                        absError = o.optDouble("abs_error", 0.0),
                    )
                }
            }.orEmpty()
            val attrs = j.optJSONArray("feature_attribution")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    FeatureAttributionRow(
                        modelName = o.optString("model_name"),
                        landmarkDay = o.optDouble("landmark_day", 0.0),
                        feature = o.optString("feature"),
                        method = o.optString("method"),
                        value = o.optDouble("value", 0.0),
                        causal = o.optBoolean("causal", false),
                    )
                }
            }.orEmpty()
            val subgroups = j.optJSONArray("subgroup_metrics")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    SubgroupMetricRow(
                        group = o.optString("group"),
                        stratum = o.optString("stratum"),
                        nRows = o.optInt("n_rows", 0),
                        nUniquePatients = o.optInt("n_unique_patients", 0),
                        nEvents = o.optInt("n_events", 0),
                        cIndex = o.optDouble("c_index", 0.0),
                    )
                }
            }.orEmpty()

            val curvesObj = j.optJSONObject("survival_curves")
            fun parsePoints(key: String): List<Pair<Float, Float>> {
                val arr = curvesObj?.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).mapNotNull { i ->
                    val pair = arr.optJSONArray(i) ?: return@mapNotNull null
                    if (pair.length() < 2) null else pair.optDouble(0).toFloat() to pair.optDouble(1).toFloat()
                }
            }
            val parsedCurves = if (curvesObj != null && curvesObj.length() > 0) {
                SurvivalCurves(parsePoints("low"), parsePoints("mid"), parsePoints("high"))
            } else {
                null
            }

            return ExperimentReport(
                runId = j.optString("run_id", ""),
                engineVersion = j.optString("engine_version", ""),
                datasetName = j.optString("dataset_name", ""),
                timeOriginMode = j.optString("time_origin_mode", "unspecified"),
                landmarkStrategy = j.optString("landmark_strategy", "landmark_specific"),
                primaryMetricName = j.optString("primary_metric_name", "ipcw_c"),
                primaryMetricValue = j.optNullableDouble("primary_metric_value"),
                validationStatus = j.optString("validation_status", "research_internal_only"),
                splitStrategy = j.optString("split_strategy", ""),
                splitFingerprint = j.optString("split_fingerprint", ""),
                splitWarning = j.optString("split_warning", "").takeIf { it.isNotBlank() && it != "null" },
                patientOverlapVerified = j.optInt("patient_overlap_verified", -1),
                uniquePatients = j.optInt("unique_patients", 0),
                trainPatients = j.optInt("train_patients", 0),
                testPatients = j.optInt("test_patients", 0),
                totalRows = j.optInt("total_rows", 0),
                landmarkCount = j.optInt("landmark_count", 1),
                duplicateRows = j.optInt("duplicate_rows", 0),
                progressionEvents = j.optInt("progression_events", 0),
                censoredRows = j.optInt("censored_rows", 0),
                horizonsDays = horizons,
                evalHorizonDays = j.optInt("eval_horizon_days", 180),
                randomSeed = j.optInt("random_seed", 42),
                bestModel = j.optString("best_model", ""),
                datasetSha256 = j.optString("dataset_sha256", ""),
                phFormalTestPerformed = j.optBoolean("ph_formal_test_performed", false),
                phMethod = j.optString("ph_method", "not_performed"),
                phStatus = j.optString("ph_status", "not_performed"),
                phNote = j.optString("ph_note", ""),
                phViolations = phViols,
                temporalLeakageWarning = j.optString("temporal_leakage_warning", "").takeIf { it.isNotBlank() && it != "null" },
                preservedEcgCount = j.optInt("preserved_ecg_count", 0),
                excludedFeatureCount = j.optInt("excluded_feature_count", 0),
                biomarkerNote = j.optString("biomarker_note", ""),
                modelMetrics = models,
                landmarkEvaluations = landmarkEvals,
                calibrationBins = calBins,
                featureAttribution = attrs,
                attributionCaveat = j.optString("attribution_caveat", "Model attribution reflects statistical association only, NOT causal effects."),
                subgroupMetrics = subgroups,
                survivalCurves = parsedCurves,
                durationSeconds = j.optDouble("duration_seconds", 0.0),
                warnings = warns,
                rawJson = raw,
            )
        }
    }
}
