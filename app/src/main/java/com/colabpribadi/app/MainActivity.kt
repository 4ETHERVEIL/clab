package com.colabpribadi.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.colabpribadi.app.ui.AppRoot
import com.colabpribadi.app.ui.AppViewModel
import com.colabpribadi.app.ui.theme.ColabPribadiTheme
import com.colabpribadi.app.util.toUserMessage

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels()

    private val authReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                ACTION_AUTH_RESPONSE -> {
                    bringAppToFront()
                    viewModel.handleAuthIntent(intent)
                }

                ACTION_AUTH_CANCEL -> {
                    bringAppToFront()
                    viewModel.handleAuthCancel(intent)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        val filter = IntentFilter().apply {
            addAction(ACTION_AUTH_RESPONSE)
            addAction(ACTION_AUTH_CANCEL)
        }
        ContextCompat.registerReceiver(
            this,
            authReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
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

    override fun onDestroy() {
        runCatching { unregisterReceiver(authReceiver) }
        super.onDestroy()
    }

    private fun startLogin() {
        viewModel.onAuthStarted()
        try {
            val service = viewModel.authorizationService
            val completeIntent = authPendingIntent(ACTION_AUTH_RESPONSE, REQUEST_CODE_AUTH_RESPONSE)
            val cancelIntent = authPendingIntent(ACTION_AUTH_CANCEL, REQUEST_CODE_AUTH_CANCEL)
            val request = viewModel.createAuthorizationRequest()
            val customTabsIntent = service
                .createCustomTabsIntentBuilder(Uri.parse(viewModel.redirectUri))
                .build()
            service.performAuthorizationRequest(request, completeIntent, cancelIntent, customTabsIntent)
        } catch (t: Throwable) {
            viewModel.onAuthLaunchFailed(t.toUserMessage())
        }
    }

    private fun authPendingIntent(action: String, requestCode: Int): android.app.PendingIntent {
        val intent = Intent(action).setPackage(packageName)
        return android.app.PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE
        )
    }

    private fun bringAppToFront() {
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            startActivity(intent)
        } catch (_: Throwable) {
            // Aktivitas sudah di depan; abaikan.
        }
    }

    companion object {
        const val ACTION_AUTH_RESPONSE = "com.colabpribadi.app.AUTH_RESPONSE"
        const val ACTION_AUTH_CANCEL = "com.colabpribadi.app.AUTH_CANCEL"
        private const val REQUEST_CODE_AUTH_RESPONSE = 1001
        private const val REQUEST_CODE_AUTH_CANCEL = 1002
    }
}
