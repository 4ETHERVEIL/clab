package com.colabpribadi.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun LoginScreen(viewModel: AppViewModel, onLogin: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top
        ) {
            Spacer(Modifier.height(24.dp))
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .padding(14.dp)
                        .size(40.dp)
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Colab Pribadi",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Tulis dan jalankan Python di Google Colab Anda sendiri, langsung dari ponsel.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))

            SectionCard {
                Text(
                    text = "Masuk dengan akun Google",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Aplikasi terhubung langsung ke Google Colab API memakai OAuth resmi dan Android OAuth Client milik Anda. " +
                        "Token akses disimpan hanya di perangkat ini.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                if (viewModel.isConfigured) {
                    LabeledValue("Client ID", viewModel.clientId)
                    Spacer(Modifier.height(10.dp))
                    LabeledValue("Redirect URI", viewModel.redirectUri)
                } else {
                    InfoBanner(
                        text = "COLAB_CLIENT_ID belum diisi di gradle.properties. Ikuti langkah di README.md, isi Client ID, lalu build ulang APK.",
                        isError = true
                    )
                }
                Spacer(Modifier.height(16.dp))
                viewModel.authError?.let { error ->
                    InfoBanner(text = error, isError = true)
                    Spacer(Modifier.height(12.dp))
                }
                Button(
                    onClick = onLogin,
                    enabled = viewModel.isConfigured && !viewModel.authBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    if (viewModel.authBusy) {
                        Text("Menyelesaikan login...")
                    } else {
                        Icon(Icons.Default.AccountCircle, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("Masuk dengan Google")
                    }
                }
                if (viewModel.authBusy) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        onClick = { viewModel.cancelAuthAttempt() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Batalkan proses login")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Browser akan terbuka untuk memilih akun dan menyetujui izin Colab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(16.dp))

            SectionCard {
                Text(
                    text = "Pastikan sebelum login",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(8.dp))
                Bullet("Google Colab API sudah diaktifkan di project Google Cloud Anda.")
                Bullet("OAuth consent screen memuat scope https://www.googleapis.com/auth/colaboratory, dan akun Anda terdaftar sebagai Test user (atau aplikasi sudah dipublikasikan ke Production).")
                Bullet("Android OAuth client memakai package com.colabpribadi.app dan SHA-1 signing key yang dipakai saat build.")
                Bullet("Opsi custom URI scheme diaktifkan untuk client tersebut (Google Cloud Console > Clients > Advanced Settings).")
                Bullet("Akun Anda sudah pernah membuka colab.research.google.com dan menyetujui Terms of Service Colab.")
            }

            if (viewModel.isConfigured) {
                Spacer(Modifier.height(16.dp))
                SectionCard {
                    Text(
                        text = "Catatan masa berlaku login",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Jika OAuth consent screen masih berstatus Testing, Google membatasi refresh token 7 hari. " +
                            "Untuk pemakaian jangka panjang, publikasikan consent screen ke Production (atau gunakan mode internal Workspace).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
