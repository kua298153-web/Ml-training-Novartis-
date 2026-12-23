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

data class RemoteDataset(
    val filename: String,
    val sizeBytes: Long,
    val sha256: String = "",
    val version: Int = 1,
    val uploadedAt: String = "",
)

data class HealthResponse(
    val status: String,
    val service: String,
    val version: String,
    val engineVersion: String = "",
    val lifelinesAvailable: Boolean = false,
    val xgboostAvailable: Boolean = false,
)

data class UploadResult(
    val filename: String,
    val sizeBytes: Long,
    val sha256: String,
    val version: Int = 1,
)

data class DatasetValidationSummary(
    val valid: Boolean,
    val errors: List<String>,
    val warnings: List<String>,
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
)

data class RunStatusResponse(
    val runId: String,
    val datasetName: String,
    val status: String,
    val progress: Float,
    val message: String,
    val error: String?,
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
    val modelName: String,
    val backend: String,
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

data class SubgroupMetricRow(
    val group: String,
    val stratum: String,
    val nRows: Int,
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
    val phMethod: String,
    val phStatus: String,
    val phViolations: List<PhViolation>,
    val temporalLeakageWarning: String?,
    val preservedEcgCount: Int,
    val excludedFeatureCount: Int,
    val biomarkerNote: String,
    val modelMetrics: List<ModelMetricRow>,
    val subgroupMetrics: List<SubgroupMetricRow>,
    val survivalCurves: SurvivalCurves?,
    val durationSeconds: Double,
    val warnings: List<String>,
    val rawJson: String,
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

    suspend fun checkHealth(creds: BackendCredentials): Result<HealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = Request.Builder().url("$base/health").get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Health check HTTP ${resp.code}" }
                val json = JSONObject(resp.body?.string().orEmpty())
                val stack = json.optJSONObject("scientific_stack") ?: JSONObject()
                HealthResponse(
                    status = json.optString("status", "ok"),
                    service = json.optString("service", "novartis-ml-backend"),
                    version = json.optString("version", "unknown"),
                    engineVersion = json.optString("engine_version", ""),
                    lifelinesAvailable = stack.optBoolean("lifelines", false),
                    xgboostAvailable = stack.optBoolean("xgboost", false),
                )
            }
        }
    }

    suspend fun listDatasets(creds: BackendCredentials): Result<List<RemoteDataset>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = authBuilder("$base/datasets", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "List datasets HTTP ${resp.code}" }
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("datasets") ?: JSONArray()
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    RemoteDataset(
                        filename = o.getString("filename"),
                        sizeBytes = o.optLong("size_bytes", 0L),
                        sha256 = o.optString("sha256", ""),
                        version = o.optInt("version", 1),
                        uploadedAt = o.optString("uploaded_at", ""),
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
                check(resp.isSuccessful) { "Upload failed: HTTP ${resp.code}" }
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
    ): Result<DatasetValidationSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val enc = URLEncoder.encode(filename, "UTF-8")
            val req = authBuilder("$base/datasets/$enc/validate", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Validation HTTP ${resp.code}" }
                val j = JSONObject(resp.body?.string().orEmpty())
                val errs = j.optJSONArray("errors")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                val warns = j.optJSONArray("warnings")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                val temp = j.optJSONObject("temporal_leakage")
                val tWarn = temp?.optString("warning", "")?.takeIf { it.isNotBlank() && it != "null" }
                DatasetValidationSummary(
                    valid = j.optBoolean("valid", false),
                    errors = errs,
                    warnings = warns,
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
                )
            }
        }
    }

    suspend fun startTrainingRun(
        creds: BackendCredentials,
        datasetName: String,
        cvFolds: Int,
        horizons: List<Int>,
        models: List<String>,
        seed: Int,
    ): Result<RunStatusResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val payload = JSONObject()
                .put("dataset_name", datasetName)
                .put("cv_folds", cvFolds)
                .put("horizons", JSONArray(horizons))
                .put("models", JSONArray(models))
                .put("seed", seed)
                .toString()
            val req = authBuilder("$base/runs/start", creds)
                .post(payload.toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Start run HTTP ${resp.code}: ${resp.body?.string()?.take(180).orEmpty()}" }
                parseRunStatus(JSONObject(resp.body?.string().orEmpty()))
            }
        }
    }

    suspend fun listRuns(creds: BackendCredentials): Result<List<RunStatusResponse>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = authBuilder("$base/runs", creds).get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "List runs HTTP ${resp.code}" }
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
                    check(resp.isSuccessful) { "Run status HTTP ${resp.code}" }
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
                    check(resp.isSuccessful) { "Logs HTTP ${resp.code}" }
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
                    check(resp.isSuccessful) { "Run $action HTTP ${resp.code}" }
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
                    check(resp.isSuccessful) { "Fetch report HTTP ${resp.code}" }
                    val raw = resp.body?.string().orEmpty()
                    parseReportJson(raw)
                }
            }
        }

    suspend fun fetchModelJson(creds: BackendCredentials, runId: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
                val req = authBuilder("$base/runs/$runId/model", creds).get().build()
                client.newCall(req).execute().use { resp ->
                    check(resp.isSuccessful) { "Fetch model HTTP ${resp.code}" }
                    resp.body?.string().orEmpty()
                }
            }
        }

    companion object {
        internal fun parseRunStatus(j: JSONObject): RunStatusResponse = RunStatusResponse(
            runId = j.getString("run_id"),
            datasetName = j.optString("dataset_name", ""),
            status = j.optString("status", "unknown"),
            progress = j.optDouble("progress", 0.0).toFloat(),
            message = j.optString("message", ""),
            error = j.optString("error", "").takeIf { it.isNotBlank() && it != "null" },
            hasReport = j.optBoolean("has_report", false),
            hasModel = j.optBoolean("has_model", false),
            reportSha256 = j.optString("report_sha256", "").takeIf { it.isNotBlank() && it != "null" },
            modelSha256 = j.optString("model_sha256", "").takeIf { it.isNotBlank() && it != "null" },
            updatedAt = j.optString("updated_at", ""),
        )

        private fun JSONObject.optNullableDouble(key: String): Double? =
            if (!has(key) || isNull(key)) null else optDouble(key).takeIf { it.isFinite() }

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
                        modelName = o.optString("model_name"),
                        backend = o.optString("backend", ""),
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
            val subgroups = j.optJSONArray("subgroup_metrics")?.let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    SubgroupMetricRow(
                        group = o.optString("group"),
                        stratum = o.optString("stratum"),
                        nRows = o.optInt("n_rows", 0),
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
                phMethod = j.optString("ph_method", "skipped"),
                phStatus = j.optString("ph_status", "unknown"),
                phViolations = phViols,
                temporalLeakageWarning = j.optString("temporal_leakage_warning", "").takeIf { it.isNotBlank() && it != "null" },
                preservedEcgCount = j.optInt("preserved_ecg_count", 0),
                excludedFeatureCount = j.optInt("excluded_feature_count", 0),
                biomarkerNote = j.optString("biomarker_note", ""),
                modelMetrics = models,
                subgroupMetrics = subgroups,
                survivalCurves = parsedCurves,
                durationSeconds = j.optDouble("duration_seconds", 0.0),
                warnings = warns,
                rawJson = raw,
            )
        }
    }
}
