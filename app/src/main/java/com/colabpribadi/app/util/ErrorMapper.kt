package com.colabpribadi.app.util

import com.colabpribadi.app.api.ColabApiException
import com.colabpribadi.app.auth.AuthException
import com.colabpribadi.app.runtime.ContentException
import com.colabpribadi.app.runtime.JupyterException
import com.colabpribadi.app.runtime.RuntimeUnavailableException
import java.io.IOException

/**
 * Mengubah exception teknis menjadi pesan berbahasa Indonesia yang bisa ditampilkan di UI.
 */
fun Throwable.toUserMessage(): String = when (this) {
    is AuthException -> message?.takeIf { it.isNotBlank() } ?: "Sesi login bermasalah. Silakan login ulang."
    is ColabApiException -> when {
        isAuth || httpCode == 401 -> {
            "Sesi login Google tidak valid atau kedaluwarsa. Keluar lalu masuk lagi di tab Pengaturan."
        }
        isNotFound -> {
            "Runtime tidak ditemukan. Kemungkinan sudah dihentikan otomatis oleh Colab atau dihapus. Muat ulang tab Runtime."
        }
        rpcCode == 7 || httpCode == 403 -> {
            "Akses ditolak Google Colab. Pastikan Colab API sudah diaktifkan di Google Cloud, scope colaboratory disetujui, " +
                "dan akun Anda sudah pernah membuka colab.research.google.com. Detail: $message"
        }
        rpcCode == 9 -> {
            "Permintaan tidak dapat diproses. Biasanya karena runtime tidak eligible untuk akun Anda, kuota habis, " +
                "atau masih ada runtime aktif lain. Detail: $message"
        }
        rpcCode == 8 || httpCode == 429 -> {
            "Terlalu banyak permintaan ke Google Colab (rate limit). Tunggu sebentar lalu coba lagi. Detail: $message"
        }
        isDeadlineExceeded -> {
            "Waktu permintaan habis. Coba lagi. Detail: $message"
        }
        httpCode == 0 -> message
        else -> "Google Colab mengembalikan error (HTTP $httpCode" +
            (rpcStatus?.let { "/$it" } ?: "") + "): $message"
    }
    is RuntimeUnavailableException -> message?.takeIf { it.isNotBlank() } ?: "Runtime tidak tersedia."
    is ContentException -> message
    is JupyterException -> message
    is IOException -> "Tidak dapat terhubung ke server. Periksa koneksi internet Anda."
    else -> message?.takeIf { it.isNotBlank() } ?: "Terjadi kesalahan tidak terduga."
}
