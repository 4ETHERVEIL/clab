package com.colabpribadi.app.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("colab_settings", Context.MODE_PRIVATE)

    private val _useForegroundService = MutableStateFlow(prefs.getBoolean(KEY_USE_FGS, true))
    val useForegroundService: StateFlow<Boolean> = _useForegroundService.asStateFlow()

    fun setUseForegroundService(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_FGS, enabled).apply()
        _useForegroundService.value = enabled
    }

    companion object {
        private const val KEY_USE_FGS = "use_foreground_service"
    }
}
