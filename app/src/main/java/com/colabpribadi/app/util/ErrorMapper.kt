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
        isQuotaExceeded() -> {
            val resource = quotaResourceLabel()
            "Kuota waktu pemakaian ${resource ?: "runtime"} untuk akun Google Anda sedang habis. " +
                "Ini batas dari Google Colab, bukan kesalahan aplikasi. Gunakan runtime CPU Standar untuk sementara, " +
                "tunggu kuota direset otomatis oleh Colab, atau pertimbangkan langganan Colab Pro. Detail: $message"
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

private fun ColabApiException.isQuotaExceeded(): Boolean {
    val detail = message
    return detail.contains("usage-time quota exceeded", ignoreCase = true) ||
        detail.contains("usage quota exhausted", ignoreCase = true)
}

/** Menyimpulkan jenis resource dari detail pool Colab, misalnya `pool=GPU/T4/STANDARD` menjadi "GPU T4". */
private fun ColabApiException.quotaResourceLabel(): String? {
    val pool = Regex("pool=([^\\s)]+)").find(message)?.groupValues?.getOrNull(1) ?: return null
    return when {
        pool.startsWith("GPU/T4") -> "GPU T4"
        pool.startsWith("GPU/") -> "GPU"
        pool.startsWith("TPU/") -> "TPU"
        pool.startsWith("CPU/") -> "CPU"
        else -> null
    }
}
