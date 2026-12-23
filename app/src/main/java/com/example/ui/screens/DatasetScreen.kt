package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Dataset
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.TrainingUiState
import com.example.ui.theme.LocalStatusColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DatasetScreen(
    uiState: TrainingUiState,
    onPickInspectCsv: () -> Unit,
    onPickUploadCsv: () -> Unit,
    onOverwriteToggle: (Boolean) -> Unit,
    onValidateRemote: () -> Unit,
    onSelectDataset: (String) -> Unit,
    onSchemaChange: (pat: String?, ev: String?, day: String?, lm: String?, site: String?) -> Unit,
    onOriginModeChange: (String) -> Unit,
    onOriginRationaleChange: (String) -> Unit,
    onConfirmTimeOrigin: () -> Unit,
    onSelectDriftRef: (String) -> Unit,
    onRunDrift: () -> Unit,
    onOpenAiAudit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalStatusColors.current
    val activeDs = uiState.remoteDatasets.firstOrNull { it.filename == uiState.selectedDataset }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Dataset, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text("Dataset Inspector & Uploader", style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    "Streams RFC-4180 previews locally (250-row cap) before content-sniffed 64 KiB uploads (250 MiB cap). Any dataset update invalidates prior time-origin confirmation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Allow replacing existing filename", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = uiState.overwriteExistingDataset, onCheckedChange = onOverwriteToggle)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onPickInspectCsv, modifier = Modifier.weight(1f).testTag("inspect_local_csv_button")) {
                        Icon(Icons.Rounded.DocumentScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Inspect Local")
                    }
                    Button(
                        onClick = onPickUploadCsv,
                        enabled = uiState.backendOnline,
                        modifier = Modifier.weight(1f).testTag("upload_csv_button"),
                    ) {
                        Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Upload CSV/ZIP")
                    }
                }
                if (uiState.uploading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Uploading: ${uiState.uploadProgressBytes / 1024} KiB sent…", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        // Uploaded Cohorts List
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Versioned Backend Cohorts", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(
                        onClick = onValidateRemote,
                        enabled = uiState.backendOnline && uiState.selectedDataset.isNotBlank() && !uiState.validatingRemote,
                    ) {
                        Icon(Icons.Rounded.FactCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Validate")
                    }
                }
                if (uiState.validatingRemote) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (uiState.remoteDatasets.isEmpty()) {
                    Text(
                        if (uiState.backendOnline) "No datasets uploaded yet." else "Connect FastAPI backend to list versioned cohorts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    uiState.remoteDatasets.forEach { ds ->
                        val selected = ds.filename == uiState.selectedDataset
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth().clickable { onSelectDataset(ds.filename) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("${ds.filename} (v${ds.version})", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${ds.sizeBytes / 1024} KiB • sha=${ds.sha256.take(12).ifBlank { "n/a" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusBadge(
                                    text = if (ds.timeOriginConfirmed) ds.confirmedOriginMode ?: "Confirmed" else "Unconfirmed",
                                    bg = if (ds.timeOriginConfirmed) statusColors.completedBg else statusColors.warningBg,
                                    fg = if (ds.timeOriginConfirmed) statusColors.completedFg else statusColors.warningFg,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Validation Summary, Quality Score & Provenance Audit
        val serverVal = uiState.serverValidation
        if (serverVal != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Technical Validation & Provenance", style = MaterialTheme.typography.titleSmall)
                        StatusBadge(
                            text = "Tech ${serverVal.dataQualityScore}/100",
                            bg = if (serverVal.valid && serverVal.dataQualityScore >= 80) statusColors.completedBg else statusColors.warningBg,
                            fg = if (serverVal.valid && serverVal.dataQualityScore >= 80) statusColors.completedFg else statusColors.warningFg,
                        )
                    }
                    Text(serverVal.dataQualityNote, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Rows=${serverVal.rowCount} • Pts=${serverVal.uniquePatients} • Landmarks=${serverVal.distinctLandmarks} • Events=${serverVal.progressionEvents} • Censored=${serverVal.censoredRows}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    serverVal.findings.take(8).forEach { f ->
                        val col = when (f.severity) {
                            "blocking" -> statusColors.errorFg
                            "warning" -> statusColors.warningFg
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text("[${f.severity.uppercase()}] ${f.message}", style = MaterialTheme.typography.bodySmall, color = col)
                    }
                    if (serverVal.featureProvenance.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("Feature-Time Provenance (sample)", style = MaterialTheme.typography.labelLarge)
                        serverVal.featureProvenance.take(10).forEach { p ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(p.column, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(
                                    "${p.status} (${if (p.included) "kept" else "excluded"})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (p.status == "post_landmark_leak") statusColors.errorFg else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Explicit Time-Origin Recommendation & Confirmation Gate
        if (uiState.backendOnline && activeDs != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text("Time-Origin Confirmation Gate", style = MaterialTheme.typography.titleMedium)
                    }
                    val rec = serverVal?.timeOriginRecommendation
                    if (rec != null) {
                        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    "Recommended: ${rec.recommendedOrigin} (confidence=${rec.confidence})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                rec.evidence.take(5).forEach { ev ->
                                    Text("• $ev", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(value = uiState.mapPatientIdCol, onValueChange = { onSchemaChange(it, null, null, null, null) }, label = { Text("Patient ID col") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = uiState.mapEventCol, onValueChange = { onSchemaChange(null, it, null, null, null) }, label = { Text("Event col") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(value = uiState.mapDayCol, onValueChange = { onSchemaChange(null, null, it, null, null) }, label = { Text("Time/Day col") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = uiState.mapLandmarkCol, onValueChange = { onSchemaChange(null, null, null, it, null) }, label = { Text("Landmark col") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.selectedOriginMode == "baseline_relative",
                            onClick = { onOriginModeChange("baseline_relative") },
                            label = { Text("baseline_relative") },
                        )
                        FilterChip(
                            selected = uiState.selectedOriginMode == "landmark_relative",
                            onClick = { onOriginModeChange("landmark_relative") },
                            label = { Text("landmark_relative") },
                        )
                    }
                    OutlinedTextField(
                        value = uiState.originRationale,
                        onValueChange = onOriginRationaleChange,
                        label = { Text("Protocol rationale (min 8 chars, required)") },
                        modifier = Modifier.fillMaxWidth().testTag("time_origin_rationale_input"),
                    )
                    Button(
                        onClick = onConfirmTimeOrigin,
                        enabled = !uiState.confirmingOrigin && uiState.selectedOriginMode in setOf("baseline_relative", "landmark_relative"),
                        modifier = Modifier.fillMaxWidth().testTag("confirm_time_origin_button"),
                    ) {
                        Text(if (activeDs.timeOriginConfirmed) "Re-confirm Time Origin" else "Confirm Time Origin for Training")
                    }
                }
            }
        }

        // Reference-Based Dataset Drift Comparison
        if (uiState.backendOnline && uiState.remoteDatasets.size >= 1 && activeDs != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.CompareArrows, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text("Dataset Drift Check (PSI / KS)", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        uiState.remoteDatasets.forEach { ds ->
                            FilterChip(
                                selected = uiState.driftRefDataset == ds.filename,
                                onClick = { onSelectDriftRef(ds.filename) },
                                label = { Text("Ref: ${ds.filename}", style = MaterialTheme.typography.labelMedium) },
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onRunDrift,
                        enabled = !uiState.runningDrift && uiState.driftRefDataset.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("run_drift_button"),
                    ) {
                        Text("Compare Reference vs ${activeDs.filename}")
                    }
                    if (uiState.runningDrift) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    uiState.driftReport?.let { dr ->
                        Text(dr.caveat, style = MaterialTheme.typography.labelSmall, color = statusColors.warningFg)
                        dr.features.take(10).forEach { f ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(f.feature, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(
                                    "PSI=${f.psi?.let { "%.3f".format(it) } ?: "n/a"} • KS=${f.ksStat?.let { "%.3f".format(it) } ?: "n/a"} • Δmiss=${"%.2f".format(f.missingDelta)} (${f.shiftLevel})",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Local Preview Card
        val preview = uiState.localCsvPreview
        if (preview != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Local Preview: ${preview.filename}", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Previewed ${preview.previewedRowCount} rows${if (preview.truncated) " (capped at 250)" else ""} • ${preview.columns.size} cols",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            onOpenAiAudit(
                                "Audit this de-identified column schema (${preview.columns.joinToString(", ")}) for temporal leakage, landmark alignment, and legitimate ECG/biomarker retention.",
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = statusColors.thinkingFg, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Audit Schema (High Thinking)", color = statusColors.thinkingFg)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
