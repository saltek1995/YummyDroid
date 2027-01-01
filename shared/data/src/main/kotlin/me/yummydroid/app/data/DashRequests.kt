package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Response

class InvalidDashManifest(cause: IOException) : IOException("Invalid DASH manifest", cause)

/** Use the same non-redirecting client for the MPD and all resources derived from its origin. */
suspend fun OkHttpClient.fetchDashDownloadPlan(
    stream: ResolvedVideoStream,
    quality: PreferredQuality,
): SegmentedMp4Plan {
    val request = stream.downloadRequest(stream.url)
    val url = request.url
    if (followRedirects || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) {
        throw IOException("Invalid DASH origin")
    }
    val xml = withCancellableResponse(request) { it.readDashManifest() }
    currentCoroutineContext().ensureActive()
    return try {
        parseDashDownloadPlan(xml, url, quality, stream.providerAudioId)
    } catch (failure: IOException) {
        throw InvalidDashManifest(failure)
    }
}

private fun Response.readDashManifest(): String {
    if (code != 200) throw downloadHttpFailure(code)
    if (header("Content-Range") != null ||
        headers("Content-Encoding").any { !it.equals("identity", ignoreCase = true) }
    ) throw IOException("Unexpected DASH manifest response")
    val length = body.contentLength()
    val source = body.source()
    if (length > MAX_DASH_MANIFEST_BYTES || source.request(MAX_DASH_MANIFEST_BYTES + 1)) {
        throw IOException("DASH manifest is too large")
    }
    val bytes = source.readByteArray()
    if (length >= 0 && bytes.size.toLong() != length) throw IOException("Incomplete DASH manifest")
    return bytes.decodeToString(throwOnInvalidSequence = true)
}
