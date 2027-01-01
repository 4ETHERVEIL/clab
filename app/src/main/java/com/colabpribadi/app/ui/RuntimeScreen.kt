package com.colabpribadi.app.ui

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colabpribadi.app.api.Runtime
import com.colabpribadi.app.api.RuntimeSpec
import com.colabpribadi.app.api.Subscription

private fun tierLabel(subscription: Subscription?): String = when (val tier = subscription?.tier) {
    "SUBSCRIPTION_TIER_PRO" -> "Colab Pro"
    "SUBSCRIPTION_TIER_PRO_PLUS" -> "Colab Pro+"
    "SUBSCRIPTION_TIER_FREE" -> "Colab Free"
    null, "" -> "Belum diketahui"
    else -> tier
}

private fun specSortKey(spec: RuntimeSpec): Int = when (spec.key.variant) {
    "VARIANT_CPU" -> 0
    "VARIANT_GPU" -> 1
    "VARIANT_TPU" -> 2
    else -> 3
}

@Composable
fun RuntimeScreen(
    viewModel: AppViewModel,
    onGoCode: () -> Unit,
    onGoFiles: () -> Unit
) {
    val state by viewModel.runtimeState.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<Runtime?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // ------------------------------------------------------------------
        // Langganan
        // ------------------------------------------------------------------
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Langganan Google Colab",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = tierLabel(state.subscription),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(
                    onClick = { viewModel.refreshRuntimes() },
                    enabled = !state.loading
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Muat ulang")
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Tier akun menentukan runtime apa yang tersedia. Pembuatan runtime tetap mengikuti kuota dan kebijakan resmi Google Colab.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.loading) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        state.busyAction?.let { action ->
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(text = action, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        state.error?.let { error ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                InfoBanner(text = error, isError = true)
                TextButton(onClick = { viewModel.clearRuntimeError() }) {
                    Text("Tutup pesan")
                }
            }
        }

        // ------------------------------------------------------------------
        // Runtime milik akun
        // ------------------------------------------------------------------
        Text(
            text = "Runtime Anda",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (state.runtimes.isEmpty() && !state.loading) {
            SectionCard {
                Text(
                    text = "Belum ada runtime. Pilih salah satu spesifikasi yang tersedia di bawah untuk membuat runtime pertama Anda.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        state.runtimes.forEach { runtime ->
            val isSelected = state.selectedRuntimeName == runtime.name
            val connected = isSelected && state.activeConnection != null
            SectionCard {
                Row(verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Runtime ${shortRuntimeName(runtime.name)}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Spesifikasi: ${runtime.runtimeSpec?.label() ?: "tidak diketahui"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    when {
                        connected -> StatusPill(
                            text = "Terhubung",
                            background = MaterialTheme.colorScheme.secondaryContainer,
                            foreground = MaterialTheme.colorScheme.onSecondaryContainer
                        )

                        isSelected -> StatusPill(
                            text = "Belum terhubung",
                            background = MaterialTheme.colorScheme.errorContainer,
                            foreground = MaterialTheme.colorScheme.onErrorContainer
                        )

                        else -> StatusPill(
                            text = "Tidak dipilih",
                            background = MaterialTheme.colorScheme.surfaceVariant,
                            foreground = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.selectRuntime(runtime.name) },
                        enabled = state.busyAction == null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isSelected) "Hubungkan ulang" else "Pilih & hubungkan")
                    }
                    TextButton(
                        onClick = { pendingDelete = runtime },
                        enabled = state.busyAction == null
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Hapus", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (connected) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onGoCode) { Text("Buka tab Kode") }
                        TextButton(onClick = onGoFiles) { Text("Buka tab Berkas") }
                    }
                }
            }
        }

        // ------------------------------------------------------------------
        // Buat runtime
        // ------------------------------------------------------------------
        Text(
            text = "Buat runtime baru",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        val sortedSpecs = remember(state.specs) {
            state.specs.sortedWith(
                compareBy<RuntimeSpec> { if (it.eligible) 0 else 1 }
                    .thenBy { specSortKey(it) }
                    .thenBy { it.key.accelerator }
                    .thenBy { it.key.shape }
            )
        }
        SectionCard {
            if (sortedSpecs.isEmpty()) {
                Text(
                    text = "Daftar spesifikasi runtime belum tersedia. Tekan tombol muat ulang di kartu langganan.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    sortedSpecs.forEachIndexed { index, spec ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = spec.key.label(),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = if (spec.eligible) "Tersedia untuk akun Anda (kuota bisa terbatas)"
                                    else "Tidak tersedia untuk akun / tier ini",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (spec.eligible) MaterialTheme.colorScheme.secondary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = { viewModel.createRuntime(spec) },
                                enabled = spec.eligible && state.busyAction == null && !state.loading
                            ) {
                                Text("Buat")
                            }
                        }
                        if (index != sortedSpecs.lastIndex) {
                            Spacer(Modifier.height(2.dp))
                        }
                    }
                }
            }
        }

        InfoBanner(
            text = "Runtime dibuat lewat Google Colab API resmi dan muncul di akun Colab Anda. " +
                "Di tier gratis biasanya hanya boleh ada satu runtime aktif. Runtime tetap hidup selama ada eksekusi di kernel, " +
                "tetapi Colab dapat menghentikannya otomatis saat idle (sekitar 90 menit) atau mencapai batas masa hidup. " +
                "Label \"Tersedia\" hanya menunjukkan spesifikasi diizinkan untuk akun Anda; kuota waktu GPU/TPU tetap " +
                "dibatasi Google Colab dan bisa habis walaupun runtime belum dibuat."
        )

        Spacer(Modifier.height(8.dp))
    }

    pendingDelete?.let { runtime ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Hapus runtime?") },
            text = {
                Text(
                    "Runtime ${shortRuntimeName(runtime.name)} akan dihentikan dan dihapus. " +
                        "Kode, berkas di /content, dan job yang berjalan di runtime tersebut akan hilang."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = runtime
                        pendingDelete = null
                        viewModel.deleteRuntime(target.name)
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
}
