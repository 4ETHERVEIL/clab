package com.colabpribadi.app.notebook

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Parser dan serializer notebook Jupyter nbformat 4 (format yang dipakai Google Colab).
 *
 * - `source`, `text`, `traceback`, dan data teks dapat berupa string maupun array baris.
 * - Metadata notebook dan metadata cell dipertahankan apa adanya saat dibaca lalu ditulis ulang.
 * - `id` cell selalu dibuat; `nbformat_minor` dinaikkan minimal 5 agar sesuai spesifikasi sel ber-id.
 */
object NotebookCodec {

    private val json = Json { ignoreUnknownKeys = true }
    @OptIn(ExperimentalSerializationApi::class)
    private val prettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = " "
    }

    fun newCellId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    /** Mengembalikan nama berkas `.ipynb` yang aman (tanpa folder), atau null bila tidak valid. */
    fun normalizeNotebookName(raw: String): String? {
        var name = raw.trim()
        if (name.isEmpty()) return null
        if (name.contains('/') || name.contains('\\')) return null
        if (name == "." || name == "..") return null
        if (!name.endsWith(".ipynb", ignoreCase = true)) name += ".ipynb"
        return name
    }

    fun defaultMetadata(): JsonObject = buildJsonObject {
        put("kernelspec", buildJsonObject {
            put("display_name", "Python 3")
            put("name", "python3")
        })
        put("language_info", buildJsonObject { put("name", "python") })
        put("colab", buildJsonObject {
            put("provenance", buildJsonArray { })
        })
    }

    fun parseOrThrow(text: String): NotebookDocument {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("JSON notebook tidak dapat dibaca.")
        }
        val root = element as? JsonObject
            ?: throw IllegalArgumentException("Isi berkas bukan notebook Jupyter yang valid.")
        return fromJsonObject(root)
    }

    fun fromJsonObject(root: JsonObject): NotebookDocument {
        val nbformat = root["nbformat"].intOrNullValue() ?: 4
        if (nbformat != 4) {
            throw IllegalArgumentException(
                "Hanya notebook nbformat 4 yang didukung (berkas ini nbformat $nbformat)."
            )
        }
        val minor = root["nbformat_minor"].intOrNullValue() ?: 0
        val cellsEl = root["cells"] as? JsonArray
            ?: throw IllegalArgumentException("Berkas .ipynb tidak memiliki daftar cell.")
        val usedIds = HashSet<String>()
        val cells = ArrayList<NotebookCell>(cellsEl.size)
        cellsEl.forEachIndexed { index, el ->
            val obj = el as? JsonObject ?: return@forEachIndexed
            cells.add(parseCell(obj, index, usedIds))
        }
        val metadata = root["metadata"] as? JsonObject ?: JsonObject(emptyMap())
        return NotebookDocument(
            cells = cells,
            metadata = metadata,
            nbformat = 4,
            nbformatMinor = minor
        )
    }

    fun encode(doc: NotebookDocument): String =
        prettyJson.encodeToString(JsonObject.serializer(), toJsonObject(doc))

    fun toJsonObject(doc: NotebookDocument): JsonObject = buildJsonObject {
        put("cells", buildJsonArray { doc.cells.forEach { add(cellToJson(it)) } })
        put("metadata", doc.metadata)
        put("nbformat", 4)
        put("nbformat_minor", maxOf(doc.nbformatMinor, 5))
    }

    private fun parseCell(
        obj: JsonObject,
        index: Int,
        usedIds: MutableSet<String>
    ): NotebookCell {
        val type = NotebookCellType.fromNbValue(obj["cell_type"].stringOrNullValue())
        val rawId = obj["id"].stringOrNullValue()?.takeIf { isValidCellId(it) && it !in usedIds }
        val id = rawId ?: generateUniqueId(usedIds)
        usedIds.add(id)

        val source = readMultiline(obj["source"])
        val metadata = obj["metadata"] as? JsonObject ?: JsonObject(emptyMap())
        val executionCount = obj["execution_count"].intOrNullValue()
        val outputs = if (type == NotebookCellType.CODE) {
            (obj["outputs"] as? JsonArray)?.mapNotNull { el ->
                (el as? JsonObject)?.let { parseOutput(it) }
            }.orEmpty()
        } else {
            emptyList()
        }
        return NotebookCell(
            id = id,
            type = type,
            source = source,
            executionCount = if (type == NotebookCellType.CODE) executionCount else null,
            outputs = outputs,
            metadata = metadata
        )
    }

    private fun parseOutput(obj: JsonObject): NotebookOutput? {
        val outputType = obj["output_type"].stringOrNullValue() ?: return null
        return when (outputType) {
            NotebookOutput.TYPE_STREAM -> NotebookOutput(
                outputType = outputType,
                name = obj["name"].stringOrNullValue() ?: "stdout",
                text = readMultiline(obj["text"])
            )

            NotebookOutput.TYPE_DISPLAY_DATA, NotebookOutput.TYPE_EXECUTE_RESULT -> {
                val dataObj = obj["data"] as? JsonObject ?: JsonObject(emptyMap())
                val data = LinkedHashMap<String, String>()
                dataObj.forEach { (mime, value) -> data[mime] = readMultiline(value) }
                NotebookOutput(
                    outputType = outputType,
                    data = data,
                    executionCount = obj["execution_count"].intOrNullValue()
                )
            }

            NotebookOutput.TYPE_ERROR -> {
                val traceback = when (val tb = obj["traceback"]) {
                    is JsonArray -> tb.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    is JsonPrimitive -> listOfNotNull(tb.contentOrNull)
                    else -> emptyList()
                }
                NotebookOutput(
                    outputType = outputType,
                    ename = obj["ename"].stringOrNullValue(),
                    evalue = obj["evalue"].stringOrNullValue(),
                    traceback = traceback
                )
            }

            else -> null
        }
    }

    private fun cellToJson(cell: NotebookCell): JsonObject = buildJsonObject {
        put("cell_type", cell.type.nbValue)
        put("id", cell.id)
        put("metadata", cell.metadata)
        put("source", sourceToJson(cell.source))
        if (cell.type == NotebookCellType.CODE) {
            val count = cell.executionCount
            if (count == null) put("execution_count", JsonNull) else put("execution_count", count)
            put("outputs", buildJsonArray { cell.outputs.forEach { add(outputToJson(it)) } })
        }
    }

    private fun outputToJson(output: NotebookOutput): JsonObject = buildJsonObject {
        when (output.outputType) {
            NotebookOutput.TYPE_STREAM -> {
                put("output_type", NotebookOutput.TYPE_STREAM)
                put("name", output.name ?: "stdout")
                put("text", sourceToJson(output.text.orEmpty()))
            }

            NotebookOutput.TYPE_ERROR -> {
                put("output_type", NotebookOutput.TYPE_ERROR)
                put("ename", output.ename ?: "Error")
                put("evalue", output.evalue.orEmpty())
                put("traceback", buildJsonArray { output.traceback.forEach { add(it) } })
            }

            else -> {
                val type = if (output.outputType == NotebookOutput.TYPE_EXECUTE_RESULT) {
                    NotebookOutput.TYPE_EXECUTE_RESULT
                } else {
                    NotebookOutput.TYPE_DISPLAY_DATA
                }
                put("output_type", type)
                if (type == NotebookOutput.TYPE_EXECUTE_RESULT) {
                    val count = output.executionCount
                    if (count == null) put("execution_count", JsonNull) else put("execution_count", count)
                }
                put("data", buildJsonObject {
                    output.data.forEach { (mime, value) ->
                        if (isTextLikeMime(mime)) {
                            put(mime, sourceToJson(value))
                        } else {
                            put(mime, value)
                        }
                    }
                })
                put("metadata", buildJsonObject { })
            }
        }
    }

    private fun isTextLikeMime(mime: String): Boolean =
        mime.startsWith("text/") ||
            mime == "application/json" ||
            mime == "application/javascript" ||
            mime == "image/svg+xml"

    private fun isValidCellId(id: String): Boolean =
        id.length in 1..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun generateUniqueId(usedIds: MutableSet<String>): String {
        while (true) {
            val candidate = newCellId()
            if (candidate !in usedIds) return candidate
        }
    }

    /** Enkode teks multi-baris menjadi array baris dengan akhir baris dipertahankan. */
    private fun sourceToJson(text: String): JsonArray = buildJsonArray {
        if (text.isEmpty()) return@buildJsonArray
        var start = 0
        for (i in text.indices) {
            if (text[i] == '\n') {
                add(text.substring(start, i + 1))
                start = i + 1
            }
        }
        if (start < text.length) add(text.substring(start))
    }

    private fun readMultiline(element: JsonElement?): String = when (element) {
        null -> ""
        is JsonPrimitive -> element.contentOrNull.orEmpty()
        is JsonArray -> element.joinToString("") { child ->
            (child as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
        else -> ""
    }

    private fun JsonElement?.stringOrNullValue(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.intOrNullValue(): Int? = (this as? JsonPrimitive)?.intOrNull
    private fun JsonElement?.booleanOrNullValue(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull
}
