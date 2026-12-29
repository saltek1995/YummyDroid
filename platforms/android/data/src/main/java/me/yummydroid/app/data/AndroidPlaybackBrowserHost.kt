package me.yummydroid.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal class AndroidPlaybackBrowserHost(context: Context) : PlaybackBrowserHost {
    private val appContext = context.applicationContext
    override val dispatcher = Dispatchers.Main.immediate

    override fun newPage(): PlaybackPage = AndroidPlaybackPage(appContext)

    override fun logTiming(message: String) {
        Log.i(message.substringBefore(' '), message.substringAfter(' '))
    }
}

private class AndroidPlaybackPage(context: Context) : PlaybackPage {
    override val supportsDocumentStartScript: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    private val view = WebView(context)
    private val cookies = CookieManager.getInstance()
    private val main = Handler(Looper.getMainLooper())
    private var documentScript: ScriptHandler? = null
    private var bridgeName: String? = null
    private var rendererGone = false
    @Volatile private var closed = false

    // Interception and bridge callbacks can read these from a non-WebView thread.
    override val applicationId: String = context.packageName
    override val version: String? = WebViewCompat.getCurrentWebViewPackage(context)?.versionName
    @Volatile override var userAgent: String = view.settings.userAgentString
        private set

    override fun cookie(url: String): String? = cookies.getCookie(url)

    override suspend fun setCookie(url: String, value: String) = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { continuation ->
            cookies.setCookie(url, value) { if (continuation.isActive) continuation.resume(Unit) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun load(config: PageConfig) {
        check(!closed)
        PlayerWebPolicy.configure(view)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = config.requireGesture
            if (config.allowMixedContent) mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            config.userAgent?.let { userAgentString = it }
            loadsImagesAutomatically = config.loadImages
            blockNetworkImage = !config.loadImages
        }
        userAgent = view.settings.userAgentString
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(view, true)
        // An unattached WebView has zero bounds. Some players wait for a viewport before requesting media.
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1280, 720)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            WebViewCompat.setAudioMuted(view, true)
        }
        config.bridgeName?.let { name ->
            config.installAndroidBridge(view, name)
            bridgeName = name
        }
        config.documentScript?.let { script ->
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                documentScript = WebViewCompat.addDocumentStartJavaScript(
                    view, script, setOf(requireNotNull(config.scriptOrigin)),
                )
            } else {
                throw IOException("WebView document-start script is not supported for runtime player discovery.")
            }
        }
        view.webViewClient = Client(config)
        view.loadDataWithBaseURL(config.baseUrl, config.html, "text/html", "UTF-8", null)
    }

    private inner class Client(private val config: PageConfig) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
            PlayerWebPolicy.blockNavigation(request)

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            rendererGone = true
            if (!closed) config.failed(IOException("Player browser renderer stopped"))
            return true
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            if (closed || request == null) return emptyResponse()
            return try {
                val response = config.intercept(
                    PageRequest(request.url.toString(), request.method, request.requestHeaders.orEmpty()),
                ) ?: return null
                WebResourceResponse(
                    response.mimeType, response.encoding, response.statusCode, response.reason,
                    response.headers, ByteArrayInputStream(response.body),
                )
            } catch (failure: Exception) {
                // WebView can also reject invalid status codes and reason phrases on this worker thread.
                main.post { if (!closed) config.failed(failure) }
                emptyResponse()
            }
        }

        private fun emptyResponse() = WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))

        override fun onReceivedHttpError(
            view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?,
        ) {
            if (!closed && request != null && errorResponse != null) {
                config.httpError(request.url.toString(), errorResponse.statusCode)
            }
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            if (!closed && request != null && error != null) {
                config.networkError(request.url.toString(), error.errorCode, error.description.toString())
            }
        }

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            handler?.cancel()
            if (!closed && error != null) config.tlsError(error.url, error.primaryError)
        }
    }

    override fun evaluate(script: String) {
        if (!closed && !rendererGone) view.evaluateJavascript(script, null)
    }

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        if (documentScript != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching { documentScript?.remove() }
            documentScript = null
        }
        if (!rendererGone) {
            runCatching { view.stopLoading() }
            bridgeName?.let { runCatching { view.removeJavascriptInterface(it) } }
        }
        runCatching { view.removeAllViews() }
        runCatching { view.destroy() }
    }
}

// WebView exposes every annotated method on an object. Keep page interfaces disjoint.
private fun PageConfig.installAndroidBridge(view: WebView, name: String) = when (bridgeMethods) {
    setOf("failed") -> view.addJavascriptInterface(object {
        @JavascriptInterface fun failed(raw: String?) = message("failed", listOf(raw))
    }, name)
    setOf("captureResponse", "handoffSession", "captureSession") -> view.addJavascriptInterface(object {
        @JavascriptInterface
        fun captureResponse(url: String?, contentType: String?, body: String?) =
            message("captureResponse", listOf(url, contentType, body))

        @JavascriptInterface fun handoffSession(raw: String?) = message("handoffSession", listOf(raw))
        @JavascriptInterface fun captureSession(raw: String?) = message("captureSession", listOf(raw))
    }, name)
    setOf("environment", "metadata", "ready", "trace", "failed") -> view.addJavascriptInterface(object {
        @JavascriptInterface fun environment(raw: String?) = message("environment", listOf(raw))
        @JavascriptInterface fun metadata(raw: String?) = message("metadata", listOf(raw))
        @JavascriptInterface fun ready(raw: String?) = message("ready", listOf(raw))
        @JavascriptInterface fun trace(raw: String?) = message("trace", listOf(raw))
        @JavascriptInterface fun failed(raw: String?) = message("failed", listOf(raw))
    }, name)
    else -> error("Unsupported playback browser bridge methods")
}
