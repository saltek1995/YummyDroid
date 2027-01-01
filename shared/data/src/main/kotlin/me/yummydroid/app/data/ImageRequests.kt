package me.yummydroid.app.data

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.time.Clock
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Cache
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.BufferedSource
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8

const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
private const val MAX_IMAGE_REDIRECTS = 4
private const val IMAGE_ACCEPT = "image/webp,image/jpeg,image/png,image/*;q=0.8,application/octet-stream;q=0.5"

private val localImageHostSuffixes = listOf(".local", ".localhost", ".internal", ".home.arpa")

private fun HttpUrl.isPublicImageUrl(): Boolean =
    isHttps && username.isEmpty() && password.isEmpty() && '.' in host && host.last().isLetter() &&
        localImageHostSuffixes.none { host.endsWith(it) }

/** API fields can contain protocol-relative or site-relative links. Never pass a local URI to a decoder. */
internal fun String.imageUrlOrNull(): String? {
    if (isBlank()) return null
    val url = normalizeUrl().toHttpUrlOrNull() ?: return null
    // Old API records can spell the site's own CDN with HTTP. Upgrade only that known origin.
    val secure = if (!url.isHttps && url.host == "static.yani.tv" && url.port == 80) {
        url.newBuilder().scheme("https").port(443).build()
    } else url
    if (!secure.isPublicImageUrl()) return null
    return if (secure.fragment == null) secure.toString() else secure.newBuilder().fragment(null).build().toString()
}

// Filter the addresses OkHttp actually connects to, including the result of every redirected lookup.
internal fun Dns.publicMediaDns(): Dns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        this@publicMediaDns.lookup(hostname).filterNot(InetAddress::isNonPublicMediaAddress)
}

private fun InetAddress.isNonPublicMediaAddress(): Boolean =
    isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress ||
        isMulticastAddress || address.isReservedMediaSubnet()

private fun ByteArray.isReservedMediaSubnet(): Boolean = when (size) {
    16 -> (this[0].toInt() and 0xfe) == 0xfc // IPv6 unique local addresses
    4 -> this[0].toInt() == 0 || (this[0].toInt() == 100 && (this[1].toInt() and 0xc0) == 0x40)
    else -> false
}

private class RejectedImageRequest : IOException("Invalid image URL or redirect")

// Check each redirect before any DNS lookup or connection. Keep cache directives when following
// a redirect, but never forward credentials, cookies or validators to another origin.
private object ImageRedirects : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        var link = original.url
        var sensitive = false
        for (hop in 0..MAX_IMAGE_REDIRECTS) {
            if (!link.isPublicImageUrl()) throw RejectedImageRequest()
            sensitive = sensitive || link.query != null
            val request = Request.Builder()
                .url(link.newBuilder().fragment(null).build())
                .header("Accept", IMAGE_ACCEPT)
                .cacheControl(original.cacheControl)
                .apply {
                    if (hop == 0) {
                        original.header("If-Modified-Since")?.let { header("If-Modified-Since", it) }
                        original.header("If-None-Match")?.let { header("If-None-Match", it) }
                    }
                    if (sensitive) addHeader("Cache-Control", "no-store")
                }.build()
            val response = chain.proceed(request)
            if (!response.isRedirect) return response.forImageDecoder()
            link = response.use { it.header("Location")?.let(link::resolve) } ?: throw RejectedImageRequest()
        }
        throw RejectedImageRequest()
    }
}

/** Dedicated, unauthenticated transport. Coil and the desktop cache own their respective decoders. */
fun imageHttpClient(
    cache: Cache? = null,
    builder: OkHttpClient.Builder = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(Dns.SYSTEM.publicMediaDns()),
): OkHttpClient = builder
    .followRedirects(false)
    .callTimeout(15, TimeUnit.SECONDS)
    .cache(cache)
    .apply { interceptors().add(0, ImageRedirects) }
    .addNetworkInterceptor { chain -> chain.proceed(chain.request()).forImageCache() }
    .build()

private val avifBrand = "ftypavif".encodeUtf8()
private val avifSequenceBrand = "ftypavis".encodeUtf8()
private val pngSignature = "89504e470d0a1a0a".decodeHex()
private val jpegSignature = "ffd8ff".decodeHex()
private val gifSignatures = listOf("GIF87a".encodeUtf8(), "GIF89a".encodeUtf8())
private val riffSignature = "RIFF".encodeUtf8()
private val webpSignature = "WEBP".encodeUtf8()

fun ByteArray.isAvifImage(): Boolean = size >= 12 &&
    (avifBrand.rangeEquals(0, this, 4, avifBrand.size) ||
        avifSequenceBrand.rangeEquals(0, this, 4, avifSequenceBrand.size))

private fun BufferedSource.detectImageType(): String = when {
    rangeEquals(4, avifBrand) || rangeEquals(4, avifSequenceBrand) -> "image/avif"
    rangeEquals(0, pngSignature) -> "image/png"
    rangeEquals(0, jpegSignature) -> "image/jpeg"
    gifSignatures.any { rangeEquals(0, it) } -> "image/gif"
    rangeEquals(0, riffSignature) && rangeEquals(8, webpSignature) -> "image/webp"
    else -> throw RejectedImageRequest()
}

// Run after decompression. Some screenshot servers send valid images as text/html.
// The network cache must still see the original, untrusted MIME type.
private fun Response.forImageDecoder(): Response {
    if (code != 200) return this
    if (acceptableImageBody()) return this
    try {
        if (body.contentLength() > MAX_IMAGE_BYTES) throw RejectedImageRequest()
        val source = body.source()
        val type = source.detectImageType()
        if (body.contentLength() < 0 && source.request(MAX_IMAGE_BYTES + 1L)) throw RejectedImageRequest()
        return newBuilder()
            .header("Cache-Control", "no-store")
            .header("Content-Type", type)
            .body(source.asResponseBody(type.toMediaType(), body.contentLength()))
            .build()
    } catch (failure: Throwable) {
        close()
        throw failure
    }
}

private fun Response.acceptableImageBody(): Boolean {
    val type = body.contentType()
    return body.contentLength() <= MAX_IMAGE_BYTES &&
        (type == null || type.type == "image" || type.type == "application" && type.subtype == "octet-stream")
}

private val imageHeaders = setOf(
    "age", "cache-control", "content-encoding", "content-length", "content-type", "date",
    "etag", "expires", "last-modified", "pragma", "transfer-encoding", "vary",
)

// Only retain image and HTTP freshness metadata, including when a 304 updates a cache entry.
private fun Response.forImageCache(): Response {
    if (code != 200 && code != 304) {
        // A redirect's Location may itself contain a signature.
        return newBuilder().header("Cache-Control", "no-store").build()
    }
    val result = newBuilder()
    for (name in headers.names()) {
        if (name.lowercase() !in imageHeaders) result.removeHeader(name)
    }
    if (!allowsImageCaching()) result.header("Cache-Control", "no-store")
    return result.build()
}

private fun Response.allowsImageCaching(): Boolean =
    !request.cacheControl.noStore && !cacheControl.isPrivate && header("Set-Cookie") == null &&
        header("Location") == null && acceptableImageBody()

/** One instance per visible load. Never shorten a server-requested pause to fit the retry budget. */
class ImageRetryPolicy(
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val clock: Clock = Clock.systemUTC(),
) {
    private var retries = 0

    suspend fun retry(error: Throwable? = null, response: Response? = null): Boolean {
        if (retries == 2 || !isRetryable(error, response)) return false
        val now = clock.millis().coerceAtLeast(0)
        val deadline = response?.let { httpRetryAfterEpochMs(it.headers.toMultimap(), now) }
        val wait = maxOf(3_000L * (retries + 1), (deadline ?: now) - now)
        if (wait >= 20_000L) return false
        retries++
        currentCoroutineContext().ensureActive()
        pause(wait)
        currentCoroutineContext().ensureActive()
        return true
    }

    private fun isRetryable(error: Throwable?, response: Response?): Boolean {
        if (response != null) return response.code == 408 || response.code == 429 || response.code in 500..599
        return error is IOException && error !is SSLHandshakeException &&
            error !is SSLPeerUnverifiedException && error !is RejectedImageRequest
    }
}
