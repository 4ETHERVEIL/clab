package com.colabpribadi.app.runtime

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.min

data class RemoteEntry(
    val name: String,
    val path: String,
    val type: String,
    val size: Long?,
    val lastModified: String?,
    val mimeType: String?
) {
    val isDirectory: Boolean get() = type == "directory"
}

data class FileStat(
    val type: String,
    val size: Long,
    val lastModified: String?
)

data class RangeChunk(
    val bytes: ByteArray,
    val nextOffset: Long,
    val eof: Boolean
)

/**
 * Klien Jupyter Contents API + endpoint /files/ di runtime Colab.
 * Semua path adalah relatif terhadap root Jupyter, yaitu /content.
 */
class ContentsClient(
    private val http: OkHttpClient,
    private val json: Json,
    private val provider: ConnectionProvider
) {

    private data class RawResponse(
        val code: Int,
        val bytes: ByteArray,
        val contentRange: String?,
        val errorText: String
    )

    private suspend fun rawRequest(
        method: String,
        build: (HttpUrl.Builder) -> Unit,
        body: RequestBody? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        allowNotFound: Boolean = false
    ): RawResponse? {
        var force = false
        for (attempt in 0..1) {
            val ac = provider(force)
            val url = ac.connection.url.toHttpUrl().newBuilder().apply(build).build()
            val builder = Request.Builder()
                .url(url)
                .header("X-Colab-Runtime-Proxy-Token", ac.connection.token)
                .header("Accept", "application/json, */*")
                .method(method, body)
            extraHeaders.forEach { (k, v) -> builder.header(k, v) }
            val raw = withContext(Dispatchers.IO) {
                try {
                    http.newCall(builder.build()).execute().use { r ->
                        RawResponse(
                            code = r.code,
                            bytes = r.body?.bytes() ?: ByteArray(0),
                            contentRange = r.header("Content-Range"),
                            errorText = ""
                        )
                    }
                } catch (e: IOException) {
                    throw ContentException("Tidak dapat terhubung ke penyimpanan runtime Colab.", cause = e)
                }
            }
            if (raw.code in 200..299) return raw
            if (allowNotFound && raw.code == 404) return null
            if ((raw.code == 401 || raw.code == 403) && attempt == 0) {
                force = true
                continue
            }
            val text = raw.bytes.toString(Charsets.UTF_8)
            val message = parseErrorText(text)
            if (raw.code == 404) {
                throw ContentNotFoundException(message)
            }
            throw ContentException("Permintaan berkas gagal (HTTP ${raw.code}): $message", raw.code)
        }
        throw ContentException("Akses ke penyimpanan runtime ditolak.", 401)
    }

    private fun parseErrorText(text: String): String {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        return obj?.get("message")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: text.take(300).ifBlank { "tanpa keterangan" }
    }

    private suspend fun jsonRequest(
        method: String,
        build: (HttpUrl.Builder) -> Unit,
        body: String? = null,
        allowNotFound: Boolean = false
    ): JsonObject? {
        val raw = rawRequest(
            method = method,
            build = build,
            body = body?.toRequestBody(JSON_MEDIA),
            allowNotFound = allowNotFound
        ) ?: return null
        val text = raw.bytes.toString(Charsets.UTF_8)
        if (text.isBlank()) return null
        return runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
    }

    private fun HttpUrl.Builder.contentsPath(rel: String) {
        addPathSegments("api/contents")
        if (rel.isNotEmpty()) addPathSegments(rel)
    }

    private fun HttpUrl.Builder.filesPath(rel: String) {
        addPathSegment("files")
        if (rel.isNotEmpty()) addPathSegments(rel)
    }

    private fun parseEntry(obj: JsonObject): RemoteEntry? {
        val path = obj["path"]?.jsonPrimitive?.contentOrNull?.trimStart('/') ?: return null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: path.substringAfterLast('/')
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "file"
        val size = (obj["size"] as? JsonPrimitive)?.longOrNull
        val lastModified = obj["last_modified"]?.jsonPrimitive?.contentOrNull
        val mime = (obj["mimetype"] ?: obj["mimeType"])?.let {
            runCatching { it.jsonPrimitive.contentOrNull }.getOrNull()
        }
        return RemoteEntry(name, path, type, size, lastModified, mime)
    }

    private fun clean(rel: String): String = rel.trim().trimStart('/').trimEnd('/')

    suspend fun list(path: String): List<RemoteEntry> {
        val rel = clean(path)
        val obj = jsonRequest(
            method = "GET",
            build = {
                it.contentsPath(rel)
                it.addQueryParameter("content", "1")
            },
            allowNotFound = true
        ) ?: throw ContentNotFoundException("Folder /content/${rel.ifEmpty { "" }} tidak ditemukan.")
        return when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "directory" -> {
                val arr: JsonArray = obj["content"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: JsonArray(emptyList())
                arr.mapNotNull { el -> runCatching { parseEntry(el.jsonObject) }.getOrNull() }
                    .sortedWith(
                        compareBy<RemoteEntry> { if (it.isDirectory) 0 else 1 }
                            .thenBy { it.name.lowercase() }
                    )
            }
            "file" -> listOfNotNull(parseEntry(obj))
            else -> emptyList()
        }
    }

    suspend fun stat(path: String): FileStat? {
        val rel = clean(path)
        if (rel.isEmpty()) return FileStat("directory", 0, null)
        val obj = jsonRequest(
            method = "GET",
            build = {
                it.contentsPath(rel)
                it.addQueryParameter("content", "0")
            },
            allowNotFound = true
        ) ?: return null
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val size = (obj["size"] as? JsonPrimitive)?.longOrNull ?: 0L
        val last = obj["last_modified"]?.jsonPrimitive?.contentOrNull
        return FileStat(type, size, last)
    }

    suspend fun downloadBytes(path: String): ByteArray {
        val rel = clean(path)
        if (rel.isEmpty()) throw ContentException("Path berkas kosong.")
        val raw = rawRequest("GET", { it.filesPath(rel) })
            ?: throw ContentNotFoundException()
        return raw.bytes
    }

    /**
     * Membaca sebagian berkas mulai [offset]. Memakai HTTP Range; bila server mengabaikan
     * Range (HTTP 200), fallback memotong byte dari awal.
     */
    suspend fun readFrom(path: String, offset: Long, maxBytes: Int = 256 * 1024): RangeChunk {
        val rel = clean(path)
        if (rel.isEmpty()) throw ContentException("Path berkas kosong.")
        var force = false
        for (attempt in 0..1) {
            val ac = provider(force)
            val url = ac.connection.url.toHttpUrl().newBuilder().apply { filesPath(rel) }.build()
            val req = Request.Builder()
                .url(url)
                .header("X-Colab-Runtime-Proxy-Token", ac.connection.token)
                .header("Range", "bytes=$offset-")
                .method("GET", null)
                .build()
            val raw = withContext(Dispatchers.IO) {
                try {
                    http.newCall(req).execute().use { r ->
                        val code = r.code
                        when {
                            code == 206 -> {
                                val cr = r.header("Content-Range")
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(16 * 1024)
                                var remaining = maxBytes
                                val stream = r.body?.byteStream()
                                while (remaining > 0 && stream != null) {
                                    val n = stream.read(buf, 0, min(buf.size, remaining))
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                    remaining -= n
                                }
                                RawResponse(code, out.toByteArray(), cr, "")
                            }
                            code in 200..299 -> RawResponse(
                                code,
                                r.body?.bytes() ?: ByteArray(0),
                                r.header("Content-Range"),
                                ""
                            )
                            else -> RawResponse(code, ByteArray(0), null, r.body?.string().orEmpty())
                        }
                    }
                } catch (e: IOException) {
                    throw ContentException("Tidak dapat membaca berkas dari runtime Colab.", cause = e)
                }
            }
            if (raw.code == 401 || raw.code == 403) {
                if (attempt == 0) {
                    force = true
                    continue
                }
                throw ContentException("Akses ke berkas runtime ditolak.", raw.code)
            }
            if (raw.code == 404) throw ContentNotFoundException()
            if (raw.code == 416) {
                return RangeChunk(ByteArray(0), offset, eof = true)
            }
            if (raw.code !in 200..299) {
                throw ContentException(
                    "Gagal membaca berkas (HTTP ${raw.code}): ${parseErrorText(raw.errorText)}",
                    raw.code
                )
            }
            if (raw.code == 206) {
                val range = parseContentRange(raw.contentRange)
                val bytes = if (raw.bytes.size > maxBytes) raw.bytes.copyOf(maxBytes) else raw.bytes
                val next = offset + bytes.size
                val total = range?.third
                val eof = if (total != null) next >= total else bytes.isEmpty()
                return RangeChunk(bytes, next, eof)
            }
            // HTTP 200: seluruh berkas dikirim.
            val total = raw.bytes.size.toLong()
            val from = offset.coerceIn(0L, total).toInt()
            val to = min(raw.bytes.size, from + maxBytes)
            val slice = raw.bytes.copyOfRange(from, to)
            val next = to.toLong()
            return RangeChunk(slice, next, eof = next >= total)
        }
        throw ContentException("Gagal membaca berkas.")
    }

    private fun parseContentRange(header: String?): Triple<Long, Long, Long?>? {
        if (header == null) return null
        val m = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)").find(header) ?: return null
        val start = m.groupValues[1].toLongOrNull() ?: return null
        val end = m.groupValues[2].toLongOrNull() ?: return null
        val total = m.groupValues[3].toLongOrNull()
        return Triple(start, end, total)
    }

    private suspend fun putChunk(rel: String, name: String, slice: ByteArray, chunk: Int?) {
        val body = buildJsonObject {
            put("name", name)
            put("path", rel)
            put("type", "file")
            put("format", "base64")
            put("content", Base64.encodeToString(slice, Base64.NO_WRAP))
            // Hanya unggahan multi-chunk yang memakai field "chunk". Unggahan kecil
            // dikirim sebagai simpan biasa (tanpa "chunk") agar tidak dianggap belum selesai.
            if (chunk != null) put("chunk", chunk)
        }.toString()
        jsonRequest("PUT", { it.contentsPath(rel) }, body)
    }

    suspend fun ensureDirectory(dirPath: String) {
        val rel = clean(dirPath)
        if (rel.isEmpty()) return
        val existing = stat(rel)
        if (existing?.type == "directory") return
        if (existing != null) throw ContentException("/content/$rel sudah ada dan bukan folder.")
        val parent = rel.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDirectory(parent)
        try {
            jsonRequest(
                "PUT",
                { it.contentsPath(rel) },
                buildJsonObject {
                    put("name", rel.substringAfterLast('/'))
                    put("path", rel)
                    put("type", "directory")
                }.toString()
            )
        } catch (e: ContentException) {
            // Kalau folder ternyata sudah dibuat balapan, anggap berhasil.
            if (stat(rel)?.type != "directory") throw e
        }
    }

    suspend fun makeDirectory(path: String) {
        val rel = clean(path)
        if (rel.isEmpty()) throw ContentException("Nama folder tidak boleh kosong.")
        ensureDirectory(rel)
    }

    private suspend fun deletePath(rel: String) {
        rawRequest(
            "DELETE",
            { it.contentsPath(rel) },
            allowNotFound = true
        )
    }

    suspend fun deleteRecursive(path: String) {
        val rel = clean(path)
        if (rel.isEmpty()) throw ContentException("Root /content tidak dapat dihapus.")
        val info = stat(rel) ?: return
        if (info.type == "directory") {
            val children = try {
                list(rel)
            } catch (e: ContentNotFoundException) {
                emptyList()
            }
            children.forEach { child -> deleteRecursive(child.path) }
        }
        deletePath(rel)
    }

    /**
     * Mengunggah berkas ke path relatif [path] (relatif terhadap /content).
     * Berkas kecil dikirim satu chunk; berkas besar dipecah per 20 MiB sesuai protokol
     * chunked save Jupyter (chunk 1..n-1 lalu -1 untuk potongan terakhir).
     */
    suspend fun uploadBytes(path: String, bytes: ByteArray) {
        val rel = clean(path)
        if (rel.isEmpty()) throw ContentException("Path unggahan kosong.")
        val parent = rel.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) ensureDirectory(parent)
        val name = rel.substringAfterLast('/')
        val chunkSize = 20 * 1024 * 1024
        if (bytes.size <= chunkSize) {
            putChunk(rel, name, bytes, null)
            return
        }
        var offset = 0
        var index = 1
        while (offset < bytes.size) {
            val end = min(bytes.size, offset + chunkSize)
            val isLast = end >= bytes.size
            val slice = bytes.copyOfRange(offset, end)
            putChunk(rel, name, slice, if (isLast) -1 else index)
            offset = end
            index++
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()

        /** Mengubah input pengguna seperti "/content/.colabpribadi/checkpoint" menjadi path relatif. */
        fun normalizeUserPath(raw: String): String {
            var p = raw.trim().trimStart('/').trimEnd('/')
            if (p == "content") return ""
            if (p.startsWith("content/")) p = p.removePrefix("content/")
            return p
        }
    }
}
