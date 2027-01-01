package com.colabpribadi.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.colabpribadi.app.ColabApp
import com.colabpribadi.app.MainActivity
import com.colabpribadi.app.R
import com.colabpribadi.app.runtime.ForegroundServiceController

/**
 * Foreground service bertipe specialUse yang menjaga proses aplikasi tetap hidup saat
 * eksekusi kode atau job 24/7 berjalan di latar belakang. Notifikasi menampilkan status
 * terbaru dari JobManager / ViewModel.
 */
class ColabForegroundService : Service() {

    private var currentTitle: String = "Colab Pribadi aktif"
    private var currentText: String = "Menjalankan aktivitas di latar belakang"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            intent.getStringExtra(ForegroundServiceController.EXTRA_TITLE)?.let { currentTitle = it }
            intent.getStringExtra(ForegroundServiceController.EXTRA_TEXT)?.let { currentText = it }
            // Wajib segera memanggil startForeground setelah startForegroundService().
            startForeground(NOTIFICATION_ID, buildNotification())
        } else {
            // Sistem me-restart service sticky setelah proses aplikasi dimatikan.
            val container = (application as ColabApp).container
            if (!container.jobManager.hasResumableJob()) {
                stopSelf()
                return START_NOT_STICKY
            }
            currentTitle = "Job 24/7 Colab"
            currentText = container.jobManager.state.value.status
            // Panggil startForeground lebih dulu agar memenuhi batas waktu sistem.
            startForeground(NOTIFICATION_ID, buildNotification())
            container.jobManager.onServiceRestarted()
        }
        return START_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.notification_channel_description)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_colab)
            .setContentTitle(currentTitle)
            .setContentText(currentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(currentText))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "colab_activity"
        const val NOTIFICATION_ID = 1001
    }
}
