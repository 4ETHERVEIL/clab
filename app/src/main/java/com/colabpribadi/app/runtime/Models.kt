package com.colabpribadi.app.runtime

import com.colabpribadi.app.api.ConnectionInfo

data class ActiveConnection(
    val runtimeName: String,
    val connection: ConnectionInfo
)

/** Membuat/menyegarkan koneksi runtime (token proxy Colab) secara malas. */
typealias ConnectionProvider = suspend (force: Boolean) -> ActiveConnection

open class RuntimeUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Runtime ada, tetapi connectionInfo (URL proxy + token) belum tersedia. */
class RuntimeNotReadyException(message: String) : RuntimeUnavailableException(message)

open class JupyterException(
    override val message: String,
    val httpCode: Int = 0,
    val responseBody: String? = null,
    cause: Throwable? = null
) : Exception(message, cause)

open class ContentException(
    override val message: String,
    val httpCode: Int = 0,
    cause: Throwable? = null
) : Exception(message, cause)

class ContentNotFoundException(message: String = "Berkas atau folder tidak ditemukan.") : ContentException(message, 404)

sealed interface ExecEvent {
    data class Stream(val name: String, val text: String) : ExecEvent
    data class Display(
        val data: Map<String, String>,
        val executionCount: Int? = null,
        val outputType: String = "display_data"
    ) : ExecEvent

    data class Error(val ename: String, val evalue: String, val traceback: String) : ExecEvent
    data class Executed(val executionCount: Int?) : ExecEvent
    data class Busy(val executing: Boolean) : ExecEvent
    data class ClearOutput(val wait: Boolean) : ExecEvent
}
