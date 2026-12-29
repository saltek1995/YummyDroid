package me.yummydroid.app.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val DEFAULT_SITE_BASE_URL = "https://ru.yummyani.me/"
const val APP_USER_AGENT = "YummyDroid Android TV"

// Old links remain valid inputs even when the mirror no longer serves the player pages.
val KNOWN_YUMMY_SITE_DOMAINS: List<String> = listOf(
    DEFAULT_SITE_BASE_URL,
    "https://ru.yummy-ani.me/",
    "https://old.yummyani.me/",
    "https://old.yummy-ani.me/",
    "https://new.yummyani.me/",
    "https://new.yummy-ani.me/",
    "https://yummyani.me/",
    "https://yummy-ani.me/",
    "https://yummyani.meme/",
    "https://site.yummyani.me/",
    "https://en.yummyani.me/",
    "https://en.yummy-ani.me/",
    "https://uk.yummyani.me/",
    "https://uk.yummy-ani.me/",
    "https://yummy-anime.ru/",
)

val DEFAULT_YUMMY_SITE_DOMAINS: List<String> = KNOWN_YUMMY_SITE_DOMAINS.filter {
    it.startsWith("https://ru.") || it.startsWith("https://en.") || it.startsWith("https://uk.")
}

fun normalizeSiteBaseUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return null
    val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "https://$trimmed"
    }
    return runCatching {
        withScheme.toHttpUrl()
            .newBuilder()
            .encodedPath("/")
            .query(null)
            .fragment(null)
            .build()
            .toString()
    }.getOrNull()
}

fun Iterable<String>.normalizedSiteBaseUrls(): List<String> {
    return mapNotNull(::normalizeSiteBaseUrl)
        .distinctBy { it.trimEnd('/').lowercase() }
}

fun String.urlOrigin(): String? {
    val url = toHttpUrlOrNull() ?: return null
    val defaultPort = when (url.scheme) {
        "http" -> 80
        "https" -> 443
        else -> -1
    }
    val port = url.port
        .takeIf { it > 0 && it != defaultPort }
        ?.let { ":$it" }
        .orEmpty()
    return "${url.scheme}://${url.host}$port"
}

fun String.resolveUrlAgainst(baseUrl: String): String {
    val clean = trim().trim('"', '\'')
    return when {
        clean.startsWith("//") -> "https:$clean"
        clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true) ||
            clean.startsWith("blob:", ignoreCase = true) -> clean
        clean.startsWith("/") -> "${baseUrl.urlOrigin() ?: baseUrl.trimEnd('/')}$clean"
        else -> baseUrl.toHttpUrlOrNull()?.resolve(clean)?.toString() ?: clean
    }
}
