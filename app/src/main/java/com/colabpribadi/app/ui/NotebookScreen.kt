package com.colabpribadi.app.ui

import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.widget.TextView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colabpribadi.app.notebook.NotebookCell
import com.colabpribadi.app.notebook.NotebookCellType
import com.colabpribadi.app.notebook.NotebookOutput
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.delay

private val COMPACT_BUTTON_PADDING = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

@Composable
fun NotebookScreen(
    viewModel: AppViewModel,
    onGoRuntime: () -> Unit
) {
    val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
    val jobState by viewModel.jobState.collectAsStateWithLifecycle()
    val state = viewModel.notebookState
    val picker = viewModel.notebookPicker
    val hasRuntime = runtimeState.selectedRuntimeName != null && runtimeState.activeConnection != null
    val notebookExecuting = viewModel.isNotebookExecuting
    val codeExecuting = viewModel.isExecuting

    var editingMarkdownCellId by rememberSaveable { mutableStateOf<String?>(null) }
    var showNewDialog by remember { mutableStateOf(false) }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var pendingAfterDiscard by remember { mutableStateOf<(() -> Unit)?>(null) }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.openNotebookFromUri(uri)
    }

    val requestNotebookSwitch: (() -> Unit) -> Unit = { action ->
        if (state.open && state.dirty) {
            pendingAfterDiscard = action
        } else {
            action()
        }
    }

    val canModify = !state.busy && !notebookExecuting
    val runStartEnabled = state.open && hasRuntime && !state.busy && !notebookExecuting &&
        !codeExecuting && !jobState.active
    val restartEnabled = state.open && hasRuntime && canModify && !codeExecuting && !jobState.active
    val hasRunnableCode = state.cells.any { it.type == NotebookCellType.CODE && it.source.isNotBlank() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        if (!hasRuntime) {
            RuntimeMissingBanner(onGoRuntime = onGoRuntime)
        }

        if (!state.open) {
            NoNotebookOpenState(
                state = state,
                onNew = { requestNotebookSwitch { showNewDialog = true } },
                onOpenFromContent = { requestNotebookSwitch { viewModel.openNotebookPicker() } },
                onImportFromDevice = { requestNotebookSwitch { openDocLauncher.launch(arrayOf("*/*")) } },
                onDismissMessage = { viewModel.dismissNotebookMessage() }
            )
        } else {
            // --------------------------------------------------------------
            // Header notebook
            // --------------------------------------------------------------
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = state.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusPill(
                        text = if (state.dirty) "Belum tersimpan" else "Tersimpan",
                        background = if (state.dirty) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.secondaryContainer,
                        foreground = if (state.dirty) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (state.path.isBlank()) "Belum disimpan ke /content"
                        else "/content/${state.path}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    KernelStatusPill(
                        hasRuntime = hasRuntime,
                        busy = notebookExecuting || codeExecuting || jobState.active
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Baris aksi eksekusi
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { viewModel.runAllNotebookCells() },
                        enabled = runStartEnabled && hasRunnableCode,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Jalankan Semua")
                    }
                    OutlinedButton(
                        onClick = { viewModel.stopNotebookExecution() },
                        enabled = notebookExecuting,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop")
                    }
                    OutlinedButton(
                        onClick = { viewModel.restartNotebookKernel() },
                        enabled = restartEnabled,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Restart kernel")
                    }
                }

                Spacer(Modifier.height(6.dp))

                // Baris aksi berkas
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { viewModel.saveNotebook() },
                        enabled = canModify,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Simpan")
                    }
                    OutlinedButton(
                        onClick = { showSaveAsDialog = true },
                        enabled = canModify,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) { Text("Simpan Sebagai") }
                    OutlinedButton(
                        onClick = { viewModel.exportNotebook() },
                        enabled = canModify,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) { Text("Ekspor") }
                    OutlinedButton(
                        onClick = { requestNotebookSwitch { showNewDialog = true } },
                        enabled = canModify,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) { Text("Baru") }
                    OutlinedButton(
                        onClick = { requestNotebookSwitch { viewModel.openNotebookPicker() } },
                        enabled = canModify,
                        contentPadding = COMPACT_BUTTON_PADDING
                    ) { Text("Buka") }
                }
            }

            if (state.busy || notebookExecuting) {
                Spacer(Modifier.height(6.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (notebookExecuting) {
                        val totalCells = state.runInfo.size
                        val finishedCells = state.runInfo.values.count {
                            it.state == NotebookCellRunState.DONE ||
                                it.state == NotebookCellRunState.FAILED
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (state.runAll) {
                                "Menjalankan notebook • $finishedCells/$totalCells cell selesai"
                            } else {
                                "Menjalankan cell..."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            state.message?.let { message ->
                Spacer(Modifier.height(8.dp))
                NotebookMessageBanner(
                    text = message,
                    isError = state.messageIsError,
                    onDismiss = { viewModel.dismissNotebookMessage() },
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            // --------------------------------------------------------------
            // Daftar cell
            // --------------------------------------------------------------
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(state.cells, key = { _, cell -> cell.id }) { index, cell ->
                    NotebookCellCard(
                        viewModel = viewModel,
                        cell = cell,
                        index = index,
                        cellCount = state.cells.size,
                        runInfo = state.runInfo[cell.id],
                        isEditingMarkdown = editingMarkdownCellId == cell.id,
                        editable = !state.busy,
                        canRun = runStartEnabled,
                        canModify = canModify,
                        onStartEditMarkdown = {
                            if (!state.busy) editingMarkdownCellId = cell.id
                        },
                        onFinishEditMarkdown = {
                            if (editingMarkdownCellId == cell.id) editingMarkdownCellId = null
                        }
                    )
                }
                if (state.cells.isEmpty()) {
                    item(key = "notebook-empty") {
                        Text(
                            text = "Notebook ini belum memiliki cell. Tambahkan cell Code atau Markdown di bawah.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item(key = "notebook-add-buttons") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.addNotebookCellAtEnd(NotebookCellType.CODE) },
                            enabled = canModify,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cell Code")
                        }
                        OutlinedButton(
                            onClick = { viewModel.addNotebookCellAtEnd(NotebookCellType.MARKDOWN) },
                            enabled = canModify,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cell Markdown")
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Dialog: notebook baru
    // ---------------------------------------------------------------------
    if (showNewDialog) {
        var newName by remember { mutableStateOf("notebook_baru.ipynb") }
        AlertDialog(
            onDismissRequest = { showNewDialog = false },
            title = { Text("Notebook baru") },
            text = {
                Column {
                    Text(
                        text = "Notebook akan disimpan ke /content saat Anda menekan Simpan.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        label = { Text("Nama berkas") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newName
                        showNewDialog = false
                        editingMarkdownCellId = null
                        viewModel.newNotebook(name)
                    },
                    enabled = newName.isNotBlank()
                ) { Text("Buat") }
            },
            dismissButton = {
                TextButton(onClick = { showNewDialog = false }) { Text("Batal") }
            }
        )
    }

    // ---------------------------------------------------------------------
    // Dialog: simpan sebagai
    // ---------------------------------------------------------------------
    if (showSaveAsDialog) {
        var saveAsName by remember { mutableStateOf(state.name) }
        AlertDialog(
            onDismissRequest = { showSaveAsDialog = false },
            title = { Text("Simpan sebagai") },
            text = {
                Column {
                    Text(
                        text = "Berkas akan disimpan ke /content. Nama yang sudah ada tidak ditimpa lewat dialog ini.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = saveAsName,
                        onValueChange = { saveAsName = it },
                        singleLine = true,
                        label = { Text("Nama berkas") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = saveAsName
                        showSaveAsDialog = false
                        viewModel.saveNotebookAs(name)
                    },
                    enabled = saveAsName.isNotBlank()
                ) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveAsDialog = false }) { Text("Batal") }
            }
        )
    }

    // ---------------------------------------------------------------------
    // Dialog: konfirmasi buang perubahan
    // ---------------------------------------------------------------------
    pendingAfterDiscard?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingAfterDiscard = null },
            title = { Text("Buang perubahan?") },
            text = {
                Text(
                    "Notebook \"${state.name}\" memiliki perubahan yang belum disimpan ke runtime. " +
                        "Perubahan tersebut akan hilang bila Anda melanjutkan."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingAfterDiscard = null
                        editingMarkdownCellId = null
                        action()
                    }
                ) {
                    Text("Buang & Lanjutkan", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingAfterDiscard = null }) { Text("Batal") }
            }
        )
    }

    // ---------------------------------------------------------------------
    // Dialog: pilih notebook di /content
    // ---------------------------------------------------------------------
    picker?.let { p ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissNotebookPicker() },
            title = { Text("Buka notebook") },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { viewModel.notebookPickerUp() },
                            enabled = p.dir.isNotEmpty()
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Folder induk")
                        }
                        Text(
                            text = "/content" + if (p.dir.isEmpty()) "" else "/${p.dir}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { viewModel.refreshNotebookPicker() },
                            enabled = !p.loading
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Muat ulang daftar")
                        }
                    }
                    if (p.loading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    p.error?.let { err ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    if (!p.loading && p.entries.isEmpty() && p.error == null) {
                        Text(
                            text = "Tidak ada folder atau notebook .ipynb di sini.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        p.entries.forEach { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !p.loading) {
                                        viewModel.onNotebookPickerEntry(entry)
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.MenuBook,
                                    contentDescription = null,
                                    tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!entry.isDirectory) {
                                        val sizeText = formatSize(entry.size)
                                        if (sizeText.isNotBlank()) {
                                            Text(
                                                text = sizeText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            viewModel.dismissNotebookPicker()
                            openDocLauncher.launch(arrayOf("*/*"))
                        }
                    ) { Text("Dari HP") }
                    TextButton(onClick = { viewModel.dismissNotebookPicker() }) { Text("Tutup") }
                }
            }
        )
    }
}

@Composable
private fun RuntimeMissingBanner(onGoRuntime: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Runtime belum terhubung. Anda tetap bisa membuka/mengedit notebook, tetapi eksekusi dan simpan ke /content memerlukan runtime.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onGoRuntime) { Text("Buka Runtime") }
        }
    }
}

@Composable
private fun KernelStatusPill(hasRuntime: Boolean, busy: Boolean) {
    val text = when {
        !hasRuntime -> "Kernel: Terputus"
        busy -> "Kernel: Sibuk"
        else -> "Kernel: Siap"
    }
    val bg = when {
        !hasRuntime -> MaterialTheme.colorScheme.errorContainer
        busy -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val fg = when {
        !hasRuntime -> MaterialTheme.colorScheme.onErrorContainer
        busy -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    StatusPill(text = text, background = bg, foreground = fg)
}

@Composable
private fun NotebookRunStatusPill(info: NotebookCellRunInfo) {
    val startedAt = info.startedAtMs
    val running = info.state == NotebookCellRunState.RUNNING && startedAt != null
    val elapsedMs by produceState<Long?>(
        initialValue = when {
            running -> (System.currentTimeMillis() - startedAt!!).coerceAtLeast(0L)
            else -> info.durationMs
        },
        key1 = info.state,
        key2 = info.startedAtMs,
        key3 = info.durationMs
    ) {
        if (running) {
            while (true) {
                value = (System.currentTimeMillis() - startedAt!!).coerceAtLeast(0L)
                delay(500)
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    val label: String
    val bg: Color
    val fg: Color
    when (info.state) {
        NotebookCellRunState.QUEUED -> {
            label = "Menunggu giliran"
            bg = colors.surfaceVariant
            fg = colors.onSurfaceVariant
        }
        NotebookCellRunState.RUNNING -> {
            label = elapsedMs?.let { "Berjalan ${formatElapsed(it)}" } ?: "Berjalan"
            bg = colors.primaryContainer
            fg = colors.onPrimaryContainer
        }
        NotebookCellRunState.DONE -> {
            label = elapsedMs?.let { "Selesai ${formatElapsed(it)}" } ?: "Selesai"
            bg = colors.secondaryContainer
            fg = colors.onSecondaryContainer
        }
        NotebookCellRunState.FAILED -> {
            label = elapsedMs?.let { "Gagal ${formatElapsed(it)}" } ?: "Gagal"
            bg = colors.errorContainer
            fg = colors.onErrorContainer
        }
        NotebookCellRunState.STOPPED -> {
            label = "Dihentikan"
            bg = colors.surfaceVariant
            fg = colors.onSurfaceVariant
        }
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = fg,
            maxLines = 1
        )
    }
}

private fun formatElapsed(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0L)
    return when {
        totalSec < 60 -> "$totalSec dtk"
        totalSec < 3600 -> {
            val minutes = totalSec / 60
            val seconds = (totalSec % 60).toString().padStart(2, '0')
            "$minutes mnt $seconds dtk"
        }
        else -> {
            val hours = totalSec / 3600
            val minutes = ((totalSec % 3600) / 60).toString().padStart(2, '0')
            "$hours j $minutes mnt"
        }
    }
}

@Composable
private fun NotebookMessageBanner(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        InfoBanner(
            text = text,
            isError = isError,
            modifier = Modifier.weight(1f)
        )
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                Icons.Default.Close,
                contentDescription = "Tutup pesan",
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun NoNotebookOpenState(
    state: NotebookUiState,
    onNew: () -> Unit,
    onOpenFromContent: () -> Unit,
    onImportFromDevice: () -> Unit,
    onDismissMessage: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard {
            Text(
                text = "Belum ada notebook terbuka",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Buat notebook baru, buka berkas .ipynb dari /content, atau impor dari penyimpanan HP. " +
                    "Cell kode dijalankan di kernel Colab yang sama dengan tab Kode.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onNew,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Notebook Baru")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenFromContent,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Buka dari /content")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onImportFromDevice,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Impor .ipynb dari HP")
            }
            if (state.busy) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            state.message?.let { message ->
                Spacer(Modifier.height(10.dp))
                NotebookMessageBanner(
                    text = message,
                    isError = state.messageIsError,
                    onDismiss = onDismissMessage
                )
            }
        }
        InfoBanner(
            text = "Notebook yang sedang diedit disimpan otomatis sebagai draft di penyimpanan aplikasi, " +
                "jadi tidak hilang bila proses aplikasi dimatikan. Tekan Simpan agar tersimpan ke /content."
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotebookCellCard(
    viewModel: AppViewModel,
    cell: NotebookCell,
    index: Int,
    cellCount: Int,
    runInfo: NotebookCellRunInfo?,
    isEditingMarkdown: Boolean,
    editable: Boolean,
    canRun: Boolean,
    canModify: Boolean,
    onStartEditMarkdown: () -> Unit,
    onFinishEditMarkdown: () -> Unit
) {
    var menuOpen by remember(cell.id) { mutableStateOf(false) }
    val isCode = cell.type == NotebookCellType.CODE
    val isMarkdown = cell.type == NotebookCellType.MARKDOWN
    val isExecutingCell = runInfo?.state == NotebookCellRunState.RUNNING

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        border = when (runInfo?.state) {
            NotebookCellRunState.RUNNING -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            NotebookCellRunState.FAILED -> BorderStroke(1.dp, MaterialTheme.colorScheme.error)
            else -> null
        }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isCode) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = if (isExecutingCell) "[*]"
                            else "[${cell.executionCount?.toString() ?: " "}]",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = cell.type.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (runInfo != null) {
                    Spacer(Modifier.width(6.dp))
                    NotebookRunStatusPill(runInfo)
                }
                Spacer(Modifier.weight(1f))
                if (isMarkdown && !isEditingMarkdown) {
                    IconButton(
                        onClick = onStartEditMarkdown,
                        enabled = editable,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit markdown",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (isCode) {
                    if (isExecutingCell) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        IconButton(
                            onClick = { viewModel.runNotebookCell(cell.id) },
                            enabled = canRun && cell.source.isNotBlank(),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Jalankan cell",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Menu cell")
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false }
                    ) {
                        if (isCode) {
                            DropdownMenuItem(
                                text = { Text("Jalankan cell") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.runNotebookCell(cell.id)
                                },
                                enabled = canRun && cell.source.isNotBlank()
                            )
                            DropdownMenuItem(
                                text = { Text("Jalankan dari cell ini") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.runNotebookFromCell(cell.id)
                                },
                                enabled = canRun && cell.source.isNotBlank()
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Sisipkan Code di Bawah") },
                            onClick = {
                                menuOpen = false
                                viewModel.insertNotebookCell(cell.id, below = true, type = NotebookCellType.CODE)
                            },
                            enabled = canModify
                        )
                        DropdownMenuItem(
                            text = { Text("Sisipkan Markdown di Bawah") },
                            onClick = {
                                menuOpen = false
                                viewModel.insertNotebookCell(cell.id, below = true, type = NotebookCellType.MARKDOWN)
                            },
                            enabled = canModify
                        )
                        DropdownMenuItem(
                            text = { Text("Sisipkan Code di Atas") },
                            onClick = {
                                menuOpen = false
                                viewModel.insertNotebookCell(cell.id, below = false, type = NotebookCellType.CODE)
                            },
                            enabled = canModify
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Pindah ke Atas") },
                            onClick = {
                                menuOpen = false
                                viewModel.moveNotebookCell(cell.id, -1)
                            },
                            enabled = canModify && index > 0
                        )
                        DropdownMenuItem(
                            text = { Text("Pindah ke Bawah") },
                            onClick = {
                                menuOpen = false
                                viewModel.moveNotebookCell(cell.id, 1)
                            },
                            enabled = canModify && index < cellCount - 1
                        )
                        DropdownMenuItem(
                            text = { Text("Duplikat cell") },
                            onClick = {
                                menuOpen = false
                                viewModel.duplicateNotebookCell(cell.id)
                            },
                            enabled = canModify
                        )
                        if (isCode && (cell.outputs.isNotEmpty() || cell.executionCount != null)) {
                            DropdownMenuItem(
                                text = { Text("Hapus output cell") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.clearNotebookCellOutput(cell.id)
                                },
                                enabled = canModify
                            )
                        }
                        if (cell.type != NotebookCellType.CODE) {
                            DropdownMenuItem(
                                text = { Text("Ubah jadi Code") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.setNotebookCellType(cell.id, NotebookCellType.CODE)
                                },
                                enabled = canModify
                            )
                        }
                        if (cell.type != NotebookCellType.MARKDOWN) {
                            DropdownMenuItem(
                                text = { Text("Ubah jadi Markdown") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.setNotebookCellType(cell.id, NotebookCellType.MARKDOWN)
                                },
                                enabled = canModify
                            )
                        }
                        if (cell.type != NotebookCellType.RAW) {
                            DropdownMenuItem(
                                text = { Text("Ubah jadi Raw") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.setNotebookCellType(cell.id, NotebookCellType.RAW)
                                },
                                enabled = canModify
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Hapus cell", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuOpen = false
                                viewModel.deleteNotebookCell(cell.id)
                            },
                            enabled = canModify
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            when (cell.type) {
                NotebookCellType.MARKDOWN -> {
                    if (isEditingMarkdown) {
                        OutlinedTextField(
                            value = cell.source,
                            onValueChange = { viewModel.updateNotebookCellSource(cell.id, it) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = editable,
                            textStyle = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            ),
                            placeholder = { Text("Tulis markdown di sini...") },
                            minLines = 3,
                            maxLines = 15,
                            shape = RoundedCornerShape(10.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = onFinishEditMarkdown) { Text("Selesai") }
                        }
                    } else if (cell.source.isBlank()) {
                        Text(
                            text = "Cell markdown kosong. Ketuk untuk mengedit.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = editable, onClick = onStartEditMarkdown)
                                .padding(vertical = 6.dp)
                        )
                    } else {
                        MarkdownCellView(
                            source = cell.source,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = editable, onClick = onStartEditMarkdown)
                        )
                    }
                }

                NotebookCellType.CODE, NotebookCellType.RAW -> {
                    OutlinedTextField(
                        value = cell.source,
                        onValueChange = { viewModel.updateNotebookCellSource(cell.id, it) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = editable,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        ),
                        placeholder = {
                            Text(if (isCode) "Tulis kode Python di sini..." else "Cell raw...")
                        },
                        minLines = 2,
                        maxLines = 18,
                        shape = RoundedCornerShape(10.dp)
                    )
                }
            }

            if (isCode && cell.outputs.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    cell.outputs.forEach { output ->
                        NotebookOutputView(output, isRunning = isExecutingCell)
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCellView(
    source: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val textColor = colors.onSurface.toArgb()
    val linkColor = colors.primary.toArgb()
    val codeBackground = colors.surfaceVariant.toArgb()
    val markwon = remember(context, textColor, linkColor, codeBackground) {
        Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder
                        .linkColor(linkColor)
                        .codeTextColor(textColor)
                        .codeBackgroundColor(codeBackground)
                        .codeBlockTextColor(textColor)
                        .codeBlockBackgroundColor(codeBackground)
                        .blockQuoteColor(linkColor)
                        .thematicBreakColor(textColor)
                        .headingBreakColor(textColor)
                }
            })
            .build()
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextView(ctx).apply {
                setTextIsSelectable(true)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setLineSpacing(0f, 1.15f)
                movementMethod = LinkMovementMethod.getInstance()
                setPadding(0, 0, 0, 0)
            }
        },
        update = { tv ->
            tv.setTextColor(textColor)
            markwon.setMarkdown(tv, source)
        }
    )
}

@Composable
private fun NotebookOutputView(output: NotebookOutput, isRunning: Boolean) {
    when (output.outputType) {
        NotebookOutput.TYPE_STREAM -> {
            val isErr = output.name == "stderr"
            TerminalOutputBox(
                text = output.text.orEmpty(),
                isRunning = isRunning,
                contentColor = if (isErr) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface
            )
        }

        NotebookOutput.TYPE_ERROR -> {
            val text = output.traceback.joinToString("\n").trim()
                .ifEmpty { "${output.ename ?: "Error"}: ${output.evalue.orEmpty()}".trim() }
            TerminalOutputBox(
                text = text,
                isRunning = isRunning,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer
            )
        }

        else -> {
            val images = listOf("image/png", "image/jpeg")
                .filter { !output.data[it].isNullOrBlank() }
            if (images.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    images.forEach { mime ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Base64Image(
                                base64 = output.data.getValue(mime),
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                }
            } else {
                val plain = output.data["text/plain"]?.takeIf { it.isNotBlank() }
                val jsonText = output.data["application/json"]?.takeIf { it.isNotBlank() }
                val markdownText = output.data["text/markdown"]?.takeIf { it.isNotBlank() }
                val html = output.data["text/html"]?.takeIf { it.isNotBlank() }
                when {
                    plain != null -> OutputPlainText(plain, isRunning)
                    jsonText != null -> OutputPlainText(jsonText, isRunning)
                    markdownText != null -> OutputPlainText(markdownText, isRunning)
                    html != null -> Text(
                        text = "[Output HTML tidak dirender di aplikasi.]",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else -> Text(
                        text = "[Output tidak didukung: ${output.data.keys.joinToString()}]",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun OutputPlainText(text: String, isRunning: Boolean) {
    TerminalOutputBox(text = text, isRunning = isRunning)
}

private val OUTPUT_MAX_HEIGHT = 140.dp

/**
 * Kotak output terminal ringkas yang dapat di-scroll tanpa batas karakter.
 * Teks lengkap tetap ditampilkan (tanpa batas 20.000 karakter) dan output yang
 * sedang berjalan mengikuti bagian bawah selama pengguna tidak menggulir ke atas.
 */
@Composable
private fun TerminalOutputBox(
    text: String,
    isRunning: Boolean,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurface
) {
    val normalized = remember(text) { normalizeTerminalText(text) }
    val scrollState = rememberScrollState()
    var stickToBottom by remember { mutableStateOf(true) }

    LaunchedEffect(scrollState) {
        snapshotFlow { scrollState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) {
                stickToBottom = !scrollState.canScrollForward
            }
        }
    }
    LaunchedEffect(normalized, isRunning) {
        if (isRunning && stickToBottom && !scrollState.isScrollInProgress) {
            withFrameNanos { }
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = OUTPUT_MAX_HEIGHT)
                .verticalScroll(scrollState)
                .padding(10.dp)
        ) {
            SelectionContainer {
                Text(
                    text = normalized.ifEmpty { " " },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = contentColor
                )
            }
        }
    }
}

private val ANSI_REGEX = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

/**
 * Membuang kode ANSI dan meruntuhkan progress bar berbasis `\r` (tqdm/pip)
 * menjadi segmen terakhir yang terlihat, persis seperti tampilan terminal.
 */
private fun normalizeTerminalText(text: String): String {
    val plain = ANSI_REGEX.replace(text, "")
    if ('\r' !in plain) return plain
    return plain.split('\n').joinToString("\n") { line ->
        if ('\r' !in line) {
            line
        } else {
            line.split('\r').lastOrNull { it.isNotEmpty() } ?: ""
        }
    }
}
