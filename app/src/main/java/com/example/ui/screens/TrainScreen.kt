package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
    onOpenAiAudit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalStatusColors.current
    val availableModels = listOf("CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest")

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Hero Clinical Safety Header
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
                        text = "Breast-Cancer PFS Control Plane",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Text(
                    text = "Patient-grouped validation (USUBJID), biomarker protection (PD_L1, PD_1, QTcF/ECG), in-fold preprocessing, and censoring-aware survival metrics.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBadge(
                        text = if (uiState.backendOnline) "FastAPI Online" else "Dry-Run Mode",
                        bg = if (uiState.backendOnline) statusColors.completedBg else statusColors.warningBg,
                        fg = if (uiState.backendOnline) statusColors.completedFg else statusColors.warningFg,
                    )
                    StatusBadge(
                        text = uiState.runPhase.label,
                        bg = when (uiState.runPhase) {
                            RunPhase.RUNNING -> statusColors.runningBg
                            RunPhase.COMPLETED -> statusColors.completedBg
                            RunPhase.PAUSED -> statusColors.warningBg
                            else -> MaterialTheme.colorScheme.surface
                        },
                        fg = when (uiState.runPhase) {
                            RunPhase.RUNNING -> statusColors.runningFg
                            RunPhase.COMPLETED -> statusColors.completedFg
                            RunPhase.PAUSED -> statusColors.warningFg
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }

        // Experiment Configuration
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
                            Text("Active Cohort", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(uiState.selectedDataset, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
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

                if (uiState.runProgress > 0f) {
                    LinearProgressIndicator(
                        progress = { uiState.runProgress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onStartTraining,
                        enabled = uiState.runPhase != RunPhase.RUNNING && uiState.runPhase != RunPhase.PAUSED,
                        modifier = Modifier.weight(1f).testTag("start_training_button"),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Start Run")
                    }
                    OutlinedButton(
                        onClick = onTogglePause,
                        enabled = uiState.runPhase == RunPhase.RUNNING || uiState.runPhase == RunPhase.PAUSED,
                        modifier = Modifier.testTag("pause_training_button"),
                    ) {
                        Icon(
                            if (uiState.runPhase == RunPhase.PAUSED) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = "Pause or resume training",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    OutlinedButton(
                        onClick = onStopTraining,
                        enabled = uiState.runPhase == RunPhase.RUNNING || uiState.runPhase == RunPhase.PAUSED,
                        modifier = Modifier.testTag("stop_training_button"),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop training", modifier = Modifier.size(18.dp))
                    }
                }

                OutlinedButton(
                    onClick = {
                        onOpenAiAudit(
                            "Design an optimal nested patient-grouped CV and landmark validation plan for ${uiState.selectedModels.joinToString(", ")} with horizons ${uiState.horizonDaysText} days and ${uiState.cvFolds} folds.",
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

        // Execution Audit Log
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Run Lifecycle & Integrity Log", style = MaterialTheme.typography.titleMedium)
                uiState.statusLog.take(10).forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
