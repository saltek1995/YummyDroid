package me.yummydroid.app

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.util.zip.GZIPInputStream
import javax.xml.parsers.SAXParserFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.yummydroid.app.data.LibraryChange
import me.yummydroid.app.data.LibraryEntry
import me.yummydroid.app.data.LibraryFormat
import me.yummydroid.app.data.UserAnimeListMark
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val MAX_FILE_BYTES = 16 * 1024 * 1024
private const val MAX_ROWS = 20_000
private const val MAX_XML_FIELD_LENGTH = 128

data class LibraryFile(
    val format: LibraryFormat,
    val statuses: Map<Long, UserAnimeListMark>,
    val count: Int,
)

data class LibraryImportPreview(
    val format: LibraryFormat,
    val additions: List<LibraryChange>,
    val conflicts: List<LibraryChange>,
    val unchanged: Int,
    val skipped: Int,
) {
    fun changes(replace: Boolean) = if (replace) additions + conflicts else additions
}

data class LibraryExportPreview(
    val format: LibraryFormat,
    val entries: List<LibraryEntry>,
    val skipped: Int,
)

fun LibraryFile.preview(matches: List<LibraryEntry>): LibraryImportPreview {
    val byRemoteId = matches.distinct().groupBy { it.externalId }
    val additions = mutableListOf<LibraryChange>()
    val conflicts = mutableListOf<LibraryChange>()
    var unchanged = 0
    // Both sides must be unambiguous. Never compare titles or equate IDs across services.
    val resolved = statuses.mapNotNull { (remoteId, status) ->
        byRemoteId[remoteId]?.singleOrNull()?.takeIf { it.animeId > 0 }?.let { LibraryChange(it, status) }
    }.groupBy { it.entry.animeId }.values.mapNotNull { it.singleOrNull() }
    for (change in resolved) {
        when (change.entry.status) {
            null -> additions += change
            change.requested -> unchanged++
            else -> conflicts += change
        }
    }
    return LibraryImportPreview(format, additions, conflicts, unchanged, count - resolved.size)
}

fun libraryExportPreview(format: LibraryFormat, records: List<LibraryEntry>): LibraryExportPreview {
    val byAnime = records.groupBy { it.animeId }
    val entries = byAnime.values.mapNotNull { group ->
        group.filter { it.status != null }.distinct().singleOrNull()
    }.filter { it.animeId > 0 && (it.externalId ?: 0) > 0 }
        .groupBy { it.externalId }.values.mapNotNull { it.singleOrNull() }
    return LibraryExportPreview(format, entries, byAnime.size - entries.size)
}

private class LibraryFileReader {
    private val statuses = mutableMapOf<Long, UserAnimeListMark>()
    private val ambiguous = mutableSetOf<Long>()
    private var count = 0

    fun row(id: Long?, status: String?) {
        require(++count <= MAX_ROWS)
        if (id == null || id <= 0 || id in ambiguous) return
        val mark = when (status?.trim()?.lowercase()) {
            "watching", "rewatching", "1" -> UserAnimeListMark.Watching
            "completed", "2" -> UserAnimeListMark.Watched
            "on-hold", "on hold", "on_hold", "3" -> UserAnimeListMark.Postponed
            "dropped", "4" -> UserAnimeListMark.Dropped
            "plan to watch", "plan_to_watch", "planned", "6" -> UserAnimeListMark.Planned
            else -> return
        }
        if (statuses.put(id, mark)?.let { it != mark } == true) {
            statuses.remove(id)
            ambiguous += id
        }
    }

    fun result(format: LibraryFormat) = LibraryFile(format, statuses, count)
}

private fun InputStream.readLibraryBytes(): ByteArray {
    val bytes = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val n = read(chunk)
        if (n == -1) return bytes.toByteArray()
        require(bytes.size() + n <= MAX_FILE_BYTES)
        bytes.write(chunk, 0, n)
    }
}

fun readLibraryFile(input: InputStream): LibraryFile {
    // Bound the file itself (including gzip headers) and its uncompressed payload independently.
    val file = input.use { it.readLibraryBytes() }
    val gzip = file.size >= 2 && file[0] == 0x1f.toByte() && file[1] == 0x8b.toByte()
    val payload = if (gzip) GZIPInputStream(file.inputStream()).use { it.readLibraryBytes() } else file
    val text = payload.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF").trimStart()
    val reader = LibraryFileReader()
    return when (text.firstOrNull()) {
        '<' -> {
            parseMalXml(text, reader)
            reader.result(LibraryFormat.MyAnimeList)
        }
        '[' -> {
            val rows = Json.parseToJsonElement(text) as JsonArray
            require(rows.size <= MAX_ROWS)
            for (element in rows) {
                val obj = element as? JsonObject
                fun field(key: String) = (obj?.get(key) as? JsonPrimitive)?.contentOrNull
                val type = field("target_type")
                val id = when {
                    type.equals("Anime", ignoreCase = true) -> field("target_id")
                    type == null -> field("anime_id")
                    else -> null
                }
                reader.row(id?.toLongOrNull(), field("status"))
            }
            reader.result(LibraryFormat.Shikimori)
        }
        else -> error("Invalid library file")
    }
}

private fun parseMalXml(text: String, reader: LibraryFileReader) {
    // Only UTF-8 character input reaches the parser. No DTDs or external entities are needed.
    require("<!DOCTYPE" !in text && "<!ENTITY" !in text && '\u0000' !in text)
    val handler = object : DefaultHandler() {
        var depth = 0
        var inAnime = false
        var id: String? = null
        var status: String? = null
        val value = StringBuilder()

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("External entities are disabled")

        override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
            require(++depth <= 32)
            if (depth == 1) require(qName == "myanimelist")
            if (inAnime) require(depth <= 3)
            if (depth == 2) {
                inAnime = qName == "anime"
                id = null
                status = null
            }
            value.setLength(0)
        }

        override fun characters(chars: CharArray, start: Int, length: Int) {
            if (inAnime && depth == 3 && value.length <= MAX_XML_FIELD_LENGTH) {
                // Keep one extra character so an overlong ID or status cannot match by prefix.
                value.append(chars, start, minOf(length, MAX_XML_FIELD_LENGTH + 1 - value.length))
            }
        }

        private fun readAnimeField(qName: String) {
            val validLength = value.length <= MAX_XML_FIELD_LENGTH
            when (qName) {
                "series_animedb_id" -> id = if (id == null && validLength) value.toString().trim() else ""
                "my_status" -> status = if (status == null && validLength) value.toString() else ""
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            if (inAnime && depth == 3) readAnimeField(qName)
            if (inAnime && depth == 2) reader.row(id?.toLongOrNull(), status)
            depth--
        }
    }
    SAXParserFactory.newInstance().newSAXParser().parse(InputSource(StringReader(text)), handler)
}

private val UserAnimeListMark.malStatus: String get() = when (this) {
    UserAnimeListMark.Watching -> "Watching"
    UserAnimeListMark.Planned -> "Plan to Watch"
    UserAnimeListMark.Watched -> "Completed"
    UserAnimeListMark.Postponed -> "On-Hold"
    UserAnimeListMark.Dropped -> "Dropped"
}

private val UserAnimeListMark.shikimoriStatus: String get() = when (this) {
    UserAnimeListMark.Watching -> "watching"
    UserAnimeListMark.Planned -> "planned"
    UserAnimeListMark.Watched -> "completed"
    UserAnimeListMark.Postponed -> "on_hold"
    UserAnimeListMark.Dropped -> "dropped"
}

fun LibraryExportPreview.encode(): String = when (format) {
    LibraryFormat.MyAnimeList -> buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("<myanimelist>")
        appendLine("<myinfo><user_export_type>1</user_export_type><user_total_anime>${entries.size}</user_total_anime></myinfo>")
        for (entry in entries) {
            val title = entry.title.filter { it in ' '..'\uFFFD' }
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            appendLine("<anime>")
            appendLine("<series_animedb_id>${checkNotNull(entry.externalId)}</series_animedb_id>")
            appendLine("<series_title>$title</series_title>")
            appendLine("<my_status>${checkNotNull(entry.status).malStatus}</my_status>")
            appendLine("<update_on_import>1</update_on_import>")
            appendLine("</anime>")
        }
        appendLine("</myanimelist>")
    }
    LibraryFormat.Shikimori -> entries.joinToString(",\n", "[\n", "\n]") { entry ->
        buildJsonObject {
            put("target_type", "Anime")
            put("target_id", checkNotNull(entry.externalId))
            put("target_title", entry.title)
            put("status", checkNotNull(entry.status).shikimoriStatus)
        }.toString()
    }
}
