package com.example.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class NotebookCellType(val jsonName: String, val badge: String) {
    CODE("code", "CODE"),
    MARKDOWN("markdown", "MD"),
    RAW("raw", "RAW");

    companion object {
        fun fromJson(raw: String?): NotebookCellType = when (raw?.lowercase()) {
            "markdown" -> MARKDOWN
            "raw" -> RAW
            else -> CODE
        }
    }
}

data class NotebookOutputItem(
    val outputType: String,
    val text: String = "",
    val streamName: String = "stdout",
    val htmlPresent: Boolean = false,
    val svgPresent: Boolean = false,
    val imagePngBase64: String? = null,
    val imageJpegBase64: String? = null,
    val errorName: String? = null,
    val errorValue: String? = null,
    val rawJson: String,
)

data class NotebookCell(
    val id: String,
    val type: NotebookCellType,
    val source: String,
    val executionCount: Int? = null,
    val outputs: List<NotebookOutputItem> = emptyList(),
    val metadataJson: String = "{}",
    val attachmentsJson: String? = null,
    val extraFieldsJson: String = "{}",
)

data class JupyterNotebook(
    val nbformat: Int = 4,
    val nbformatMinor: Int = 5,
    val metadataJson: String = "{}",
    val cells: List<NotebookCell> = emptyList(),
    val extraTopLevelJson: String = "{}",
) {
    val kernelDisplayName: String
        get() = runCatching {
            JSONObject(metadataJson)
                .optJSONObject("kernelspec")
                ?.optString("display_name", "")
                ?.takeIf { it.isNotBlank() }
                ?: JSONObject(metadataJson)
                    .optJSONObject("language_info")
                    ?.optString("name", "python3")
                ?: "python3"
        }.getOrDefault("python3")
}

object NotebookEngine {

    private val validCellIdRegex = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val knownTopLevelKeys = setOf("nbformat", "nbformat_minor", "metadata", "cells")
    private val knownCellKeys = setOf("id", "cell_type", "source", "metadata", "execution_count", "outputs", "attachments")

    fun newCellId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    fun sanitizeCellId(raw: String?): String {
        val candidate = raw?.trim().orEmpty()
        if (validCellIdRegex.matches(candidate)) return candidate
        val cleaned = candidate.replace(Regex("[^A-Za-z0-9_-]"), "").take(64)
        return cleaned.ifBlank { newCellId() }
    }

    fun parse(jsonText: String): Result<JupyterNotebook> = runCatching {
        val root = JSONObject(jsonText)
        val nbformat = root.optInt("nbformat", 4)
        val nbformatMinor = root.optInt("nbformat_minor", 5)
        val metadataObj = root.optJSONObject("metadata") ?: JSONObject()

        val extraTop = JSONObject()
        val topKeys = root.keys()
        while (topKeys.hasNext()) {
            val k = topKeys.next()
            if (k !in knownTopLevelKeys) extraTop.put(k, root.get(k))
        }

        val cellsArr = root.optJSONArray("cells") ?: JSONArray()
        val cells = (0 until cellsArr.length()).map { idx ->
            val obj = cellsArr.getJSONObject(idx)
            val id = sanitizeCellId(obj.optString("id", ""))
            val type = NotebookCellType.fromJson(obj.optString("cell_type", "code"))
            val source = readSourceField(obj.opt("source"))
            val metaStr = (obj.optJSONObject("metadata") ?: JSONObject()).toString()
            val execCount = if (type == NotebookCellType.CODE && obj.has("execution_count") && !obj.isNull("execution_count")) {
                obj.optInt("execution_count")
            } else {
                null
            }
            val outputs = if (type == NotebookCellType.CODE && obj.has("outputs")) {
                parseOutputs(obj.optJSONArray("outputs") ?: JSONArray())
            } else {
                emptyList()
            }
            val attachmentsJson = if (obj.has("attachments") && !obj.isNull("attachments")) {
                obj.optJSONObject("attachments")?.toString()
            } else {
                null
            }

            val extraCell = JSONObject()
            val cKeys = obj.keys()
            while (cKeys.hasNext()) {
                val ck = cKeys.next()
                if (ck !in knownCellKeys) extraCell.put(ck, obj.get(ck))
            }

            NotebookCell(
                id = id,
                type = type,
                source = source,
                executionCount = execCount,
                outputs = outputs,
                metadataJson = metaStr,
                attachmentsJson = attachmentsJson,
                extraFieldsJson = extraCell.toString(),
            )
        }

        JupyterNotebook(nbformat, nbformatMinor, metadataObj.toString(), cells, extraTop.toString())
    }

    fun serialize(notebook: JupyterNotebook, indent: Int = 2): String {
        val root = JSONObject()
        val extraTop = runCatching { JSONObject(notebook.extraTopLevelJson) }.getOrDefault(JSONObject())
        val eKeys = extraTop.keys()
        while (eKeys.hasNext()) {
            val k = eKeys.next()
            root.put(k, extraTop.get(k))
        }

        val cellsArr = JSONArray()
        notebook.cells.forEach { cell ->
            val obj = JSONObject()
            val extraCell = runCatching { JSONObject(cell.extraFieldsJson) }.getOrDefault(JSONObject())
            val ck = extraCell.keys()
            while (ck.hasNext()) {
                val key = ck.next()
                obj.put(key, extraCell.get(key))
            }
            obj.put("cell_type", cell.type.jsonName)
            obj.put("id", sanitizeCellId(cell.id))
            obj.put("metadata", runCatching { JSONObject(cell.metadataJson) }.getOrDefault(JSONObject()))
            obj.put("source", writeSourceField(cell.source))
            if (cell.attachmentsJson != null) {
                runCatching { JSONObject(cell.attachmentsJson) }.onSuccess { obj.put("attachments", it) }
            }
            if (cell.type == NotebookCellType.CODE) {
                obj.put("execution_count", cell.executionCount ?: JSONObject.NULL)
                val outArr = JSONArray()
                cell.outputs.forEach { item ->
                    runCatching { JSONObject(item.rawJson) }.onSuccess { outArr.put(it) }
                }
                obj.put("outputs", outArr)
            }
            cellsArr.put(obj)
        }

        root.put("cells", cellsArr)
        root.put("metadata", runCatching { JSONObject(notebook.metadataJson) }.getOrDefault(JSONObject()))
        root.put("nbformat", notebook.nbformat)
        root.put("nbformat_minor", notebook.nbformatMinor)
        return root.toString(indent)
    }

    private fun readSourceField(raw: Any?): String = when (raw) {
        is JSONArray -> buildString { for (i in 0 until raw.length()) append(raw.optString(i, "")) }
        is String -> raw
        else -> ""
    }

    internal fun writeSourceField(source: String): JSONArray {
        val arr = JSONArray()
        if (source.isEmpty()) return arr
        val parts = source.split('\n')
        parts.forEachIndexed { idx, line ->
            if (idx < parts.lastIndex) arr.put("$line\n") else if (line.isNotEmpty()) arr.put(line)
        }
        return arr
    }

    private fun parseOutputs(arr: JSONArray): List<NotebookOutputItem> {
        val list = mutableListOf<NotebookOutputItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val type = obj.optString("output_type", "stream")
            val rawJson = obj.toString()
            when (type) {
                "stream" -> list.add(
                    NotebookOutputItem(type, readSourceField(obj.opt("text")), obj.optString("name", "stdout"), rawJson = rawJson),
                )
                "error" -> {
                    val ename = obj.optString("ename", "Error")
                    val evalue = obj.optString("evalue", "")
                    val tb = obj.optJSONArray("traceback")?.let { t ->
                        (0 until t.length()).joinToString("\n") { t.optString(it) }
                    }.orEmpty()
                    list.add(
                        NotebookOutputItem(type, if (tb.isNotBlank()) tb else "$ename: $evalue", errorName = ename, errorValue = evalue, rawJson = rawJson),
                    )
                }
                "execute_result", "display_data" -> {
                    val data = obj.optJSONObject("data") ?: JSONObject()
                    list.add(
                        NotebookOutputItem(
                            outputType = type,
                            text = readSourceField(data.opt("text/plain")),
                            htmlPresent = data.has("text/html"),
                            svgPresent = data.has("image/svg+xml"),
                            imagePngBase64 = data.optString("image/png", "").takeIf { it.isNotBlank() },
                            imageJpegBase64 = data.optString("image/jpeg", "").takeIf { it.isNotBlank() },
                            rawJson = rawJson,
                        ),
                    )
                }
                else -> list.add(NotebookOutputItem(type, "[output_type: $type]", rawJson = rawJson))
            }
        }
        return list
    }

    fun addCell(nb: JupyterNotebook, type: NotebookCellType, source: String = "", afterIndex: Int? = null): JupyterNotebook {
        val cell = NotebookCell(id = newCellId(), type = type, source = source)
        val mutable = nb.cells.toMutableList()
        val insertAt = if (afterIndex != null) (afterIndex + 1).coerceIn(0, mutable.size) else mutable.size
        mutable.add(insertAt, cell)
        return nb.copy(cells = mutable)
    }

    fun updateCellSource(nb: JupyterNotebook, cellId: String, source: String): JupyterNotebook =
        nb.copy(cells = nb.cells.map { if (it.id == cellId) it.copy(source = source) else it })

    fun updateCellExecution(
        nb: JupyterNotebook,
        cellId: String,
        executionCount: Int,
        outputs: List<NotebookOutputItem>,
    ): JupyterNotebook = nb.copy(
        cells = nb.cells.map {
            if (it.id == cellId) it.copy(executionCount = executionCount, outputs = outputs) else it
        },
    )

    fun deleteCell(nb: JupyterNotebook, cellId: String): JupyterNotebook =
        nb.copy(cells = nb.cells.filterNot { it.id == cellId })

    fun duplicateCell(nb: JupyterNotebook, cellId: String): JupyterNotebook {
        val idx = nb.cells.indexOfFirst { it.id == cellId }
        if (idx < 0) return nb
        val copy = nb.cells[idx].copy(id = newCellId(), executionCount = null)
        val mutable = nb.cells.toMutableList()
        mutable.add(idx + 1, copy)
        return nb.copy(cells = mutable)
    }

    fun moveCell(nb: JupyterNotebook, cellId: String, delta: Int): JupyterNotebook {
        val idx = nb.cells.indexOfFirst { it.id == cellId }
        val target = idx + delta
        if (idx < 0 || target !in nb.cells.indices) return nb
        val mutable = nb.cells.toMutableList()
        val item = mutable.removeAt(idx)
        mutable.add(target, item)
        return nb.copy(cells = mutable)
    }

    fun changeCellType(nb: JupyterNotebook, cellId: String, type: NotebookCellType): JupyterNotebook =
        nb.copy(
            cells = nb.cells.map { cell ->
                if (cell.id != cellId) {
                    cell
                } else {
                    cell.copy(
                        type = type,
                        executionCount = if (type == NotebookCellType.CODE) cell.executionCount else null,
                        outputs = if (type == NotebookCellType.CODE) cell.outputs else emptyList(),
                    )
                }
            },
        )

    fun clearOutputs(nb: JupyterNotebook, cellId: String? = null): JupyterNotebook =
        nb.copy(
            cells = nb.cells.map { cell ->
                if (cellId == null || cell.id == cellId) cell.copy(outputs = emptyList(), executionCount = null) else cell
            },
        )

    fun toPythonScript(nb: JupyterNotebook): String = buildString {
        appendLine("# Exported from Novartis ML Research Notebook (${nb.cells.size} cells)")
        nb.cells.forEach { cell ->
            appendLine()
            when (cell.type) {
                NotebookCellType.CODE -> {
                    appendLine("# %%")
                    appendLine(cell.source)
                }
                NotebookCellType.MARKDOWN -> {
                    appendLine("# %% [markdown]")
                    cell.source.split('\n').forEach { appendLine("# $it") }
                }
                NotebookCellType.RAW -> {
                    appendLine("# %% [raw]")
                    cell.source.split('\n').forEach { appendLine("# $it") }
                }
            }
        }
    }.trimEnd() + "\n"

    fun createProgressionAuditNotebook(): JupyterNotebook {
        val metadata = JSONObject()
            .put("kernelspec", JSONObject().put("display_name", "Python 3").put("language", "python").put("name", "python3"))
            .put("language_info", JSONObject().put("name", "python").put("version", "3.11"))
        val cells = listOf(
            NotebookCell(
                id = newCellId(),
                type = NotebookCellType.MARKDOWN,
                source = "# Breast Cancer Progression & PFS Audit\n\nVerify patient-level `USUBJID` isolation, `ECG_records_by_landmark`, QTc stability, and proportional-hazards assumptions on a secured remote Jupyter Server.",
            ),
            NotebookCell(
                id = newCellId(),
                type = NotebookCellType.CODE,
                source = "import pandas as pd\nfrom lifelines import CoxPHFitter\nfrom lifelines.statistics import proportional_hazard_test\n\n# Load your approved synthetic/de-identified cohort\n# df = pd.read_csv('cohort_synthetic.csv')\n# assert df['USUBJID'].nunique() > 0\nprint('Connect a remote HTTPS/WSS Jupyter Server to run survival diagnostics.')",
            ),
            NotebookCell(
                id = newCellId(),
                type = NotebookCellType.CODE,
                source = "# Temporal leakage audit: ensure landmark & ECG_last_day <= PROGRESSDAY\n# bad_lm = (df['LANDMARK_DAY'] > df['PROGRESSDAY']).sum()\n# bad_ecg = (df['ECG_last_day'] > df['PROGRESSDAY']).sum()\n# print(f'Temporal violations -> landmark={bad_lm}, ecg_last_day={bad_ecg}')",
            ),
        )
        return JupyterNotebook(nbformat = 4, nbformatMinor = 5, metadataJson = metadata.toString(), cells = cells)
    }
}
