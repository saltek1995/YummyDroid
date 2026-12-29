package me.yummydroid.app.data

fun String.subtitleMimeTypeFromUrl(): String? {
    val lower = substringBefore('?').substringBefore('#').lowercase()
    return when {
        lower.endsWith(".vtt") -> "text/vtt"
        lower.endsWith(".srt") -> "application/x-subrip"
        lower.endsWith(".ass") || lower.endsWith(".ssa") -> "text/x-ssa"
        lower.endsWith(".ttml") || lower.endsWith(".dfxp") -> "application/ttml+xml"
        lower.endsWith(".m3u8") -> "application/x-mpegURL"
        else -> null
    }
}

fun String?.subtitleMimeTypeFromContentType(): String? {
    val lower = this
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase()
        .orEmpty()
    return when {
        lower == "text/vtt" || lower == "text/webvtt" -> "text/vtt"
        "subrip" in lower -> "application/x-subrip"
        "x-ssa" in lower || "x-ass" in lower -> "text/x-ssa"
        "ttml" in lower || "dfxp" in lower -> "application/ttml+xml"
        "mpegurl" in lower -> "application/x-mpegURL"
        else -> null
    }
}
