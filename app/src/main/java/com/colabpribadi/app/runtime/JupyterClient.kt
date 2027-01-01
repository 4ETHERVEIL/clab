package com.colabpribadi.app.runtime

import com.colabpribadi.app.api.ConnectionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.time.Instant
import java.util.UUID

data class KernelInfo(
    val id: String,
    val name: String?,
    val executionState: String?
)

/**
 * Klien protokol Jupyter di balik Colab runtime proxy.
 *
 * Autentikasi memakai header X-Colab-Runtime-Proxy-Token. Bila proxy membalas 401/403,
 * klien meminta [ConnectionProvider] mengambil connectionInfo terbaru (token proxy
 * Colab berlaku sekitar 1 jam) lalu mencoba lagi satu kali.
 */
class JupyterClient(
    private val http: OkHttpClient,
    private val json: Json,
    private val provider: ConnectionProvider
) {

    private class WsAuthException : Exception("WebSocket unauthorized")

    private sealed interface WsEvent {
        data class Message(val frame: JsonObject) : WsEvent
        data class Closed(val code: Int, val reason: String) : WsEvent
        data class Failure(val throwable: Throwable, val httpCode: Int?) : WsEvent
    }

    private suspend fun httpCall(
        method: String,
        build: (HttpUrl.Builder) -> Unit,
        body: RequestBody? = null,
        allowNotFound: Boolean = false
    ): Pair<Int, String>? {
        var force = false
        for (attempt in 0..1) {
            val ac = provider(force)
            val url = ac.connection.url.toHttpUrl().newBuilder().apply(build).build()
            val req = Request.Builder()
                .url(url)
                .header("X-Colab-Runtime-Proxy-Token", ac.connection.token)
                .header("Accept", "application/json")
                .method(method, body)
                .build()
            val (code, text) = withContext(Dispatchers.IO) {
                try {
                    http.newCall(req).execute().use { r ->
                        r.code to r.body?.string().orEmpty()
                    }
                } catch (e: IOException) {
                    throw JupyterException(
                        "Tidak dapat terhubung ke runtime Colab. Periksa koneksi internet Anda.",
                        cause = e
                    )
                }
            }
            if (code in 200..299) return code to text
            if (allowNotFound && code == 404) return null
            if ((code == 401 || code == 403) && attempt == 0) {
                force = true
                continue
            }
            throw JupyterException(
                "Permintaan Jupyter gagal (HTTP $code): ${parseJupyterError(text)}",
                httpCode = code,
                responseBody = text
            )
        }
        throw JupyterException("Akses ke runtime Colab ditolak.")
    }

    private fun parseJupyterError(text: String): String {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        return obj?.get("message")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj?.get("reason")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: text.take(300).ifBlank { "tanpa keterangan" }
    }

    private fun parseKernel(obj: JsonObject, fallbackId: String = ""): KernelInfo = KernelInfo(
        id = obj["id"]?.jsonPrimitive?.contentOrNull ?: fallbackId,
        name = obj["name"]?.jsonPrimitive?.contentOrNull,
        executionState = obj["execution_state"]?.jsonPrimitive?.contentOrNull
    )

    suspend fun listKernels(): List<KernelInfo> {
        val (_, text) = httpCall("GET", { it.addPathSegments("api/kernels") }) ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            runCatching { parseKernel(el.jsonObject) }.getOrNull()?.takeIf { it.id.isNotBlank() }
        }
    }

    suspend fun getKernel(kernelId: String): KernelInfo? {
        val res = httpCall(
            "GET",
            { it.addPathSegments("api/kernels").addPathSegment(kernelId) },
            allowNotFound = true
        ) ?: return null
        val obj = runCatching { json.parseToJsonElement(res.second).jsonObject }.getOrNull() ?: return null
        return parseKernel(obj, fallbackId = kernelId).takeIf { it.id.isNotBlank() }
    }

    /** Memakai kernel Python yang sudah ada, atau membuat kernel Python3 baru. */
    suspend fun ensureKernel(): String {
        val kernels = listKernels()
        val python = kernels.firstOrNull {
            it.name == "python3" || it.name == "python"
        } ?: kernels.firstOrNull {
            it.name.isNullOrBlank() || it.name!!.startsWith("python", ignoreCase = true)
        }
        if (python != null) return python.id

        val (_, text) = httpCall(
            "POST",
            { it.addPathSegments("api/kernels") },
            body = "{}".toRequestBody(JSON_MEDIA)
        ) ?: throw JupyterException("Gagal membuat kernel baru.")
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val id = obj?.get("id")?.jsonPrimitive?.contentOrNull
        if (!id.isNullOrBlank()) return id

        val again = listKernels().firstOrNull {
            it.name == "python3" || it.name == "python" || it.name.isNullOrBlank()
        } ?: throw JupyterException("Kernel baru dibuat tetapi ID-nya tidak ditemukan.")
        return again.id
    }

    suspend fun interruptKernel(kernelId: String) {
        httpCall(
            "POST",
            { it.addPathSegments("api/kernels").addPathSegment(kernelId).addPathSegment("interrupt") },
            body = "{}".toRequestBody(JSON_MEDIA)
        )
    }

    suspend fun restartKernel(kernelId: String) {
        httpCall(
            "POST",
            { it.addPathSegments("api/kernels").addPathSegment(kernelId).addPathSegment("restart") },
            body = "{}".toRequestBody(JSON_MEDIA)
        )
    }

    suspend fun deleteKernel(kernelId: String) {
        httpCall(
            "DELETE",
            { it.addPathSegments("api/kernels").addPathSegment(kernelId) },
            allowNotFound = true
        )
    }

    /**
     * Menjalankan [code] di [kernelId] dan mengalirkan output sampai status kernel kembali idle.
     * Melempar [JupyterDisconnectedException] bila koneksi WebSocket terputus sebelum selesai.
     */
    suspend fun execute(kernelId: String, code: String, onEvent: suspend (ExecEvent) -> Unit) {
        var force = false
        for (attempt in 0..1) {
            val ac = provider(force)
            try {
                executeOnConnection(ac.connection, kernelId, code, waitForStart = false, onEvent = onEvent)
                return
            } catch (e: WsAuthException) {
                if (attempt == 0) {
                    force = true
                    continue
                }
                throw JupyterException("Akses WebSocket ke runtime ditolak. Coba pilih ulang runtime.")
            }
        }
    }

    /**
     * Mengirim satu execute_request lalu menutup WebSocket segera setelah kernel mulai
     * mengeksekusi (status busy / execute_input). Eksekusi tetap berjalan di server (detached).
     */
    suspend fun startDetached(kernelId: String, code: String) {
        var force = false
        for (attempt in 0..1) {
            val ac = provider(force)
            try {
                executeOnConnection(ac.connection, kernelId, code, waitForStart = true, onEvent = {})
                return
            } catch (e: WsAuthException) {
                if (attempt == 0) {
                    force = true
                    continue
                }
                throw JupyterException("Akses WebSocket ke runtime ditolak.")
            }
        }
    }

    private suspend fun executeOnConnection(
        conn: ConnectionInfo,
        kernelId: String,
        code: String,
        waitForStart: Boolean,
        onEvent: suspend (ExecEvent) -> Unit
    ) {
        val sessionId = UUID.randomUUID().toString()
        val msgId = UUID.randomUUID().toString()

        // OkHttp melakukan upgrade WebSocket dari URL http/https biasa.
        val wsUrl = conn.url.toHttpUrl().newBuilder()
            .addPathSegments("api/kernels")
            .addPathSegment(kernelId)
            .addPathSegment("channels")
            .addQueryParameter("session_id", sessionId)
            .build()

        val channel = Channel<WsEvent>(Channel.UNLIMITED)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val sent = webSocket.send(buildExecuteFrame(msgId, sessionId, code).toString())
                if (!sent) {
                    channel.trySend(
                        WsEvent.Failure(IOException("Gagal mengirim permintaan eksekusi."), null)
                    )
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                channel.trySend(WsEvent.Message(obj))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                onMessage(webSocket, bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                channel.trySend(WsEvent.Closed(code, reason))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                channel.trySend(WsEvent.Failure(t, response?.code))
            }
        }

        val request = Request.Builder()
            .url(wsUrl)
            .header("X-Colab-Runtime-Proxy-Token", conn.token)
            .build()
        val ws = http.newWebSocket(request, listener)

        try {
            if (waitForStart) {
                try {
                    withTimeout(20_000L) {
                        consume(channel, msgId, waitForStart = true, onEvent = onEvent)
                    }
                } catch (e: TimeoutCancellationException) {
                    throw JupyterException("Waktu habis menunggu kernel memulai job. Coba lagi.")
                }
            } else {
                consume(channel, msgId, waitForStart = false, onEvent = onEvent)
            }
        } finally {
            ws.close(1000, "done")
        }
    }

    private suspend fun consume(
        channel: Channel<WsEvent>,
        msgId: String,
        waitForStart: Boolean,
        onEvent: suspend (ExecEvent) -> Unit
    ) {
        for (event in channel) {
            when (event) {
                is WsEvent.Message -> {
                    val frame = event.frame
                    val header = frame["header"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: continue
                    val parent = frame["parent_header"]?.let { runCatching { it.jsonObject }.getOrNull() }
                    val parentId = parent?.get("msg_id")?.jsonPrimitive?.contentOrNull
                    if (parentId != msgId) continue
                    val msgType = header["msg_type"]?.jsonPrimitive?.contentOrNull ?: continue
                    val content = frame["content"]?.let { runCatching { it.jsonObject }.getOrNull() }
                        ?: buildJsonObject { }

                    if (waitForStart) {
                        if (msgType == "execute_input") return
                        if (msgType == "status" &&
                            content["execution_state"]?.jsonPrimitive?.contentOrNull == "busy"
                        ) return
                        if (msgType == "error") {
                            val ename = content["ename"]?.jsonPrimitive?.contentOrNull ?: "Error"
                            val evalue = content["evalue"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            throw JupyterException("Kernel menolak job: $ename: $evalue")
                        }
                        if (msgType == "status" &&
                            content["execution_state"]?.jsonPrimitive?.contentOrNull == "idle"
                        ) {
                            throw JupyterException("Kernel kembali idle sebelum job sempat berjalan.")
                        }
                        continue
                    }

                    when (msgType) {
                        "stream" -> {
                            val text = content["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val name = content["name"]?.jsonPrimitive?.contentOrNull ?: "stdout"
                            if (text.isNotEmpty()) onEvent(ExecEvent.Stream(name, text))
                        }

                        "execute_input" -> {
                            val count = content["execution_count"]?.let { el ->
                                runCatching { el.jsonPrimitive.intOrNull }.getOrNull()
                            }
                            onEvent(ExecEvent.Executed(count))
                        }

                        "display_data", "execute_result", "update_display_data" -> {
                            val dataObj = content["data"]?.let { runCatching { it.jsonObject }.getOrNull() }
                            if (dataObj != null) {
                                val map = dataObj.mapValues { (_, v) -> jsonElementToText(v) }
                                val count = content["execution_count"]?.let { el ->
                                    runCatching { el.jsonPrimitive.intOrNull }.getOrNull()
                                }
                                val outputType = if (msgType == "update_display_data") {
                                    "display_data"
                                } else {
                                    msgType
                                }
                                onEvent(ExecEvent.Display(map, count, outputType))
                            }
                        }

                        "error" -> {
                            val ename = content["ename"]?.jsonPrimitive?.contentOrNull ?: "Error"
                            val evalue = content["evalue"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val traceback = content["traceback"]?.let { tb ->
                                runCatching {
                                    tb.jsonArray.joinToString("\n") { line ->
                                        runCatching { line.jsonPrimitive.contentOrNull }.getOrNull()
                                            ?: line.toString()
                                    }
                                }.getOrNull()
                            }.orEmpty()
                            onEvent(ExecEvent.Error(ename, evalue, traceback))
                        }

                        "clear_output" -> {
                            val wait = content["wait"]?.jsonPrimitive?.booleanOrNull ?: false
                            onEvent(ExecEvent.ClearOutput(wait))
                        }

                        "status" -> {
                            when (content["execution_state"]?.jsonPrimitive?.contentOrNull) {
                                "busy" -> onEvent(ExecEvent.Busy(true))
                                "idle" -> return
                            }
                        }
                    }
                }

                is WsEvent.Closed -> {
                    if (waitForStart) {
                        throw JupyterException("Koneksi WebSocket ditutup sebelum job dimulai.")
                    }
                    throw JupyterDisconnectedException(
                        "Koneksi ke kernel terputus (code ${event.code}" +
                            (if (event.reason.isNotBlank()) ": ${event.reason}" else "") + ")."
                    )
                }

                is WsEvent.Failure -> {
                    if (event.httpCode == 401 || event.httpCode == 403) throw WsAuthException()
                    val msg = event.throwable.message ?: "Koneksi WebSocket gagal"
                    if (waitForStart) {
                        throw JupyterException("Gagal membuka WebSocket ke kernel: $msg", cause = event.throwable)
                    }
                    throw JupyterDisconnectedException("Koneksi ke kernel terputus: $msg", event.throwable)
                }
            }
        }
        throw JupyterDisconnectedException("Koneksi ke kernel berakhir sebelum eksekusi selesai.")
    }

    private fun jsonElementToText(element: JsonElement): String = when (element) {
        is JsonPrimitive -> element.contentOrNull ?: element.toString()
        is JsonArray -> element.joinToString("") { child ->
            if (child is JsonPrimitive) child.contentOrNull ?: child.toString() else child.toString()
        }
        else -> element.toString()
    }

    private fun buildExecuteFrame(msgId: String, sessionId: String, code: String): JsonObject =
        buildJsonObject {
            put("channel", "shell")
            put("header", buildJsonObject {
                put("msg_id", msgId)
                put("username", "colab-pribadi")
                put("session", sessionId)
                put("date", Instant.now().toString())
                put("msg_type", "execute_request")
                put("version", "5.3")
            })
            put("parent_header", buildJsonObject { })
            put("metadata", buildJsonObject { })
            put("content", buildJsonObject {
                put("code", code)
                put("silent", false)
                put("store_history", true)
                put("user_expressions", buildJsonObject { })
                put("allow_stdin", false)
                put("stop_on_error", true)
            })
            put("buffers", buildJsonArray { })
        }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
    }
}

class JupyterDisconnectedException(message: String, cause: Throwable? = null) : JupyterException(message, cause = cause)
