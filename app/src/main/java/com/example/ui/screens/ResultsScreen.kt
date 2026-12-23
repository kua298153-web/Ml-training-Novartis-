package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.TrainingUiState
import com.example.ui.components.SurvivalTertileChart
import com.example.ui.theme.LocalStatusColors

@Composable
fun ResultsScreen(
    uiState: TrainingUiState,
    onExportReport: () -> Unit,
    onDownloadModel: () -> Unit,
    onOpenAiAudit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rep = uiState.latestReport
    val statusColors = LocalStatusColors.current

    if (rep == null) {
        Column(
            modifier = modifier.fillMaxSize().padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Rounded.Science,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text("No real evaluation report loaded yet", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Connect your FastAPI backend, upload a dataset, and complete a training run (or tap a completed run in Train) to inspect real survival metrics.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    fun fmt(v: Double?, digits: Int = 3): String = if (v == null) "n/a" else "%.${digits}f".format(v)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Artifact Download Controls
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onExportReport,
                modifier = Modifier.weight(1f).testTag("export_report_button"),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Save Report")
            }
            OutlinedButton(
                onClick = onDownloadModel,
                enabled = uiState.backendOnline,
                modifier = Modifier.weight(1f).testTag("download_model_button"),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Save Model")
            }
        }

        // Cohort Separation Scorecard
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Run ${rep.runId} • Engine ${rep.engineVersion}", style = MaterialTheme.typography.titleMedium)
                    StatusBadge(
                        text = "Overlap: ${rep.patientOverlapVerified}",
                        bg = if (rep.patientOverlapVerified == 0) statusColors.completedBg else statusColors.errorBg,
                        fg = if (rep.patientOverlapVerified == 0) statusColors.completedFg else statusColors.errorFg,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricTile("Unique Pts", "${rep.uniquePatients}", Modifier.weight(1f))
                    MetricTile("Rows", "${rep.totalRows}", Modifier.weight(1f))
                    MetricTile("Landmarks", "${rep.landmarkCount}", Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricTile("Events", "${rep.progressionEvents}", Modifier.weight(1f))
                    MetricTile("Censored", "${rep.censoredRows}", Modifier.weight(1f))
                    MetricTile("ECG Cols", "${rep.preservedEcgCount}", Modifier.weight(1f))
                }
                Text(
                    text = "Split: ${rep.splitStrategy} (${rep.splitFingerprint}) • Train pts=${rep.trainPatients} / Test pts=${rep.testPatients} • Seed=${rep.randomSeed}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Dataset SHA: ${rep.datasetSha256.take(16)}… • Runtime: ${"%.2f".format(rep.durationSeconds)}s • Best: ${rep.bestModel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rep.splitWarning?.let { Text("SPLIT WARN: $it", style = MaterialTheme.typography.bodySmall, color = statusColors.warningFg) }
                rep.temporalLeakageWarning?.let { Text("TEMPORAL WARN: $it", style = MaterialTheme.typography.bodySmall, color = statusColors.errorFg) }
            }
        }

        // Model Leaderboard (BOTH row/landmark and patient-deduplicated metrics + 95% CI + KM baseline!)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Trained Survival Model Evaluation", style = MaterialTheme.typography.titleMedium)
                rep.modelMetrics.forEachIndexed { idx, row ->
                    if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(row.modelName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text("Patient C=${fmt(row.patientLevelC)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Text("Backend: ${row.backend}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "CV C=${fmt(row.cvHarrellC)} (pt=${fmt(row.cvPatientC)}) • Test Row C=${fmt(row.harrellC)} • 95% CI=[${fmt(row.ci95Low)}, ${fmt(row.ci95High)}]",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            "IPCW C=${fmt(row.ipcwC)} • td-AUC@${row.evalHorizonDays}=${fmt(row.tdAuc)} • Brier=${fmt(row.ipcwBrier)} • IBS=${fmt(row.ibs)} (KM=${fmt(row.kmBaselineIbs)}, Skill=${fmt(row.brierSkillVsKm)})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("Calibration: ${row.calibrationStatus}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Real Kaplan-Meier Tertile Curves
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Observed KM PFS by Predicted Risk Tertile", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Common horizons: ${rep.horizonsDays.joinToString(", ")} days",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SurvivalTertileChart(curves = rep.survivalCurves)
            }
        }

        // PH Diagnostics & Subgroups
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Proportional-Hazards Audit", style = MaterialTheme.typography.titleMedium)
                    StatusBadge(
                        text = rep.phStatus,
                        bg = if (rep.phStatus == "ph_violated") statusColors.warningBg else statusColors.completedBg,
                        fg = if (rep.phStatus == "ph_violated") statusColors.warningFg else statusColors.completedFg,
                    )
                }
                Text("Method: ${rep.phMethod}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                rep.phViolations.forEach { v ->
                    Text("• ${v.feature}: p = ${"%.4f".format(v.pValue)}", style = MaterialTheme.typography.labelSmall)
                }
                if (rep.subgroupMetrics.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
                    Text("Subgroup C-index", style = MaterialTheme.typography.labelLarge)
                    rep.subgroupMetrics.forEach { sg ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${sg.group} = ${sg.stratum} (n=${sg.nRows})", style = MaterialTheme.typography.bodySmall)
                            Text("C=${"%.3f".format(sg.cIndex)}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        onOpenAiAudit(
                            "Interpret our trained survival results (${rep.bestModel}, PH status=${rep.phStatus}), bootstrap CIs, Brier skill vs KM baseline, and subgroup concordance differences.",
                        )
                    },
                    modifier = Modifier.fillMaxWidth().testTag("results_ai_audit_button"),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = statusColors.thinkingFg, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Interpret Results (High Thinking)", color = statusColors.thinkingFg)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(vertical = 2.dp)) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
