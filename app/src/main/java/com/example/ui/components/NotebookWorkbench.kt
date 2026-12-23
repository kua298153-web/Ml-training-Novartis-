package com.example.ui.components

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.JupyterNotebook
import com.example.data.NotebookCell
import com.example.data.NotebookCellType
import com.example.data.NotebookEngine
import com.example.data.NotebookOutputItem
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalStatusColors

@Composable
fun NotebookWorkbench(
    notebookJson: String,
    remoteJupyterConnected: Boolean,
    onNotebookJsonChange: (String) -> Unit,
    onRunCell: (NotebookCell) -> Unit,
    onRunAllCells: () -> Unit,
    onExportPython: () -> Unit,
    onReviewCellWithAi: (NotebookCell) -> Unit,
    modifier: Modifier = Modifier,
) {
    val parsedResult = remember(notebookJson) { NotebookEngine.parse(notebookJson) }
    val previewMarkdown = remember { mutableStateMapOf<String, Boolean>() }
    val statusColors = LocalStatusColors.current

    if (parsedResult.isFailure) {
        Surface(
            modifier = modifier.fillMaxWidth().padding(12.dp),
            shape = RoundedCornerShape(14.dp),
            color = statusColors.errorBg,
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Invalid .ipynb JSON structure",
                    style = MaterialTheme.typography.titleSmall,
                    color = statusColors.errorFg,
                )
                Text(
                    text = parsedResult.exceptionOrNull()?.message ?: "Parse failure",
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColors.errorFg,
                )
            }
        }
        return
    }

    val nb = parsedResult.getOrThrow()
    fun update(next: JupyterNotebook) = onNotebookJsonChange(NotebookEngine.serialize(next))

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 2.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (remoteJupyterConnected) statusColors.completedBg else MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Text(
                    text = if (remoteJupyterConnected) "Remote Jupyter Ready" else "Offline Editor",
                    color = if (remoteJupyterConnected) statusColors.completedFg else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            NbChip("+ Code", "nb_add_code") { update(NotebookEngine.addCell(nb, NotebookCellType.CODE)) }
            NbChip("+ MD", "nb_add_md") { update(NotebookEngine.addCell(nb, NotebookCellType.MARKDOWN, "### Note\n")) }
            NbChip("+ Raw", "nb_add_raw") { update(NotebookEngine.addCell(nb, NotebookCellType.RAW)) }
            NbChip("Run All", "nb_run_all", enabled = remoteJupyterConnected, onClick = onRunAllCells)
            NbChip("Clear Out", "nb_clear_out") { update(NotebookEngine.clearOutputs(nb)) }
            NbChip("Export .py", "nb_export_py", onClick = onExportPython)
        }

        Text(
            text = "nbformat ${nb.nbformat}.${nb.nbformatMinor} • ${nb.cells.size} cells • kernel=${nb.kernelDisplayName}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(nb.cells, key = { _, c -> c.id }) { idx, cell ->
                val isMdPreview = previewMarkdown[cell.id] == true && cell.type == NotebookCellType.MARKDOWN
                NotebookCellCard(
                    cell = cell,
                    index = idx,
                    total = nb.cells.size,
                    canRunRemote = remoteJupyterConnected,
                    markdownPreview = isMdPreview,
                    onTogglePreview = { previewMarkdown[cell.id] = !isMdPreview },
                    onSourceChange = { src -> update(NotebookEngine.updateCellSource(nb, cell.id, src)) },
                    onRun = { onRunCell(cell) },
                    onReviewAi = { onReviewCellWithAi(cell) },
                    onCycleType = {
                        val nextType = when (cell.type) {
                            NotebookCellType.CODE -> NotebookCellType.MARKDOWN
                            NotebookCellType.MARKDOWN -> NotebookCellType.RAW
                            NotebookCellType.RAW -> NotebookCellType.CODE
                        }
                        update(NotebookEngine.changeCellType(nb, cell.id, nextType))
                    },
                    onMoveUp = { update(NotebookEngine.moveCell(nb, cell.id, -1)) },
                    onMoveDown = { update(NotebookEngine.moveCell(nb, cell.id, 1)) },
                    onDuplicate = { update(NotebookEngine.duplicateCell(nb, cell.id)) },
                    onDelete = { update(NotebookEngine.deleteCell(nb, cell.id)) },
                )
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun NbChip(label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun NotebookCellCard(
    cell: NotebookCell,
    index: Int,
    total: Int,
    canRunRemote: Boolean,
    markdownPreview: Boolean,
    onTogglePreview: () -> Unit,
    onSourceChange: (String) -> Unit,
    onRun: () -> Unit,
    onReviewAi: () -> Unit,
    onCycleType: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .padding(start = 10.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (cell.type == NotebookCellType.CODE) "[${cell.executionCount ?: " "}]" else "#${index + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onCycleType),
                ) {
                    Text(
                        text = cell.type.badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (cell.type == NotebookCellType.CODE) {
                    IconButton(onClick = onRun, enabled = canRunRemote, modifier = Modifier.testTag("nb_run_cell_$index")) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = "Execute cell on remote Jupyter Server",
                            tint = if (canRunRemote) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    IconButton(onClick = onReviewAi, modifier = Modifier.testTag("nb_ai_review_$index")) {
                        Icon(
                            Icons.Rounded.Psychology,
                            contentDescription = "Deep audit cell with High Thinking AI",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                if (cell.type == NotebookCellType.MARKDOWN) {
                    IconButton(onClick = onTogglePreview) {
                        Icon(Icons.Rounded.Visibility, contentDescription = "Toggle Markdown preview", modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = onMoveUp, enabled = index > 0) {
                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move cell up", modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onMoveDown, enabled = index < total - 1) {
                    Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move cell down", modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onDuplicate) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate cell", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete cell", modifier = Modifier.size(17.dp))
                }
            }

            if (markdownPreview) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    cell.source.split('\n').forEach { line ->
                        val t = line.trimStart()
                        when {
                            t.startsWith("# ") -> Text(t.removePrefix("# "), style = MaterialTheme.typography.titleMedium)
                            t.startsWith("## ") -> Text(t.removePrefix("## "), style = MaterialTheme.typography.titleSmall)
                            else -> Text(line, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                    if (cell.source.isEmpty()) {
                        Text(
                            text = if (cell.type == NotebookCellType.CODE) "# Python cell…" else "Enter ${cell.type.jsonName}…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = cell.source,
                        onValueChange = onSourceChange,
                        textStyle = TextStyle(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            fontFamily = JetBrainsMonoFamily,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                    )
                }
            }

            if (cell.outputs.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    cell.outputs.forEach { NotebookOutputView(it) }
                }
            }
        }
    }
}

@Composable
private fun NotebookOutputView(out: NotebookOutputItem) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (out.text.isNotBlank()) {
            Text(
                text = out.text.trimEnd(),
                style = MaterialTheme.typography.labelSmall,
                color = if (out.outputType == "error" || out.streamName == "stderr") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
        val b64 = out.imagePngBase64 ?: out.imageJpegBase64
        if (b64 != null && b64.length < 4_000_000) {
            val bitmap = remember(b64) {
                runCatching {
                    val bytes = Base64.decode(b64.trim(), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }.getOrNull()
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "Notebook plot output",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).clip(RoundedCornerShape(8.dp)),
                )
            }
        }
        if (out.htmlPresent || out.svgPresent) {
            Text(
                text = "[Rich HTML/SVG output preserved in .ipynb — active markup is isolated for security]",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}
