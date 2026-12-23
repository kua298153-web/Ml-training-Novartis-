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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.ui.TrainingUiState
import com.example.ui.theme.LocalStatusColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackendScreen(
    uiState: TrainingUiState,
    onSaveCredentials: (url: String, token: String, allowLocalHttp: Boolean) -> Unit,
    onClearToken: () -> Unit,
    onCheckHealth: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalStatusColors.current
    var urlInput by remember(uiState.creds.serverUrl) { mutableStateOf(uiState.creds.serverUrl) }
    var tokenInput by remember(uiState.creds.apiToken) { mutableStateOf(uiState.creds.apiToken) }
    var allowLocal by remember(uiState.creds.allowLocalhostHttp) { mutableStateOf(uiState.creds.allowLocalhostHttp) }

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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text("Secure FastAPI Backend", style = MaterialTheme.typography.titleMedium)
                    }
                    StatusBadge(
                        text = if (uiState.backendOnline) "Online" else "Offline",
                        bg = if (uiState.backendOnline) statusColors.completedBg else MaterialTheme.colorScheme.surfaceVariant,
                        fg = if (uiState.backendOnline) statusColors.completedFg else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(uiState.backendStatusText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("Server URL (https://…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("backend_url_input"),
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text("API Bearer Token (AndroidKeyStore AES-GCM)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("backend_token_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Allow cleartext HTTP for localhost only", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = allowLocal, onCheckedChange = { allowLocal = it })
                }

                if (uiState.backendBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSaveCredentials(urlInput, tokenInput, allowLocal) },
                        modifier = Modifier.weight(1f).testTag("save_backend_creds_button"),
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save Encrypted")
                    }
                    OutlinedButton(
                        onClick = onCheckHealth,
                        modifier = Modifier.weight(1f).testTag("check_backend_health_button"),
                    ) {
                        Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Probe Backend")
                    }
                }
                OutlinedButton(onClick = onClearToken, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear Stored Token")
                }
            }
        }

        // Honest Estimator Capability Manifest
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text("Verified Estimator Capability Manifest", style = MaterialTheme.typography.titleMedium)
                }
                if (uiState.capabilities.isEmpty()) {
                    Text(
                        "Probe the FastAPI backend to inspect live dependency checks, versions, self-tests, and honestly disabled estimators.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    uiState.capabilities.forEachIndexed { idx, cap ->
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(cap.displayName, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                StatusBadge(
                                    text = when {
                                        !cap.available -> "Disabled"
                                        cap.experimental -> "Experimental"
                                        else -> "Verified"
                                    },
                                    bg = when {
                                        !cap.available -> statusColors.errorBg
                                        cap.experimental -> statusColors.warningBg
                                        else -> statusColors.completedBg
                                    },
                                    fg = when {
                                        !cap.available -> statusColors.errorFg
                                        cap.experimental -> statusColors.warningFg
                                        else -> statusColors.completedFg
                                    },
                                )
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Impl: ${cap.implementation}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("v${cap.version.ifBlank { "missing" }}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Self-test: ${cap.selfTestStatus}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!cap.available) {
                                cap.disabledReason?.let { Text("Reason: $it", style = MaterialTheme.typography.bodySmall, color = statusColors.errorFg) }
                                if (cap.installHint.isNotBlank()) {
                                    Text("Install: ${cap.installHint}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } else if (cap.limitations.isNotBlank()) {
                                Text("Note: ${cap.limitations}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text("Security & Research-Use Disclaimer", style = MaterialTheme.typography.titleMedium)
                }
                SecurityRow("Keystore AES-256-GCM token storage & allowBackup=false")
                SecurityRow("HTTPS/WSS enforced globally; localhost-only cleartext exception")
                SecurityRow("Content-sniffed uploads, safe ZIP check, HTTP 409 overwrite guard")
                SecurityRow("Zero silent estimator substitutions; durable SQLite WAL job store")
                SecurityRow("No raw patient identifiers in logs, reports, Git commits, or AI prompts")

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = statusColors.warningBg,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Text(
                        "Research-Use-Only Notice: This software is NOT a cleared medical device or clinical decision-support system. Do not use predictions for patient care or upload identifiable PHI/PII over unapproved tunnels.",
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColors.warningFg,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SecurityRow(text: String) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = LocalStatusColors.current.completedFg,
            modifier = Modifier.padding(top = 2.dp).size(16.dp),
        )
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}
