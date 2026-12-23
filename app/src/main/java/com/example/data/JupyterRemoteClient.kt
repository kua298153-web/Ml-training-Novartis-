package com.example.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class JupyterConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    ERROR("Error"),
}

data class JupyterServerConfig(
    val baseUrl: String,
    val token: String = "",
    val kernelName: String = "python3",
    val allowInsecureLocalhost: Boolean = true,
)

data class JupyterConnectionState(
    val status: JupyterConnectionStatus = JupyterConnectionStatus.DISCONNECTED,
    val serverUrl: String = "",
    val kernelId: String = "",
    val kernelState: String = "unknown",
    val lastError: String = "",
)

data class KernelExecutionResult(
    val executionCount: Int,
    val outputs: List<NotebookOutputItem>,
    val ok: Boolean,
    val kernelBackend: String,
)

class JupyterRemoteClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
) {
    private val _state = MutableStateFlow(JupyterConnectionState())
    val state: StateFlow<JupyterConnectionState> = _state.asStateFlow()

    @Volatile private var config: JupyterServerConfig? = null
    @Volatile private var webSocket: WebSocket? = null
    private val sessionId = UUID.randomUUID().toString()
    private val pendingOutputs = ConcurrentHashMap<String, MutableList<NotebookOutputItem>>()
    private val pendingDeferreds = ConcurrentHashMap<String, CompletableDeferred<KernelExecutionResult>>()
    private val pendingReplies = ConcurrentHashMap<String, Pair<Int, Boolean>>()
    private val pendingIdle: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val localHosts = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")

    fun validateServerUrl(rawUrl: String, allowInsecureLocalhost: Boolean = true): Result<String> = runCatching {
        val trimmed = rawUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Jupyter Server URL cannot be empty." }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: error("Enter a valid Jupyter Server URL starting with https://")
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "Do not embed credentials in the Jupyter Server URL."
        }
        require(parsed.query.isNullOrEmpty() && parsed.fragment.isNullOrEmpty()) {
            "Jupyter Server URL must not contain query parameters or fragments."
        }
        if (parsed.scheme == "http") {
            require(allowInsecureLocalhost && parsed.host in localHosts) {
                "Remote Jupyter servers must use HTTPS/WSS (HTTP/WS allowed for localhost only)."
            }
        }
        trimmed
    }

    suspend fun connect(cfg: JupyterServerConfig): Result<String> = withContext(Dispatchers.IO) {
        var createdKernelId: String? = null
        var cleanBase = cfg.baseUrl
        try {
            cleanBase = validateServerUrl(cfg.baseUrl, cfg.allowInsecureLocalhost).getOrThrow()
            _state.value = JupyterConnectionState(JupyterConnectionStatus.CONNECTING, cleanBase)

            val payload = JSONObject().put("name", cfg.kernelName).toString()
            val req = Request.Builder()
                .url("$cleanBase/api/kernels")
                .apply { if (cfg.token.isNotBlank()) header("Authorization", "token ${cfg.token}") }
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()

            val kernelId = httpClient.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "Jupyter /api/kernels failed: HTTP ${resp.code}" }
                JSONObject(resp.body?.string().orEmpty()).getString("id")
            }
            createdKernelId = kernelId

            openChannelsWebSocketAndAwait(cleanBase, kernelId, cfg.token)
            config = cfg.copy(baseUrl = cleanBase)
            _state.value = JupyterConnectionState(
                status = JupyterConnectionStatus.CONNECTED,
                serverUrl = cleanBase,
                kernelId = kernelId,
                kernelState = "idle",
            )
            Result.success(kernelId)
        } catch (err: Exception) {
            if (createdKernelId != null) {
                deleteKernelQuietly(cleanBase, createdKernelId, cfg.token)
            }
            webSocket?.close(1000, "Handshake failed")
            webSocket = null
            val msg = redactSecretTokens(err.message ?: "Jupyter connection failed")
            _state.value = JupyterConnectionState(
                status = JupyterConnectionStatus.ERROR,
                serverUrl = cleanBase,
                lastError = msg,
            )
            Result.failure(err)
        }
    }

    suspend fun executeCell(code: String, nextExecutionCount: Int, timeoutMs: Long = 30_000L): KernelExecutionResult {
        val ws = webSocket ?: return KernelExecutionResult(
            executionCount = nextExecutionCount,
            outputs = listOf(errorItem("NotConnected", "No active remote Jupyter Server connection.")),
            ok = false,
            kernelBackend = "jupyter-remote",
        )
        val msgId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<KernelExecutionResult>()
        pendingOutputs[msgId] = mutableListOf()
        pendingDeferreds[msgId] = deferred

        val sent = ws.send(buildExecuteRequestJson(msgId, sessionId, code))
        if (!sent) {
            pendingOutputs.remove(msgId)
            pendingDeferreds.remove(msgId)
            pendingReplies.remove(msgId)
            pendingIdle.remove(msgId)
            return KernelExecutionResult(
                nextExecutionCount,
                listOf(errorItem("WebSocketError", "Failed to send execute_request frame.")),
                false,
                "jupyter-remote",
            )
        }

        return try {
            val res = withTimeout(timeoutMs) { deferred.await() }
            if (res.executionCount > 0) res else res.copy(executionCount = nextExecutionCount)
        } catch (_: Exception) {
            pendingOutputs.remove(msgId)
            pendingDeferreds.remove(msgId)
            pendingReplies.remove(msgId)
            pendingIdle.remove(msgId)
            KernelExecutionResult(
                nextExecutionCount,
                listOf(errorItem("TimeoutError", "Remote Jupyter kernel timed out after ${timeoutMs / 1000}s.")),
                false,
                "jupyter-remote",
            )
        }
    }

    suspend fun interruptKernel(): Result<Unit> = withContext(Dispatchers.IO) {
        val cfg = config ?: return@withContext Result.failure(IllegalStateException("Disconnected"))
        val kid = _state.value.kernelId
        runCatching {
            val req = Request.Builder()
                .url("${cfg.baseUrl}/api/kernels/$kid/interrupt")
                .apply { if (cfg.token.isNotBlank()) header("Authorization", "token ${cfg.token}") }
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { check(it.isSuccessful) { "Interrupt HTTP ${it.code}" } }
        }
    }

    suspend fun restartKernel(): Result<Unit> = withContext(Dispatchers.IO) {
        val cfg = config ?: return@withContext Result.failure(IllegalStateException("Disconnected"))
        val kid = _state.value.kernelId
        runCatching {
            val req = Request.Builder()
                .url("${cfg.baseUrl}/api/kernels/$kid/restart")
                .apply { if (cfg.token.isNotBlank()) header("Authorization", "token ${cfg.token}") }
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { check(it.isSuccessful) { "Restart HTTP ${it.code}" } }
        }
    }

    suspend fun disconnect(): Unit = withContext(Dispatchers.IO) {
        val cfg = config
        val kid = _state.value.kernelId
        webSocket?.close(1000, "Client disconnected")
        webSocket = null
        pendingDeferreds.values.forEach { it.cancel() }
        pendingDeferreds.clear()
        pendingOutputs.clear()
        pendingReplies.clear()
        pendingIdle.clear()
        if (cfg != null && kid.isNotBlank()) {
            deleteKernelQuietly(cfg.baseUrl, kid, cfg.token)
        }
        config = null
        _state.value = JupyterConnectionState(JupyterConnectionStatus.DISCONNECTED)
    }

    private fun deleteKernelQuietly(baseUrl: String, kernelId: String, token: String) {
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/api/kernels/$kernelId")
                .apply { if (token.isNotBlank()) header("Authorization", "token $token") }
                .delete()
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    private suspend fun openChannelsWebSocketAndAwait(
        baseHttpUrl: String,
        kernelId: String,
        token: String,
    ) {
        val wsBase = when {
            baseHttpUrl.startsWith("https://", ignoreCase = true) -> "wss://" + baseHttpUrl.substring(8)
            baseHttpUrl.startsWith("http://", ignoreCase = true) -> "ws://" + baseHttpUrl.substring(7)
            else -> baseHttpUrl
        }
        val wsUrl = "$wsBase/api/kernels/$kernelId/channels?session_id=$sessionId"
        val req = Request.Builder()
            .url(wsUrl)
            .apply { if (token.isNotBlank()) header("Authorization", "token $token") }
            .build()

        val opened = CompletableDeferred<Unit>()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = redactSecretTokens(t.message ?: "WebSocket failure (${response?.code ?: -1})")
                if (!opened.isCompleted) {
                    opened.completeExceptionally(IllegalStateException(msg, t))
                } else {
                    _state.value = _state.value.copy(status = JupyterConnectionStatus.ERROR, lastError = msg)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (_state.value.status == JupyterConnectionStatus.CONNECTED) {
                    _state.value = _state.value.copy(status = JupyterConnectionStatus.DISCONNECTED)
                }
            }
        })
        withTimeout(12_000L) { opened.await() }
    }

    internal fun handleIncomingMessage(rawJson: String) {
        val msg = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val msgType = msg.optString("msg_type").ifBlank {
            msg.optJSONObject("header")?.optString("msg_type").orEmpty()
        }
        val parentMsgId = msg.optJSONObject("parent_header")?.optString("msg_id").orEmpty()
        val content = msg.optJSONObject("content") ?: JSONObject()

        when (msgType) {
            "status" -> {
                val execState = content.optString("execution_state", "unknown")
                _state.value = _state.value.copy(kernelState = execState)
                if (execState == "idle" && parentMsgId.isNotBlank()) {
                    pendingIdle.add(parentMsgId)
                    maybeFinishExecution(parentMsgId)
                }
            }
            "stream" -> {
                val name = content.optString("name", "stdout")
                val textVal = content.opt("text")
                val rawText = if (textVal is JSONArray) {
                    (0 until textVal.length()).joinToString("") { textVal.optString(it) }
                } else {
                    textVal?.toString().orEmpty()
                }
                val text = redactSecretTokens(rawText)
                val raw = JSONObject().put("output_type", "stream").put("name", name).put("text", text)
                pendingOutputs[parentMsgId]?.add(NotebookOutputItem("stream", text, name, rawJson = raw.toString()))
            }
            "execute_result", "display_data" -> {
                val data = content.optJSONObject("data") ?: JSONObject()
                val plain = redactSecretTokens(data.optString("text/plain", ""))
                val raw = JSONObject().put("output_type", msgType).put("data", data)
                pendingOutputs[parentMsgId]?.add(
                    NotebookOutputItem(
                        outputType = msgType,
                        text = plain,
                        htmlPresent = data.has("text/html"),
                        svgPresent = data.has("image/svg+xml"),
                        imagePngBase64 = data.optString("image/png", "").takeIf { it.isNotBlank() },
                        imageJpegBase64 = data.optString("image/jpeg", "").takeIf { it.isNotBlank() },
                        rawJson = raw.toString(),
                    ),
                )
            }
            "error" -> {
                val ename = content.optString("ename", "Error")
                val evalue = redactSecretTokens(content.optString("evalue", ""))
                val tbArr = content.optJSONArray("traceback") ?: JSONArray()
                val tb = (0 until tbArr.length()).joinToString("\n") { redactSecretTokens(tbArr.optString(it)) }
                val raw = JSONObject().put("output_type", "error").put("ename", ename).put("evalue", evalue).put("traceback", tbArr)
                pendingOutputs[parentMsgId]?.add(
                    NotebookOutputItem("error", tb.ifBlank { "$ename: $evalue" }, errorName = ename, errorValue = evalue, rawJson = raw.toString()),
                )
            }
            "execute_reply" -> {
                val status = content.optString("status", "ok")
                val execCount = content.optInt("execution_count", 0)
                if (parentMsgId.isNotBlank()) {
                    pendingReplies[parentMsgId] = execCount to (status == "ok")
                    maybeFinishExecution(parentMsgId)
                }
            }
        }
    }

    private fun maybeFinishExecution(parentMsgId: String) {
        val reply = pendingReplies[parentMsgId] ?: return
        if (!pendingIdle.contains(parentMsgId)) return
        val deferred = pendingDeferreds.remove(parentMsgId) ?: return
        pendingReplies.remove(parentMsgId)
        pendingIdle.remove(parentMsgId)
        val outputs = pendingOutputs.remove(parentMsgId)?.toList().orEmpty()
        deferred.complete(
            KernelExecutionResult(reply.first, outputs, reply.second, "jupyter-remote"),
        )
    }

    companion object {
        private val tokenRx = Regex("(?i)(token|bearer)\\s+[A-Za-z0-9._~+/=-]{8,}")

        internal fun redactSecretTokens(text: String): String =
            tokenRx.replace(text) { m -> "${m.groupValues[1]} [REDACTED]" }

        fun buildExecuteRequestJson(msgId: String, sessionId: String, code: String): String {
            val isoDate = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).format(Date())
            val header = JSONObject()
                .put("msg_id", msgId)
                .put("username", "novartis_researcher")
                .put("session", sessionId)
                .put("date", isoDate)
                .put("msg_type", "execute_request")
                .put("version", "5.3")
            val content = JSONObject()
                .put("code", code)
                .put("silent", false)
                .put("store_history", true)
                .put("user_expressions", JSONObject())
                .put("allow_stdin", false)
                .put("stop_on_error", true)
            return JSONObject()
                .put("header", header)
                .put("parent_header", JSONObject())
                .put("metadata", JSONObject())
                .put("content", content)
                .put("channel", "shell")
                .toString()
        }

        private fun errorItem(name: String, value: String): NotebookOutputItem {
            val raw = JSONObject().put("output_type", "error").put("ename", name).put("evalue", value)
                .put("traceback", JSONArray().put("$name: $value"))
            return NotebookOutputItem("error", "$name: $value", errorName = name, errorValue = value, rawJson = raw.toString())
        }
    }
}
