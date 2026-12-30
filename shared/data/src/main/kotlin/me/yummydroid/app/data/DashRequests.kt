package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient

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
    val xml = withCancellableResponse(request) { response ->
        if (response.code != 200) throw downloadHttpFailure(response.code)
        if (response.header("Content-Range") != null ||
            response.headers("Content-Encoding").any { !it.equals("identity", ignoreCase = true) }
        ) throw IOException("Unexpected DASH manifest response")
        val length = response.body.contentLength()
        val source = response.body.source()
        if (length > MAX_DASH_MANIFEST_BYTES || source.request(MAX_DASH_MANIFEST_BYTES + 1)) {
            throw IOException("DASH manifest is too large")
        }
        val bytes = source.readByteArray()
        if (length >= 0 && bytes.size.toLong() != length) throw IOException("Incomplete DASH manifest")
        bytes.decodeToString(throwOnInvalidSequence = true)
    }
    currentCoroutineContext().ensureActive()
    return try {
        parseDashDownloadPlan(xml, url, quality, stream.providerAudioId)
    } catch (failure: IOException) {
        throw InvalidDashManifest(failure)
    }
}
