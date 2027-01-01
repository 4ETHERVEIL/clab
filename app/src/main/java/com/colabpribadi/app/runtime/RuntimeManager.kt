package com.colabpribadi.app.runtime

import android.content.SharedPreferences
import com.colabpribadi.app.api.ColabApi
import com.colabpribadi.app.api.ColabApiException
import com.colabpribadi.app.api.ConnectionInfo
import com.colabpribadi.app.api.Key
import com.colabpribadi.app.api.Operation
import com.colabpribadi.app.api.Runtime
import com.colabpribadi.app.api.RuntimeSpec
import com.colabpribadi.app.api.Subscription
import com.colabpribadi.app.auth.AuthException
import com.colabpribadi.app.auth.AuthRepository
import com.colabpribadi.app.util.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import java.time.Instant
import java.util.UUID

data class RuntimeStoreState(
    val subscription: Subscription? = null,
    val specs: List<RuntimeSpec> = emptyList(),
    val runtimes: List<Runtime> = emptyList(),
    val selectedRuntimeName: String? = null,
    val activeConnection: ConnectionInfo? = null,
    val loading: Boolean = false,
    val busyAction: String? = null,
    val error: String? = null
)

/**
 * Mengelola daftar runtime, langganan, spesifikasi, pembuatan/penghapusan runtime, dan
 * connectionInfo (URL proxy + token yang berlaku ~1 jam) untuk runtime terpilih.
 */
class RuntimeManager(
    private val api: ColabApi,
    private val auth: AuthRepository,
    private val json: Json,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(RuntimeStoreState())
    val state: StateFlow<RuntimeStoreState> = _state.asStateFlow()

    private val connMutex = Mutex()
    private val refreshMutex = Mutex()
    private val actionMutex = Mutex()

    /**
     * Cache connectionInfo per nama runtime. Job 24/7 dan UI bisa memakai runtime berbeda
     * secara bersamaan, sehingga cache tidak boleh hanya menyimpan satu koneksi terakhir.
     */
    private val connCache = java.util.concurrent.ConcurrentHashMap<String, ConnectionInfo>()

    /** Callback agar JobManager dapat menghentikan job sebelum runtime-nya dihapus pengguna. */
    var onRuntimeWillDelete: (suspend (String) -> Unit)? = null

    init {
        // Segarkan token proxy Colab sebelum kedaluwarsa (~1 jam) selama aplikasi hidup.
        scope.launch {
            while (isActive) {
                delay(60_000L)
                if (auth.isLoggedIn) {
                    val name = _state.value.selectedRuntimeName
                    if (name != null) {
                        try {
                            connectionFor(name, force = false)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // Error akan ditampilkan saat aksi berikutnya / refresh manual.
                        }
                    }
                }
            }
        }
    }

    suspend fun refreshAll() {
        if (!auth.isLoggedIn) {
            onLoggedOut()
            return
        }
        if (!refreshMutex.tryLock()) return
        try {
            _state.update { it.copy(loading = true, error = null) }

            val (subRes, specsRes, runtimesRes) = coroutineScope {
                val sub = async { runCatching { api.getSubscription() } }
                val specs = async { runCatching { api.listRuntimeSpecs() } }
                val runtimes = async { runCatching { api.listRuntimes() } }
                Triple(sub.await(), specs.await(), runtimes.await())
            }

            val firstError = runtimesRes.exceptionOrNull()
                ?: specsRes.exceptionOrNull()
                ?: subRes.exceptionOrNull()

            val oldSelected = _state.value.selectedRuntimeName
            val runtimes = (runtimesRes.getOrNull() ?: _state.value.runtimes)
                .filter { it.name.isNotBlank() }
            if (runtimesRes.isSuccess) {
                val names = runtimes.map { it.name }.toSet()
                connCache.keys.retainAll(names)
            }
            val saved = prefs.getString(KEY_SELECTED, null)
            val selected = when {
                runtimes.isEmpty() -> null
                saved != null && runtimes.any { it.name == saved } -> saved
                oldSelected != null && runtimes.any { it.name == oldSelected } -> oldSelected
                else -> runtimes.first().name
            }
            if (selected == null) {
                prefs.edit().remove(KEY_SELECTED).apply()
            } else if (selected != saved) {
                prefs.edit().putString(KEY_SELECTED, selected).apply()
            }
            val cachedConn = selected?.let { sel -> connCache[sel]?.takeIf { !expiresSoon(it) } }

            _state.update { st ->
                st.copy(
                    subscription = subRes.getOrNull() ?: st.subscription,
                    specs = specsRes.getOrNull() ?: st.specs,
                    runtimes = runtimes,
                    selectedRuntimeName = selected,
                    activeConnection = cachedConn,
                    loading = false,
                    error = firstError?.let { it.toUserMessage() }
                )
            }

            if (selected != null) {
                try {
                    connectionFor(selected, force = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    _state.update { st -> st.copy(error = st.error ?: e.toUserMessage()) }
                }
            }
        } finally {
            _state.update { it.copy(loading = false) }
            refreshMutex.unlock()
        }
    }

    suspend fun connection(force: Boolean = false): ActiveConnection {
        val name = _state.value.selectedRuntimeName
            ?: throw RuntimeUnavailableException("Belum ada runtime yang dipilih. Buat runtime di tab Runtime terlebih dahulu.")
        return connectionFor(name, force)
    }

    suspend fun connectionFor(runtimeName: String, force: Boolean = false): ActiveConnection {
        if (!auth.isLoggedIn) throw AuthException("Anda belum masuk. Silakan login terlebih dahulu.")
        val name = runtimeName.trim('/')
        return connMutex.withLock {
            val cached = connCache[name]
            if (cached != null && !force && !expiresSoon(cached)) {
                _state.update { st ->
                    if (st.selectedRuntimeName == name && st.activeConnection !== cached) {
                        st.copy(activeConnection = cached)
                    } else {
                        st
                    }
                }
                return@withLock ActiveConnection(name, cached)
            }
            val rt = try {
                api.getRuntime(name)
            } catch (e: ColabApiException) {
                if (e.isNotFound) {
                    connCache.remove(name)
                    _state.update { st ->
                        if (st.selectedRuntimeName == name) st.copy(activeConnection = null) else st
                    }
                    throw RuntimeUnavailableException(
                        "Runtime tidak ditemukan. Kemungkinan sudah dihentikan otomatis oleh Colab (idle/kedaluwarsa) atau dihapus.",
                        e
                    )
                }
                throw e
            } catch (e: CancellationException) {
                throw e
            }
            val ci = rt.connectionInfo
            if (ci == null || ci.url.isBlank() || ci.token.isBlank()) {
                throw RuntimeNotReadyException("Runtime belum siap (connectionInfo belum tersedia). Coba lagi sebentar.")
            }
            connCache[name] = ci
            _state.update { st ->
                if (st.selectedRuntimeName == name) st.copy(activeConnection = ci) else st
            }
            ActiveConnection(name, ci)
        }
    }

    private fun expiresSoon(conn: ConnectionInfo): Boolean {
        val raw = conn.expireTime
        if (raw.isBlank()) return true
        val exp = runCatching { Instant.parse(raw) }.getOrNull() ?: return false
        return Instant.now().plusSeconds(300).isAfter(exp)
    }

    suspend fun selectRuntime(name: String) {
        if (!auth.isLoggedIn) throw AuthException("Anda belum masuk. Silakan login terlebih dahulu.")
        prefs.edit().putString(KEY_SELECTED, name).apply()
        val cached = connCache[name]?.takeIf { !expiresSoon(it) }
        _state.update { st ->
            st.copy(
                selectedRuntimeName = name,
                activeConnection = cached,
                error = null
            )
        }
        try {
            connectionFor(name, force = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _state.update { st -> st.copy(error = e.toUserMessage()) }
        }
    }

    /**
     * Membuat runtime baru lewat Colab API, mem-poll operasi, memilih runtime tersebut,
     * lalu menunggu connectionInfo tersedia. Mengembalikan nama runtime (runtimes/...).
     */
    suspend fun createRuntime(spec: Key): String {
        if (!auth.isLoggedIn) throw AuthException("Anda belum masuk. Silakan login terlebih dahulu.")
        return actionMutex.withLock {
            _state.update { it.copy(busyAction = "Membuat runtime ${spec.label()}...", error = null) }
            try {
                val createdName = createRuntimeInternal(spec)
                val list = runCatching { api.listRuntimes() }.getOrNull()
                val oldSelected = _state.value.selectedRuntimeName
                prefs.edit().putString(KEY_SELECTED, createdName).apply()
                val cached = if (oldSelected == createdName) {
                    connCache[createdName]?.takeIf { !expiresSoon(it) }
                } else {
                    null
                }
                _state.update { st ->
                    val updatedList = list ?: st.runtimes
                    st.copy(
                        runtimes = if (updatedList.any { it.name == createdName }) {
                            updatedList
                        } else {
                            listOf(Runtime(name = createdName, runtimeSpec = spec)) + updatedList
                        },
                        selectedRuntimeName = createdName,
                        activeConnection = cached,
                        busyAction = null,
                        error = null
                    )
                }
                try {
                    connectionFor(createdName, force = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    _state.update { st -> st.copy(error = e.toUserMessage()) }
                }
                createdName
            } catch (e: CancellationException) {
                _state.update { it.copy(busyAction = null) }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(busyAction = null, error = e.toUserMessage()) }
                throw e
            }
        }
    }

    private suspend fun createRuntimeInternal(spec: Key): String {
        val requestId = UUID.randomUUID().toString()
        val knownNames = _state.value.runtimes.map { it.name }.toSet()
        val deadline = System.currentTimeMillis() + CREATE_TIMEOUT_MS
        var operation: Operation? = null
        var lastError: Throwable? = null

        // Jika gateway membalas DEADLINE_EXCEEDED, operasi mungkin tetap berjalan.
        // Dokumentasi Colab: ulangi panggilan yang sama persis dengan requestId yang sama.
        while (System.currentTimeMillis() < deadline) {
            try {
                operation = api.createRuntime(spec, requestId)
                lastError = null
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: ColabApiException) {
                if (e.isDeadlineExceeded) {
                    lastError = e
                    delay(3500L)
                } else {
                    throw e
                }
            }
        }
        var op = operation ?: throw (lastError
            ?: ColabApiException(0, message = "Waktu habis membuat runtime."))

        while (!op.done) {
            if (System.currentTimeMillis() >= deadline) {
                throw ColabApiException(0, message = "Waktu habis menunggu runtime selesai dibuat.")
            }
            delay(2000L)
            try {
                op = api.getOperation(op.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ColabApiException) {
                if (e.isDeadlineExceeded || e.isUnavailable) {
                    delay(1500L)
                } else {
                    throw e
                }
            }
        }

        op.error?.let { st ->
            throw ColabApiException(
                httpCode = 0,
                rpcCode = st.code,
                message = st.message.ifBlank { "Operasi pembuatan runtime gagal." }
            )
        }

        val fromResponse = op.response?.let { resp ->
            runCatching { json.decodeFromJsonElement<Runtime>(resp) }.getOrNull()
        }
        var name = fromResponse?.name?.takeIf { it.isNotBlank() }

        if (name == null) {
            // Respons operasi tidak selalu menyertakan Runtime; cari runtime baru di daftar.
            val listDeadline = System.currentTimeMillis() + 30_000L
            while (System.currentTimeMillis() < listDeadline && name == null) {
                val list = runCatching { api.listRuntimes() }.getOrNull()
                if (list != null) {
                    name = list.firstOrNull { it.name.isNotBlank() && it.name !in knownNames }?.name
                        ?: list.firstOrNull { it.name.isNotBlank() }?.name
                }
                if (name == null) delay(2000L)
            }
        }
        val runtimeName = name
            ?: throw ColabApiException(0, message = "Runtime berhasil dibuat tetapi tidak ditemukan di daftar runtime.")

        if (fromResponse?.connectionInfo?.url?.isNotBlank() == true &&
            fromResponse.connectionInfo.token.isNotBlank()
        ) {
            return runtimeName
        }

        // Tunggu sampai connectionInfo (URL proxy + token) tersedia.
        val connDeadline = System.currentTimeMillis() + 60_000L
        while (System.currentTimeMillis() < connDeadline) {
            val rt = runCatching { api.getRuntime(runtimeName) }.getOrNull()
            val ci = rt?.connectionInfo
            if (ci != null && ci.url.isNotBlank() && ci.token.isNotBlank()) break
            delay(2000L)
        }
        return runtimeName
    }

    suspend fun deleteRuntime(name: String) {
        if (!auth.isLoggedIn) throw AuthException("Anda belum masuk. Silakan login terlebih dahulu.")
        actionMutex.withLock {
            _state.update { it.copy(busyAction = "Menghapus runtime...", error = null) }
            try {
                try {
                    onRuntimeWillDelete?.invoke(name)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Job manager menangani errornya sendiri; penghapusan tetap dilanjutkan.
                }
                try {
                    api.deleteRuntime(name, allowMissing = true)
                } catch (e: ColabApiException) {
                    if (!e.isNotFound) throw e
                }
                connCache.remove(name)
                val oldSelected = _state.value.selectedRuntimeName
                val remaining = _state.value.runtimes.filter { it.name != name }
                val newSelected = if (oldSelected == name) remaining.firstOrNull()?.name else oldSelected
                if (newSelected == null) {
                    prefs.edit().remove(KEY_SELECTED).apply()
                } else {
                    prefs.edit().putString(KEY_SELECTED, newSelected).apply()
                }
                _state.update { st ->
                    val newConn = if (oldSelected == name) {
                        newSelected?.let { sel -> connCache[sel]?.takeIf { !expiresSoon(it) } }
                    } else {
                        st.activeConnection
                    }
                    st.copy(
                        runtimes = remaining,
                        selectedRuntimeName = newSelected,
                        activeConnection = newConn,
                        busyAction = null,
                        error = null
                    )
                }
                if (newSelected != null) {
                    try {
                        connectionFor(newSelected, force = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        _state.update { st -> st.copy(error = e.toUserMessage()) }
                    }
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(busyAction = null) }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(busyAction = null, error = e.toUserMessage()) }
                throw e
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun onLoggedOut() {
        connCache.clear()
        prefs.edit().remove(KEY_SELECTED).apply()
        _state.value = RuntimeStoreState()
    }

    fun runtimeByName(name: String?): Runtime? =
        name?.let { n -> _state.value.runtimes.firstOrNull { it.name == n } }

    companion object {
        private const val KEY_SELECTED = "selected_runtime_name"
        private const val CREATE_TIMEOUT_MS = 8 * 60 * 1000L
    }
}
