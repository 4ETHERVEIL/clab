package com.colabpribadi.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private data class MainTab(val label: String, val icon: ImageVector)

private val TABS = listOf(
    MainTab("Runtime", Icons.Default.Memory),
    MainTab("Kode", Icons.Default.Code),
    MainTab("Notebook", Icons.AutoMirrored.Filled.MenuBook),
    MainTab("File", Icons.Default.Folder),
    MainTab("Pengaturan", Icons.Default.Settings)
)

@Composable
fun AppRoot(viewModel: AppViewModel, onLogin: () -> Unit) {
    val auth by viewModel.authState.collectAsStateWithLifecycle()
    if (auth?.isAuthorized == true) {
        MainScaffold(viewModel)
    } else {
        LoginScreen(viewModel = viewModel, onLogin = onLogin)
    }
}

@Composable
private fun MainScaffold(viewModel: AppViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Ditolak pun job tetap berjalan; notifikasi hanya tidak tampil. */ }

    // Minta izin notifikasi sekali setelah login (Android 13+), untuk notifikasi foreground service.
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val prefs = context.getSharedPreferences("colab_ui", Context.MODE_PRIVATE)
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted && !prefs.getBoolean("notif_asked", false)) {
                prefs.edit().putBoolean("notif_asked", true).apply()
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                TABS.forEachIndexed { index, item ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(item.icon, contentDescription = item.label) },
                        label = { Text(item.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (tab) {
                0 -> RuntimeScreen(
                    viewModel = viewModel,
                    onGoCode = { tab = 1 },
                    onGoFiles = { tab = 3 }
                )

                1 -> CodeScreen(
                    viewModel = viewModel,
                    onGoRuntime = { tab = 0 }
                )

                2 -> NotebookScreen(
                    viewModel = viewModel,
                    onGoRuntime = { tab = 0 }
                )

                3 -> FilesScreen(
                    viewModel = viewModel,
                    onGoRuntime = { tab = 0 },
                    onOpenNotebook = { tab = 2 }
                )

                else -> SettingsScreen(viewModel = viewModel)
            }
        }
    }
}
