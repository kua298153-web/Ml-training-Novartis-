package com.example.data

import android.content.ContentResolver
import android.net.Uri
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets

data class LocalColumnProfile(
    val name: String,
    val inferredType: String,
    val previewedCount: Int,
    val missingCount: Int,
    val distinctCount: Int,
    val sample: String,
)

data class ClinicalCsvPreview(
    val filename: String,
    val columns: List<String>,
    val previewRows: List<List<String>>,
    val previewedRowCount: Int,
    val truncated: Boolean,
    val hasProgressCol: Boolean,
    val hasProgressDayCol: Boolean,
    val patientIdCol: String?,
    val splitCol: String?,
    val ecgColumnsCount: Int,
    val temporalFlagCount: Int,
    val profiles: List<LocalColumnProfile>,
)

object DatasetLocalInspector {

    const val PREVIEW_MAX_ROWS = 250
    const val MAX_FIELD_CHARS = 16_384

    fun inspectSafCsv(
        contentResolver: ContentResolver,
        uri: Uri,
        filename: String,
        maxRows: Int = PREVIEW_MAX_ROWS,
    ): Result<ClinicalCsvPreview> = runCatching {
        val delimiter = if (filename.lowercase().endsWith(".tsv")) '\t' else ','
        val stream = contentResolver.openInputStream(uri)
            ?: error("Unable to open selected file stream.")
        stream.use { input ->
            inspectStream(input, filename, delimiter, maxRows)
        }
    }

    fun inspectStream(
        inputStream: InputStream,
        filename: String,
        delimiter: Char = ',',
        maxRows: Int = PREVIEW_MAX_ROWS,
    ): ClinicalCsvPreview {
        InputStreamReader(inputStream, StandardCharsets.UTF_8).buffered().use { reader ->
            return inspectReader(reader, filename, delimiter, maxRows)
        }
    }

    fun inspectReader(
        reader: Reader,
        filename: String,
        delimiter: Char = ',',
        maxRows: Int = PREVIEW_MAX_ROWS,
        maxFieldChars: Int = MAX_FIELD_CHARS,
    ): ClinicalCsvPreview {
        val headers = mutableListOf<String>()
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var headerParsed = false
        var truncated = false
        var chInt = reader.read()
        var pendingChar: Int? = null

        fun nextChar(): Int {
            val p = pendingChar
            if (p != null) {
                pendingChar = null
                return p
            }
            return reader.read()
        }

        fun commitField() {
            currentRow.add(field.toString())
            field.clear()
        }

        fun commitRow() {
            if (currentRow.size == 1 && currentRow[0].isEmpty() && headerParsed) {
                currentRow.clear()
                return
            }
            if (!headerParsed) {
                headers.addAll(currentRow.map { it.trim() })
                headerParsed = true
            } else if (rows.size < maxRows) {
                rows.add(List(headers.size) { idx -> currentRow.getOrElse(idx) { "" } })
            } else {
                truncated = true
            }
            currentRow.clear()
        }

        while (chInt != -1 && !truncated) {
            val ch = chInt.toChar()
            when {
                inQuotes -> {
                    if (ch == '"') {
                        val lookahead = nextChar()
                        if (lookahead == '"'.code) {
                            if (field.length < maxFieldChars) field.append('"')
                        } else {
                            inQuotes = false
                            if (lookahead != -1) pendingChar = lookahead
                        }
                    } else if (field.length < maxFieldChars) {
                        field.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == delimiter -> commitField()
                ch == '\r' -> {
                    val lookahead = nextChar()
                    if (lookahead != '\n'.code && lookahead != -1) pendingChar = lookahead
                    commitField()
                    commitRow()
                }
                ch == '\n' -> {
                    commitField()
                    commitRow()
                }
                else -> if (field.length < maxFieldChars) field.append(ch)
            }
            chInt = nextChar()
        }
        if (!truncated && (field.isNotEmpty() || currentRow.isNotEmpty())) {
            commitField()
            commitRow()
        }

        val upperIndex = headers.withIndex().associate { (i, h) -> h.uppercase() to i }
        val upperMap = headers.associateBy { it.uppercase() }
        val patientIdCol = listOf("USUBJID", "SUBJECT_ID", "PATIENT_ID", "SUBJID", "PATID")
            .firstNotNullOfOrNull { upperMap[it] }
        val splitCol = listOf("SPLIT", "DATA_SPLIT", "DATASET_SPLIT", "TRAIN_TEST", "PARTITION")
            .firstNotNullOfOrNull { upperMap[it] }
        val ecgCount = headers.count { h ->
            val u = h.uppercase()
            u.startsWith("ECG") || u.startsWith("QTC") || u == "QT" || u == "RR" || u == "HR"
        }

        val dayIdx = upperIndex["PROGRESSDAY"]
        val lmIdx = upperIndex["LANDMARK_DAY"] ?: upperIndex["LANDMARK"]
        val ecgLastIdx = upperIndex["ECG_LAST_DAY"]
        var temporalFlags = 0
        if (dayIdx != null) {
            rows.forEach { r ->
                val y = r.getOrElse(dayIdx) { "" }.toDoubleOrNull()
                if (y != null) {
                    val lm = lmIdx?.let { r.getOrElse(it) { "" }.toDoubleOrNull() }
                    val el = ecgLastIdx?.let { r.getOrElse(it) { "" }.toDoubleOrNull() }
                    if ((lm != null && lm > y) || (el != null && el > y)) temporalFlags++
                }
            }
        }

        return ClinicalCsvPreview(
            filename = filename,
            columns = headers,
            previewRows = rows,
            previewedRowCount = rows.size,
            truncated = truncated,
            hasProgressCol = "PROGRESS" in upperMap,
            hasProgressDayCol = "PROGRESSDAY" in upperMap,
            patientIdCol = patientIdCol,
            splitCol = splitCol,
            ecgColumnsCount = ecgCount,
            temporalFlagCount = temporalFlags,
            profiles = profileColumns(headers, rows),
        )
    }

    private fun profileColumns(columns: List<String>, rows: List<List<String>>): List<LocalColumnProfile> =
        columns.mapIndexed { colIdx, name ->
            val values = rows.map { it.getOrElse(colIdx) { "" }.trim() }
            val nonEmpty = values.filter { it.isNotEmpty() && !it.equals("null", true) && !it.equals("nan", true) }
            val nums = nonEmpty.mapNotNull { it.toDoubleOrNull() }
            val type = when {
                nonEmpty.isEmpty() -> "empty"
                nonEmpty.all { it.equals("true", true) || it.equals("false", true) } -> "boolean"
                nums.size == nonEmpty.size && nonEmpty.all { it.toLongOrNull() != null } -> "int"
                nums.size == nonEmpty.size -> "float"
                else -> "string"
            }
            LocalColumnProfile(
                name = name,
                inferredType = type,
                previewedCount = values.size,
                missingCount = values.size - nonEmpty.size,
                distinctCount = nonEmpty.toSet().size,
                sample = nonEmpty.firstOrNull().orEmpty().take(24),
            )
        }
}
