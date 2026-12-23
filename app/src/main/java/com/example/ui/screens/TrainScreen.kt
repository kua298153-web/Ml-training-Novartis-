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
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.RunPhase
import com.example.ui.TrainingUiState
import com.example.ui.theme.LocalStatusColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrainScreen(
    uiState: TrainingUiState,
    onCvFoldsChange: (Int) -> Unit,
    onSeedChange: (String) -> Unit,
    onHorizonsChange: (String) -> Unit,
    onToggleModel: (String) -> Unit,
    onStartTraining: () -> Unit,
    onTogglePause: () -> Unit,
    onStopTraining: () -> Unit,
    onRefreshRuns: () -> Unit,
    onLoadRunReport: (String) -> Unit,
    onOpenAiAudit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalStatusColors.current
    val availableModels = listOf("CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest")
    val isActive = uiState.runPhase == RunPhase.RUNNING || uiState.runPhase == RunPhase.QUEUED
    val isPaused = uiState.runPhase == RunPhase.PAUSED

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Breast-Cancer PFS Training Engine",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Text(
                    text = "Executes real patient-grouped survival training jobs on your secured FastAPI backend. No simulated progress or hardcoded scores.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBadge(
                        text = if (uiState.backendOnline) "FastAPI Online" else "Backend Offline",
                        bg = if (uiState.backendOnline) statusColors.completedBg else statusColors.errorBg,
                        fg = if (uiState.backendOnline) statusColors.completedFg else statusColors.errorFg,
                    )
                    StatusBadge(
                        text = uiState.runPhase.label,
                        bg = when (uiState.runPhase) {
                            RunPhase.RUNNING, RunPhase.QUEUED -> statusColors.runningBg
                            RunPhase.COMPLETED -> statusColors.completedBg
                            RunPhase.PAUSED, RunPhase.CANCELLING -> statusColors.warningBg
                            RunPhase.FAILED, RunPhase.INTERRUPTED -> statusColors.errorBg
                            else -> MaterialTheme.colorScheme.surface
                        },
                        fg = when (uiState.runPhase) {
                            RunPhase.RUNNING, RunPhase.QUEUED -> statusColors.runningFg
                            RunPhase.COMPLETED -> statusColors.completedFg
                            RunPhase.PAUSED, RunPhase.CANCELLING -> statusColors.warningFg
                            RunPhase.FAILED, RunPhase.INTERRUPTED -> statusColors.errorFg
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Experiment Configuration", style = MaterialTheme.typography.titleMedium)

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Selected Cohort", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = uiState.selectedDataset.ifBlank { "None uploaded — go to Dataset tab" },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Patient-Grouped CV Folds", style = MaterialTheme.typography.bodyMedium)
                        Text("${uiState.cvFolds} folds", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = uiState.cvFolds.toFloat(),
                        onValueChange = { onCvFoldsChange(it.toInt()) },
                        valueRange = 2f..10f,
                        steps = 7,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = uiState.horizonDaysText,
                        onValueChange = onHorizonsChange,
                        label = { Text("Horizons (days)") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f),
                    )
                    OutlinedTextField(
                        value = uiState.seed.toString(),
                        onValueChange = onSeedChange,
                        label = { Text("Seed") },
                        singleLine = true,
                        modifier = Modifier.weight(0.8f),
                    )
                }

                Text("Survival Estimators", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    availableModels.forEach { model ->
                        FilterChip(
                            selected = model in uiState.selectedModels,
                            onClick = { onToggleModel(model) },
                            label = { Text(model, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }

                if (uiState.runError != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = statusColors.errorBg,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = uiState.runError,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColors.errorFg,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                if (uiState.runProgress > 0f || isActive) {
                    LinearProgressIndicator(
                        progress = { uiState.runProgress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onStartTraining,
                        enabled = uiState.backendOnline && uiState.selectedDataset.isNotBlank() && !isActive && !isPaused,
                        modifier = Modifier.weight(1f).testTag("start_training_button"),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Start Real Run")
                    }
                    OutlinedButton(
                        onClick = onTogglePause,
                        enabled = isActive || isPaused,
                        modifier = Modifier.testTag("pause_training_button"),
                    ) {
                        Icon(
                            if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = "Pause or resume training",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    OutlinedButton(
                        onClick = onStopTraining,
                        enabled = isActive || isPaused,
                        modifier = Modifier.testTag("stop_training_button"),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Cancel training", modifier = Modifier.size(18.dp))
                    }
                }

                OutlinedButton(
                    onClick = {
                        onOpenAiAudit(
                            "Design a leakage-free patient-grouped CV and landmark validation plan for ${uiState.selectedModels.joinToString(", ")} with horizons ${uiState.horizonDaysText} days and ${uiState.cvFolds} folds.",
                        )
                    },
                    modifier = Modifier.fillMaxWidth().testTag("train_high_thinking_audit"),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = statusColors.thinkingFg, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Deep Audit Plan (High Thinking)", color = statusColors.thinkingFg)
                }
            }
        }

        if (uiState.runHistory.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Persisted Backend Runs", style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = onRefreshRuns) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh runs")
                        }
                    }
                    uiState.runHistory.take(8).forEach { r ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = r.hasReport) { onLoadRunReport(r.runId) },
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("${r.runId} • ${r.datasetName}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                    Text(r.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(r.status.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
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
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Job Logs", style = MaterialTheme.typography.titleMedium)
                uiState.statusLog.take(12).forEach { line ->
                    Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
internal fun StatusBadge(
    text: String,
    bg: androidx.compose.ui.graphics.Color,
    fg: androidx.compose.ui.graphics.Color,
) {
    Surface(shape = RoundedCornerShape(8.dp), color = bg) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
