package com.colabpribadi.app.notebook

import kotlinx.serialization.json.JsonObject

enum class NotebookCellType(val nbValue: String, val label: String) {
    CODE("code", "Code"),
    MARKDOWN("markdown", "Markdown"),
    RAW("raw", "Raw");

    companion object {
        fun fromNbValue(value: String?): NotebookCellType =
            entries.firstOrNull { it.nbValue == value } ?: RAW
    }
}

/**
 * Satu output cell notebook, mengikuti struktur output nbformat 4.
 * Untuk gambar, [data] menyimpan base64 apa adanya dengan kunci MIME (`image/png`, dsb).
 */
data class NotebookOutput(
    val outputType: String,
    val name: String? = null,
    val text: String? = null,
    val data: Map<String, String> = emptyMap(),
    val ename: String? = null,
    val evalue: String? = null,
    val traceback: List<String> = emptyList(),
    val executionCount: Int? = null
) {
    companion object {
        const val TYPE_STREAM = "stream"
        const val TYPE_DISPLAY_DATA = "display_data"
        const val TYPE_EXECUTE_RESULT = "execute_result"
        const val TYPE_ERROR = "error"
    }
}

data class NotebookCell(
    val id: String,
    val type: NotebookCellType,
    val source: String = "",
    val executionCount: Int? = null,
    val outputs: List<NotebookOutput> = emptyList(),
    val metadata: JsonObject = JsonObject(emptyMap())
)

data class NotebookDocument(
    val cells: List<NotebookCell> = emptyList(),
    val metadata: JsonObject = JsonObject(emptyMap()),
    val nbformat: Int = 4,
    val nbformatMinor: Int = 5
)
