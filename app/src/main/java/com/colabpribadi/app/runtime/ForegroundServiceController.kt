package com.colabpribadi.app.runtime

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.colabpribadi.app.service.ColabForegroundService

/** Pembungkus sederhana untuk memulai/memperbarui/menghentikan foreground service. */
class ForegroundServiceController(private val context: Context) {

    fun startOrUpdate(title: String, text: String) {
        val intent = Intent(context, ColabForegroundService::class.java)
            .setAction(ACTION_UPDATE)
            .putExtra(EXTRA_TITLE, title)
            .putExtra(EXTRA_TEXT, text)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (_: Throwable) {
            // Foreground service bisa ditolak sistem pada kondisi tertentu (mis. pembatasan background).
            // Job tetap berjalan selama proses aplikasi hidup.
        }
    }

    fun stop() {
        try {
            context.stopService(Intent(context, ColabForegroundService::class.java))
        } catch (_: Throwable) {
            // abaikan
        }
    }

    companion object {
        const val ACTION_UPDATE = "com.colabpribadi.app.action.UPDATE_FOREGROUND"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_TEXT = "extra_text"
    }
}
