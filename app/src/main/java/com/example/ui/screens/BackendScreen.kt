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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.ui.TrainingUiState
import com.example.ui.theme.LocalStatusColors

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
                uiState.backendHealth?.let { h ->
                    Text(
                        "Engine v${h.engineVersion.ifBlank { h.version }} • lifelines: ${if (h.lifelinesAvailable) "yes" else "pure-Python"} • xgboost: ${if (h.xgboostAvailable) "yes" else "pure-Python"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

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
                        Text("Check Health")
                    }
                }
                OutlinedButton(onClick = onClearToken, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear Stored Token")
                }
            }
        }

        // Verified Security & Launcher Posture Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text("Security & Infrastructure Posture", style = MaterialTheme.typography.titleMedium)
                }
                SecurityRow("Keystore AES-256-GCM token encryption & legacy plaintext purge")
                SecurityRow("allowBackup=false with backup_rules & data_extraction_rules exclusions")
                SecurityRow("HTTPS/WSS enforced globally; localhost-only cleartext exception")
                SecurityRow("Trusted-proxy X-Forwarded-For validation & dataset overwrite protection (HTTP 409)")
                SecurityRow("cloudflared pinned to 2026.12.2 with amd64/arm64 SHA-256 verification")
                SecurityRow("No unrestricted local shell execution; HTML/SVG notebook outputs isolated")

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = statusColors.warningBg,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Text(
                        "Privacy Warning: Never upload identifiable clinical PHI/PII over public quick tunnels (trycloudflare.com) or shared Colab/Kaggle notebooks without explicit institutional security approval.",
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
