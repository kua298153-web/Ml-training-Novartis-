package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.example.data.GitCommitEntry
import com.example.data.GitRepoStatus
import com.example.data.JupyterConnectionState
import com.example.data.JupyterConnectionStatus
import com.example.data.NotebookCell
import com.example.ui.components.NotebookWorkbench
import com.example.ui.theme.LocalStatusColors

@Composable
fun ResearchScreen(
    notebooks: List<String>,
    activeNotebookName: String?,
    activeNotebookJson: String?,
    jupyterState: JupyterConnectionState,
    backendOnline: Boolean,
    gitStatus: GitRepoStatus?,
    gitDiff: String,
    gitHistory: List<GitCommitEntry>,
    gitBusy: Boolean,
    onCreateNotebook: () -> Unit,
    onOpenNotebook: (String) -> Unit,
    onImportIpynb: () -> Unit,
    onSaveIpynbToSaf: () -> Unit,
    onNotebookJsonChange: (String) -> Unit,
    onRunCell: (NotebookCell) -> Unit,
    onRunAllCells: () -> Unit,
    onExportPython: () -> Unit,
    onReviewCellWithAi: (NotebookCell) -> Unit,
    onConnectJupyter: (url: String, token: String) -> Unit,
    onDisconnectJupyter: () -> Unit,
    onInterruptJupyter: () -> Unit,
    onRefreshGit: () -> Unit,
    onSnapshotNotebookToGit: () -> Unit,
    onCommitGit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalStatusColors.current
    var jupyterUrl by remember(jupyterState.serverUrl) { mutableStateOf(jupyterState.serverUrl) }
    var jupyterToken by remember { mutableStateOf("") }
    var showServerPanel by remember { mutableStateOf(false) }
    var showGitPanel by remember { mutableStateOf(false) }
    var commitMsg by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Science, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text("Notebooks & Git", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(
                            onClick = {
                                showGitPanel = !showGitPanel
                                if (showGitPanel && backendOnline) onRefreshGit()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("toggle_git_panel"),
                        ) {
                            Text("Git", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(
                            onClick = { showServerPanel = !showServerPanel },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("toggle_jupyter_server_panel"),
                        ) {
                            Text(if (jupyterState.status == JupyterConnectionStatus.CONNECTED) "Jupyter On" else "Jupyter", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(onClick = onCreateNotebook, modifier = Modifier.weight(1f).testTag("new_notebook_button")) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New")
                    }
                    OutlinedButton(onClick = onImportIpynb, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Import")
                    }
                    OutlinedButton(onClick = onSaveIpynbToSaf, enabled = activeNotebookJson != null, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save")
                    }
                }

                if (notebooks.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        notebooks.forEach { name ->
                            val selected = name == activeNotebookName
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.minimumInteractiveComponentSize().clickable { onOpenNotebook(name) },
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }

                if (showServerPanel) {
                    if (jupyterState.status == JupyterConnectionStatus.CONNECTED) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Text("Connected: ${jupyterState.kernelId.take(8)} (${jupyterState.kernelState})", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = onInterruptJupyter) { Icon(Icons.Rounded.Stop, contentDescription = "Interrupt kernel", modifier = Modifier.size(16.dp)) }
                            OutlinedButton(onClick = onDisconnectJupyter) { Text("Disconnect") }
                        }
                    } else {
                        Text(
                            "Optional HTTPS/WSS Jupyter Server (distinct from FastAPI training backend).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(value = jupyterUrl, onValueChange = { jupyterUrl = it }, label = { Text("Jupyter URL (https://…)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("jupyter_url_input"))
                        OutlinedTextField(value = jupyterToken, onValueChange = { jupyterToken = it }, label = { Text("Auth Token (in-memory only)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth().testTag("jupyter_token_input"))
                        if (jupyterState.lastError.isNotBlank()) {
                            Text(jupyterState.lastError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Button(onClick = { onConnectJupyter(jupyterUrl, jupyterToken) }, modifier = Modifier.fillMaxWidth().testTag("jupyter_connect_button")) { Text("Connect Remote Jupyter") }
                    }
                }

                if (showGitPanel) {
                    if (!backendOnline) {
                        Text("Connect the FastAPI backend to use the guarded local Git research repo.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Guarded Git (${gitStatus?.branch ?: "main"}) — blocks datasets/secrets/IDs", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            IconButton(onClick = onRefreshGit) { Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Git status") }
                        }
                        if (gitBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = onSnapshotNotebookToGit, enabled = activeNotebookJson != null, modifier = Modifier.fillMaxWidth()) {
                            Text("Snapshot Active Notebook (secret-scanned)")
                        }
                        gitStatus?.let { st ->
                            Text("Eligible: ${st.eligible.size} • Blocked by guard: ${st.rejected.size}", style = MaterialTheme.typography.labelSmall)
                            st.rejected.take(3).forEach { r ->
                                Text("BLOCKED ${r.path}: ${r.detail}", style = MaterialTheme.typography.labelSmall, color = statusColors.errorFg)
                            }
                        }
                        if (gitDiff.isNotBlank()) {
                            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), modifier = Modifier.fillMaxWidth()) {
                                Text(gitDiff.take(400), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp))
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(value = commitMsg, onValueChange = { commitMsg = it }, label = { Text("Commit message") }, singleLine = true, modifier = Modifier.weight(1f))
                            Button(onClick = { onCommitGit(commitMsg); commitMsg = "" }, enabled = commitMsg.trim().length >= 3) { Text("Commit") }
                        }
                        gitHistory.take(4).forEach { c ->
                            Text("${c.shortSha} • ${c.message}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        if (activeNotebookJson == null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No Research Notebook Open", style = MaterialTheme.typography.titleMedium)
                    Text("Tap 'New' for a lossless nbformat v4.5+ survival audit notebook or 'Import' to open an existing .ipynb file.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            NotebookWorkbench(
                notebookJson = activeNotebookJson,
                remoteJupyterConnected = jupyterState.status == JupyterConnectionStatus.CONNECTED,
                onNotebookJsonChange = onNotebookJsonChange,
                onRunCell = onRunCell,
                onRunAllCells = onRunAllCells,
                onExportPython = onExportPython,
                onReviewCellWithAi = onReviewCellWithAi,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
