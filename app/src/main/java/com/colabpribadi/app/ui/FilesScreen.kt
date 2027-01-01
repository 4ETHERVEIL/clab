package com.colabpribadi.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colabpribadi.app.runtime.RemoteEntry

@Composable
fun FilesScreen(
    viewModel: AppViewModel,
    onGoRuntime: () -> Unit,
    onOpenNotebook: () -> Unit = {}
) {
    val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
    val files = viewModel.filesState
    val selectedRuntime = runtimeState.selectedRuntimeName
    val hasRuntime = selectedRuntime != null && runtimeState.activeConnection != null

    var showNewFolder by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<RemoteEntry?>(null) }
    var pendingNotebookOpen by remember { mutableStateOf<Pair<String, String>?>(null) }
    val uploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.uploadUri(uri)
    }

    val openInNotebook: (String, String) -> Unit = { path, name ->
        viewModel.dismissPreview()
        val nb = viewModel.notebookState
        if (nb.open && nb.dirty) {
            pendingNotebookOpen = path to name
        } else {
            viewModel.openNotebookFromPath(path, name)
            onOpenNotebook()
        }
    }

    LaunchedEffect(selectedRuntime, hasRuntime) {
        if (selectedRuntime == null) {
            viewModel.clearFilesForNoRuntime()
        } else if (hasRuntime) {
            viewModel.loadFiles("")
        }
    }

    if (!hasRuntime) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            SectionCard {
                Text(
                    text = "Belum ada runtime yang terhubung",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Berkas di /content dapat dijelajahi setelah runtime dibuat dan terhubung.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = onGoRuntime) { Text("Buka tab Runtime") }
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { viewModel.navigateUpFiles() },
                    enabled = files.currentDir.isNotEmpty()
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Folder induk")
                }
                Text(
                    text = "/content" + if (files.currentDir.isEmpty()) "" else "/${files.currentDir}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { viewModel.refreshFiles() },
                    enabled = !files.busy
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Muat ulang berkas")
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { showNewFolder = true },
                    enabled = !files.busy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Folder")
                }
                Button(
                    onClick = { uploadLauncher.launch(arrayOf("*/*")) },
                    enabled = !files.busy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Unggah")
                }
            }
            if (files.loading || files.busy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            files.message?.let { message ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.dismissFilesMessage() }) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Tutup pesan",
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        if (!files.loading && files.entries.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                Text(
                    text = "Folder ini kosong. Unggah berkas atau buat folder baru.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(files.entries, key = { it.path }) { entry ->
                    FileRow(
                        entry = entry,
                        enabled = !files.busy,
                        onOpen = { viewModel.openEntry(entry) },
                        onDownload = { viewModel.downloadEntry(entry) },
                        onDelete = { pendingDelete = entry }
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }

    if (showNewFolder) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            title = { Text("Folder baru") },
            text = {
                Column {
                    Text(
                        text = "Dibuat di /content/${files.currentDir}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = folderName,
                        onValueChange = { folderName = it },
                        singleLine = true,
                        label = { Text("Nama folder") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = folderName
                        showNewFolder = false
                        viewModel.makeFolder(name)
                    },
                    enabled = folderName.isNotBlank()
                ) { Text("Buat") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolder = false }) { Text("Batal") }
            }
        )
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(if (entry.isDirectory) "Hapus folder?" else "Hapus berkas?") },
            text = {
                Text(
                    if (entry.isDirectory) {
                        "Folder ${entry.name} beserta seluruh isinya akan dihapus permanen dari /content."
                    } else {
                        "Berkas ${entry.name} akan dihapus permanen dari /content."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = entry
                        pendingDelete = null
                        viewModel.deleteEntry(target)
                    }
                ) {
                    Text("Hapus", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Batal") }
            }
        )
    }

    files.preview?.let { preview ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissPreview() },
            title = {
                Text(
                    text = when (preview) {
                        is FilePreview.Text -> preview.name
                        is FilePreview.Image -> preview.name
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                when (preview) {
                    is FilePreview.Text -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        SelectionContainer {
                            Text(
                                text = preview.content.ifEmpty { "(berkas kosong)" },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }

                    is FilePreview.Image -> Column {
                        Image(
                            bitmap = preview.bitmap.asImageBitmap(),
                            contentDescription = "Pratinjau ${preview.name}",
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp),
                            contentScale = ContentScale.Fit
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (preview is FilePreview.Text &&
                        preview.name.endsWith(".ipynb", ignoreCase = true)
                    ) {
                        TextButton(onClick = { openInNotebook(preview.path, preview.name) }) {
                            Text("Buka di Notebook")
                        }
                    }
                    TextButton(onClick = { viewModel.dismissPreview() }) { Text("Tutup") }
                }
            }
        )
    }

    pendingNotebookOpen?.let { (path, name) ->
        AlertDialog(
            onDismissRequest = { pendingNotebookOpen = null },
            title = { Text("Buang perubahan notebook?") },
            text = {
                Text(
                    "Notebook \"${viewModel.notebookState.name}\" masih memiliki perubahan yang belum disimpan. " +
                        "Membuka \"$name\" akan membuang perubahan tersebut."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingNotebookOpen = null
                        viewModel.openNotebookFromPath(path, name)
                        onOpenNotebook()
                    }
                ) {
                    Text("Buang & Buka", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingNotebookOpen = null }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun FileRow(
    entry: RemoteEntry,
    enabled: Boolean,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    val subtitle = if (entry.isDirectory) {
        "Folder"
    } else {
        buildString {
            append(formatSize(entry.size))
            entry.mimeType?.takeIf { it.isNotBlank() }?.let { mime ->
                if (isNotEmpty()) append(" • ")
                append(mime)
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile,
                contentDescription = null,
                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!entry.isDirectory) {
                IconButton(onClick = onDownload, enabled = enabled) {
                    Icon(Icons.Default.Download, contentDescription = "Unduh ${entry.name}")
                }
            }
            IconButton(onClick = onDelete, enabled = enabled) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Hapus ${entry.name}",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
