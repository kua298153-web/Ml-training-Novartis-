package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.AiAuditUiState
import com.example.ui.theme.LocalStatusColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiAuditBottomSheet(
    queryDraft: String,
    aiState: AiAuditUiState,
    onQueryChange: (String) -> Unit,
    onRunAudit: (String?) -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val statusColors = LocalStatusColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(shape = RoundedCornerShape(10.dp), color = statusColors.thinkingBg) {
                        Icon(
                            Icons.Rounded.Psychology,
                            contentDescription = null,
                            tint = statusColors.thinkingFg,
                            modifier = Modifier.padding(8.dp).size(20.dp),
                        )
                    }
                    Column {
                        Text("High-Thinking ML Audit", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "gemini-4-carbon • ThinkingLevel.HIGH",
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColors.thinkingFg,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close audit sheet")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SuggestionChip(
                    onClick = { onRunAudit("Audit our patient-grouped CV, temporal leakage checks, and ECG/QTc landmark setup for breast-cancer PFS.") },
                    label = { Text("Leakage Audit") },
                )
                SuggestionChip(
                    onClick = { onRunAudit("Our Schoenfeld PH test flagged QTCF_delta_landmark (p=0.0182). Suggest rigorous modeling alternatives and diagnostics.") },
                    label = { Text("PH Violations") },
                )
                SuggestionChip(
                    onClick = { onRunAudit("Compare CoxPH_Ridge, XGBoost_Survival_Cox, and RSF using Harrell C, Uno IPCW C, td-AUC, Brier, and IBS.") },
                    label = { Text("Metric Critique") },
                )
                SuggestionChip(
                    onClick = { onRunAudit("Review our biomarker preservation rule keeping PD_L1/PD_1 while excluding PD_DATE/PD_STATUS.") },
                    label = { Text("Biomarker Rules") },
                )
            }

            OutlinedTextField(
                value = queryDraft,
                onValueChange = onQueryChange,
                label = { Text("Ask a complex survival / ML methodology question") },
                placeholder = { Text("De-identified experiment context is attached automatically…") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth().testTag("ai_audit_query_input"),
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val busy = aiState is AiAuditUiState.Thinking || aiState is AiAuditUiState.Streaming
                Button(
                    onClick = { onRunAudit(null) },
                    enabled = !busy && queryDraft.isNotBlank(),
                    modifier = Modifier.weight(1f).testTag("ai_audit_submit_button"),
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Run Deep Audit")
                }
                if (busy) {
                    OutlinedButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop")
                    }
                }
            }

            when (aiState) {
                AiAuditUiState.Idle -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Deep reasoning uses high thinking mode with no output token cap so complex statistical audits, CoxPH assumption checks, and Python notebook reviews complete thoroughly. Only de-identified metadata is sent.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
                AiAuditUiState.Thinking -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            "Reasoning deeply (ThinkingLevel.HIGH)… first tokens may take a moment.",
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColors.thinkingFg,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                is AiAuditUiState.Streaming -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    ) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
                            Text(aiState.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                is AiAuditUiState.Success -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    ) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) {
                            Text(aiState.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                is AiAuditUiState.Error -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = statusColors.errorBg,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = aiState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColors.errorFg,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
