package me.yummydroid.app.data

import java.net.URI
import java.net.URISyntaxException

sealed interface ReadingBlock {
    data class Paragraph(val text: String) : ReadingBlock
    data class Heading(val text: String) : ReadingBlock
    data class Image(val url: String, val alt: String = "") : ReadingBlock
}

internal data class ReadingContent(val text: String, val blocks: List<ReadingBlock>, val formatted: Boolean)

internal fun String.readableText(): String = readingContent().text

private const val MAX_INLINE_IMAGES = 32
private const val MAX_IMAGE_URL_LENGTH = 4096

// A single pass over the API's HTML fragments and known BBCode leaves editorial brackets untouched.
// Quoted attributes can contain '>'. Possessive repeats avoid recursive matching on long fields.
private val markup = Regex(
    """(?is)<!--.*?(?:-->|\z)|<![^<>]*+>""" +
        """|<(/?)([a-z][a-z0-9:-]*+)(?:\s(?:[^<>"']++|"[^"]*+"|'[^']*+')*+)?/?>""" +
        """|\[(/?)(h[1-6]|p|br|hr|quote|center|left|right|align|list|ul|ol|li|\*|img|url|b|i|u|s|""" +
        """strike|strong|em|size|font|color|spoiler|code|youtube|video)(?:=[^\[\]\r\n]*+)?]""",
)
private val attribute = Regex("""([^\s"'=<>/]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>]+)))?""")
private val hiddenStyle = Regex("""(?i)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)\b""")
private val hiddenTags = setOf(
    "head", "script", "style", "noscript", "template", "iframe", "object", "svg", "canvas", "audio", "video", "youtube",
)
private val voidTags = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr")
private val readingSpaces = Regex("""[\t \u00a0\u2000-\u200a\u202f]+""")
private val readingLineBreak = Regex(""" *(?:\r\n?|\n) *""")
private val readingParagraphBreak = Regex("""\n{2,}""")

private class HiddenElement(val name: String, val html: Boolean, val start: Int, var depth: Int = 1)

internal fun String.readingContent(): ReadingContent {
    val blocks = mutableListOf<ReadingBlock>()
    val pending = StringBuilder()
    var heading = false
    var bullet = false
    var formatted = false
    var images = 0

    fun flush() {
        if (pending.isEmpty()) return
        val plain = pending.toString().decodeEntities().trim()
            .replace(readingSpaces, " ").replace(readingLineBreak, "\n")
        pending.clear()
        if (plain.isEmpty()) return
        for (paragraph in plain.split(readingParagraphBreak)) {
            val text = if (bullet) "• $paragraph" else paragraph
            blocks += if (heading) ReadingBlock.Heading(text) else ReadingBlock.Paragraph(text)
            bullet = false
        }
    }

    fun image(src: String?, alt: String = "") {
        if (images >= MAX_INLINE_IMAGES || src == null || src.length > MAX_IMAGE_URL_LENGTH) return
        val url = src.decodeEntities().readingImageUrl() ?: return
        flush()
        images++
        blocks += ReadingBlock.Image(url, alt.decodeEntities().trim())
    }

    var start = 0
    var hidden: HiddenElement? = null
    for (token in markup.findAll(this)) {
        if (hidden == null) pending.append(this, start, token.range.first)
        start = token.range.last + 1
        formatted = true
        val html = token.groups[2] != null
        val name = (token.groups[2] ?: token.groups[4])?.value?.lowercase() ?: continue
        val closing = token.groupValues[if (html) 1 else 3] == "/"
        if (hidden != null) {
            if (name == hidden.name && html == hidden.html) {
                if (closing) {
                    if (--hidden.depth == 0) {
                        if (name == "img" && token.range.first - hidden.start <= MAX_IMAGE_URL_LENGTH) {
                            image(substring(hidden.start, token.range.first))
                        }
                        hidden = null
                    }
                } else if (name != "script" && name != "style" && !token.value.endsWith("/>")) hidden.depth++
            }
            continue
        }
        if (!closing) {
            var skip = name in hiddenTags || !html && name == "img"
            var src: String? = null
            var alt = ""
            if (html && token.value.length > name.length + 2) {
                for (attr in attribute.findAll(token.value, name.length + 1)) {
                    val value = (attr.groups[2] ?: attr.groups[3] ?: attr.groups[4])?.value.orEmpty()
                    when (attr.groupValues[1].lowercase()) {
                        "src" -> src = value
                        "alt" -> alt = value
                        "hidden" -> skip = true
                        "aria-hidden" -> if (value.equals("true", ignoreCase = true)) skip = true
                        "style" -> if (hiddenStyle.containsMatchIn(value)) skip = true
                    }
                }
            }
            if (skip) {
                if (!html || name !in voidTags && !token.value.endsWith("/>")) {
                    hidden = HiddenElement(name, html, start)
                }
                continue
            }
            if (name == "img") image(src, alt)
        }
        when (name) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                flush()
                heading = !closing
            }
            "li", "*" -> {
                flush()
                bullet = !closing
            }
            "list", "ul", "ol" -> {
                flush()
                bullet = false
            }
            "p", "div", "blockquote", "quote", "center", "left", "right", "align", "hr", "tr",
            "section", "article", "figure", "figcaption", "pre" -> flush()
            "br" -> pending.append('\n')
            "td", "th" -> pending.append(' ')
        }
    }
    if (hidden == null) pending.append(this, start, length)
    flush()
    val text = blocks.asSequence().mapNotNull {
        when (it) {
            is ReadingBlock.Paragraph -> it.text
            is ReadingBlock.Heading -> it.text
            is ReadingBlock.Image -> null
        }
    }.joinToString("\n")
    return ReadingContent(text, blocks, formatted)
}

private val readingImageHosts = KNOWN_YUMMY_SITE_DOMAINS.mapTo(mutableSetOf("static.yani.tv")) { URI(it).host }

private fun String.readingImageUrl(): String? {
    val uri = try {
        URI(normalizeUrl())
    } catch (_: URISyntaxException) {
        return null
    }
    return uri.takeIf {
        it.scheme.equals("https", ignoreCase = true) && it.host?.lowercase() in readingImageHosts &&
            it.rawUserInfo == null && (it.port == -1 || it.port == 443) && it.fragment == null && it.path.isNotBlank()
    }?.toASCIIString()
}

private val readingEntities = Regex("""&(#\d++|#[xX][\da-fA-F]++|[a-zA-Z]++);""")

private fun String.decodeEntities(): String = replace(readingEntities) { match ->
    when (val entity = match.groupValues[1]) {
        "nbsp", "thinsp", "ensp", "emsp" -> " "
        "amp", "AMP" -> "&"
        "lt", "LT" -> "<"
        "gt", "GT" -> ">"
        "quot", "QUOT" -> "\""
        "apos" -> "'"
        "hellip" -> "…"
        "mdash" -> "—"
        "ndash" -> "–"
        "laquo" -> "«"
        "raquo" -> "»"
        "ldquo" -> "“"
        "rdquo" -> "”"
        "bdquo" -> "„"
        "lsquo" -> "‘"
        "rsquo" -> "’"
        "bull" -> "•"
        "middot" -> "·"
        "copy" -> "©"
        "reg" -> "®"
        "trade" -> "™"
        else -> {
            val code = when {
                entity.startsWith("#x", ignoreCase = true) -> entity.drop(2).toIntOrNull(16)
                entity.startsWith('#') -> entity.drop(1).toIntOrNull()
                else -> null
            }
            if (code != null && code in 1..0x10ffff && code !in 0xd800..0xdfff) {
                String(Character.toChars(code))
            } else match.value
        }
    }
}
