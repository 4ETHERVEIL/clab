package com.colabpribadi.app.api

import com.colabpribadi.app.auth.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable
data class Key(
    val variant: String = "VARIANT_CPU",
    val shape: String = "SHAPE_STANDARD",
    val accelerator: String = "NONE"
) {
    fun label(): String {
        val accel = accelerator.uppercase()
        val highMem = shape == "SHAPE_HIGHMEM"
        return when (variant) {
            "VARIANT_GPU" -> "GPU $accel" + if (highMem) " High-RAM" else ""
            "VARIANT_TPU" -> "TPU $accel" + if (highMem) " High-RAM" else ""
            else -> if (highMem) "CPU High-RAM" else "CPU Standar"
        }
    }

    companion object {
        val DEFAULT = Key("VARIANT_CPU", "SHAPE_STANDARD", "NONE")
    }
}

@Serializable
data class ConnectionInfo(
    val token: String = "",
    val expireTime: String = "",
    val url: String = ""
)

@Serializable
data class Runtime(
    val name: String = "",
    val connectionInfo: ConnectionInfo? = null,
    val runtimeSpec: Key? = null,
    val version: String? = null
)

@Serializable
data class RuntimeSpec(
    val key: Key = Key(),
    val eligible: Boolean = false
)

@Serializable
data class Subscription(
    val name: String = "",
    val tier: String = ""
)

@Serializable
private data class ListRuntimeSpecsResponse(
    val runtimeSpecs: List<RuntimeSpec> = emptyList()
)

@Serializable
private data class ListRuntimesResponse(
    val runtimes: List<Runtime> = emptyList()
)

@Serializable
data class RpcStatus(
    val code: Int = 0,
    val message: String = ""
)

@Serializable
data class Operation(
    val name: String = "",
    val done: Boolean = false,
    val error: RpcStatus? = null,
    val response: JsonObject? = null
)

@Serializable
private data class CreateRuntimeRequest(
    val runtimeSpec: Key
)

class ColabApiException(
    val httpCode: Int,
    val rpcCode: Int? = null,
    val rpcStatus: String? = null,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause) {
    val isAuth: Boolean get() = httpCode == 401 || rpcCode == 16 || rpcStatus == "UNAUTHENTICATED"
    val isNotFound: Boolean get() = httpCode == 404 || rpcCode == 5 || rpcStatus == "NOT_FOUND"
    val isDeadlineExceeded: Boolean get() = rpcCode == 4 || rpcStatus == "DEADLINE_EXCEEDED" || httpCode == 504 || httpCode == 408
    val isUnavailable: Boolean get() = rpcCode == 14 || rpcStatus == "UNAVAILABLE" || httpCode == 503
}

/**
 * Klien REST resmi Google Colab API (https://colaboratory.googleapis.com, v1beta).
 * Semua permintaan memakai access token OAuth milik pengguna.
 */
class ColabApi(
    private val http: OkHttpClient,
    private val json: Json,
    private val auth: AuthRepository
) {
    private val baseUrl = "https://colaboratory.googleapis.com/".toHttpUrl()

    private suspend fun request(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: String? = null
    ): JsonElement? = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            val token = auth.freshAccessToken(force = attempt > 0)
            val urlBuilder = baseUrl.newBuilder().addPathSegments(path.trim('/'))
            query.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
            val requestBody = when {
                body != null -> body.toRequestBody(JSON_MEDIA)
                method == "POST" || method == "PUT" || method == "PATCH" ->
                    "{}".toRequestBody(JSON_MEDIA)
                else -> null
            }
            val req = Request.Builder()
                .url(urlBuilder.build())
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .method(method, requestBody)
                .build()

            val response = try {
                http.newCall(req).execute()
            } catch (e: IOException) {
                throw ColabApiException(
                    httpCode = 0,
                    message = "Tidak dapat terhubung ke Google Colab. Periksa koneksi internet Anda.",
                    cause = e
                )
            }
            val (code, text) = response.use { r ->
                val t = try {
                    r.body?.string().orEmpty()
                } catch (e: IOException) {
                    throw ColabApiException(
                        httpCode = r.code,
                        message = "Gagal membaca respons Google Colab.",
                        cause = e
                    )
                }
                r.code to t
            }

            if (code in 200..299) {
                if (text.isBlank()) return@withContext null
                return@withContext try {
                    json.parseToJsonElement(text)
                } catch (t: Throwable) {
                    throw ColabApiException(code, message = "Respons Google tidak dapat dibaca.")
                }
            }

            val ex = parseError(code, text)
            if (ex.isAuth && attempt == 0) {
                continue // coba sekali lagi dengan token yang dipaksa refresh
            }
            throw ex
        }
        throw ColabApiException(0, message = "Permintaan ke Google Colab gagal.")
    }

    private fun parseError(httpCode: Int, text: String): ColabApiException {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val err = root?.get("error")?.let { runCatching { it.jsonObject }.getOrNull() } ?: root
        val rpcCode = err?.get("code")?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
        val status = err?.get("status")?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
        val message = err?.get("message")?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
            ?: text.take(400).ifBlank { "HTTP $httpCode" }
        return ColabApiException(httpCode, rpcCode, status, message)
    }

    private inline fun <reified T> decode(element: JsonElement?): T? =
        element?.let { json.decodeFromJsonElement<T>(it) }

    suspend fun getSubscription(): Subscription =
        decode<Subscription>(request("GET", "v1beta/subscription"))
            ?: throw ColabApiException(0, message = "Langganan tidak dapat dibaca.")

    suspend fun listRuntimeSpecs(): List<RuntimeSpec> =
        decode<ListRuntimeSpecsResponse>(request("GET", "v1beta/runtimespecs"))?.runtimeSpecs.orEmpty()

    suspend fun listRuntimes(): List<Runtime> =
        decode<ListRuntimesResponse>(request("GET", "v1beta/runtimes"))?.runtimes.orEmpty()

    suspend fun getRuntime(name: String): Runtime =
        decode<Runtime>(request("GET", "v1beta/${name.trim('/')}"))
            ?: throw ColabApiException(0, message = "Runtime tidak dapat dibaca.")

    suspend fun createRuntime(spec: Key, requestId: String): Operation {
        val body = json.encodeToString(CreateRuntimeRequest(spec))
        return decode<Operation>(
            request(
                method = "POST",
                path = "v1beta/runtimes",
                query = mapOf("requestId" to requestId),
                body = body
            )
        ) ?: throw ColabApiException(0, message = "Operasi pembuatan runtime tidak dapat dibaca.")
    }

    suspend fun getOperation(name: String): Operation =
        decode<Operation>(request("GET", "v1beta/${name.trim('/')}"))
            ?: throw ColabApiException(0, message = "Operasi tidak dapat dibaca.")

    suspend fun deleteRuntime(name: String, allowMissing: Boolean = true) {
        request(
            method = "DELETE",
            path = "v1beta/${name.trim('/')}",
            query = mapOf("allowMissing" to allowMissing.toString())
        )
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
