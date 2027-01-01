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

private class HiddenElement(val name: String, val html: Boolean, val start: Int) {
    private var depth = 1

    fun endsAt(tag: ReadingTag): Boolean {
        if (tag.name != name || tag.html != html) return false
        if (tag.closing) return --depth == 0
        if (name != "script" && name != "style" && !tag.selfClosing) depth++
        return false
    }
}

private class ReadingTag(val token: MatchResult, val name: String) {
    val html = token.groups[2] != null
    val closing = token.groupValues[if (html) 1 else 3] == "/"
    val selfClosing get() = token.value.endsWith("/>")
    var hidden = name in hiddenTags || !html && name == "img"
        private set
    var src: String? = null
        private set
    var alt = ""
        private set

    fun readAttributes() {
        if (!html || token.value.length <= name.length + 2) return
        for (attr in attribute.findAll(token.value, name.length + 1)) {
            val value = (attr.groups[2] ?: attr.groups[3] ?: attr.groups[4])?.value.orEmpty()
            when (attr.groupValues[1].lowercase()) {
                "src" -> src = value
                "alt" -> alt = value
                "hidden" -> hidden = true
                "aria-hidden" -> if (value.equals("true", ignoreCase = true)) hidden = true
                "style" -> if (hiddenStyle.containsMatchIn(value)) hidden = true
            }
        }
    }
}

internal fun String.readingContent(): ReadingContent = ReadingParser(this).parse()

private class ReadingParser(private val source: String) {
    private val blocks = mutableListOf<ReadingBlock>()
    private val pending = StringBuilder()
    private var heading = false
    private var bullet = false
    private var images = 0
    private var hidden: HiddenElement? = null

    fun parse(): ReadingContent {
        var start = 0
        for (token in markup.findAll(source)) {
            if (hidden == null) pending.append(source, start, token.range.first)
            start = token.range.last + 1
            val name = (token.groups[2] ?: token.groups[4])?.value?.lowercase() ?: continue
            val tag = ReadingTag(token, name)
            val element = hidden
            when {
                element != null -> consumeHidden(element, tag)
                tag.closing -> format(tag)
                else -> open(tag, start)
            }
        }
        if (hidden == null) pending.append(source, start, source.length)
        flush()
        val text = blocks.asSequence().mapNotNull {
            when (it) {
                is ReadingBlock.Paragraph -> it.text
                is ReadingBlock.Heading -> it.text
                is ReadingBlock.Image -> null
            }
        }.joinToString("\n")
        return ReadingContent(text, blocks, formatted = start > 0)
    }

    private fun flush() {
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

    private fun image(src: String?, alt: String = "") {
        if (images >= MAX_INLINE_IMAGES || src == null || src.length > MAX_IMAGE_URL_LENGTH) return
        val url = src.decodeEntities().readingImageUrl() ?: return
        flush()
        images++
        blocks += ReadingBlock.Image(url, alt.decodeEntities().trim())
    }

    private fun consumeHidden(element: HiddenElement, tag: ReadingTag) {
        if (!element.endsAt(tag)) return
        val end = tag.token.range.first
        if (element.name == "img" && end - element.start <= MAX_IMAGE_URL_LENGTH) {
            image(source.substring(element.start, end))
        }
        hidden = null
    }

    private fun open(tag: ReadingTag, start: Int) {
        tag.readAttributes()
        if (tag.hidden) {
            if (!tag.html || tag.name !in voidTags && !tag.selfClosing) {
                hidden = HiddenElement(tag.name, tag.html, start)
            }
            return
        }
        if (tag.name == "img") image(tag.src, tag.alt)
        format(tag)
    }

    private fun format(tag: ReadingTag) {
        when (tag.name) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                flush()
                heading = !tag.closing
            }
            "li", "*" -> {
                flush()
                bullet = !tag.closing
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
