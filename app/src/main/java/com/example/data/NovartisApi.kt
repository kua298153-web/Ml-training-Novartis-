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
import java.util.concurrent.TimeUnit

data class RemoteDataset(
    val filename: String,
    val sizeBytes: Long,
)

data class HealthResponse(
    val status: String,
    val service: String,
    val version: String,
)

data class UploadResult(
    val filename: String,
    val sizeBytes: Long,
    val sha256: String,
)

data class ModelMetricRow(
    val modelName: String,
    val harrellC: Double,
    val ipcwC: Double,
    val tdAuc180: Double,
    val ipcwBrier180: Double,
    val ibs: Double,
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

data class ExperimentReport(
    val runId: String,
    val datasetName: String,
    val splitStrategy: String,
    val splitWarning: String?,
    val patientOverlapVerified: Int,
    val uniquePatients: Int,
    val totalRows: Int,
    val landmarkCount: Int,
    val progressionEvents: Int,
    val censoredRows: Int,
    val horizonsDays: List<Int>,
    val randomSeed: Int,
    val datasetSha256: String,
    val phMethod: String,
    val phStatus: String,
    val phViolations: List<PhViolation>,
    val temporalLeakageWarning: String?,
    val preservedEcgCount: Int,
    val biomarkerNote: String,
    val modelMetrics: List<ModelMetricRow>,
    val subgroupMetrics: List<SubgroupMetricRow>,
    val isSyntheticPreview: Boolean = false,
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

    suspend fun checkHealth(creds: BackendCredentials): Result<HealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = Request.Builder().url("$base/health").get().build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Health check HTTP ${resp.code}" }
                val json = JSONObject(resp.body?.string().orEmpty())
                HealthResponse(
                    status = json.optString("status", "ok"),
                    service = json.optString("service", "novartis-ml-backend"),
                    version = json.optString("version", "unknown"),
                )
            }
        }
    }

    suspend fun listDatasets(creds: BackendCredentials): Result<List<RemoteDataset>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val req = Request.Builder()
                .url("$base/datasets")
                .apply { if (creds.apiToken.isNotBlank()) header("Authorization", "Bearer ${creds.apiToken}") }
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "List datasets HTTP ${resp.code}" }
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("datasets") ?: JSONArray()
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    RemoteDataset(o.getString("filename"), o.optLong("size_bytes", 0L))
                }
            }
        }
    }

    suspend fun uploadDataset(
        creds: BackendCredentials,
        contentResolver: ContentResolver,
        uri: Uri,
        filename: String,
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
            val req = Request.Builder()
                .url("$base/datasets/upload")
                .apply { if (creds.apiToken.isNotBlank()) header("Authorization", "Bearer ${creds.apiToken}") }
                .post(body)
                .build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Upload failed: HTTP ${resp.code}" }
                val json = JSONObject(resp.body?.string().orEmpty())
                UploadResult(
                    filename = json.optString("filename", filename),
                    sizeBytes = json.optLong("size_bytes", 0L),
                    sha256 = json.optString("sha256", ""),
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
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBaseUrl(creds.serverUrl, creds.allowLocalhostHttp).getOrThrow()
            val payload = JSONObject()
                .put("dataset_name", datasetName)
                .put("cv_folds", cvFolds)
                .put("horizons", JSONArray(horizons))
                .put("models", JSONArray(models))
                .put("seed", seed)
                .toString()
            val req = Request.Builder()
                .url("$base/runs/start")
                .apply { if (creds.apiToken.isNotBlank()) header("Authorization", "Bearer ${creds.apiToken}") }
                .post(payload.toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Start run HTTP ${resp.code}" }
                JSONObject(resp.body?.string().orEmpty()).getString("run_id")
            }
        }
    }
}
