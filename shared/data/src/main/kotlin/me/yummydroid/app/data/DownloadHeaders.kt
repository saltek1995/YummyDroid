package me.yummydroid.app.data

import java.io.IOException

fun parseDownloadContentRange(contentRange: String?): LongRange {
    val range = DownloadContentRangePattern.matchEntire(contentRange.orEmpty())
        ?: throw IOException("Missing or invalid download Content-Range")
    val start = range.groupValues[1].toLongOrNull()
    val end = range.groupValues[2].toLongOrNull()
    val total = range.groupValues[3].toLongOrNull()
    if (total == null && range.groupValues[3] != "*") throw IOException("Invalid download Content-Range size")
    if (start == null || end == null) throw IOException("Invalid download Content-Range bounds")
    if (end < start || (total != null && end >= total)) {
        throw IOException("Invalid download Content-Range bounds")
    }
    return start..end
}

private val DownloadContentRangePattern = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

fun String?.strongDirectDownloadEtag(): String? = this?.takeIf {
    it.length >= 2 && it.first() == '"' && it.last() == '"' &&
        it.substring(1, it.lastIndex).all { char -> char == '\u0021' || char in '\u0023'..'\u007e' || char in '\u0080'..'\u00ff' }
}
