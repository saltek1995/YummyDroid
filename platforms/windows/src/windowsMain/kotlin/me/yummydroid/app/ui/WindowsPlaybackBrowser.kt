package me.yummydroid.app.ui

import com.sun.jna.Pointer
import com.sun.jna.WString
import java.io.File
import java.io.IOException
import java.lang.ref.Reference
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import me.yummydroid.app.data.PageConfig
import me.yummydroid.app.data.PageRequest
import me.yummydroid.app.data.PageResponse
import me.yummydroid.app.data.PlaybackBrowserHost
import me.yummydroid.app.data.PlaybackCookies
import me.yummydroid.app.data.PlaybackPage
import me.yummydroid.app.data.urlOrigin
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object WindowsPlaybackBrowser : PlaybackBrowserHost {
    override val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread(task, "YummyDroid-WebView2-Discovery").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    override fun newPage(): PlaybackPage =
        WindowsPlaybackPage(File(desktopPlatform.shelfDirectory.parentFile, "WebView2/Discovery"))
}

internal class WindowsPlaybackPage(
    private val directory: File,
    loadApi: () -> WindowsWebApi = { windowsWebApi },
) : PlaybackPage {
    private val api by lazy(loadApi)
    private val scope = CoroutineScope(SupervisorJob() + WindowsPlaybackBrowser.dispatcher)
    private val messages = Dispatchers.IO.limitedParallelism(1)
    private val initialized = CompletableDeferred<Unit>()
    private val cookies = PlaybackCookies()
    private var handle: Pointer? = null
    private var listener: WindowsWebApi.Listener? = null

    @Volatile override var userAgent = ""
        private set
    @Volatile override var version: String? = null
        private set

    override fun cookie(url: String): String? = url.toHttpUrlOrNull()?.let { cookies.header(it) }

    override suspend fun setCookie(url: String, value: String) {
        val target = url.toHttpUrlOrNull() ?: return
        val cookie = Cookie.parse(target, value) ?: return
        if (scope.isActive) cookies.saveFromResponse(target, listOf(cookie))
    }

    override fun load(config: PageConfig) {
        check(scope.isActive && listener == null)
        requireNotNull(desktopWebUri(config.baseUrl))
        // Native navigation compares the wrapper URI exactly after WebView2 canonicalizes it.
        val wrapper = requireNotNull(config.baseUrl.urlOrigin()) + "/__yummydroid_frame.html"
        val script = config.initScript()
        if (config.initialBridgeMethod == null) initialized.complete(Unit)
        else require(config.bridgeName != null && config.initialBridgeMethod in config.bridgeMethods)
        // The native STA must be free to deliver messages even while Kotlin is answering a request.
        val callback = WindowsWebApi.Listener { value ->
            val event = value.toString()
            scope.launch {
                try {
                    receive(config, event)
                } catch (_: Exception) {
                    if (isActive) config.failed(IOException("Playback browser event failed"))
                }
            }
        }
        listener = callback
        handle = try {
            api.ydCreateWithFilter(
                Pointer.NULL, WString(directory.absolutePath), WString(wrapper),
                WString(config.html), WString(script), 2, config.userAgent?.let(::WString), callback, null,
            ) ?: throw IOException("Could not start playback browser")
        } catch (_: LinkageError) {
            throw IOException("Playback browser is unavailable")
        }
    }

    private suspend fun receive(config: PageConfig, event: String) {
        when {
            event == """{"type":"host-error"}""" -> config.failed(IOException("Playback browser stopped"))
            event.startsWith("@agent\n") || event.startsWith("@error\n") -> receiveBrowserInfo(config, event)
            event.startsWith("@message\n") -> withContext(messages) {
                val method = config.deliver(event.substringAfter('\n'))
                if (method != null && method == config.initialBridgeMethod) initialized.complete(Unit)
            }
            event.startsWith("@request\n") -> respond(config, event)
        }
    }

    private fun receiveBrowserInfo(config: PageConfig, event: String) {
        val parts = event.split('\n', limit = 3)
        if (parts.size != 3) return
        when (parts[0]) {
            "@agent" -> {
                version = parts[1].ifBlank { null }
                userAgent = parts[2]
            }
            "@error" -> config.httpError(parts[2], parts[1].toIntOrNull() ?: return)
        }
    }

    private fun parseRequest(event: String): Pair<Long, PageRequest>? {
        val fields = event.split('\n', limit = 5)
        if (fields.size != 5) return null
        if (fields[1].any { it !in '0'..'9' }) return null
        val id = fields[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val headers = mutableMapOf<String, String>()
        for (line in fields[4].lineSequence()) {
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon)] = line.substring(colon + 1).trim()
        }
        return id to PageRequest(fields[3], fields[2], headers)
    }

    private suspend fun respond(config: PageConfig, event: String) {
        val (id, request) = parseRequest(event) ?: return
        val url = request.url.toHttpUrlOrNull()
        val observed = request.requestHeaders.entries.firstOrNull { it.key.equals("Cookie", true) }?.value
        if (url != null) cookies.observe(url, observed)

        // WebView2 can deliver a frame request ahead of a message posted by its parent.
        initialized.await()
        val response = withContext(Dispatchers.IO) { config.interceptBrowserRequest(request) }
        val current = handle ?: return
        if (response == null) {
            val cookie = url?.let { cookies.header(it, observed) }
            val extra = if (cookie != null && cookie != observed) "Cookie: $cookie" else ""
            api.ydRespond(current, id, 0, WString(""), WString(extra), null, 0)
        } else {
            val body = response.body
            api.ydRespond(
                current, id, response.statusCode, WString(response.reason), WString(response.rawHeaders()),
                body.takeIf { it.isNotEmpty() }, body.size,
            )
        }
    }

    override fun evaluate(script: String) {
        handle?.let { api.ydEval(it, WString(script)) }
    }

    override fun close() {
        scope.cancel()
        val current = handle
        handle = null
        if (current != null) api.ydClose(current)
        Reference.reachabilityFence(listener)
        listener = null
        cookies.clear()
    }
}

private fun PageConfig.interceptBrowserRequest(request: PageRequest): PageResponse? {
    if (!loadImages && request.requestHeaders.any { it.key.equals("Sec-Fetch-Dest", true) && it.value == "image" }) {
        return PageResponse("text/plain", ByteArray(0))
    }
    return intercept(request)
}

private fun PageConfig.initScript() = buildString {
    bridgeName?.let { name ->
        val methods = JsonArray(bridgeMethods.map { JsonPrimitive(it) })
        appendLine(
            """
            window[${JsonPrimitive(name)}] = Object.fromEntries($methods.map(name => [
                name, (...args) => window.chrome.webview.postMessage(JSON.stringify([name, ...args]))
            ]));
            """.trimIndent(),
        )
    }
    documentScript?.let { script ->
        appendLine("if (location.origin === ${JsonPrimitive(requireNotNull(scriptOrigin))}) {")
        appendLine(script)
        appendLine("}")
    }
}

private fun PageConfig.deliver(json: String): String? {
    if (bridgeName == null) return null
    val values = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return null
    val method = (values.firstOrNull() as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (method !in bridgeMethods) return null
    val arguments = values.drop(1).map {
        if (it === JsonNull) null else (it as? JsonPrimitive)?.takeIf { arg -> arg.isString }?.content ?: return null
    }
    message(method, arguments)
    return method
}

private fun PageResponse.rawHeaders() = buildList {
    if (headers.keys.none { it.equals("Content-Type", true) }) add("Content-Type: $mimeType; charset=$encoding")
    for ((name, value) in headers) {
        if (name.lowercase() !in setOf("connection", "transfer-encoding", "content-length")) add("$name: $value")
    }
}.joinToString("\r\n")
