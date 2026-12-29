package me.yummydroid.app.data

import java.security.MessageDigest
import java.util.concurrent.TimeUnit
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

class DownloadOrigin(val url: HttpUrl)

fun defaultVideoDownloadClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .addNetworkInterceptor { chain ->
            // Check every redirect hop as well as child URLs supplied by a playlist.
            val initial = chain.call().request()
            val origin = initial.tag(DownloadOrigin::class.java)?.url ?: initial.url
            val request = chain.request()
            val target = request.url
            val sameOrigin = origin.scheme == target.scheme && origin.host == target.host && origin.port == target.port
            val outgoing = if (sameOrigin) request else request.newBuilder()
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
