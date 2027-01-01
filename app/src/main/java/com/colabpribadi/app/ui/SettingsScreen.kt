package com.colabpribadi.app.ui

import android.widget.Toast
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
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colabpribadi.app.BuildConfig

@Composable
fun SettingsScreen(viewModel: AppViewModel) {
    val jobState by viewModel.jobState.collectAsStateWithLifecycle()
    val useFgs by viewModel.useFgs.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    var showLogoutConfirm by remember { mutableStateOf(false) }
    var checkpointInput by remember { mutableStateOf(jobState.checkpointPath) }
    val settingsMessage = viewModel.settingsMessage

    LaunchedEffect(jobState.checkpointPath) {
        checkpointInput = jobState.checkpointPath
    }
    LaunchedEffect(Unit) {
        viewModel.clearSettingsMessage()
    }

    val copyText: (String) -> Unit = { text ->
        clipboard.setText(AnnotatedString(text))
        Toast.makeText(context, "Disalin ke clipboard", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // ------------------------------------------------------------------
        // Akun
        // ------------------------------------------------------------------
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.AccountCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = viewModel.accountName(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    viewModel.accountEmail()?.let { email ->
                        Text(
                            text = email,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                StatusPill(
                    text = "Masuk",
                    background = MaterialTheme.colorScheme.secondaryContainer,
                    foreground = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { showLogoutConfirm = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Logout,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("Keluar dari akun")
            }
        }

        // ------------------------------------------------------------------
        // Latar belakang & notifikasi
        // ------------------------------------------------------------------
        SectionCard {
            Text(
                text = "Eksekusi di latar belakang",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                title = "Foreground service",
                description = "Menampilkan notifikasi status dan menjaga proses aplikasi tetap hidup saat kode interaktif " +
                    "atau job 24/7 berjalan. Di Android 13+, izinkan notifikasi agar status terlihat.",
                checked = useFgs,
                enabled = true,
                onCheckedChange = { viewModel.setUseForegroundService(it) }
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Jika dimatikan, eksekusi tetap berjalan selama proses aplikasi tidak dibunuh sistem. " +
                    "Job detached di Colab bisa terus berjalan, tetapi pemantauan log dan auto-resume berhenti " +
                    "sampai aplikasi dibuka kembali.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ------------------------------------------------------------------
        // Job 24/7
        // ------------------------------------------------------------------
        SectionCard {
            Text(
                text = "Job 24/7 & auto-resume",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))
            SwitchRow(
                title = "Auto-resume",
                description = "Jika runtime dihentikan Colab atau kernel mati, buat runtime baru dengan spesifikasi yang sama, " +
                    "pulihkan checkpoint, lalu jalankan ulang skrip.",
                checked = jobState.autoResume,
                enabled = !jobState.active,
                onCheckedChange = { viewModel.setAutoResume(it) }
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = checkpointInput,
                onValueChange = {
                    checkpointInput = it
                    viewModel.clearSettingsMessage()
                },
                enabled = !jobState.active,
                singleLine = true,
                label = { Text("Path checkpoint di runtime") },
                supportingText = {
                    Text("Relatif terhadap /content. Contoh: .colabpribadi/checkpoint atau models/ckpt.json")
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (jobState.active) "Hentikan job untuk mengubah pengaturan ini."
                    else "File ini dicadangkan otomatis ke perangkat dan diunggah kembali saat auto-resume.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { viewModel.saveCheckpointPath(checkpointInput) },
                    enabled = !jobState.active &&
                        checkpointInput.trim().isNotEmpty() &&
                        checkpointInput.trim() != jobState.checkpointPath
                ) {
                    Text("Simpan")
                }
            }
            settingsMessage?.let { message ->
                Spacer(Modifier.height(8.dp))
                InfoBanner(
                    text = message,
                    isError = viewModel.settingsMessageIsError
                )
            }
        }

        // ------------------------------------------------------------------
        // Penjelasan 24/7
        // ------------------------------------------------------------------
        SectionCard {
            Text(
                text = "Cara kerja & batasan 24/7",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            Bullet("Skrip job diunggah ke /content/.colabpribadi/job.py dan dijalankan detached di kernel Colab. " +
                "Aplikasi tidak perlu menjaga WebSocket tetap terbuka; log dibaca dari /content/.colabpribadi/job.log.")
            Bullet("Checkpoint adalah file biasa di /content milik Anda. Simpan progres secara atomik (tulis file sementara lalu os.replace) " +
                "agar tidak rusak bila runtime tiba-tiba berhenti.")
            Bullet("Google Colab dapat menghentikan runtime yang idle (sekitar 90 menit) dan membatasi masa hidup runtime " +
                "(sekitar 12 jam di tier Free, 24 jam di tier Pro). Aplikasi tidak memalsukan aktivitas untuk menembus batas tersebut.")
            Bullet("Saat runtime hilang, auto-resume membuat runtime baru sesuai kuota, memulihkan checkpoint terakhir, lalu menjalankan ulang skrip dari awal. " +
                "Skrip Anda harus membaca checkpoint agar melanjutkan pekerjaan, bukan mengulang dari nol.")
            Bullet("Foreground service meningkatkan peluang proses aplikasi tetap hidup, tetapi tetap bisa dihentikan sistem " +
                "(misalnya oleh penghemat baterai merek tertentu). Nonaktifkan optimasi baterai untuk aplikasi ini bila perlu.")
            Bullet("Untuk kebutuhan 24/7 yang sesungguhnya, gunakan server/VM berbayar (Compute Engine, Cloud Run, atau sejenisnya). " +
                "Mode ini adalah upaya terbaik di dalam batas layanan Colab.")
        }

        // ------------------------------------------------------------------
        // OAuth
        // ------------------------------------------------------------------
        SectionCard {
            Text(
                text = "Konfigurasi OAuth",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Nilai berikut dibaca dari gradle.properties saat build (COLAB_CLIENT_ID). " +
                    "Tidak dapat diubah dari dalam aplikasi.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    LabeledValue(
                        label = "Client ID",
                        value = viewModel.clientId.ifBlank { "(belum diisi)" }
                    )
                }
                IconButton(
                    onClick = { copyText(viewModel.clientId) },
                    enabled = viewModel.clientId.isNotBlank()
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Salin Client ID")
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    LabeledValue(
                        label = "Redirect URI",
                        value = viewModel.redirectUri
                    )
                }
                IconButton(onClick = { copyText(viewModel.redirectUri) }) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Salin Redirect URI")
                }
            }
            Spacer(Modifier.height(8.dp))
            InfoBanner(
                text = "Jika OAuth consent screen masih berstatus Testing, Google membatasi refresh token 7 hari. " +
                    "Setelah 7 hari atau jika muncul pesan sesi tidak valid, keluar lalu masuk lagi. " +
                    "Untuk pemakaian jangka panjang, publikasikan consent screen ke Production atau gunakan mode Internal."
            )
        }

        // ------------------------------------------------------------------
        // Tentang
        // ------------------------------------------------------------------
        SectionCard {
            Text(
                text = "Tentang aplikasi",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Colab Pribadi versi ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Aplikasi tidak resmi yang terhubung ke Google Colab memakai Colab API resmi (colaboratory.googleapis.com) " +
                    "dan Jupyter runtime proxy dengan token OAuth milik Anda. Patuhi Terms of Service Google Colab.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(8.dp))
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            title = { Text("Keluar dari akun?") },
            text = {
                Text(
                    "Job 24/7 yang sedang berjalan akan dihentikan. Token login dihapus dari perangkat ini, " +
                        "tetapi runtime dan berkas di akun Colab Anda tidak dihapus."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutConfirm = false
                        viewModel.logout()
                    }
                ) {
                    Text("Keluar", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirm = false }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}
