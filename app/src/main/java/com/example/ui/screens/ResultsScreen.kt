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
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
    onOpenAiAudit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rep = uiState.latestReport
    val statusColors = LocalStatusColors.current

    if (rep == null) {
        Column(
            modifier = modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("No evaluation report yet", style = MaterialTheme.typography.titleMedium)
            Text(
                "Launch a training or synthetic verification run on the Train tab to inspect survival metrics.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (rep.isSyntheticPreview) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = statusColors.warningBg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = statusColors.warningFg, modifier = Modifier.size(18.dp))
                    Text(
                        "Synthetic preview metrics shown for UI/methodology verification. Connect the FastAPI backend for real cohort runs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColors.warningFg,
                    )
                }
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
                    Text("Cohort Separation Audit", style = MaterialTheme.typography.titleMedium)
                    StatusBadge("Overlap: ${rep.patientOverlapVerified}", statusColors.completedBg, statusColors.completedFg)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricTile("Patients", rep.uniquePatients.toString(), Modifier.weight(1f))
                    MetricTile("Rows", rep.totalRows.toString(), Modifier.weight(1f))
                    MetricTile("Landmarks", rep.landmarkCount.toString(), Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricTile("Events", rep.progressionEvents.toString(), Modifier.weight(1f))
                    MetricTile("Censored", rep.censoredRows.toString(), Modifier.weight(1f))
                    MetricTile("ECG Cols", rep.preservedEcgCount.toString(), Modifier.weight(1f))
                }
                Text(
                    text = "Split: ${rep.splitStrategy} • Seed: ${rep.randomSeed} • SHA: ${rep.datasetSha256.take(12)}…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = rep.biomarkerNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Model Leaderboard
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Censoring-Aware Survival Metrics", style = MaterialTheme.typography.titleMedium)
                rep.modelMetrics.forEachIndexed { idx, row ->
                    if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(row.modelName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text("Harrell C ${"%.3f".format(row.harrellC)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            text = "IPCW C=${"%.3f".format(row.ipcwC)} • td-AUC@180=${"%.3f".format(row.tdAuc180)} • Brier@180=${"%.3f".format(row.ipcwBrier180)} • IBS=${"%.3f".format(row.ibs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Calibration: ${row.calibrationStatus}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Survival Tertile Chart
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Predicted PFS Risk-Tertile Curves", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Common horizons: ${rep.horizonsDays.joinToString(", ")} days",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SurvivalTertileChart()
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
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))
                Text("Subgroup C-index", style = MaterialTheme.typography.labelLarge)
                rep.subgroupMetrics.forEach { sg ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${sg.group} = ${sg.stratum} (n=${sg.nRows})", style = MaterialTheme.typography.bodySmall)
                        Text("C=${"%.3f".format(sg.cIndex)}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                }
                OutlinedButton(
                    onClick = {
                        onOpenAiAudit(
                            "Interpret these survival results, PH violations (${rep.phViolations.joinToString { "${it.feature} p=${it.pValue}" }}), and subgroup C-index differences. Recommend concrete modeling & calibration improvements.",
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
