package com.colabpribadi.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CodeScreen(
    viewModel: AppViewModel,
    onGoRuntime: () -> Unit
) {
    val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
    val jobState by viewModel.jobState.collectAsStateWithLifecycle()
    val hasRuntime = runtimeState.selectedRuntimeName != null && runtimeState.activeConnection != null
    val notebookExecuting = viewModel.isNotebookExecuting
    val jobLogText = jobState.log.takeLast(20_000)
    val jobLogScroll = rememberScrollState()

    LaunchedEffect(jobLogText.length, jobLogScroll.maxValue, jobState.active) {
        jobLogScroll.scrollTo(jobLogScroll.maxValue)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!hasRuntime) {
            SectionCard {
                Text(
                    text = "Belum ada runtime yang terhubung",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Buat atau pilih runtime di tab Runtime terlebih dahulu. Setelah terhubung, Anda bisa menjalankan kode dan mengelola berkas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = onGoRuntime) {
                    Text("Buka tab Runtime")
                }
            }
        }

        // ------------------------------------------------------------------
        // Editor kode
        // ------------------------------------------------------------------
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Kode Python",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                runtimeState.selectedRuntimeName?.let { runtimeName ->
                    StatusPill(
                        text = if (runtimeState.activeConnection != null) "Runtime ${shortRuntimeName(runtimeName)}"
                        else "Runtime belum terhubung",
                        background = if (runtimeState.activeConnection != null) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.errorContainer,
                        foreground = if (runtimeState.activeConnection != null) MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = viewModel.codeText,
                onValueChange = { viewModel.setCode(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(270.dp),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                ),
                placeholder = { Text("Tulis kode Python di sini...") },
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = { viewModel.insertSamplePlot() },
                    label = { Text("Contoh grafik") }
                )
                AssistChip(
                    onClick = { viewModel.insertSampleJob() },
                    label = { Text("Contoh job 24/7") }
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { viewModel.runCode() },
                    enabled = hasRuntime && !viewModel.isExecuting && !jobState.active && !notebookExecuting,
                    modifier = Modifier.weight(1f)
                ) {
                    if (viewModel.isExecuting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Berjalan...")
                    } else {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Jalankan")
                    }
                }
                OutlinedButton(
                    onClick = { viewModel.stopExecution() },
                    enabled = viewModel.isExecuting,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stop")
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.restartKernel() },
                    enabled = hasRuntime && !viewModel.isExecuting && !jobState.active && !notebookExecuting,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Restart kernel")
                }
                TextButton(
                    onClick = { viewModel.clearOutputs() },
                    enabled = !viewModel.isExecuting,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Bersihkan output")
                }
            }
        }

        // ------------------------------------------------------------------
        // Output eksekusi interaktif
        // ------------------------------------------------------------------
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Output",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (viewModel.isExecuting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (viewModel.outputs.isEmpty()) {
                Text(
                    text = if (viewModel.isExecuting) "Menunggu output dari kernel..."
                    else "Belum ada output. Tekan Jalankan untuk mengeksekusi kode secara interaktif; grafik matplotlib akan tampil sebagai gambar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    viewModel.outputs.forEach { block ->
                        when (block) {
                            is OutputBlock.Text -> OutputTextBlock(block)
                            is OutputBlock.Image -> Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Base64Image(
                                    base64 = block.base64,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }

                            is OutputBlock.Error -> Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = block.text,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }

                            is OutputBlock.Notice -> Text(
                                text = block.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------------
        // Job 24/7
        // ------------------------------------------------------------------
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Job 24/7 (best-effort)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                val jobPill = when {
                    jobState.active -> "Aktif"
                    jobState.exitCode == 0 -> "Selesai"
                    jobState.exitCode != null -> "Gagal"
                    else -> "Siap"
                }
                StatusPill(
                    text = jobPill,
                    background = when {
                        jobState.active -> MaterialTheme.colorScheme.primaryContainer
                        jobState.exitCode == 0 -> MaterialTheme.colorScheme.secondaryContainer
                        jobState.exitCode != null -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    foreground = when {
                        jobState.active -> MaterialTheme.colorScheme.onPrimaryContainer
                        jobState.exitCode == 0 -> MaterialTheme.colorScheme.onSecondaryContainer
                        jobState.exitCode != null -> MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = jobState.status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            jobState.resumedCount.takeIf { it > 0 }?.let {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Auto-resume terjadi $it kali dalam job ini.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            jobState.lastBackupAt?.let { ts ->
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Backup checkpoint terakhir: ${formatClock(ts)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { viewModel.startJob() },
                    enabled = hasRuntime && !viewModel.isExecuting && !jobState.active && !notebookExecuting && viewModel.codeText.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Mulai Job")
                }
                OutlinedButton(
                    onClick = { viewModel.stopJob() },
                    enabled = jobState.active,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Hentikan Job")
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Auto-resume: ${if (jobState.autoResume) "aktif" else "nonaktif"} • checkpoint: /content/${displayCheckpoint(jobState.checkpointPath)} • atur di tab Pengaturan",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (jobState.active || jobState.log.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF0A0D12),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                ) {
                    SelectionContainer {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp)
                        ) {
                            Text(
                                text = jobLogText.ifEmpty { "Menunggu log dari runtime..." },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(jobLogScroll),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = Color(0xFFD7DEE8)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Job dijalankan sebagai proses detached di kernel Colab. Log diambil dari /content/.colabpribadi/job.log; " +
                    "output grafik tidak tersedia dalam mode ini. Jika runtime dihentikan Colab, aplikasi membuat runtime baru, " +
                    "memulihkan checkpoint, lalu menjalankan ulang skrip.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        InfoBanner(
            text = "24/7 di sini bersifat best-effort. Google Colab dapat menghentikan runtime idle (~90 menit) dan membatasi masa hidup " +
                "runtime (sekitar 12 jam untuk Free, 24 jam untuk Pro). Aplikasi tidak memalsukan aktivitas untuk menembus batas tersebut."
        )

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun OutputTextBlock(block: OutputBlock.Text) {
    val textColor = if (block.stream == "stderr") MaterialTheme.colorScheme.error
    else MaterialTheme.colorScheme.onSurface
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        SelectionContainer {
            Text(
                text = block.text,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = textColor
            )
        }
    }
}

private fun displayCheckpoint(raw: String): String {
    var p = raw.trim().trimStart('/').trimEnd('/')
    if (p == "content") return ".colabpribadi/checkpoint"
    if (p.startsWith("content/")) p = p.removePrefix("content/")
    return p.ifEmpty { ".colabpribadi/checkpoint" }
}

private fun formatClock(timestamp: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestamp))
