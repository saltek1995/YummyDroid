package me.yummydroid.app.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** Media3 owns adaptive video selection, but may only see the audio selected for this episode. */
class YummyDashAudioInterceptor(manifest: String, private val role: String) : Interceptor {
    private val origin = manifest.toHttpUrl()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (request.url != origin || request.method != "GET" || !response.isSuccessful) return response
        return response.use {
            if (it.code != 200 || it.header("Content-Range") != null ||
                it.body.contentLength() > MAX_DASH_MANIFEST_BYTES || it.body.source().request(MAX_DASH_MANIFEST_BYTES + 1)
            ) throw IOException("Expected a complete DASH manifest")
            val bytes = renderSelectedAudio(it.body.string())
            it.newBuilder()
                .removeHeader("Content-Encoding")
                .removeHeader("ETag")
                .header("Content-Type", "application/dash+xml")
                .header("Content-Length", bytes.size.toString())
                .body(bytes.toResponseBody("application/dash+xml".toMediaType()))
                .build()
        }
    }

    private fun renderSelectedAudio(xml: String): ByteArray {
        val root = parseDashDocument(xml, role)
        return try {
            val out = ByteArrayOutputStream()
            TransformerFactory.newInstance().newTransformer().transform(DOMSource(root), StreamResult(out))
            out.toByteArray()
        } catch (failure: javax.xml.transform.TransformerException) {
            throw IOException("Cannot render DASH audio selection", failure)
        }
    }
}
