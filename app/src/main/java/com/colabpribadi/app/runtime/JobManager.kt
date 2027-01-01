package com.colabpribadi.app.runtime

import android.content.Context
import com.colabpribadi.app.api.ColabApiException
import com.colabpribadi.app.api.Key
import com.colabpribadi.app.auth.AuthException
import com.colabpribadi.app.settings.SettingsStore
import com.colabpribadi.app.util.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Serializable
data class JobConfig(
    val code: String,
    val autoResume: Boolean = true,
    val checkpointPath: String = ".colabpribadi/checkpoint",
    val runtimeKey: Key? = null
)

@Serializable
data class JobMeta(
    val active: Boolean = false,
    val config: JobConfig? = null,
    val runtimeName: String? = null,
    val kernelId: String? = null,
    val logOffset: Long = 0
)

data class JobUiState(
    val active: Boolean = false,
    val status: String = "Belum ada job. Tulis kode lalu mulai Job 24/7.",
    val log: String = "",
    val exitCode: Int? = null,
    val autoResume: Boolean = true,
    val checkpointPath: String = ".colabpribadi/checkpoint",
    val runtimeName: String? = null,
    val resumedCount: Int = 0,
    val lastBackupAt: Long? = null,
    val startedAt: Long? = null
)

/**
 * Menjalankan "Job 24/7" best-effort sebagai eksekusi detached di kernel Colab:
 *  - kode diunggah ke /content/.colabpribadi/job.py lalu dibungkus wrapper yang menulis
 *    log ke /content/.colabpribadi/job.log dan kode keluar ke /content/.colabpribadi/job.exit;
 *  - WebSocket ditutup setelah kernel mulai mengeksekusi, lalu aplikasi memantau log via HTTP;
 *  - file checkpoint di /content/<checkpointPath> dicadangkan otomatis ke perangkat;
 *  - bila runtime dihentikan Colab (idle/kedaluwarsa), runtime baru dibuat memakai spesifikasi
 *    yang sama, checkpoint diunggah kembali, dan skrip dijalankan ulang (auto-resume).
 *
 * Ini BUKAN jaminan 24/7: batas resmi Colab (reclaim saat idle, masa hidup maksimum, kuota)
 * tetap berlaku.
 */
class JobManager(
    context: Context,
    http: OkHttpClient,
    private val json: Json,
    private val runtimeManager: RuntimeManager,
    private val settings: SettingsStore,
    private val fgs: ForegroundServiceController,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("colab_job", Context.MODE_PRIVATE)

    private val metaFile = File(appContext.filesDir, "job_meta.json")
    private val configFile = File(appContext.filesDir, "job_config.json")
    private val checkpointFile = File(appContext.filesDir, "job_checkpoint.bin")
    private val logFile = File(appContext.filesDir, "job.log")

    private val _state = MutableStateFlow(
        JobUiState(
            autoResume = prefs.getBoolean(KEY_AUTO_RESUME, true),
            checkpointPath = prefs.getString(KEY_CHECKPOINT, DEFAULT_CHECKPOINT) ?: DEFAULT_CHECKPOINT
        )
    )
    val state: StateFlow<JobUiState> = _state.asStateFlow()

    @Volatile
    private var jobRuntimeName: String? = null

    @Volatile
    private var jobKernelId: String? = null

    private var remoteLogOffset: Long = 0L
    private var lastCheckpointSignature: String? = null
    private var checkpointProbeTick = 0
    private var idleObservations = 0
    private var lastNotifiedStatus: String? = null
    private var jobLoopJob: Job? = null
    private var jobConfig: JobConfig? = null
    private var jobMeta: JobMeta = JobMeta()

    private val jobJupyter = JupyterClient(http, json) { force ->
        val name = jobRuntimeName ?: throw RuntimeUnavailableException("Runtime job belum tersedia.")
        runtimeManager.connectionFor(name, force)
    }

    private val jobContents = ContentsClient(http, json) { force ->
        val name = jobRuntimeName ?: throw RuntimeUnavailableException("Runtime job belum tersedia.")
        runtimeManager.connectionFor(name, force)
    }

    private enum class RuntimeCheck { ALIVE, LOST, AUTH, UNCERTAIN }

    private class KernelLostException : Exception()

    init {
        loadPersisted()
    }

    private fun loadPersisted() {
        jobMeta = runCatching {
            if (metaFile.exists()) json.decodeFromString<JobMeta>(metaFile.readText()) else JobMeta()
        }.getOrDefault(JobMeta())
        if (jobMeta.active && jobMeta.config == null) {
            jobMeta = jobMeta.copy(active = false)
            persistMeta()
        }
        jobConfig = if (jobMeta.active) jobMeta.config else null
        jobRuntimeName = jobMeta.runtimeName
        jobKernelId = jobMeta.kernelId
        remoteLogOffset = jobMeta.logOffset
        val active = jobMeta.active && jobConfig != null
        val savedLog = readLogFileTail()
        _state.update {
            it.copy(
                active = active,
                status = if (active) "Menyambung ulang job setelah aplikasi dimulai ulang..." else it.status,
                log = savedLog,
                exitCode = null,
                runtimeName = jobMeta.runtimeName,
                autoResume = prefs.getBoolean(KEY_AUTO_RESUME, true),
                checkpointPath = prefs.getString(KEY_CHECKPOINT, DEFAULT_CHECKPOINT) ?: DEFAULT_CHECKPOINT
            )
        }
    }

    private fun persistMeta() {
        runCatching { metaFile.writeText(json.encodeToString(jobMeta)) }
    }

    private fun readLogFileTail(): String = runCatching {
        if (!logFile.exists()) return@runCatching ""
        val length = logFile.length()
        if (length <= 0L) return@runCatching ""
        // Hanya baca bagian ekor agar file log yang membesar tidak memicu OOM saat start.
        java.io.RandomAccessFile(logFile, "r").use { raf ->
            val start = maxOf(0L, length - MAX_UI_LOG)
            val bytes = ByteArray((length - start).toInt())
            raf.seek(start)
            raf.readFully(bytes)
            bytes.toString(Charsets.UTF_8)
        }
    }.getOrDefault("")

    fun setAutoResume(enabled: Boolean) {
        if (_state.value.active) return
        prefs.edit().putBoolean(KEY_AUTO_RESUME, enabled).apply()
        _state.update { it.copy(autoResume = enabled) }
    }

    fun setCheckpointPath(raw: String) {
        if (_state.value.active) return
        prefs.edit().putString(KEY_CHECKPOINT, raw).apply()
        _state.update { it.copy(checkpointPath = raw) }
    }

    fun hasResumableJob(): Boolean = _state.value.active

    fun onServiceRestarted() {
        resumeIfNeeded()
    }

    /** Melanjutkan pemantauan job aktif setelah proses aplikasi dimulai ulang atau dibuka lagi. */
    fun resumeIfNeeded() {
        if (!_state.value.active) return
        if (jobLoopJob?.isActive == true) return
        if (settings.useForegroundService.value) {
            lastNotifiedStatus = null
            fgs.startOrUpdate(FGS_TITLE, _state.value.status)
        }
        jobLoopJob = scope.launch {
            runJobLoop(reattach = true)
        }
    }

    suspend fun startJob(code: String) {
        if (_state.value.active) {
            throw IllegalStateException("Masih ada job 24/7 yang berjalan. Hentikan dulu sebelum memulai job baru.")
        }
        if (code.isBlank()) throw IllegalArgumentException("Kode job masih kosong.")
        val runtimeName = runtimeManager.state.value.selectedRuntimeName
            ?: throw RuntimeUnavailableException("Pilih atau buat runtime di tab Runtime sebelum memulai job.")

        val autoResume = prefs.getBoolean(KEY_AUTO_RESUME, true)
        var checkpointPath = ContentsClient.normalizeUserPath(
            prefs.getString(KEY_CHECKPOINT, DEFAULT_CHECKPOINT) ?: DEFAULT_CHECKPOINT
        )
        if (checkpointPath.isEmpty()) checkpointPath = DEFAULT_CHECKPOINT
        if (checkpointPath.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            throw IllegalArgumentException(
                "Path checkpoint tidak valid. Gunakan path relatif terhadap /content, misalnya .colabpribadi/checkpoint."
            )
        }
        if (isReservedCheckpointPath(checkpointPath)) {
            throw IllegalArgumentException(
                "Path checkpoint tidak boleh memakai berkas internal job: ${RESERVED_PATHS.joinToString(", ")}."
            )
        }
        val runtimeKey = runtimeManager.runtimeByName(runtimeName)?.runtimeSpec ?: Key.DEFAULT
        val config = JobConfig(
            code = code,
            autoResume = autoResume,
            checkpointPath = checkpointPath,
            runtimeKey = runtimeKey
        )

        withContext(Dispatchers.IO) {
            runCatching { checkpointFile.delete() }
            runCatching { logFile.writeText("") }
            configFile.writeText(json.encodeToString(config))
        }

        jobConfig = config
        jobRuntimeName = runtimeName
        jobKernelId = null
        remoteLogOffset = 0L
        lastCheckpointSignature = null
        checkpointProbeTick = 0
        idleObservations = 0
        lastNotifiedStatus = null
        jobMeta = JobMeta(
            active = true,
            config = config,
            runtimeName = runtimeName,
            kernelId = null,
            logOffset = 0L
        )
        persistMeta()
        _state.update {
            it.copy(
                active = true,
                status = "Menyiapkan job...",
                log = "",
                exitCode = null,
                runtimeName = runtimeName,
                resumedCount = 0,
                lastBackupAt = null,
                startedAt = System.currentTimeMillis()
            )
        }
        if (settings.useForegroundService.value) {
            lastNotifiedStatus = "Menyiapkan job..."
            fgs.startOrUpdate(FGS_TITLE, "Menyiapkan job...")
        }
        jobLoopJob = scope.launch {
            runJobLoop(reattach = false)
        }
    }

    private suspend fun runJobLoop(reattach: Boolean) {
        val cfg = jobConfig
        if (cfg == null) {
            failJob("Konfigurasi job tidak ditemukan.")
            return
        }
        val self = currentCoroutineContext()[Job]
        var needLaunch = !reattach || jobRuntimeName == null || jobKernelId == null
        var resumed = reattach
        if (reattach) {
            idleObservations = 0
            appendLogSeparator("Menyambung ulang ke job yang sudah berjalan...")
            updateStatus("Menyambung ulang ke job...")
        }

        try {
            while (currentCoroutineContext().isActive && _state.value.active) {
                try {
                    if (needLaunch) {
                        launchJob(cfg, resumed)
                        needLaunch = false
                        resumed = false
                    } else {
                        val exit = monitorJob(cfg)
                        if (exit != null) {
                            finishJob(exit)
                            return
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: KernelLostException) {
                    if (!_state.value.active) return
                    appendLogSeparator("Kernel berhenti atau di-restart sebelum job selesai. Menjalankan ulang dari checkpoint...")
                    updateStatus("Kernel berhenti; menjalankan ulang job dari checkpoint...")
                    jobKernelId = null
                    remoteLogOffset = 0L
                    idleObservations = 0
                    resumed = true
                    needLaunch = true
                    persistMeta()
                } catch (e: Throwable) {
                    if (!_state.value.active) return
                    if (isAuthError(e)) {
                        failJob("Sesi login tidak valid. Job dihentikan.")
                        return
                    }
                    val rn = jobRuntimeName
                    val check = if (rn == null) RuntimeCheck.LOST else checkRuntime(rn)
                    when (check) {
                        RuntimeCheck.ALIVE -> {
                            updateStatus("Koneksi terganggu (${e.toUserMessage().take(110)}). Mencoba lagi...")
                            delay(3000L)
                        }

                        RuntimeCheck.AUTH -> {
                            failJob("Sesi login tidak valid. Job dihentikan.")
                            return
                        }

                        RuntimeCheck.UNCERTAIN -> {
                            updateStatus("Koneksi bermasalah (${e.toUserMessage().take(110)}). Menunggu koneksi...")
                            delay(5000L)
                        }

                        RuntimeCheck.LOST -> {
                            if (!cfg.autoResume) {
                                failJob("Runtime terputus dan auto-resume nonaktif. Job dihentikan.")
                                return
                            }
                            appendLogSeparator("Runtime terputus / dihentikan Colab. Auto-resume aktif: menyiapkan runtime baru...")
                            updateStatus("Runtime terputus. Menyiapkan runtime baru (auto-resume)...")
                            val newName = try {
                                createRuntimeForResume(cfg)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                failJob(
                                    if (isAuthError(e)) "Sesi login tidak valid. Job dihentikan."
                                    else "Gagal melanjutkan job: ${e.toUserMessage().take(180)}"
                                )
                                return
                            }
                            if (newName == null) return
                            jobRuntimeName = newName
                            jobKernelId = null
                            remoteLogOffset = 0L
                            idleObservations = 0
                            lastCheckpointSignature = null
                            checkpointProbeTick = 0
                            resumed = true
                            needLaunch = true
                            _state.update {
                                it.copy(runtimeName = newName, resumedCount = it.resumedCount + 1)
                            }
                            persistMeta()
                        }
                    }
                }
                if (!needLaunch && _state.value.active) {
                    delay(2000L)
                }
            }
        } finally {
            if (jobLoopJob === self) jobLoopJob = null
        }
    }

    private suspend fun launchJob(cfg: JobConfig, resumed: Boolean) {
        val rn = jobRuntimeName ?: throw RuntimeUnavailableException("Runtime job belum tersedia.")
        updateStatus(
            if (resumed) "Menyiapkan runtime & melanjutkan job..."
            else "Menyiapkan job di runtime ${shortName(rn)}..."
        )
        runtimeManager.connectionFor(rn, force = true)
        jobContents.uploadBytes(SCRIPT_PATH, cfg.code.toByteArray(Charsets.UTF_8))

        if (resumed && checkpointFile.exists() && checkpointFile.length() > 0L) {
            val ckptBytes = withContext(Dispatchers.IO) { checkpointFile.readBytes() }
            jobContents.uploadBytes(cfg.checkpointPath, ckptBytes)
            appendLogSeparator("Checkpoint lokal (${ckptBytes.size} byte) dipulihkan ke /content/${cfg.checkpointPath}.")
        }

        val kernelId = jobJupyter.ensureKernel()
        jobKernelId = kernelId
        remoteLogOffset = 0L
        idleObservations = 0
        persistMeta()

        // Hapus berkas hasil eksekusi sebelumnya agar monitor tidak membaca data basi.
        deleteRemoteQuietly(EXIT_PATH)
        deleteRemoteQuietly(LOG_PATH)

        jobJupyter.startDetached(kernelId, WRAPPER_CODE)
        lastCheckpointSignature = null
        checkpointProbeTick = 0
        if (resumed) appendLogSeparator("Job dijalankan ulang memakai checkpoint.")
        updateStatus(
            if (resumed) "Job dilanjutkan di runtime ${shortName(rn)}."
            else "Job berjalan di runtime ${shortName(rn)}."
        )
    }

    private suspend fun deleteRemoteQuietly(path: String) {
        try {
            jobContents.deleteRecursive(path)
        } catch (e: ContentException) {
            if (e !is ContentNotFoundException && e.httpCode != 404) throw e
        }
    }

    /** Mengembalikan kode keluar bila job selesai, atau null bila masih berjalan. */
    private suspend fun monitorJob(cfg: JobConfig): Int? {
        val kernelId = jobKernelId ?: throw KernelLostException()

        val exit = readExitCode()
        drainLog(if (exit != null) 64 else 4)
        if (exit != null) {
            drainLog(64)
            return exit
        }

        checkpointProbeTick++
        if (checkpointProbeTick >= 2) {
            checkpointProbeTick = 0
            backupCheckpoint(cfg)
        }

        val kernel = jobJupyter.getKernel(kernelId)
        if (kernel == null) throw KernelLostException()
        if (kernel.executionState == "idle") {
            idleObservations++
            if (idleObservations >= 2) {
                val lateExit = readExitCode()
                drainLog(64)
                if (lateExit != null) return lateExit
                throw KernelLostException()
            }
        } else {
            idleObservations = 0
        }
        return null
    }

    private suspend fun readExitCode(): Int? {
        return try {
            val bytes = jobContents.downloadBytes(EXIT_PATH)
            bytes.toString(Charsets.UTF_8).trim().toIntOrNull() ?: 1
        } catch (e: ContentException) {
            if (e is ContentNotFoundException || e.httpCode == 404) null else throw e
        }
    }

    private suspend fun drainLog(maxChunks: Int) {
        var count = 0
        while (count < maxChunks) {
            val chunk = try {
                jobContents.readFrom(LOG_PATH, remoteLogOffset, 256 * 1024)
            } catch (e: ContentException) {
                if (e is ContentNotFoundException || e.httpCode == 404) return
                throw e
            }
            if (chunk.bytes.isEmpty()) return

            val (text, consumed) = decodeUtf8Partial(chunk.bytes)
            if (text.isNotEmpty()) appendLog(text)
            if (consumed > 0) {
                remoteLogOffset += consumed
                jobMeta = jobMeta.copy(logOffset = remoteLogOffset)
                persistMeta()
            }
            count++
            if (consumed == 0) return
            // Byte terakhir adalah awalan karakter UTF-8 yang belum lengkap; tunggu byte berikutnya.
            if (consumed < chunk.bytes.size) return
            if (chunk.eof) return
        }
    }

    private fun decodeUtf8Partial(bytes: ByteArray): Pair<String, Int> {
        if (bytes.isEmpty()) return "" to 0
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val inBuf = ByteBuffer.wrap(bytes)
        val outBuf = CharBuffer.allocate(bytes.size + 4)
        decoder.decode(inBuf, outBuf, false)
        outBuf.flip()
        return outBuf.toString() to inBuf.position()
    }

    private suspend fun backupCheckpoint(cfg: JobConfig) {
        try {
            val stat = jobContents.stat(cfg.checkpointPath)
            if (stat == null || stat.type != "file") return
            val sig = "${stat.size}:${stat.lastModified.orEmpty()}"
            if (sig == lastCheckpointSignature) return
            val bytes = jobContents.downloadBytes(cfg.checkpointPath)
            withContext(Dispatchers.IO) {
                val tmp = File(appContext.filesDir, "job_checkpoint.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(checkpointFile)) {
                    runCatching { checkpointFile.delete() }
                    if (!tmp.renameTo(checkpointFile)) {
                        checkpointFile.writeBytes(bytes)
                        runCatching { tmp.delete() }
                    }
                }
            }
            lastCheckpointSignature = sig
            _state.update { it.copy(lastBackupAt = System.currentTimeMillis()) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Backup checkpoint bersifat best-effort; jangan hentikan job karenanya.
            // Kegagalan koneksi akan terdeteksi oleh pengecekan kernel/log berikutnya.
        }
    }

    private suspend fun createRuntimeForResume(cfg: JobConfig): String? {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            if (!_state.value.active) return null
            attempt++
            try {
                updateStatus("Membuat runtime baru untuk melanjutkan job...")
                val key = cfg.runtimeKey ?: Key.DEFAULT
                val name = runtimeManager.createRuntime(key)
                appendLogSeparator("Runtime baru siap: ${shortName(name)}.")
                return name
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isAuthError(e)) throw e
                val msg = e.toUserMessage().take(160)
                updateStatus("Menunggu runtime baru bisa dibuat (${msg.take(90)})...")
                if (attempt == 1 || attempt % 10 == 0) {
                    appendLog("[${time()}] Gagal membuat runtime baru: $msg\n")
                }
                delay(15_000L)
            }
        }
        return null
    }

    private suspend fun checkRuntime(name: String): RuntimeCheck {
        return try {
            runtimeManager.connectionFor(name, force = true)
            RuntimeCheck.ALIVE
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthException) {
            RuntimeCheck.AUTH
        } catch (e: ColabApiException) {
            when {
                e.isAuth -> RuntimeCheck.AUTH
                e.isNotFound -> RuntimeCheck.LOST
                else -> RuntimeCheck.UNCERTAIN
            }
        } catch (e: RuntimeNotReadyException) {
            // Runtime masih ada; connectionInfo bisa muncul sebentar lagi. Jangan picu auto-resume.
            RuntimeCheck.UNCERTAIN
        } catch (e: RuntimeUnavailableException) {
            RuntimeCheck.LOST
        } catch (e: Throwable) {
            RuntimeCheck.UNCERTAIN
        }
    }

    private fun isAuthError(e: Throwable): Boolean = when (e) {
        is AuthException -> true
        is ColabApiException -> e.isAuth
        is JupyterException -> e.httpCode == 401 || e.httpCode == 403
        is ContentException -> e.httpCode == 401 || e.httpCode == 403
        else -> false
    }

    private fun finishJob(exitCode: Int) {
        appendLog("\n[${time()}] Job selesai dengan kode keluar $exitCode.\n")
        val success = exitCode == 0
        _state.update {
            it.copy(
                active = false,
                exitCode = exitCode,
                status = if (success) "Selesai — job berhasil (exit 0)."
                else "Selesai — job gagal (exit $exitCode)."
            )
        }
        jobMeta = jobMeta.copy(active = false, logOffset = remoteLogOffset)
        persistMeta()
        lastNotifiedStatus = null
        fgs.stop()
    }

    private fun failJob(message: String) {
        appendLog("\n[${time()}] $message\n")
        _state.update { it.copy(active = false, status = message) }
        jobMeta = jobMeta.copy(active = false, logOffset = remoteLogOffset)
        persistMeta()
        lastNotifiedStatus = null
        fgs.stop()
    }

    fun stopJob(reason: String = "Job dihentikan oleh pengguna.") {
        if (!_state.value.active) return
        _state.update { it.copy(active = false, status = reason) }
        appendLog("\n[${time()}] $reason\n")
        jobMeta = jobMeta.copy(active = false, logOffset = remoteLogOffset)
        persistMeta()
        val loop = jobLoopJob
        jobLoopJob = null
        loop?.cancel()
        lastNotifiedStatus = null
        fgs.stop()

        val kernel = jobKernelId
        if (kernel != null) {
            scope.launch {
                try {
                    jobJupyter.interruptKernel(kernel)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort; runtime mungkin sudah hilang.
                }
            }
        }
    }

    fun onRuntimeDeleted(runtimeName: String) {
        if (_state.value.active && jobRuntimeName == runtimeName) {
            stopJob("Job dihentikan karena runtime dihapus.")
        }
    }

    fun onForegroundSettingChanged() {
        if (!_state.value.active) return
        if (settings.useForegroundService.value) {
            lastNotifiedStatus = null
            updateStatus(_state.value.status, forceNotify = true)
        } else {
            lastNotifiedStatus = null
            fgs.stop()
        }
    }

    private fun updateStatus(status: String, forceNotify: Boolean = false) {
        val changed = _state.value.status != status
        if (changed) _state.update { it.copy(status = status) }
        if (_state.value.active && settings.useForegroundService.value) {
            if (forceNotify || (changed && status != lastNotifiedStatus)) {
                lastNotifiedStatus = status
                fgs.startOrUpdate(FGS_TITLE, status)
            }
        }
    }

    private fun appendLog(text: String) {
        if (text.isEmpty()) return
        runCatching { logFile.appendText(text) }
        _state.update { state ->
            state.copy(log = (state.log + text).takeLast(MAX_UI_LOG))
        }
    }

    private fun appendLogSeparator(message: String) {
        appendLog("\n[${time()}] $message\n")
    }

    private fun time(): String = LocalTime.now().format(TIME_FORMAT)

    private fun shortName(runtimeName: String): String =
        runtimeName.substringAfterLast('/').take(12)

    companion object {
        const val DEFAULT_CHECKPOINT = ".colabpribadi/checkpoint"
        private const val KEY_AUTO_RESUME = "auto_resume"
        private const val KEY_CHECKPOINT = "checkpoint_path"
        private const val MAX_UI_LOG = 200_000
        private const val FGS_TITLE = "Job 24/7 Colab"
        private const val SCRIPT_PATH = ".colabpribadi/job.py"
        private const val LOG_PATH = ".colabpribadi/job.log"
        private const val EXIT_PATH = ".colabpribadi/job.exit"
        private val RESERVED_PATHS = setOf(SCRIPT_PATH, LOG_PATH, EXIT_PATH)

        /** [normalized] adalah path relatif terhadap /content (hasil ContentsClient.normalizeUserPath). */
        fun isReservedCheckpointPath(normalized: String): Boolean = normalized in RESERVED_PATHS

        private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

        private val WRAPPER_CODE = """
import os, sys, traceback
base = '/content/.colabpribadi'
os.makedirs(base, exist_ok=True)
log_path = base + '/job.log'
exit_path = base + '/job.exit'
script_path = base + '/job.py'
try:
    os.remove(exit_path)
except FileNotFoundError:
    pass
log = open(log_path, 'w', buffering=1, encoding='utf-8', errors='replace')
old_out, old_err = sys.stdout, sys.stderr
sys.stdout = log
sys.stderr = log
code = 0
try:
    with open(script_path, 'r', encoding='utf-8') as f:
        source = f.read()
    ns = {'__name__': '__main__', '__file__': script_path, '__builtins__': __builtins__}
    exec(compile(source, script_path, 'exec'), ns, ns)
except SystemExit as e:
    if e.code is None:
        code = 0
    elif isinstance(e.code, int):
        code = e.code
    else:
        print(e.code)
        code = 1
except BaseException:
    traceback.print_exc()
    code = 1
finally:
    try:
        log.flush()
    except Exception:
        pass
    sys.stdout, sys.stderr = old_out, old_err
    try:
        log.close()
    except Exception:
        pass
    tmp = exit_path + '.tmp'
    with open(tmp, 'w') as f:
        f.write(str(code))
    os.replace(tmp, exit_path)
""".trimIndent()
    }
}
