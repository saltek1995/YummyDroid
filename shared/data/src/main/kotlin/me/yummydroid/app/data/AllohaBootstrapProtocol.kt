package me.yummydroid.app.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val ALLOHA_BOOTSTRAP_NORMALIZED_SHA256 =
    "e746808552ea65f95f83b8b3bd1c01a5c8ad58b5159a4dc26912fff4e0ef2440"

data class AllohaBootstrapPage(
    val userParam: JsonObject,
    val fileList: JsonObject,
    val movie: JsonObject,
    val viewportSeed: String,
    val bundleUrl: String,
)

/** The metadata response, not array order, identifies the provider-selected translation. */
internal fun JsonObject.defaultAllohaSource(): JsonObject? {
    val sources = (this["hlsSource"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    return sources.firstOrNull { (it["default"] as? JsonPrimitive)?.booleanOrNull == true }
        ?: sources.firstOrNull()
}

internal fun JsonObject.withAllohaBootstrapSelection(): JsonObject {
    val current = this["currentSource"] as? JsonObject
    val currentId = (current?.get("audioId") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    val selected = when {
        current?.get("quality") is JsonObject -> current
        currentId != null -> (this["hlsSource"] as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.firstOrNull { (it["audioId"] as? JsonPrimitive)?.contentOrNull == currentId }
            ?: return this
        else -> defaultAllohaSource() ?: return this
    }
    // Quality selection must stay inside the selected translation. Other audio sources
    // are not mirrors, even when they happen to offer a higher resolution.
    return JsonObject(this + mapOf("currentSource" to selected, "hlsSource" to JsonArray(listOf(selected))))
}

fun parseAllohaBootstrapPage(html: String, pageUrl: String): AllohaBootstrapPage {
    val user = scalarAssignment(html, "userParam", "token", "domain")
    val movie = scalarAssignment(html, "movie", "type")
    return AllohaBootstrapPage(
        userParam = user,
        fileList = activeFileList(html),
        movie = movie,
        viewportSeed = viewportContent(html) ?: unsupported(),
        bundleUrl = bundleUrl(html, pageUrl) ?: unsupported(),
    )
}

private fun scalarAssignment(html: String, name: String, vararg required: String): JsonObject {
    val expression = assignment(html, name) ?: unsupported()
    if (!expression.startsWith('{') || !expression.endsWith('}')) unsupported()
    val fields = scalarObject(expression) ?: unsupported()
    if (required.any { fields[it].isNullOrBlank() }) unsupported()
    return JsonObject(fields.mapValues { JsonPrimitive(it.value) })
}

private fun activeFileList(html: String): JsonObject {
    val fileExpression = assignment(html, "fileList") ?: unsupported()
    val fileArgument = jsonParseArgument(fileExpression) ?: unsupported()
    val fileList = runCatching { VIDEO_RESOLVER_JSON.parseToJsonElement(fileArgument) as? JsonObject }.getOrNull() ?: unsupported()
    val active = fileList["active"] as? JsonObject ?: unsupported()
    if ((active["id"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) unsupported()
    return fileList
}

fun extractAllohaBootstrapGuard(
    bundle: String,
    expectedNormalizedSha256: String = ALLOHA_BOOTSTRAP_NORMALIZED_SHA256,
): String {
    val body = functionBody(bundle, "Xk") ?: unsupported()
    val candidates = RETURN_GUARD.findAll(body).mapNotNull { match ->
        val raw = match.groups[3]?.value ?: return@mapNotNull null
        val value = decodeJsString(raw) ?: return@mapNotNull null
        val start = bundle.indexOf(body) + match.groups[3]!!.range.first
        val normalized = bundle.replaceRange(start, start + raw.length, "\"__PROVIDER_GUARD__\"")
        value.takeIf { it.isNotBlank() && normalized.sha256Hex() == expectedNormalizedSha256 }
    }.toList()
    return candidates.singleOrNull() ?: unsupported()
}

private val RETURN_GUARD = Regex("""return\s+([A-Za-z_$][\w$]*)\s*\[\s*(['"])a\2\s*]\s*\(\s*[-+0-9xa-fA-F\s()]+\s*,\s*((?:'(?:\\.|[^'\\])*')|(?:"(?:\\.|[^"\\])*"))\s*\)""")

private fun unsupported(): Nothing = throw UnsupportedAllohaBootstrap()

private fun assignment(source: String, name: String): String? {
    val matches = Regex("""(?:const|let|var)\s+${Regex.escape(name)}\s*=""").findAll(source).mapNotNull {
        expressionAt(source, it.range.last + 1)
    }.toList()
    return matches.singleOrNull()
}

private fun skipWhitespace(source: String, offset: Int): Int {
    var start = offset
    while (source.getOrNull(start)?.isWhitespace() == true) start++
    return start
}

private fun expressionAt(source: String, offset: Int): String? {
    val start = skipWhitespace(source, offset)
    if (source.getOrNull(start) == '{') return balanced(source, start, '{', '}')
    if (!source.startsWith("JSON.parse", start)) return null
    val open = source.indexOf('(', start)
    if (open < 0) return null
    return balanced(source, open, '(', ')')?.let { "JSON.parse$it" }
}

private fun scalarObject(expression: String): Map<String, String>? {
    val result = linkedMapOf<String, String>()
    var index = skipSpaceAndComma(expression, 1)
    while (index < expression.lastIndex) {
        val (key, keyEnd) = readKey(expression, index) ?: return null
        val colon = skipSpaceAndComma(expression, keyEnd)
        if (expression.getOrNull(colon) != ':') return null
        val valueStart = skipSpaceAndComma(expression, colon + 1)
        val value = readScalar(expression, valueStart)
        val end = if (value != null) {
            result[key] = value.first
            value.second
        } else {
            skipValue(expression, valueStart) ?: return null
        }
        index = skipSpaceAndComma(expression, end)
    }
    return result
}

private fun readKey(source: String, index: Int): Pair<String, Int>? = when (source.getOrNull(index)) {
    '\'', '"' -> readQuoted(source, index)?.let { decodeJsString(it.first)?.let { value -> value to it.second } }
    else -> Regex("[A-Za-z_$][\\w$]*").find(source, index)?.takeIf { it.range.first == index }?.let { it.value to it.range.last + 1 }
}

private fun readScalar(source: String, index: Int): Pair<String, Int>? = when (source.getOrNull(index)) {
    '\'', '"' -> readQuoted(source, index)?.let { decodeJsString(it.first)?.let { value -> value to it.second } }
    else -> Regex("(?:true|false|null|-?(?:0|[1-9]\\d*)(?:\\.\\d+)?)(?![\\w$])").find(source, index)
        ?.takeIf { it.range.first == index }?.let { it.value to it.range.last + 1 }
}

private fun jsonParseArgument(expression: String): String? {
    val match = Regex("""^JSON\.parse\s*\(""").find(expression) ?: return null
    val start = skipWhitespace(expression, match.range.last + 1)
    val (argument, end) = readQuoted(expression, start) ?: return null
    if (expression.substring(end).trim() != ")") return null
    return decodeJsString(argument)
}

private fun skipValue(source: String, index: Int): Int? {
    var i = index
    var parens = 0
    while (i < source.length - 1) {
        when (source[i]) {
            '\'', '"' -> { val quoted = readQuoted(source, i) ?: return null; i = quoted.second; continue }
            '{' -> { val objectValue = balanced(source, i, '{', '}') ?: return null; i += objectValue.length; continue }
            '[' -> { val arrayValue = balanced(source, i, '[', ']') ?: return null; i += arrayValue.length; continue }
            '(' -> parens++
            ')' -> if (parens-- == 0) return null
            ',' -> if (parens == 0) return i
        }
        i++
    }
    return source.length - 1
}

private fun skipLineComment(source: String, start: Int): Int {
    var i = start + 2
    while (i < source.length && source[i] != '\r' && source[i] != '\n') i++
    return i
}

private fun skipSpaceAndComma(source: String, initial: Int): Int {
    var i = initial
    while (i < source.length) {
        when {
            source[i].isWhitespace() || source[i] == ',' -> i++
            source.startsWith("//", i) -> i = skipLineComment(source, i)
            else -> break
        }
    }
    return i
}

private fun String.quoteAt(index: Int): Char? = getOrNull(index)?.takeIf { it in "'\"" }

private fun readQuoted(source: String, start: Int): Pair<String, Int>? {
    val quote = source.quoteAt(start) ?: return null
    var i = start + 1
    while (i < source.length) {
        if (source[i] == quote) return source.substring(start, i + 1) to i + 1
        i += if (source[i] == '\\') 2 else 1
    }
    return null
}

private val jsEscapes = mapOf(
    '\\' to '\\', '\'' to '\'', '"' to '"', '/' to '/',
    'n' to '\n', 'r' to '\r', 't' to '\t', 'b' to '\b', 'f' to '\u000C',
)

private fun decodeJsString(raw: String): String? {
    if (raw.length < 2 || raw.quoteAt(0) != raw.last()) return null
    val out = StringBuilder()
    var start = 1
    var slash = raw.indexOf('\\', start)
    while (slash >= 0) {
        out.append(raw, start, slash)
        val (character, end) = readJsEscape(raw, slash + 1) ?: return null
        out.append(character)
        start = end
        slash = raw.indexOf('\\', start)
    }
    return out.append(raw, start, raw.lastIndex).toString()
}

private fun readJsEscape(raw: String, index: Int): Pair<Char, Int>? {
    val escape = raw[index]
    jsEscapes[escape]?.let { return it to index + 1 }
    val digits = when (escape) {
        'x' -> 2
        'u' -> 4
        else -> return null
    }
    val end = index + 1 + digits
    if (end > raw.lastIndex) return null
    val code = raw.substring(index + 1, end).toIntOrNull(16) ?: return null
    return code.toChar() to end
}

private fun balanced(source: String, start: Int, open: Char, close: Char): String? {
    var depth = 0; var i = start
    while (i < source.length) {
        when (source[i]) {
            '/' -> if (source.startsWith("//", i)) { i = skipLineComment(source, i); continue }
            '\'', '"' -> { val quote = readQuoted(source, i) ?: return null; i = quote.second; continue }
            open -> depth++
            close -> if (--depth == 0) return source.substring(start, i + 1)
        }; i++
    }; return null
}

private fun viewportContent(html: String): String? = META.findAll(html).mapNotNull { tag ->
    val attrs = attributes(tag.value)
    attrs["name"]?.equals("viewporti", true)?.takeIf { it }?.let { attrs["content"]?.let(::decodeHtml) }
}.singleOrNull()?.takeIf { it.isNotBlank() }

private fun bundleUrl(html: String, pageUrl: String): String? {
    val page = pageUrl.toHttpUrlOrNull() ?: return null
    val candidates = SCRIPT.findAll(html).mapNotNull { attributes(it.value)["src"] }
        .filter { Regex("""(?:^|/)build/app\.[A-Za-z0-9_-]+\.js(?:[?#].*)?$""").matches(it) }
        .mapNotNull { page.resolve(decodeHtml(it)) }
        .filter { it.scheme == "https" && it.scheme == page.scheme && it.host == page.host && it.port == page.port }
        .map { it.toString() }.toList()
    return candidates.singleOrNull()
}

private val META = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
private val SCRIPT = Regex("""<script\b[^>]*>""", RegexOption.IGNORE_CASE)
private val ATTR = Regex("""([A-Za-z_:][-A-Za-z0-9_:.]*)\s*=\s*(?:\"([^\"]*)\"|'([^']*)'|([^\s>]+))""")
private fun attributes(tag: String) = ATTR.findAll(tag).associate { it.groupValues[1].lowercase() to it.groupValues.drop(2).firstOrNull { value -> value.isNotEmpty() }.orEmpty() }
private fun decodeHtml(value: String) = value.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

private fun functionBody(source: String, name: String): String? {
    val match = Regex("""function\s+${Regex.escape(name)}\s*\(""").findAll(source).toList().singleOrNull() ?: return null
    val brace = source.indexOf('{', match.range.last + 1); if (brace < 0) return null
    return balanced(source, brace, '{', '}')
}
