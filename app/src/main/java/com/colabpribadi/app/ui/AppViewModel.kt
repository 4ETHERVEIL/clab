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
import com.colabpribadi.app.notebook.NotebookCell
import com.colabpribadi.app.notebook.NotebookCellType
import com.colabpribadi.app.notebook.NotebookCodec
import com.colabpribadi.app.notebook.NotebookDocument
import com.colabpribadi.app.notebook.NotebookOutput
import com.colabpribadi.app.runtime.ContentsClient
import com.colabpribadi.app.runtime.ExecEvent
import com.colabpribadi.app.runtime.JobManager
import com.colabpribadi.app.runtime.RemoteEntry
import com.colabpribadi.app.util.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import net.openid.appauth.AuthorizationException
import java.io.ByteArrayOutputStream
import java.io.File

sealed interface OutputBlock {
    data class Text(val text: String, val stream: String) : OutputBlock
    data class Image(val base64: String, val mime: String) : OutputBlock
    data class Error(val text: String) : OutputBlock
    data class Notice(val text: String) : OutputBlock
}

sealed interface FilePreview {
    data class Text(val name: String, val path: String, val content: String) : FilePreview
    data class Image(val name: String, val path: String, val bitmap: Bitmap) : FilePreview
}

data class FilesUiState(
    val currentDir: String = "",
    val entries: List<RemoteEntry> = emptyList(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val preview: FilePreview? = null
)

data class NotebookPickerState(
    val dir: String = "",
    val entries: List<RemoteEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null
)

enum class NotebookCellRunState { QUEUED, RUNNING, DONE, FAILED, STOPPED }

data class NotebookCellRunInfo(
    val state: NotebookCellRunState,
    val startedAtMs: Long? = null,
    val durationMs: Long? = null
)

data class NotebookUiState(
    val open: Boolean = false,
    val name: String = "notebook_baru.ipynb",
    /** Path relatif terhadap /content; kosong berarti belum pernah disimpan ke runtime. */
    val path: String = "",
    val cells: List<NotebookCell> = emptyList(),
    val dirty: Boolean = false,
    val busy: Boolean = false,
    val runningCellId: String? = null,
    val runAll: Boolean = false,
    /** Status eksekusi terakhir per cell (tidak ikut disimpan ke draft). */
    val runInfo: Map<String, NotebookCellRunInfo> = emptyMap(),
    val message: String? = null,
    val messageIsError: Boolean = false
) {
    val isExecuting: Boolean get() = runningCellId != null || runAll
}

private data class NotebookDraft(
    val name: String,
    val path: String,
    val dirty: Boolean,
    val document: NotebookDocument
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
        notebookRunId++
        logoutEpoch++
        notebookExecJob?.cancel()
        notebookExecJob = null
        notebookKernelId = null
        pickerJob?.cancel()
        pickerJob = null
        notebookPicker = null
        draftJob?.cancel()
        draftJob = null
        draftDirty = false
        notebookMeta = NotebookCodec.defaultMetadata()
        notebookMinor = 5
        notebookState = NotebookUiState()
        val epoch = logoutEpoch
        runCatching { notebookDraftFile.delete() }
        viewModelScope.launch(Dispatchers.IO) {
            notebookDraftMutex.withLock {
                if (epoch == logoutEpoch) {
                    runCatching {
                        notebookDraftFile.delete()
                        File(app.filesDir, "$NOTEBOOK_DRAFT_FILE.tmp").delete()
                    }
                }
            }
        }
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
        if (isNotebookExecuting) {
            outputs = listOf(OutputBlock.Notice("Notebook sedang dijalankan. Hentikan eksekusi notebook terlebih dahulu."))
            return
        }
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
        if (isExecuting || isNotebookExecuting || jobState.value.active) return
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
            is ExecEvent.Executed -> Unit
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
    // Notebook (.ipynb)
    // ---------------------------------------------------------------------
    var notebookState by mutableStateOf(NotebookUiState())
        private set
    var notebookPicker by mutableStateOf<NotebookPickerState?>(null)
        private set

    val isNotebookExecuting: Boolean get() = notebookState.isExecuting

    private var notebookMeta: JsonObject = NotebookCodec.defaultMetadata()
    private var notebookMinor: Int = 5
    private var notebookExecJob: Job? = null
    private var notebookKernelId: String? = null
    private var notebookRunId = 0
    @Volatile
    private var logoutEpoch = 0
    private var pickerJob: Job? = null
    private var draftJob: Job? = null
    private var draftDirty = false
    private val notebookDraftMutex = Mutex()
    private val notebookDraftFile: File get() = File(app.filesDir, NOTEBOOK_DRAFT_FILE)

    private fun runtimeConnected(): Boolean =
        runtimeState.value.selectedRuntimeName != null && runtimeState.value.activeConnection != null

    private fun notebookBusyOrExecuting(): Boolean = notebookState.busy || isNotebookExecuting

    fun dismissNotebookMessage() {
        notebookState = notebookState.copy(message = null, messageIsError = false)
    }

    private fun setNotebookMessage(text: String?, isError: Boolean = false) {
        notebookState = notebookState.copy(message = text, messageIsError = isError)
    }

    // --- Draft lokal (bertahan saat proses aplikasi dimatikan) -----------------

    private fun restoreNotebookDraft() {
        viewModelScope.launch {
            val epoch = logoutEpoch
            val draft = withContext(Dispatchers.IO) { loadNotebookDraftSync() } ?: return@launch
            if (epoch != logoutEpoch) return@launch
            if (notebookState.open || notebookState.busy) return@launch
            notebookMeta = draft.document.metadata
            notebookMinor = draft.document.nbformatMinor
            notebookState = NotebookUiState(
                open = true,
                name = draft.name,
                path = draft.path,
                cells = draft.document.cells,
                dirty = draft.dirty,
                message = "Draft notebook dipulihkan.",
                messageIsError = false
            )
        }
    }

    private fun loadNotebookDraftSync(): NotebookDraft? {
        return runCatching {
            val file = notebookDraftFile
            if (!file.exists()) return@runCatching null
            val root = container.json.parseToJsonElement(file.readText()).jsonObject
            val docObj = root["document"] as? JsonObject ?: return@runCatching null
            val doc = NotebookCodec.fromJsonObject(docObj)
            val name = (root["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: "notebook_baru.ipynb"
            val path = (root["path"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val dirty = (root["dirty"] as? JsonPrimitive)?.booleanOrNull ?: false
            NotebookDraft(name, path, dirty, doc)
        }.getOrNull()
    }

    private fun scheduleNotebookDraftSave() {
        draftDirty = true
        if (draftJob?.isActive == true) return
        draftJob = viewModelScope.launch {
            while (draftDirty) {
                draftDirty = false
                delay(500)
                saveNotebookDraftNow()
            }
        }
    }

    private suspend fun saveNotebookDraftNow() {
        val state = notebookState
        if (!state.open) return
        val doc = NotebookDocument(
            cells = state.cells,
            metadata = notebookMeta,
            nbformat = 4,
            nbformatMinor = notebookMinor
        )
        val wrapper = buildJsonObject {
            put("version", 1)
            put("name", state.name)
            put("path", state.path)
            put("dirty", state.dirty)
            put("document", NotebookCodec.toJsonObject(doc))
        }
        val text = wrapper.toString()
        val epoch = logoutEpoch
        withContext(Dispatchers.IO) {
            notebookDraftMutex.withLock {
                if (epoch != logoutEpoch) return@withLock
                runCatching {
                    val tmp = File(app.filesDir, "$NOTEBOOK_DRAFT_FILE.tmp")
                    tmp.writeText(text)
                    if (!tmp.renameTo(notebookDraftFile)) {
                        notebookDraftFile.writeText(text)
                        tmp.delete()
                    }
                }
            }
        }
    }

    private fun applyNotebookDocument(
        doc: NotebookDocument,
        name: String,
        path: String,
        dirty: Boolean,
        message: String? = null,
        messageIsError: Boolean = false
    ) {
        notebookMeta = doc.metadata
        notebookMinor = doc.nbformatMinor
        notebookState = NotebookUiState(
            open = true,
            name = name,
            path = path,
            cells = doc.cells,
            dirty = dirty,
            message = message,
            messageIsError = messageIsError
        )
        scheduleNotebookDraftSave()
    }

    private fun buildNotebookBytes(): ByteArray = NotebookCodec.encode(
        NotebookDocument(
            cells = notebookState.cells,
            metadata = notebookMeta,
            nbformat = 4,
            nbformatMinor = notebookMinor
        )
    ).toByteArray(Charsets.UTF_8)

    // --- Buka / baru / simpan / ekspor ----------------------------------------

    fun newNotebook(name: String = "notebook_baru.ipynb") {
        if (notebookBusyOrExecuting()) {
            setNotebookMessage("Tunggu proses notebook selesai atau hentikan eksekusi terlebih dahulu.", true)
            return
        }
        val normalized = NotebookCodec.normalizeNotebookName(name)
        if (normalized == null) {
            setNotebookMessage(
                "Nama notebook tidak valid. Gunakan nama berkas tanpa garis miring, misalnya notebook_baru.ipynb.",
                true
            )
            return
        }
        val doc = NotebookDocument(
            cells = listOf(
                NotebookCell(id = NotebookCodec.newCellId(), type = NotebookCellType.CODE, source = "")
            ),
            metadata = NotebookCodec.defaultMetadata(),
            nbformat = 4,
            nbformatMinor = 5
        )
        applyNotebookDocument(doc, name = normalized, path = "", dirty = true, message = null)
    }

    fun openNotebookFromPath(path: String, displayName: String? = null) {
        if (notebookBusyOrExecuting()) {
            setNotebookMessage("Tunggu proses notebook selesai atau hentikan eksekusi terlebih dahulu.", true)
            return
        }
        if (!runtimeConnected()) {
            setNotebookMessage("Runtime belum terhubung. Buka tab Runtime untuk membuat atau memilih runtime.", true)
            return
        }
        val normalized = ContentsClient.normalizeUserPath(path)
        if (normalized.isEmpty()) {
            setNotebookMessage("Path notebook tidak valid.", true)
            return
        }
        notebookState = notebookState.copy(busy = true, message = null, messageIsError = false)
        viewModelScope.launch {
            try {
                val stat = container.contentsClient.stat(normalized)
                if (stat == null) {
                    notebookState = notebookState.copy(busy = false)
                    setNotebookMessage("Berkas /content/$normalized tidak ditemukan di runtime.", true)
                    return@launch
                }
                if (stat.size > MAX_NOTEBOOK_BYTES) {
                    notebookState = notebookState.copy(busy = false)
                    setNotebookMessage("Berkas notebook terlalu besar (maksimal 25 MB).", true)
                    return@launch
                }
                val bytes = container.contentsClient.downloadBytes(normalized)
                if (bytes.size > MAX_NOTEBOOK_BYTES) {
                    notebookState = notebookState.copy(busy = false)
                    setNotebookMessage("Berkas notebook terlalu besar (maksimal 25 MB).", true)
                    return@launch
                }
                val doc = withContext(Dispatchers.Default) {
                    NotebookCodec.parseOrThrow(bytes.toString(Charsets.UTF_8))
                }
                val name = displayName?.takeIf { it.isNotBlank() } ?: normalized.substringAfterLast('/')
                applyNotebookDocument(
                    doc = doc,
                    name = name,
                    path = normalized,
                    dirty = false,
                    message = "Notebook dibuka dari /content/$normalized"
                )
            } catch (e: CancellationException) {
                notebookState = notebookState.copy(busy = false)
                throw e
            } catch (e: Throwable) {
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Gagal membuka notebook: ${e.toUserMessage()}", true)
            }
        }
    }

    fun openNotebookFromUri(uri: Uri) {
        if (notebookBusyOrExecuting()) {
            setNotebookMessage("Tunggu proses notebook selesai atau hentikan eksekusi terlebih dahulu.", true)
            return
        }
        var displayName = "notebook_${System.currentTimeMillis()}.ipynb"
        try {
            app.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !c.isNull(idx)) {
                        c.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                    }
                }
            }
        } catch (_: Throwable) {
            // Nama fallback dipakai bila provider tidak memberi metadata.
        }
        val safeName = displayName.replace('/', '_').replace('\\', '_')
        val normalizedName = NotebookCodec.normalizeNotebookName(safeName)
            ?: "notebook_${System.currentTimeMillis()}.ipynb"
        notebookState = notebookState.copy(busy = true, message = null, messageIsError = false)
        viewModelScope.launch {
            try {
                val doc = withContext(Dispatchers.IO) {
                    val bytes = readUriBytesLimited(uri, MAX_NOTEBOOK_BYTES)
                    NotebookCodec.parseOrThrow(bytes.toString(Charsets.UTF_8))
                }
                applyNotebookDocument(
                    doc = doc,
                    name = normalizedName,
                    path = "",
                    dirty = true,
                    message = "Notebook diimpor dari perangkat. Tekan Simpan untuk menyalinnya ke /content/$normalizedName."
                )
            } catch (e: CancellationException) {
                notebookState = notebookState.copy(busy = false)
                throw e
            } catch (e: Throwable) {
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Gagal membuka notebook dari perangkat: ${e.toUserMessage()}", true)
            }
        }
    }

    private fun readUriBytesLimited(uri: Uri, maxBytes: Long): ByteArray {
        val input = app.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Berkas tidak dapat dibuka.")
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IllegalArgumentException(
                        "Berkas terlalu besar (maksimal ${maxBytes / (1024 * 1024)} MB)."
                    )
                }
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }

    fun saveNotebook() {
        val state = notebookState
        if (!state.open) return
        if (state.busy || state.isExecuting) {
            setNotebookMessage("Hentikan eksekusi atau tunggu proses selesai sebelum menyimpan.", true)
            return
        }
        if (!runtimeConnected()) {
            setNotebookMessage(
                "Runtime belum terhubung. Notebook hanya bisa disimpan ke /content setelah runtime terhubung.",
                true
            )
            return
        }
        val currentPath = state.path
        val target = currentPath.ifBlank { state.name }
        notebookState = notebookState.copy(busy = true)
        viewModelScope.launch {
            try {
                if (currentPath.isBlank()) {
                    val existing = container.contentsClient.stat(target)
                    if (existing != null) {
                        notebookState = notebookState.copy(busy = false)
                        setNotebookMessage(
                            "Berkas /content/$target sudah ada. Gunakan \"Simpan Sebagai\" dengan nama lain.",
                            true
                        )
                        return@launch
                    }
                }
                val bytes = buildNotebookBytes()
                container.contentsClient.uploadBytes(target, bytes)
                notebookState = notebookState.copy(
                    busy = false,
                    name = target.substringAfterLast('/'),
                    path = target,
                    dirty = false
                )
                setNotebookMessage("Tersimpan di /content/$target", false)
                scheduleNotebookDraftSave()
            } catch (e: CancellationException) {
                notebookState = notebookState.copy(busy = false)
                throw e
            } catch (e: Throwable) {
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Gagal menyimpan notebook: ${e.toUserMessage()}", true)
            }
        }
    }

    fun saveNotebookAs(rawName: String) {
        val state = notebookState
        if (!state.open) return
        if (state.busy || state.isExecuting) {
            setNotebookMessage("Hentikan eksekusi atau tunggu proses selesai sebelum menyimpan.", true)
            return
        }
        val normalized = NotebookCodec.normalizeNotebookName(rawName)
        if (normalized == null) {
            setNotebookMessage(
                "Nama berkas tidak valid. Gunakan nama tanpa garis miring, misalnya notebook_baru.ipynb.",
                true
            )
            return
        }
        if (!runtimeConnected()) {
            setNotebookMessage(
                "Runtime belum terhubung. Notebook hanya bisa disimpan ke /content setelah runtime terhubung.",
                true
            )
            return
        }
        notebookState = notebookState.copy(busy = true)
        viewModelScope.launch {
            try {
                val existing = container.contentsClient.stat(normalized)
                if (existing != null) {
                    notebookState = notebookState.copy(busy = false)
                    setNotebookMessage(
                        "Berkas /content/$normalized sudah ada. Buka berkas itu untuk menimpanya, atau pilih nama lain.",
                        true
                    )
                    return@launch
                }
                val bytes = buildNotebookBytes()
                container.contentsClient.uploadBytes(normalized, bytes)
                notebookState = notebookState.copy(
                    busy = false,
                    name = normalized,
                    path = normalized,
                    dirty = false
                )
                setNotebookMessage("Tersimpan sebagai /content/$normalized", false)
                scheduleNotebookDraftSave()
            } catch (e: CancellationException) {
                notebookState = notebookState.copy(busy = false)
                throw e
            } catch (e: Throwable) {
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Gagal menyimpan notebook: ${e.toUserMessage()}", true)
            }
        }
    }

    fun exportNotebook() {
        val state = notebookState
        if (!state.open) return
        if (state.busy || state.isExecuting) {
            setNotebookMessage("Hentikan eksekusi atau tunggu proses selesai sebelum mengekspor.", true)
            return
        }
        val name = state.name
        val bytes = buildNotebookBytes()
        notebookState = notebookState.copy(busy = true)
        viewModelScope.launch {
            try {
                val savedTo = withContext(Dispatchers.IO) {
                    saveToDownloads(name, "application/x-ipynb+json", bytes)
                }
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Notebook diekspor ke: $savedTo", false)
            } catch (e: CancellationException) {
                notebookState = notebookState.copy(busy = false)
                throw e
            } catch (e: Throwable) {
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Gagal mengekspor notebook: ${e.toUserMessage()}", true)
            }
        }
    }

    // --- Pemilih berkas .ipynb di /content -----------------------------------

    fun openNotebookPicker() {
        if (!runtimeConnected()) {
            setNotebookMessage("Runtime belum terhubung. Buka tab Runtime untuk membuat atau memilih runtime.", true)
            return
        }
        if (notebookBusyOrExecuting()) {
            setNotebookMessage("Tunggu proses notebook selesai atau hentikan eksekusi terlebih dahulu.", true)
            return
        }
        notebookPicker = NotebookPickerState(loading = true)
        loadNotebookPickerDir("")
    }

    private fun loadNotebookPickerDir(dir: String) {
        pickerJob?.cancel()
        val cleanDir = ContentsClient.normalizeUserPath(dir)
        val current = notebookPicker ?: NotebookPickerState()
        notebookPicker = current.copy(dir = cleanDir, loading = true, error = null)
        pickerJob = viewModelScope.launch {
            try {
                val all = container.contentsClient.list(cleanDir)
                val filtered = all
                    .filter { it.isDirectory || it.name.endsWith(".ipynb", ignoreCase = true) }
                    .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                if (notebookPicker?.dir == cleanDir) {
                    notebookPicker = notebookPicker?.copy(entries = filtered, loading = false, error = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (notebookPicker?.dir == cleanDir) {
                    notebookPicker = notebookPicker?.copy(
                        entries = emptyList(),
                        loading = false,
                        error = "Gagal memuat daftar: ${e.toUserMessage()}"
                    )
                }
            }
        }
    }

    fun notebookPickerUp() {
        val dir = notebookPicker?.dir ?: return
        if (dir.isEmpty()) return
        loadNotebookPickerDir(dir.substringBeforeLast('/', ""))
    }

    fun refreshNotebookPicker() {
        val picker = notebookPicker ?: return
        loadNotebookPickerDir(picker.dir)
    }

    fun onNotebookPickerEntry(entry: RemoteEntry) {
        if (entry.isDirectory) {
            loadNotebookPickerDir(entry.path)
        } else {
            val path = entry.path
            val name = entry.name
            dismissNotebookPicker()
            openNotebookFromPath(path, name)
        }
    }

    fun dismissNotebookPicker() {
        pickerJob?.cancel()
        pickerJob = null
        notebookPicker = null
    }

    // --- Edit cell ------------------------------------------------------------

    private fun canModifyNotebookStructure(): Boolean =
        notebookState.open && !notebookState.busy && !isNotebookExecuting

    private fun newNotebookCellId(existing: List<NotebookCell>): String {
        val ids = existing.mapTo(HashSet()) { it.id }
        while (true) {
            val candidate = NotebookCodec.newCellId()
            if (candidate !in ids) return candidate
        }
    }

    private fun updateNotebookCells(transform: (MutableList<NotebookCell>) -> Unit) {
        val cells = notebookState.cells.toMutableList()
        transform(cells)
        notebookState = notebookState.copy(cells = cells, dirty = true)
        scheduleNotebookDraftSave()
    }

    private fun updateNotebookCellById(
        cellId: String,
        scheduleDraft: Boolean = true,
        transform: (NotebookCell) -> NotebookCell
    ) {
        val cells = notebookState.cells
        val idx = cells.indexOfFirst { it.id == cellId }
        if (idx < 0) return
        val updated = cells.toMutableList()
        updated[idx] = transform(updated[idx])
        notebookState = notebookState.copy(cells = updated, dirty = true)
        if (scheduleDraft) scheduleNotebookDraftSave()
    }

    fun updateNotebookCellSource(cellId: String, source: String) {
        if (!notebookState.open || notebookState.busy) return
        val cells = notebookState.cells
        val idx = cells.indexOfFirst { it.id == cellId }
        if (idx < 0 || cells[idx].source == source) return
        updateNotebookCellById(cellId) { it.copy(source = source) }
    }

    fun setNotebookCellType(cellId: String, type: NotebookCellType) {
        if (!canModifyNotebookStructure()) return
        val cell = notebookState.cells.firstOrNull { it.id == cellId } ?: return
        if (cell.type == type) return
        updateNotebookCellById(cellId) {
            it.copy(type = type, executionCount = null, outputs = emptyList())
        }
    }

    fun addNotebookCellAtEnd(type: NotebookCellType) {
        if (!canModifyNotebookStructure()) return
        val newCell = NotebookCell(
            id = newNotebookCellId(notebookState.cells),
            type = type,
            source = ""
        )
        updateNotebookCells { it.add(newCell) }
    }

    fun insertNotebookCell(anchorCellId: String, below: Boolean, type: NotebookCellType) {
        if (!canModifyNotebookStructure()) return
        val cells = notebookState.cells
        val idx = cells.indexOfFirst { it.id == anchorCellId }
        if (idx < 0) {
            addNotebookCellAtEnd(type)
            return
        }
        val insertAt = (if (below) idx + 1 else idx).coerceIn(0, cells.size)
        val newCell = NotebookCell(id = newNotebookCellId(cells), type = type, source = "")
        updateNotebookCells { it.add(insertAt, newCell) }
    }

    fun duplicateNotebookCell(cellId: String) {
        if (!canModifyNotebookStructure()) return
        val cells = notebookState.cells
        val idx = cells.indexOfFirst { it.id == cellId }
        if (idx < 0) return
        val copy = cells[idx].copy(
            id = newNotebookCellId(cells),
            executionCount = null,
            outputs = emptyList()
        )
        updateNotebookCells { it.add(idx + 1, copy) }
    }

    fun deleteNotebookCell(cellId: String) {
        if (!canModifyNotebookStructure()) return
        if (notebookState.cells.none { it.id == cellId }) return
        updateNotebookCells { it.removeAll { c -> c.id == cellId } }
    }

    fun moveNotebookCell(cellId: String, delta: Int) {
        if (!canModifyNotebookStructure()) return
        val cells = notebookState.cells
        val idx = cells.indexOfFirst { it.id == cellId }
        val target = idx + delta
        if (idx < 0 || target !in cells.indices) return
        updateNotebookCells {
            val item = it.removeAt(idx)
            it.add(target, item)
        }
    }

    fun clearNotebookCellOutput(cellId: String) {
        if (!canModifyNotebookStructure()) return
        if (notebookState.cells.none { it.id == cellId }) return
        updateNotebookCellById(cellId) { it.copy(executionCount = null, outputs = emptyList()) }
    }

    // --- Eksekusi cell --------------------------------------------------------

    private fun canStartNotebookRun(): Boolean {
        if (!notebookState.open) return false
        if (notebookState.busy) {
            setNotebookMessage("Tunggu proses notebook selesai terlebih dahulu.", true)
            return false
        }
        if (isNotebookExecuting) return false
        if (isExecuting) {
            setNotebookMessage(
                "Kode di tab Kode sedang dijalankan. Tunggu sampai selesai atau tekan Stop.",
                true
            )
            return false
        }
        if (jobState.value.active) {
            setNotebookMessage(
                "Job 24/7 sedang berjalan. Hentikan job terlebih dahulu sebelum menjalankan notebook.",
                true
            )
            return false
        }
        if (!runtimeConnected()) {
            setNotebookMessage(
                "Belum ada runtime yang terhubung. Buka tab Runtime untuk membuat atau memilih runtime.",
                true
            )
            return false
        }
        return true
    }

    fun runNotebookCell(cellId: String) {
        if (!canStartNotebookRun()) return
        val cell = notebookState.cells.firstOrNull { it.id == cellId } ?: return
        if (cell.type != NotebookCellType.CODE) return
        if (cell.source.isBlank()) {
            setNotebookMessage("Cell kosong. Tulis kode terlebih dahulu.", true)
            return
        }
        launchNotebookRun(listOf(cellId), multi = false)
    }

    fun runNotebookFromCell(cellId: String) {
        if (!canStartNotebookRun()) return
        val cells = notebookState.cells
        val idx = cells.indexOfFirst { it.id == cellId }
        if (idx < 0) return
        val targets = cells.drop(idx)
            .filter { it.type == NotebookCellType.CODE && it.source.isNotBlank() }
            .map { it.id }
        if (targets.isEmpty()) {
            setNotebookMessage("Tidak ada cell kode berisi untuk dijalankan.", true)
            return
        }
        launchNotebookRun(targets, multi = true)
    }

    fun runAllNotebookCells() {
        if (!canStartNotebookRun()) return
        val targets = notebookState.cells
            .filter { it.type == NotebookCellType.CODE && it.source.isNotBlank() }
            .map { it.id }
        if (targets.isEmpty()) {
            setNotebookMessage("Tidak ada cell kode berisi untuk dijalankan.", true)
            return
        }
        launchNotebookRun(targets, multi = true)
    }

    private fun launchNotebookRun(targets: List<String>, multi: Boolean) {
        if (targets.isEmpty()) return
        val startNow = System.currentTimeMillis()
        val targetSet = targets.toSet()
        val nextRunInfo = LinkedHashMap<String, NotebookCellRunInfo>()
        notebookState.runInfo.forEach { (id, info) ->
            if (id !in targetSet) nextRunInfo[id] = info
        }
        targets.forEach { id ->
            nextRunInfo[id] = if (multi) {
                NotebookCellRunInfo(state = NotebookCellRunState.QUEUED)
            } else {
                NotebookCellRunInfo(state = NotebookCellRunState.RUNNING, startedAtMs = startNow)
            }
        }
        notebookState = notebookState.copy(
            runningCellId = if (multi) null else targets.first(),
            runAll = multi,
            runInfo = nextRunInfo,
            message = null,
            messageIsError = false
        )
        if (container.settingsStore.useForegroundService.value) {
            container.foregroundServiceController.startOrUpdate(
                if (multi) "Menjalankan notebook" else "Menjalankan cell notebook",
                "Menyiapkan kernel..."
            )
        }
        notebookExecJob?.cancel()
        val myRun = ++notebookRunId
        notebookExecJob = viewModelScope.launch {
            var failedAt = -1
            try {
                val kernelId = container.jupyterClient.ensureKernel()
                notebookKernelId = kernelId
                if (container.settingsStore.useForegroundService.value) {
                    container.foregroundServiceController.startOrUpdate(
                        if (multi) "Menjalankan notebook" else "Menjalankan cell notebook",
                        "Cell sedang dieksekusi..."
                    )
                }
                for ((i, id) in targets.withIndex()) {
                    val cell = notebookState.cells.firstOrNull { it.id == id } ?: continue
                    if (cell.type != NotebookCellType.CODE || cell.source.isBlank()) continue
                    val cellStart = System.currentTimeMillis()
                    notebookState = notebookState.copy(
                        runningCellId = id,
                        runInfo = notebookState.runInfo + (id to NotebookCellRunInfo(
                            state = NotebookCellRunState.RUNNING,
                            startedAtMs = cellStart
                        ))
                    )
                    val hadError = executeNotebookCell(kernelId, id, cell.source)
                    val cellDuration = (System.currentTimeMillis() - cellStart).coerceAtLeast(0L)
                    notebookState = notebookState.copy(
                        runInfo = notebookState.runInfo + (id to NotebookCellRunInfo(
                            state = if (hadError) NotebookCellRunState.FAILED else NotebookCellRunState.DONE,
                            durationMs = cellDuration
                        ))
                    )
                    if (hadError) {
                        failedAt = i
                        break
                    }
                }
                if (failedAt >= 0 && multi) {
                    val remaining = targets.drop(failedAt + 1).count { id ->
                        val c = notebookState.cells.firstOrNull { it.id == id }
                        c != null && c.type == NotebookCellType.CODE && c.source.isNotBlank()
                    }
                    setNotebookMessage(
                        if (remaining > 0) {
                            "Eksekusi dihentikan karena error. $remaining cell setelahnya tidak dijalankan."
                        } else {
                            "Eksekusi selesai, tetapi salah satu cell menghasilkan error."
                        },
                        isError = true
                    )
                } else if (multi && failedAt < 0) {
                    setNotebookMessage(
                        "Eksekusi notebook selesai: ${targets.size} cell dijalankan tanpa error.",
                        isError = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                setNotebookMessage("Gagal menjalankan notebook: ${e.toUserMessage()}", true)
            } finally {
                if (myRun == notebookRunId) {
                    notebookExecJob = null
                    notebookKernelId = null
                    val finishedInfo = notebookState.runInfo.filterValues {
                        it.state == NotebookCellRunState.DONE ||
                            it.state == NotebookCellRunState.FAILED ||
                            it.state == NotebookCellRunState.STOPPED
                    }
                    notebookState = notebookState.copy(
                        runningCellId = null,
                        runAll = false,
                        runInfo = finishedInfo
                    )
                    if (!jobState.value.active && !isExecuting) {
                        container.foregroundServiceController.stop()
                    }
                    scheduleNotebookDraftSave()
                }
            }
        }
    }

    private suspend fun executeNotebookCell(kernelId: String, cellId: String, code: String): Boolean {
        var hadError = false
        var pendingClear = false
        fun applyPendingClear() {
            if (pendingClear) {
                pendingClear = false
                updateNotebookCellById(cellId, scheduleDraft = false) { it.copy(outputs = emptyList()) }
            }
        }
        updateNotebookCellById(cellId, scheduleDraft = false) { it.copy(outputs = emptyList(), executionCount = null) }
        container.jupyterClient.execute(kernelId, code) { event ->
            when (event) {
                is ExecEvent.Stream -> {
                    applyPendingClear()
                    if (event.text.isNotEmpty()) {
                        updateNotebookCellById(cellId, scheduleDraft = false) { cell ->
                            val last = cell.outputs.lastOrNull()
                            if (last != null &&
                                last.outputType == NotebookOutput.TYPE_STREAM &&
                                last.name == event.name
                            ) {
                                cell.copy(
                                    outputs = cell.outputs.dropLast(1) +
                                        last.copy(text = (last.text ?: "") + event.text)
                                )
                            } else {
                                cell.copy(
                                    outputs = cell.outputs + NotebookOutput(
                                        outputType = NotebookOutput.TYPE_STREAM,
                                        name = event.name,
                                        text = event.text
                                    )
                                )
                            }
                        }
                    }
                }

                is ExecEvent.Display -> {
                    applyPendingClear()
                    val output = NotebookOutput(
                        outputType = event.outputType,
                        data = event.data,
                        executionCount = event.executionCount
                    )
                    updateNotebookCellById(cellId, scheduleDraft = false) { cell ->
                        cell.copy(
                            outputs = cell.outputs + output,
                            executionCount = event.executionCount ?: cell.executionCount
                        )
                    }
                }

                is ExecEvent.Error -> {
                    hadError = true
                    applyPendingClear()
                    val cleanTb = stripAnsi(event.traceback).trim()
                    val lines = if (cleanTb.isEmpty()) {
                        listOf("${event.ename}: ${event.evalue}")
                    } else {
                        cleanTb.split('\n')
                    }
                    val output = NotebookOutput(
                        outputType = NotebookOutput.TYPE_ERROR,
                        ename = event.ename,
                        evalue = event.evalue,
                        traceback = lines
                    )
                    updateNotebookCellById(cellId, scheduleDraft = false) { it.copy(outputs = it.outputs + output) }
                }

                is ExecEvent.Executed -> {
                    val count = event.executionCount
                    if (count != null) {
                        updateNotebookCellById(cellId, scheduleDraft = false) { it.copy(executionCount = count) }
                    }
                }

                is ExecEvent.ClearOutput -> {
                    if (event.wait) {
                        pendingClear = true
                    } else {
                        updateNotebookCellById(cellId, scheduleDraft = false) { it.copy(outputs = emptyList()) }
                    }
                }

                is ExecEvent.Busy -> Unit
            }
        }
        return hadError
    }

    fun stopNotebookExecution() {
        if (!isNotebookExecuting) return
        stopNotebookExecutionInternal(
            interrupt = true,
            message = "Eksekusi notebook dihentikan oleh pengguna."
        )
    }

    private fun stopNotebookExecutionInternal(interrupt: Boolean, message: String) {
        val kernelId = notebookKernelId
        notebookRunId++
        notebookKernelId = null
        notebookExecJob?.cancel()
        notebookExecJob = null
        val now = System.currentTimeMillis()
        val stoppedInfo = LinkedHashMap<String, NotebookCellRunInfo>()
        notebookState.runInfo.forEach { (id, info) ->
            when (info.state) {
                NotebookCellRunState.QUEUED -> Unit
                NotebookCellRunState.RUNNING -> {
                    val started = info.startedAtMs
                    stoppedInfo[id] = NotebookCellRunInfo(
                        state = NotebookCellRunState.STOPPED,
                        durationMs = if (started != null) (now - started).coerceAtLeast(0L) else null
                    )
                }
                else -> stoppedInfo[id] = info
            }
        }
        notebookState = notebookState.copy(
            runningCellId = null,
            runAll = false,
            runInfo = stoppedInfo,
            message = message,
            messageIsError = false
        )
        if (!jobState.value.active && !isExecuting) {
            container.foregroundServiceController.stop()
        }
        if (interrupt && kernelId != null) {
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
        scheduleNotebookDraftSave()
    }

    fun restartNotebookKernel() {
        if (!notebookState.open) return
        if (notebookState.busy) return
        if (isNotebookExecuting || isExecuting || jobState.value.active) {
            setNotebookMessage("Hentikan eksekusi atau job terlebih dahulu sebelum restart kernel.", true)
            return
        }
        if (!runtimeConnected()) {
            setNotebookMessage("Runtime belum terhubung.", true)
            return
        }
        notebookState = notebookState.copy(busy = true)
        viewModelScope.launch {
            try {
                val kernelId = container.jupyterClient.ensureKernel()
                container.jupyterClient.restartKernel(kernelId)
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Kernel di-restart. Semua state Python di memori dihapus.", false)
            } catch (e: CancellationException) {
                notebookState = notebookState.copy(busy = false)
                throw e
            } catch (e: Throwable) {
                notebookState = notebookState.copy(busy = false)
                setNotebookMessage("Gagal restart kernel: ${e.toUserMessage()}", true)
            }
        }
    }

    private fun onSelectedRuntimeChanged() {
        if (isExecuting) {
            runId++
            currentKernelId = null
            executionJob?.cancel()
            executionJob = null
            isExecuting = false
            outputs = outputs + OutputBlock.Notice("[Runtime diganti; eksekusi dihentikan]")
            if (!jobState.value.active && !isNotebookExecuting) {
                container.foregroundServiceController.stop()
            }
        }
        if (isNotebookExecuting) {
            stopNotebookExecutionInternal(
                interrupt = false,
                message = "Runtime diganti. Eksekusi notebook dihentikan; jalankan ulang cell pada runtime yang baru."
            )
        }
    }

    // ---------------------------------------------------------------------
    // Job 24/7
    // ---------------------------------------------------------------------
    fun startJob() {
        if (isExecuting || isNotebookExecuting) {
            outputs = listOf(OutputBlock.Notice("Hentikan eksekusi kode/notebook terlebih dahulu sebelum memulai job."))
            return
        }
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
                        filesState = filesState.copy(
                            busy = false,
                            preview = FilePreview.Image(entry.name, entry.path, bitmap)
                        )
                    } else {
                        filesState = filesState.copy(busy = false, message = "Gambar tidak dapat didekode.")
                    }
                } else {
                    val limit = 200_000
                    val sliced = if (bytes.size > limit) bytes.copyOf(limit) else bytes
                    val suffix = if (bytes.size > limit) "\n\n[... pratinjau dipotong pada 200.000 byte ...]" else ""
                    filesState = filesState.copy(
                        busy = false,
                        preview = FilePreview.Text(
                            entry.name,
                            entry.path,
                            sliced.toString(Charsets.UTF_8) + suffix
                        )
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
        } else if (isExecuting || isNotebookExecuting) {
            if (enabled) {
                if (isNotebookExecuting) {
                    container.foregroundServiceController.startOrUpdate(
                        "Menjalankan notebook",
                        "Cell notebook sedang dieksekusi..."
                    )
                } else {
                    container.foregroundServiceController.startOrUpdate(
                        "Menjalankan kode di Colab",
                        "Kode sedang dieksekusi..."
                    )
                }
            } else {
                container.foregroundServiceController.stop()
            }
        }
    }

    init {
        restoreNotebookDraft()
        viewModelScope.launch {
            runtimeState
                .map { it.selectedRuntimeName }
                .distinctUntilChanged()
                .drop(1)
                .collect { onSelectedRuntimeChanged() }
        }
    }

    companion object {
        private const val MAX_UPLOAD_BYTES = 100L * 1024 * 1024
        private const val MAX_PREVIEW_BYTES = 8L * 1024 * 1024
        private const val MAX_NOTEBOOK_BYTES = 25L * 1024 * 1024
        private const val NOTEBOOK_DRAFT_FILE = "notebook_draft.json"
        private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
        private val TEXT_EXTS = setOf(
            "txt", "py", "md", "ipynb", "json", "csv", "tsv", "log", "yaml", "yml",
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
