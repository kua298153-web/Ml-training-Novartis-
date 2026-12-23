package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Dataset
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
    onOpenAiAudit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalStatusColors.current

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
                    Text("Clinical Dataset Inspector & Uploader", style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = "Streams RFC-4180 previews locally (250-row cap) before 64 KiB chunked uploads (250 MiB cap). Backend blocks silent overwrites by default (HTTP 409).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Allow replacing existing dataset filename", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = uiState.overwriteExistingDataset, onCheckedChange = onOverwriteToggle)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onPickInspectCsv,
                        modifier = Modifier.weight(1f).testTag("inspect_local_csv_button"),
                    ) {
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
                    Text("Streaming upload: ${uiState.uploadProgressBytes / 1024} KiB sent…", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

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
                        Text("Backend Cohort Validation", style = MaterialTheme.typography.titleSmall)
                        StatusBadge(
                            text = if (serverVal.valid) "Valid" else "Invalid",
                            bg = if (serverVal.valid) statusColors.completedBg else statusColors.errorBg,
                            fg = if (serverVal.valid) statusColors.completedFg else statusColors.errorFg,
                        )
                    }
                    Text(
                        "Rows=${serverVal.rowCount} • Unique Patients=${serverVal.uniquePatients} • Landmarks=${serverVal.distinctLandmarks} • Duplicates=${serverVal.duplicateRows}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        "Events=${serverVal.progressionEvents} • Censored=${serverVal.censoredRows} • Split=${serverVal.splitResolution}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        "ECG/QTc preserved=${serverVal.ecgFeaturesCount} • Excluded leaky/meta=${serverVal.excludedFeaturesCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    serverVal.errors.forEach { err ->
                        Text("ERROR: $err", style = MaterialTheme.typography.bodySmall, color = statusColors.errorFg)
                    }
                    serverVal.warnings.forEach { w ->
                        Text("WARN: $w", style = MaterialTheme.typography.bodySmall, color = statusColors.warningFg)
                    }
                }
            }
        }

        val preview = uiState.localCsvPreview
        if (preview != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Local Pre-Upload Preview: ${preview.filename}", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Previewed ${preview.previewedRowCount} row(s)${if (preview.truncated) " (capped at 250)" else ""} • ${preview.columns.size} columns",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusBadge(
                            text = if (preview.patientIdCol != null) "ID: ${preview.patientIdCol}" else "Missing USUBJID",
                            bg = if (preview.patientIdCol != null) statusColors.completedBg else statusColors.errorBg,
                            fg = if (preview.patientIdCol != null) statusColors.completedFg else statusColors.errorFg,
                        )
                        StatusBadge(
                            text = if (preview.hasProgressCol && preview.hasProgressDayCol) "PROGRESS/DAY OK" else "Outcome Cols?",
                            bg = if (preview.hasProgressCol && preview.hasProgressDayCol) statusColors.completedBg else statusColors.warningBg,
                            fg = if (preview.hasProgressCol && preview.hasProgressDayCol) statusColors.completedFg else statusColors.warningFg,
                        )
                        StatusBadge("ECG/QTc: ${preview.ecgColumnsCount}", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                        StatusBadge(
                            text = "Temporal flags: ${preview.temporalFlagCount}",
                            bg = if (preview.temporalFlagCount == 0) statusColors.completedBg else statusColors.errorBg,
                            fg = if (preview.temporalFlagCount == 0) statusColors.completedFg else statusColors.errorFg,
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    preview.profiles.take(8).forEach { col ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(col.name, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(
                                "${col.inferredType} • miss=${col.missingCount} • uniq=${col.distinctCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            onOpenAiAudit(
                                "Audit this de-identified column schema (${preview.columns.joinToString(", ")}) for leakage, landmark alignment, and legitimate ECG/biomarker retention.",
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

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Uploaded Backend Cohorts", style = MaterialTheme.typography.titleMedium)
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
                        text = if (uiState.backendOnline) "No datasets uploaded yet. Tap 'Upload CSV/ZIP' above." else "Connect the FastAPI backend to list and upload versioned cohorts.",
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
                                if (selected) {
                                    Text("ACTIVE", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
