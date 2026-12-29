package me.yummydroid.app.data

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// SiteDomainResolver
class SiteDomainResolver(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(8, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build(),
    candidates: List<String> = DEFAULT_SITE_DOMAINS,
) {
    private data class DomainState(
        val candidates: List<String>,
        val cachedBaseUrl: String? = null,
        val checkedAtMs: Long = 0L,
    ) {
        val knownSiteHosts = candidates.knownSiteHosts()
    }

    private val state = AtomicReference(DomainState(candidates.normalizedSiteBaseUrls().ifEmpty { DEFAULT_SITE_DOMAINS }))

    private val lastVerified = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Long>?>(null)
    val lastVerifiedSite: kotlinx.coroutines.flow.StateFlow<Pair<String, Long>?> get() = lastVerified

    suspend fun activeBaseUrl(): String = selectBaseUrl(useCache = true, allowFallback = true)!!

    suspend fun checkReachableBaseUrl(): String? = selectBaseUrl(useCache = false, allowFallback = false)

    suspend fun orderedBaseUrlsFor(rawUrl: String): List<String> {
        if (!rawUrl.isSiteRelativeOrKnownHost()) return listOf(cachedOrDefaultBaseUrl())
        val active = activeBaseUrl()
        val current = state.get()
        return (listOf(active) + current.candidates).filter { url ->
            current.candidates.any { it.sameUrlOrigin(url) }
        }.distinct()
    }

    fun cachedOrDefaultBaseUrl(): String = state.get().let { it.cachedBaseUrl ?: it.candidates.first() }

    fun updateCandidates(rawCandidates: List<String>) {
        val candidates = rawCandidates.normalizedSiteBaseUrls().ifEmpty { DEFAULT_SITE_DOMAINS }
        state.updateAndGet { previous ->
            if (previous.candidates == candidates) return@updateAndGet previous
            if (candidates.any { it.sameUrlOrigin(previous.cachedBaseUrl) }) {
                previous.copy(candidates = candidates)
            } else {
                DomainState(candidates)
            }
        }
    }

    fun markAvailable(baseUrl: String) {
        val verified = state.updateAndGet { previous ->
            if (previous.candidates.none { it.sameUrlOrigin(baseUrl) }) previous
            else previous.copy(cachedBaseUrl = baseUrl.toRootSiteBaseUrl(), checkedAtMs = System.currentTimeMillis())
        }
        verified.cachedBaseUrl?.takeIf { it.sameUrlOrigin(baseUrl) }?.let {
            lastVerified.value = it to verified.checkedAtMs
        }
    }

    fun markUnavailable(baseUrl: String) {
        state.updateAndGet { previous ->
            if (baseUrl.sameUrlOrigin(previous.cachedBaseUrl)) previous.copy(cachedBaseUrl = null, checkedAtMs = 0L)
            else previous
        }
    }

    fun isKnownSiteHost(host: String?): Boolean {
        return !host.isNullOrBlank() && host.lowercase() in state.get().knownSiteHosts
    }

    private suspend fun selectBaseUrl(useCache: Boolean, allowFallback: Boolean): String? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val snapshot = state.get()
            val now = System.currentTimeMillis()
            if (useCache && snapshot.cachedBaseUrl != null && now - snapshot.checkedAtMs < CACHE_TTL_MS) {
                return snapshot.cachedBaseUrl
            }
            val reachable = snapshot.candidates.firstOrNull { isReachable(it) }
            val selected = reachable ?: snapshot.candidates.first().takeIf { allowFallback }
            val updated = snapshot.copy(cachedBaseUrl = reachable, checkedAtMs = if (reachable != null) now else 0L)
            if (state.compareAndSet(snapshot, updated)) {
                if (reachable != null) lastVerified.value = reachable to System.currentTimeMillis()
                return selected
            }
        }
    }

    private suspend fun isReachable(baseUrl: String): Boolean {
        val status = request(baseUrl, "HEAD")
        if (status in 200..299) return true
        if (status == 403 || status == 404 || status == 429) return false
        return request(baseUrl, "GET") in 200..299
    }

    private suspend fun request(baseUrl: String, method: String): Int {
        val request = Request.Builder()
            .url(baseUrl)
            .method(method, null)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .build()

        return runCatching {
            client.withCancellableResponse(request) { response -> response.code }
        }.onFailure { it.throwIfResolutionStopped() }.getOrDefault(0)
    }

    private fun String.isSiteRelativeOrKnownHost(): Boolean {
        val value = trim()
        if (value.startsWith("/")) return true
        val host = runCatching { value.toHttpUrl().host }.getOrNull()
        return isKnownSiteHost(host)
    }

    companion object {
        private const val CACHE_TTL_MS = 5 * 60 * 1000L
        private const val USER_AGENT = BROWSER_USER_AGENT

        val DEFAULT_SITE_DOMAINS: List<String> = DEFAULT_YUMMY_SITE_DOMAINS
    }
}

private fun Iterable<String>.knownSiteHosts(): Set<String> {
    return (this + KNOWN_YUMMY_SITE_DOMAINS)
        .mapNotNull { runCatching { it.toHttpUrl().host.lowercase() }.getOrNull() }
        .toSet()
}

// SiteUrlUtils
const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 10; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"

fun String.withTrailingSlash(): String {
    return if (endsWith("/")) this else "$this/"
}

fun String.toRootSiteBaseUrl(): String {
    return toHttpUrlOrNull()
        ?.newBuilder()
        ?.encodedPath("/")
        ?.query(null)
        ?.fragment(null)
        ?.build()
        ?.toString()
        ?: this
}

fun String.sameUrlOrigin(other: String?): Boolean {
    if (other.isNullOrBlank()) return false
    val first = toRootSiteBaseUrl().trimEnd('/')
    val second = other.toRootSiteBaseUrl().trimEnd('/')
    return first.equals(second, ignoreCase = true)
}
