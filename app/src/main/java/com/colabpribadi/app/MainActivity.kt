package com.colabpribadi.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.colabpribadi.app.ui.AppRoot
import com.colabpribadi.app.ui.AppViewModel
import com.colabpribadi.app.ui.theme.ColabPribadiTheme
import com.colabpribadi.app.util.toUserMessage

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels()

    private val authLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            viewModel.handleAuthIntent(data)
        } else {
            viewModel.handleAuthCancel(data ?: Intent())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            ColabPribadiTheme {
                AppRoot(viewModel = viewModel, onLogin = ::startLogin)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.onAppForeground()
    }

    private fun startLogin() {
        viewModel.onAuthStarted()
        try {
            val service = viewModel.authorizationService
            val request = viewModel.createAuthorizationRequest()
            val customTabsIntent = service
                .createCustomTabsIntentBuilder(Uri.parse(viewModel.redirectUri))
                .build()
            val authIntent = service.getAuthorizationRequestIntent(request, customTabsIntent)
            authLauncher.launch(authIntent)
        } catch (t: Throwable) {
            viewModel.onAuthLaunchFailed(t.toUserMessage())
        }
    }
}
