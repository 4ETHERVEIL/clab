package com.colabpribadi.app.ui

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.colabpribadi.app.ColabApp
import com.colabpribadi.app.api.RuntimeSpec
import com.colabpribadi.app.runtime.ContentsClient
import com.colabpribadi.app.runtime.ExecEvent
import com.colabpribadi.app.runtime.JobManager
import com.colabpribadi.app.runtime.RemoteEntry
import com.colabpribadi.app.util.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthorizationException
import java.io.File

sealed interface OutputBlock {
    data class Text(val text: String, val stream: String) : OutputBlock
    data class Image(val base64: String, val mime: String) : OutputBlock
    data class Error(val text: String) : OutputBlock
    data class Notice(val text: String) : OutputBlock
}

sealed interface FilePreview {
    data class Text(val name: String, val content: String) : FilePreview
    data class Image(val name: String, val bitmap: Bitmap) : FilePreview
}

data class FilesUiState(
    val currentDir: String = "",
    val entries: List<RemoteEntry> = emptyList(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val preview: FilePreview? = null
)

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val app: Application = application
    private val container = (application as ColabApp).container

    val authState = container.authRepository.authState
    val runtimeState = container.runtimeManager.state
    val jobState = container.jobManager.state
    val useFgs = container.settingsStore.useForegroundService

    val isConfigured: Boolean get() = container.authRepository.isConfigured
    val clientId: String get() = container.authRepository.clientId
    val redirectUri: String get() = container.authRepository.redirectUri.toString()
    val authorizationService get() = container.authRepository.service

    fun accountName(): String = container.authRepository.accountName()
    fun accountEmail(): String? = container.authRepository.accountEmail()

    // ---------------------------------------------------------------------
    // Status login
    // ---------------------------------------------------------------------
    var authBusy by mutableStateOf(false)
        private set
    var authError by mutableStateOf<String?>(null)
        private set

    fun createAuthorizationRequest() = container.authRepository.createAuthorizationRequest()

    /** Dipanggil sebelum browser OAuth dibuka. */
    fun onAuthStarted() {
        authBusy = true
        authError = null
    }

    fun onAuthLaunchFailed(message: String) {
        authBusy = false
        authError = message
    }

    /** Dipanggil saat alur OAuth dibatalkan (tombol back di browser atau browser tidak tersedia). */
    fun handleAuthCancel(intent: Intent) {
        val ex = AuthorizationException.fromIntent(intent)
        authBusy = false
        authError = if (ex == null) {
            "Login dibatalkan."
        } else {
            val isGeneral = ex.type == AuthorizationException.TYPE_GENERAL_ERROR
            val userCanceled = AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW.code
            val programCanceled = AuthorizationException.GeneralErrors.PROGRAM_CANCELED_AUTH_FLOW.code
            when {
                isGeneral && ex.code == userCanceled -> "Login dibatalkan."
                isGeneral && ex.code == programCanceled ->
                    "Tidak ada browser yang dapat membuka halaman login Google. Pasang browser lalu coba lagi."
                ex.error == "access_denied" -> "Izin akses ditolak. Login dibatalkan."
                else -> ex.errorDescription?.takeIf { it.isNotBlank() }
                    ?: "Login dibatalkan (${ex.error ?: "tanpa keterangan"})."
            }
        }
    }

    fun handleAuthIntent(intent: Intent) {
        authBusy = true
        authError = null
        viewModelScope.launch {
            try {
                val result = container.authRepository.completeAuthorization(intent)
                if (result.isSuccess) {
                    authBusy = false
                    container.runtimeManager.refreshAll()
                } else {
                    authBusy = false
                    authError = result.exceptionOrNull()?.toUserMessage()
                        ?: "Login gagal. Silakan coba lagi."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                authBusy = false
                authError = t.toUserMessage()
            }
        }
    }

    /** Membatalkan indikator login yang macet agar pengguna bisa mencoba lagi. */
    fun cancelAuthAttempt() {
        authBusy = false
    }

    fun onAppForeground() {
        if (!container.authRepository.isLoggedIn) return
        container.jobManager.resumeIfNeeded()
        if (runtimeState.value.runtimes.isEmpty() && !runtimeState.value.loading) {
            viewModelScope.launch { container.runtimeManager.refreshAll() }
        }
    }

    fun logout() {
        container.jobManager.stopJob("Job dihentikan karena logout.")
        runId++
        executionJob?.cancel()
        executionJob = null
        isExecuting = false
        currentKernelId = null
        filesJob?.cancel()
        container.runtimeManager.onLoggedOut()
        container.authRepository.logout()
        container.foregroundServiceController.stop()
        outputs = emptyList()
        filesState = FilesUiState()
        authError = null
        authBusy = false
        clearSettingsMessage()
    }

    // ---------------------------------------------------------------------
    // Runtime
    // ---------------------------------------------------------------------
    fun refreshRuntimes() {
        viewModelScope.launch { container.runtimeManager.refreshAll() }
    }

    fun clearRuntimeError() = container.runtimeManager.clearError()

    fun createRuntime(spec: RuntimeSpec) {
        viewModelScope.launch {
            try {
                container.runtimeManager.createRuntime(spec.key)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Pesan error sudah diisi RuntimeManager ke state.error.
            }
        }
    }

    fun selectRuntime(name: String) {
        viewModelScope.launch {
            try {
                container.runtimeManager.selectRuntime(name)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // error sudah tercatat di state
            }
        }
    }

    fun deleteRuntime(name: String) {
        viewModelScope.launch {
            try {
                container.runtimeManager.deleteRuntime(name)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // error sudah tercatat di state
            }
        }
    }

    // ---------------------------------------------------------------------
    // Eksekusi kode interaktif
    // ---------------------------------------------------------------------
    var codeText by mutableStateOf(SAMPLE_PLOT_CODE)
    var outputs by mutableStateOf<List<OutputBlock>>(emptyList())
        private set
    var isExecuting by mutableStateOf(false)
        private set

    private var runId = 0
    private var executionJob: Job? = null
    private var currentKernelId: String? = null

    fun setCode(text: String) {
        codeText = text
    }

    fun insertSamplePlot() {
        codeText = SAMPLE_PLOT_CODE
    }

    fun insertSampleJob() {
        codeText = SAMPLE_JOB_CODE
    }

    fun clearOutputs() {
        if (!isExecuting) outputs = emptyList()
    }

    fun runCode() {
        if (isExecuting) return
        if (jobState.value.active) {
            outputs = listOf(OutputBlock.Notice("Job 24/7 sedang berjalan. Hentikan job terlebih dahulu sebelum menjalankan kode interaktif."))
            return
        }
        val runtime = runtimeState.value
        if (runtime.selectedRuntimeName == null || runtime.activeConnection == null) {
            outputs = listOf(OutputBlock.Notice("Belum ada runtime yang terhubung. Buka tab Runtime untuk membuat atau memilih runtime."))
            return
        }
        val code = codeText
        if (code.isBlank()) {
            outputs = listOf(OutputBlock.Notice("Kode masih kosong."))
            return
        }

        outputs = emptyList()
        isExecuting = true
        val myRun = ++runId
        if (container.settingsStore.useForegroundService.value) {
            container.foregroundServiceController.startOrUpdate("Menjalankan kode di Colab", "Menghubungkan ke kernel...")
        }
        executionJob?.cancel()
        executionJob = viewModelScope.launch {
            try {
                val kernelId = container.jupyterClient.ensureKernel()
                if (myRun == runId) {
                    currentKernelId = kernelId
                    if (container.settingsStore.useForegroundService.value) {
                        container.foregroundServiceController.startOrUpdate("Menjalankan kode di Colab", "Kode sedang dieksekusi...")
                    }
                    container.jupyterClient.execute(kernelId, code) { event ->
                        if (myRun == runId) handleExecEvent(event)
                    }
                }
            } catch (e: CancellationException) {
                if (myRun == runId) {
                    outputs = outputs + OutputBlock.Notice("[Eksekusi dibatalkan]")
                }
            } catch (e: Throwable) {
                if (myRun == runId) {
                    outputs = outputs + OutputBlock.Error("Gagal menjalankan kode: ${e.toUserMessage()}")
                }
            } finally {
                if (myRun == runId) {
                    isExecuting = false
                    currentKernelId = null
                    if (!jobState.value.active) {
                        container.foregroundServiceController.stop()
                    }
                }
            }
        }
    }

    fun stopExecution() {
        if (!isExecuting) return
        runId++
        val kernelId = currentKernelId
        currentKernelId = null
        executionJob?.cancel()
        executionJob = null
        isExecuting = false
        if (!jobState.value.active) container.foregroundServiceController.stop()
        outputs = outputs + OutputBlock.Notice("[Dihentikan oleh pengguna]")
        if (kernelId != null) {
            viewModelScope.launch {
                try {
                    container.jupyterClient.interruptKernel(kernelId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort.
                }
            }
        }
    }

    fun restartKernel() {
        if (isExecuting || jobState.value.active) return
        if (runtimeState.value.selectedRuntimeName == null || runtimeState.value.activeConnection == null) {
            outputs = outputs + OutputBlock.Notice("Belum ada runtime yang terhubung.")
            return
        }
        viewModelScope.launch {
            try {
                val kernelId = container.jupyterClient.ensureKernel()
                container.jupyterClient.restartKernel(kernelId)
                outputs = outputs + OutputBlock.Notice("[Kernel di-restart]")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                outputs = outputs + OutputBlock.Error("Gagal restart kernel: ${e.toUserMessage()}")
            }
        }
    }

    private fun handleExecEvent(event: ExecEvent) {
        when (event) {
            is ExecEvent.Stream -> appendStream(event.name, event.text)
            is ExecEvent.Display -> handleDisplay(event.data)
            is ExecEvent.Error -> {
                val tb = stripAnsi(event.traceback).trim()
                val text = tb.ifEmpty { "${event.ename}: ${event.evalue}" }
                outputs = outputs + OutputBlock.Error(text)
            }
            is ExecEvent.ClearOutput -> {
                if (!event.wait) outputs = emptyList()
            }
            is ExecEvent.Busy -> Unit
        }
    }

    private fun appendStream(name: String, text: String) {
        if (text.isEmpty()) return
        val current = outputs
        val last = current.lastOrNull()
        outputs = if (last is OutputBlock.Text && last.stream == name) {
            current.dropLast(1) + last.copy(text = last.text + text)
        } else {
            current + OutputBlock.Text(text, name)
        }
    }

    private fun handleDisplay(data: Map<String, String>) {
        val images = listOf("image/png", "image/jpeg").mapNotNull { mime ->
            data[mime]?.takeIf { it.isNotBlank() }?.let { OutputBlock.Image(it, mime) }
        }
        if (images.isNotEmpty()) {
            outputs = outputs + images
            return
        }
        val plain = data["text/plain"]?.takeIf { it.isNotBlank() }
        if (plain != null) {
            appendStream("result", plain)
            return
        }
        val jsonText = data["application/json"]?.takeIf { it.isNotBlank() }
        if (jsonText != null) {
            appendStream("result", jsonText + "\n")
            return
        }
        if (!data["text/html"].isNullOrBlank()) {
            outputs = outputs + OutputBlock.Notice("[Output HTML tidak dirender di aplikasi. Gunakan output teks/gambar.]")
        }
    }

    private fun stripAnsi(text: String): String = ANSI_REGEX.replace(text, "")

    // ---------------------------------------------------------------------
    // Job 24/7
    // ---------------------------------------------------------------------
    fun startJob() {
        if (isExecuting) return
        if (jobState.value.active) return
        val code = codeText
        if (code.isBlank()) {
            outputs = listOf(OutputBlock.Notice("Kode job masih kosong."))
            return
        }
        viewModelScope.launch {
            try {
                container.jobManager.startJob(code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                outputs = listOf(OutputBlock.Notice("Gagal memulai job: ${e.toUserMessage()}"))
            }
        }
    }

    fun stopJob() {
        container.jobManager.stopJob()
    }

    fun setAutoResume(enabled: Boolean) = container.jobManager.setAutoResume(enabled)

    fun setCheckpointPath(raw: String) = container.jobManager.setCheckpointPath(raw)

    // ---------------------------------------------------------------------
    // Berkas
    // ---------------------------------------------------------------------
    var filesState by mutableStateOf(FilesUiState())
        private set
    private var filesJob: Job? = null

    fun loadFiles(dir: String = filesState.currentDir) {
        if (runtimeState.value.selectedRuntimeName == null) {
            filesState = filesState.copy(currentDir = "", entries = emptyList(), loading = false)
            return
        }
        filesJob?.cancel()
        filesState = filesState.copy(currentDir = dir, loading = true, preview = null)
        filesJob = viewModelScope.launch {
            try {
                val entries = container.contentsClient.list(dir)
                filesState = filesState.copy(entries = entries, loading = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                filesState = filesState.copy(
                    loading = false,
                    entries = emptyList(),
                    message = "Gagal memuat berkas: ${e.toUserMessage()}"
                )
            }
        }
    }

    fun clearFilesForNoRuntime() {
        filesJob?.cancel()
        filesState = FilesUiState()
    }

    fun refreshFiles() = loadFiles(filesState.currentDir)

    fun navigateUpFiles() {
        val dir = filesState.currentDir
        if (dir.isEmpty()) return
        loadFiles(dir.substringBeforeLast('/', ""))
    }

    fun openEntry(entry: RemoteEntry) {
        if (entry.isDirectory) {
            loadFiles(entry.path)
        } else {
            previewEntry(entry)
        }
    }

    fun makeFolder(name: String) {
        val clean = name.trim().trim('/')
        if (clean.isEmpty()) {
            filesState = filesState.copy(message = "Nama folder tidak boleh kosong.")
            return
        }
        if (clean.contains('/')) {
            filesState = filesState.copy(message = "Nama folder tidak boleh mengandung garis miring.")
            return
        }
        val path = joinPath(filesState.currentDir, clean)
        filesState = filesState.copy(busy = true)
        viewModelScope.launch {
            try {
                container.contentsClient.makeDirectory(path)
                filesState = filesState.copy(busy = false, message = "Folder dibuat: /content/$path")
                loadFiles(filesState.currentDir)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                filesState = filesState.copy(busy = false, message = "Gagal membuat folder: ${e.toUserMessage()}")
            }
        }
    }

    fun uploadUri(uri: Uri) {
        val resolver = app.contentResolver
        var displayName = "unggahan_${System.currentTimeMillis()}"
        var declaredSize = -1L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) displayName = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) declaredSize = c.getLong(sizeIdx)
                }
            }
        } catch (_: Throwable) {
            // Nama fallback dipakai bila provider tidak memberi metadata.
        }
        if (declaredSize > MAX_UPLOAD_BYTES) {
            filesState = filesState.copy(message = "Berkas terlalu besar (maksimal 100 MB untuk unggahan dari aplikasi).")
            return
        }
        val safeName = displayName.replace('/', '_').replace('\\', '_').ifBlank { "unggahan_${System.currentTimeMillis()}" }
        val dir = filesState.currentDir
        val path = joinPath(dir, safeName)
        filesState = filesState.copy(busy = true)
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Berkas tidak dapat dibuka.")
                }
                if (bytes.size > MAX_UPLOAD_BYTES) {
                    filesState = filesState.copy(busy = false, message = "Berkas terlalu besar (maksimal 100 MB untuk unggahan dari aplikasi).")
                    return@launch
                }
                container.contentsClient.uploadBytes(path, bytes)
                filesState = filesState.copy(
                    busy = false,
                    message = "Berhasil mengunggah $safeName ke /content/$path"
                )
                loadFiles(dir)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                filesState = filesState.copy(busy = false, message = "Gagal mengunggah: ${e.toUserMessage()}")
            }
        }
    }

    fun downloadEntry(entry: RemoteEntry) {
        if (entry.isDirectory) return
        filesState = filesState.copy(busy = true)
        viewModelScope.launch {
            try {
                val bytes = container.contentsClient.downloadBytes(entry.path)
                val savedTo = withContext(Dispatchers.IO) { saveToDownloads(entry.name, entry.mimeType, bytes) }
                filesState = filesState.copy(busy = false, message = "Berkas tersimpan di: $savedTo")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                filesState = filesState.copy(busy = false, message = "Gagal mengunduh: ${e.toUserMessage()}")
            }
        }
    }

    fun deleteEntry(entry: RemoteEntry) {
        filesState = filesState.copy(busy = true)
        viewModelScope.launch {
            try {
                container.contentsClient.deleteRecursive(entry.path)
                filesState = filesState.copy(busy = false, message = "Dihapus: ${entry.name}")
                loadFiles(filesState.currentDir)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                filesState = filesState.copy(busy = false, message = "Gagal menghapus: ${e.toUserMessage()}")
            }
        }
    }

    private fun previewEntry(entry: RemoteEntry) {
        if ((entry.size ?: 0L) > MAX_PREVIEW_BYTES) {
            filesState = filesState.copy(message = "Berkas terlalu besar untuk pratinjau (maksimal 8 MB). Gunakan tombol Unduh.")
            return
        }
        val ext = entry.name.substringAfterLast('.', "").lowercase()
        val isImage = entry.mimeType?.startsWith("image/") == true || ext in IMAGE_EXTS
        val isText = ext in TEXT_EXTS || entry.mimeType?.startsWith("text/") == true ||
            entry.mimeType == "application/json"
        if (!isImage && !isText) {
            filesState = filesState.copy(message = "Pratinjau tidak didukung untuk tipe berkas ini. Gunakan tombol Unduh.")
            return
        }
        filesState = filesState.copy(busy = true)
        viewModelScope.launch {
            try {
                val bytes = container.contentsClient.downloadBytes(entry.path)
                if (isImage) {
                    val bitmap = withContext(Dispatchers.Default) {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                    if (bitmap != null) {
                        filesState = filesState.copy(busy = false, preview = FilePreview.Image(entry.name, bitmap))
                    } else {
                        filesState = filesState.copy(busy = false, message = "Gambar tidak dapat didekode.")
                    }
                } else {
                    val limit = 200_000
                    val sliced = if (bytes.size > limit) bytes.copyOf(limit) else bytes
                    val suffix = if (bytes.size > limit) "\n\n[... pratinjau dipotong pada 200.000 byte ...]" else ""
                    filesState = filesState.copy(
                        busy = false,
                        preview = FilePreview.Text(entry.name, sliced.toString(Charsets.UTF_8) + suffix)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                filesState = filesState.copy(busy = false, message = "Gagal memuat pratinjau: ${e.toUserMessage()}")
            }
        }
    }

    fun dismissFilesMessage() {
        filesState = filesState.copy(message = null)
    }

    fun dismissPreview() {
        filesState = filesState.copy(preview = null)
    }

    private fun saveToDownloads(name: String, mime: String?, bytes: ByteArray): String {
        val safeName = name.substringAfterLast('/').ifBlank { "unduhan_${System.currentTimeMillis()}" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = app.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mime ?: "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Colab Pribadi")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Tidak dapat membuat berkas di folder Download.")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("Tidak dapat menulis ke folder Download.")
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            return "Download/Colab Pribadi/$safeName"
        } else {
            val base = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: app.filesDir
            val dir = File(base, "Colab Pribadi")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, safeName)
            file.writeBytes(bytes)
            return file.absolutePath
        }
    }

    private fun joinPath(dir: String, name: String): String =
        if (dir.isEmpty()) name else "$dir/$name"

    // ---------------------------------------------------------------------
    // Pengaturan
    // ---------------------------------------------------------------------
    var settingsMessage by mutableStateOf<String?>(null)
        private set
    var settingsMessageIsError by mutableStateOf(false)
        private set

    fun clearSettingsMessage() {
        settingsMessage = null
        settingsMessageIsError = false
    }

    private fun showSettingsMessage(text: String, isError: Boolean) {
        settingsMessage = text
        settingsMessageIsError = isError
    }

    fun saveCheckpointPath(raw: String) {
        if (jobState.value.active) {
            showSettingsMessage("Hentikan job terlebih dahulu sebelum mengubah path checkpoint.", isError = true)
            return
        }
        val normalized = ContentsClient.normalizeUserPath(raw)
        val segments = normalized.split('/')
        if (normalized.isEmpty() || segments.any { it.isEmpty() || it == "." || it == ".." }) {
            showSettingsMessage(
                "Path tidak valid. Gunakan path relatif terhadap /content, misalnya .colabpribadi/checkpoint.",
                isError = true
            )
            return
        }
        if (JobManager.isReservedCheckpointPath(normalized)) {
            showSettingsMessage(
                "Path tidak boleh memakai berkas internal job (.colabpribadi/job.py, job.log, job.exit).",
                isError = true
            )
            return
        }
        container.jobManager.setCheckpointPath(normalized)
        showSettingsMessage("Checkpoint disimpan: /content/$normalized", isError = false)
    }

    fun setUseForegroundService(enabled: Boolean) {
        container.settingsStore.setUseForegroundService(enabled)
        if (jobState.value.active) {
            container.jobManager.onForegroundSettingChanged()
        } else if (isExecuting) {
            if (enabled) {
                container.foregroundServiceController.startOrUpdate("Menjalankan kode di Colab", "Kode sedang dieksekusi...")
            } else {
                container.foregroundServiceController.stop()
            }
        }
    }

    companion object {
        private const val MAX_UPLOAD_BYTES = 100L * 1024 * 1024
        private const val MAX_PREVIEW_BYTES = 8L * 1024 * 1024
        private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
        private val TEXT_EXTS = setOf(
            "txt", "py", "md", "json", "csv", "tsv", "log", "yaml", "yml",
            "xml", "html", "js", "css", "sh", "ini", "cfg", "toml"
        )
        private val ANSI_REGEX = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

        val SAMPLE_PLOT_CODE = """
import matplotlib.pyplot as plt
import numpy as np

x = np.linspace(0, 2 * np.pi, 200)
plt.figure(figsize=(6, 3))
plt.plot(x, np.sin(x), label="sin(x)")
plt.plot(x, np.cos(x), label="cos(x)")
plt.legend()
plt.title("Contoh Grafik dari Colab Pribadi")
plt.show()
""".trimIndent()

        val SAMPLE_JOB_CODE = """
import json, os, time

CKPT = "/content/.colabpribadi/checkpoint"
state = {"step": 0}

if os.path.exists(CKPT):
    with open(CKPT) as f:
        state = json.load(f)
    print("Melanjutkan dari checkpoint, langkah", state["step"], flush=True)

for step in range(state["step"], 60):   # total 60 langkah
    print(f"Langkah {step + 1}/60: bekerja...", flush=True)
    time.sleep(10)                      # ganti dengan pekerjaan nyata Anda
    state["step"] = step + 1
    tmp = CKPT + ".tmp"
    with open(tmp, "w") as f:
        json.dump(state, f)
    os.replace(tmp, CKPT)

print("Job selesai!", flush=True)
""".trimIndent()
    }
}
