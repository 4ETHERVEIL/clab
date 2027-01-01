package com.colabpribadi.app

import android.content.Context
import com.colabpribadi.app.api.ColabApi
import com.colabpribadi.app.auth.AuthRepository
import com.colabpribadi.app.runtime.ContentsClient
import com.colabpribadi.app.runtime.ForegroundServiceController
import com.colabpribadi.app.runtime.JobManager
import com.colabpribadi.app.runtime.JupyterClient
import com.colabpribadi.app.runtime.RuntimeManager
import com.colabpribadi.app.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Wadah dependensi manual (tanpa framework DI) yang hidup selama proses aplikasi.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val authRepository = AuthRepository(appContext)
    val settingsStore = SettingsStore(appContext)

    private val runtimePrefs = appContext.getSharedPreferences("colab_runtime", Context.MODE_PRIVATE)

    val runtimeManager = RuntimeManager(
        api = ColabApi(httpClient, json, authRepository),
        auth = authRepository,
        json = json,
        prefs = runtimePrefs,
        scope = appScope
    )

    val foregroundServiceController = ForegroundServiceController(appContext)

    val jobManager = JobManager(
        context = appContext,
        http = httpClient,
        json = json,
        runtimeManager = runtimeManager,
        settings = settingsStore,
        fgs = foregroundServiceController,
        scope = appScope
    )

    // Klien untuk runtime terpilih (dipakai tab Kode & Berkas).
    val jupyterClient = JupyterClient(httpClient, json) { force ->
        runtimeManager.connection(force)
    }
    val contentsClient = ContentsClient(httpClient, json) { force ->
        runtimeManager.connection(force)
    }

    init {
        runtimeManager.onRuntimeWillDelete = { name ->
            jobManager.onRuntimeDeleted(name)
        }
        if (authRepository.isLoggedIn) {
            appScope.launch { runtimeManager.refreshAll() }
        }
    }
}
