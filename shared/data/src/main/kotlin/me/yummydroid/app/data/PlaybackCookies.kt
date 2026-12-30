package me.yummydroid.app.data

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** One page or transfer only. A request Cookie header proves no domain or path scope beyond that request. */
class PlaybackCookies : CookieJar {
    private val observed = mutableMapOf<HttpUrl, String>()
    private val supplied = mutableListOf<Cookie>()

    @Synchronized fun observe(url: HttpUrl, value: String?) {
        if (value.isNullOrBlank()) observed.remove(url) else observed[url] = value
    }

    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        for (cookie in cookies) {
            supplied.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            // Even an expired Set-Cookie overrides older WebView2 headers within its scope.
            supplied.add(cookie)
        }
    }

    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        return supplied.filter { it.expiresAt > now && it.matches(url) }.sortedByDescending { it.path.length }
    }

    @Synchronized fun header(url: HttpUrl) = header(url, observed[url])?.ifEmpty { null }

    @Synchronized fun header(url: HttpUrl, current: String?): String? {
        val names = supplied.filter { it.matches(url) }.mapTo(mutableSetOf()) { it.name }
        if (names.isEmpty()) return current
        val extra = loadForRequest(url)
        if (extra.isEmpty() && current == null) return null
        // An empty override clears the last cookie on a pass-through request.
        return (extra.map { "${it.name}=${it.value}" } + current.orEmpty().split(';').map { it.trim() }
            .filter { it.isNotEmpty() && it.substringBefore('=') !in names }).joinToString("; ")
    }

    @Synchronized fun clear() {
        observed.clear()
        supplied.clear()
    }
}
