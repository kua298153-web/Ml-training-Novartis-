package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import com.example.ui.components.CalibrationPlot
import com.example.ui.components.SurvivalTertileChart
import com.example.ui.theme.LocalStatusColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResultsScreen(
    uiState: TrainingUiState,
    onExportJson: () -> Unit,
    onExportCsv: () -> Unit,
    onExportPdf: () -> Unit,
    onDownloadModel: () -> Unit,
    onGenerateAuditNotebook: () -> Unit,
    onSelectCompareRuns: (runA: String?, runB: String?) -> Unit,
    onCompareRuns: () -> Unit,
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
            Icon(Icons.Rounded.Science, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
            Spacer(Modifier.height(10.dp))
            Text("No real evaluation report loaded yet", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Connect FastAPI, confirm time origin on a dataset, and complete a training run (or tap a succeeded run in Train) to inspect real survival results.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    fun fmt(v: Double?, digits: Int = 3): String = if (v == null) "n/a" else "%.${digits}f".format(v)
    val completedRuns = uiState.runHistory.filter { it.hasReport }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Export & Reproducibility Controls
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Button(onClick = onExportPdf, enabled = uiState.backendOnline, modifier = Modifier.testTag("export_pdf_button")) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("PDF")
            }
            OutlinedButton(onClick = onExportCsv, enabled = uiState.backendOnline, modifier = Modifier.testTag("export_csv_button")) {
                Text("CSV")
            }
            OutlinedButton(onClick = onExportJson, modifier = Modifier.testTag("export_report_button")) {
                Text("JSON")
            }
            OutlinedButton(onClick = onDownloadModel, enabled = uiState.backendOnline, modifier = Modifier.testTag("download_model_button")) {
                Text("Model")
            }
            OutlinedButton(onClick = onGenerateAuditNotebook, enabled = uiState.backendOnline, modifier = Modifier.testTag("gen_audit_nb_button")) {
                Text("Audit .ipynb")
            }
        }

        // Cohort Separation & Provenance Scorecard
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Run ${rep.runId} • v${rep.engineVersion}", style = MaterialTheme.typography.titleMedium)
                    StatusBadge(
                        text = if (rep.patientOverlapVerified == 0) "Overlap: 0" else "Overlap: ${rep.patientOverlapVerified}",
                        bg = if (rep.patientOverlapVerified == 0) statusColors.completedBg else statusColors.errorBg,
                        fg = if (rep.patientOverlapVerified == 0) statusColors.completedFg else statusColors.errorFg,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    StatusBadge(rep.validationStatus, statusColors.warningBg, statusColors.warningFg)
                    StatusBadge("Origin: ${rep.timeOriginMode}", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                    StatusBadge(rep.landmarkStrategy, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricTile("Unique Pts", "${rep.uniquePatients}", Modifier.weight(1f))
                    MetricTile("Episodes", "${rep.totalRows}", Modifier.weight(1f))
                    MetricTile("Landmarks", "${rep.landmarkCount}", Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricTile("Events", "${rep.progressionEvents}", Modifier.weight(1f))
                    MetricTile("Censored", "${rep.censoredRows}", Modifier.weight(1f))
                    MetricTile("Best", rep.bestModel.take(12), Modifier.weight(1f))
                }
                Text(
                    "Split: ${rep.splitStrategy} (${rep.splitFingerprint}) • Train=${rep.trainPatients} / Test=${rep.testPatients} pts • Seed=${rep.randomSeed} • SHA=${rep.datasetSha256.take(12)}…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rep.warnings.forEach { w ->
                    Text("WARN: $w", style = MaterialTheme.typography.bodySmall, color = statusColors.warningFg)
                }
            }
        }

        // Model Summary Across Eligible Landmarks
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Verified Estimator Summary", style = MaterialTheme.typography.titleMedium)
                rep.modelMetrics.forEachIndexed { idx, row ->
                    if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(row.modelName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            StatusBadge(
                                text = if (row.experimental) "Experimental" else "Standard",
                                bg = if (row.experimental) statusColors.warningBg else statusColors.completedBg,
                                fg = if (row.experimental) statusColors.warningFg else statusColors.completedFg,
                            )
                        }
                        Text("Impl: ${row.backend} v${row.libraryVersion}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "CV C=${fmt(row.cvHarrellC)} • Harrell C=${fmt(row.harrellC)} • Uno IPCW C=${fmt(row.ipcwC)} • 95% CI=[${fmt(row.ci95Low)}, ${fmt(row.ci95High)}]",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            "td-AUC@${row.evalHorizonDays}d=${fmt(row.tdAuc)} • Brier=${fmt(row.ipcwBrier)} • IBS=${fmt(row.ibs)} (KM=${fmt(row.kmBaselineIbs)}, Skill=${fmt(row.brierSkillVsKm)})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("Calibration: ${row.calibrationStatus}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Per-Landmark Risk-Set Evaluation Cards
        if (rep.landmarkEvaluations.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Landmark-Specific Risk Sets & Metrics", style = MaterialTheme.typography.titleMedium)
                    rep.landmarkEvaluations.forEachIndexed { idx, lm ->
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            "Landmark ${lm.landmarkDay.toInt()}d (${lm.timeOrigin}) • Eligible=${lm.eligibleEpisodes} ep (${lm.eligibleUniquePatients} pts)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Excluded pre-landmark: events=${lm.excludedPreLandmarkEvents}, censored=${lm.excludedPreLandmarkCensored} • Test=${lm.testEpisodes} ep (${lm.testEvents} ev)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        lm.models.forEach { m ->
                            Text(
                                "  • ${m.modelName}: C=${fmt(m.harrellC)}, IPCW-C=${fmt(m.ipcwC)}, CI=[${fmt(m.ci95Low)}, ${fmt(m.ci95High)}] (${m.ciValidResamples}/${m.ciTotalResamples} boot)",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }

        // Survival Curves & Calibration Plot
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Observed KM PFS by Risk Tertile", style = MaterialTheme.typography.titleMedium)
                SurvivalTertileChart(curves = rep.survivalCurves)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Calibration (Predicted vs Observed KM)", style = MaterialTheme.typography.titleSmall)
                CalibrationPlot(bins = rep.calibrationBins)
            }
        }

        // Honest PH Diagnostics, Non-Causal Attribution & Subgroups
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
                        text = if (!rep.phFormalTestPerformed) "Not performed" else rep.phStatus,
                        bg = when {
                            !rep.phFormalTestPerformed -> MaterialTheme.colorScheme.surfaceVariant
                            rep.phStatus == "ph_violated" -> statusColors.warningBg
                            else -> statusColors.completedBg
                        },
                        fg = when {
                            !rep.phFormalTestPerformed -> MaterialTheme.colorScheme.onSurfaceVariant
                            rep.phStatus == "ph_violated" -> statusColors.warningFg
                            else -> statusColors.completedFg
                        },
                    )
                }
                Text("Method: ${rep.phMethod}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (rep.phNote.isNotBlank()) {
                    Text(rep.phNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                rep.phViolations.forEach { v ->
                    Text("• ${v.feature}: p = ${"%.4f".format(v.pValue)}", style = MaterialTheme.typography.labelSmall)
                }
                if (rep.featureAttribution.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("Feature Attribution (Non-Causal)", style = MaterialTheme.typography.labelLarge)
                    Text(rep.attributionCaveat, style = MaterialTheme.typography.labelSmall, color = statusColors.warningFg)
                    rep.featureAttribution.take(8).forEach { fa ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${fa.feature} (${fa.landmarkDay.toInt()}d)", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                            Text("${"%.3f".format(fa.value)} [${fa.method}]", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (rep.subgroupMetrics.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("Subgroup C-index", style = MaterialTheme.typography.labelLarge)
                    rep.subgroupMetrics.forEach { sg ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${sg.group}=${sg.stratum} (${sg.nUniquePatients} pts, ${sg.nEvents} ev)", style = MaterialTheme.typography.bodySmall)
                            Text("C=${"%.3f".format(sg.cIndex)}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        onOpenAiAudit(
                            "Interpret our landmark-specific survival results (${rep.bestModel}, timeOrigin=${rep.timeOriginMode}, phFormal=${rep.phFormalTestPerformed}, phStatus=${rep.phStatus}), bootstrap CIs, calibration, and Brier skill vs KM.",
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

        // Identical-Cohort Side-by-Side Comparison
        if (uiState.backendOnline && completedRuns.size >= 2) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.CompareArrows, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text("Side-by-Side Protocol Comparison", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        completedRuns.take(8).forEach { r ->
                            FilterChip(selected = uiState.compareRunA == r.runId, onClick = { onSelectCompareRuns(r.runId, null) }, label = { Text("A: ${r.runId.take(6)}") })
                        }
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        completedRuns.take(8).forEach { r ->
                            FilterChip(selected = uiState.compareRunB == r.runId, onClick = { onSelectCompareRuns(null, r.runId) }, label = { Text("B: ${r.runId.take(6)}") })
                        }
                    }
                    OutlinedButton(onClick = onCompareRuns, modifier = Modifier.fillMaxWidth()) { Text("Compare Selected Runs") }
                    uiState.comparisonResult?.let { cmp ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (cmp.compatible) statusColors.completedBg else statusColors.warningBg,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(cmp.message, style = MaterialTheme.typography.labelSmall, color = if (cmp.compatible) statusColors.completedFg else statusColors.warningFg)
                                Text(
                                    "A (${cmp.runAModel}): ${fmt(cmp.runAMetric)}  |  B (${cmp.runBModel}): ${fmt(cmp.runBMetric)} (${cmp.metricName})",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                if (cmp.compatible && cmp.deltaBMinusA != null) {
                                    Text("Delta (B - A): ${"%+.4f".format(cmp.deltaBMinusA)}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Model Registry
        if (uiState.registryModels.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Inventory2, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text("Versioned Model Registry", style = MaterialTheme.typography.titleMedium)
                    }
                    uiState.registryModels.take(8).forEachIndexed { idx, m ->
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${m.modelName} (${m.runId.take(6)})", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                Text("${m.implementation} v${m.libraryVersion} • ${m.primaryMetricName}=${fmt(m.primaryMetricValue)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            StatusBadge(m.validationStatus, statusColors.warningBg, statusColors.warningFg)
                        }
                    }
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
