package me.yummydroid.app.data

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

// HttpHeaders
fun Map<String, String>.toOkHttpHeaders(): Headers {
    return normalizedHttpHeaders().let { headers ->
        Headers.Builder().also { builder ->
            headers.forEach { (name, value) -> builder.set(name, value) }
        }.build()
    }
}

fun Map<String, String>.normalizedHttpHeaders(): Map<String, String> {
    val headerNames = linkedMapOf<String, String>()
    val headers = linkedMapOf<String, String>()
    forEach { (rawName, rawValue) ->
        val name = rawName.trim()
        val value = rawValue.trim()
        if (name.isBlank() || value.isBlank()) return@forEach
        val key = name.lowercase()
        headerNames.remove(key)?.let(headers::remove)
        headerNames[key] = name
        headers[name] = value
    }
    return headers
}

class DownloadOrigin(val url: HttpUrl, val provider: PlaybackProvider = PlaybackProvider.Unknown)

/** Validate the entry point and every redirect before OkHttp can connect to its target. */
fun publicVideoDownloadClient(): OkHttpClient = defaultVideoDownloadClient().newBuilder()
    .dns(Dns.SYSTEM.publicMediaDns())
    .followSslRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        if (publicWebUri(request.url.toString()) == null) throw IOException("Недоступный адрес загрузки.")
        chain.proceed(request)
    }
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.isRedirect && !response.request.url.permitsVideoRedirect(response.header("Location"))) {
            response.close()
            throw IOException("Недоступный адрес загрузки.")
        }
        response
    }
    .build()

internal fun HttpUrl.permitsVideoRedirect(location: String?): Boolean {
    val target = location?.let(::resolve) ?: return false
    return publicWebUri(target.toString()) != null
}

internal fun HttpUrl.sameMediaOrigin(other: HttpUrl) =
    scheme == other.scheme && host == other.host && port == other.port

fun defaultVideoDownloadClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .addNetworkInterceptor { chain ->
            // Check every redirect hop as well as child URLs supplied by a playlist.
            val initial = chain.call().request()
            val origin = initial.tag(DownloadOrigin::class.java)?.url ?: initial.url
            val request = chain.request()
            val target = request.url
            val outgoing = if (origin.sameMediaOrigin(target)) request else request.newBuilder()
                .removeHeader("Authorization")
                .removeHeader("Proxy-Authorization")
                .removeHeader("Authorizations")
                .removeHeader("Accepts-Controls")
                .removeHeader("Cookie")
                .build()
            chain.proceed(outgoing)
        }
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}

fun String.sha256Hex(): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}
