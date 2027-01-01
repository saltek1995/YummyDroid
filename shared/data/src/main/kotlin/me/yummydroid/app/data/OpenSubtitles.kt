package me.yummydroid.app.data

import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class OpenSubtitleQuery(
    val title: String,
    val language: String,
    val season: Int? = null,
    val episode: Int? = null,
) {
    val valid: Boolean get() = title.isNotBlank() && title.length <= 200 && languageCode.matches(language) &&
        ((episode == null && season == null) || (episode != null && episode > 0 && season != null && season >= 0))

    private companion object {
        val languageCode = Regex("[a-z]{2,3}(-[a-z]{2,4})?")
    }
}

data class OpenSubtitleMatch(
    val fileId: Int,
    val name: String,
    val title: String?,
    val language: String,
    val downloads: Int?,
)

data class OpenSubtitlePage(val matches: List<OpenSubtitleMatch>, val hasNext: Boolean)

class OpenSubtitleDownload(val bytes: ByteArray, val remaining: Int?)

enum class OpenSubtitleFailure { Key, Storage, Quota, Rate, Response, File }

class OpenSubtitleException(val failure: OpenSubtitleFailure, val retrySeconds: Int? = null) : IOException()

interface OpenSubtitles {
    fun hasKey(): Boolean
    suspend fun saveKey(value: String)
    suspend fun forgetKey()
    suspend fun search(query: OpenSubtitleQuery, page: Int): OpenSubtitlePage
    suspend fun download(fileId: Int): OpenSubtitleDownload
}

/** Stores a protected, versioned value. Only contains() is called from the UI thread. */
interface OpenSubtitleKeyStore {
    fun contains(): Boolean
    fun read(): String?
    fun write(value: String)
    fun clear()
}

/** Separate client and key storage keep provider cookies, app sessions and API keys isolated. */
class OpenSubtitlesClient internal constructor(
    private val keys: OpenSubtitleKeyStore,
    private val version: String,
    private val http: OkHttpClient,
) : OpenSubtitles {
    constructor(keys: OpenSubtitleKeyStore, version: String) : this(keys, version, client)

    override fun hasKey(): Boolean = keys.contains()

    override suspend fun saveKey(value: String): Unit = withContext(Dispatchers.IO) {
        val key = value.trim()
        if (!key.validKey()) fail(OpenSubtitleFailure.Key)
        secure { keys.write(PREFIX + key) }
    }

    override suspend fun forgetKey(): Unit = withContext(Dispatchers.IO) {
        secure { keys.clear() }
    }

    private fun String.validKey() = length in 1..512 && all { it in '!'..'~' }

    private inline fun <T> secure(block: () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        fail(OpenSubtitleFailure.Storage)
    }

    private fun apiRequest(url: HttpUrl): Request.Builder {
        val stored = secure { keys.read() } ?: fail(OpenSubtitleFailure.Key)
        val key = stored.removePrefix(PREFIX)
        if (!stored.startsWith(PREFIX) || !key.validKey()) fail(OpenSubtitleFailure.Storage)
        return Request.Builder().url(url)
            .header("Api-Key", key)
            .header("User-Agent", "YummyDroid v$version")
            .header("Accept", "application/json")
    }

    override suspend fun search(query: OpenSubtitleQuery, page: Int): OpenSubtitlePage = withContext(Dispatchers.IO) {
        require(query.valid && page > 0)
        // The API canonicalizes names, sort order and default parameters by redirecting searches.
        val url = "$API/subtitles".toHttpUrl().newBuilder().apply {
            query.episode?.let { addQueryParameter("episode_number", it.toString()) }
            addQueryParameter("languages", query.language)
            if (page > 1) addQueryParameter("page", page.toString())
            addEncodedQueryParameter("query", URLEncoder.encode(query.title.trim().lowercase(), Charsets.UTF_8.name()))
            query.season?.let { addQueryParameter("season_number", it.toString()) }
            addQueryParameter("type", if (query.episode == null) "movie" else "episode")
        }.build()
        val result = apiJson(apiRequest(url).build())
        val entries = result["data"] as? JsonArray ?: fail(OpenSubtitleFailure.Response)
        val matches = entries.asSequence().flatMap { entry ->
            val attributes = (entry as? JsonObject)?.get("attributes") as? JsonObject
            attributes?.matches(query).orEmpty().asSequence()
        }.distinctBy { it.fileId }.take(100).toList()
        OpenSubtitlePage(matches, (result.number("total_pages") ?: page) > page)
    }

    override suspend fun download(fileId: Int): OpenSubtitleDownload = withContext(Dispatchers.IO) {
        require(fileId > 0)
        val body = """{"file_id":$fileId,"sub_format":"srt"}""".toRequestBody("application/json".toMediaType())
        val ticket = apiJson(apiRequest("$API/download".toHttpUrl()).post(body).build())
        val url = ticket.string("link")?.toHttpUrlOrNull()?.takeIf { it.isDownload() }
            ?: fail(OpenSubtitleFailure.Response)
        // The temporary file URL is public. Never forward the API key or persist this URL.
        val request = Request.Builder().url(url).header("User-Agent", "YummyDroid v$version").build()
        val bytes = fetch(request, file = true)
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            fail(OpenSubtitleFailure.File)
        }
        if ('\u0000' in text || text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').firstOrNull()?.isDigit() != true ||
            !text.hasSubtitleCues()
        ) fail(OpenSubtitleFailure.File)
        OpenSubtitleDownload(bytes, ticket.number("remaining")?.coerceAtLeast(0))
    }

    private suspend fun apiJson(request: Request): JsonObject =
        fetch(request, file = false).decodeToString().decodeAppJsonOrNull<JsonObject>()
            ?: fail(OpenSubtitleFailure.Response)

    private suspend fun fetch(request: Request, file: Boolean): ByteArray {
        var current = request
        repeat(3) {
            val bytes = http.withCancellableResponse(current) { response ->
                when {
                    response.isRedirect && request.method == "GET" -> {
                        val next = response.header("Location")?.let { current.url.resolve(it) }
                            ?: fail(OpenSubtitleFailure.Response)
                        val safe = if (file) next.isDownload() else next.isApiRedirect(request.url)
                        if (!safe) fail(OpenSubtitleFailure.Response)
                        current = current.newBuilder().url(next).build()
                        null
                    }
                    response.isSuccessful -> response.boundedBytes(file)
                    else -> response.failRequest(file)
                }
            }
            if (bytes != null) return bytes
        }
        fail(OpenSubtitleFailure.Response)
    }

    private fun HttpUrl.isApiRedirect(original: HttpUrl): Boolean =
        isHttps && host == original.host && port == 443 && encodedPath == original.encodedPath &&
            username.isEmpty() && password.isEmpty()

    private fun Response.failRequest(file: Boolean): Nothing = when {
        code == 429 -> throw OpenSubtitleException(
            OpenSubtitleFailure.Rate,
            header("Retry-After")?.toIntOrNull()?.takeIf { it > 0 },
        )
        code == 406 -> fail(OpenSubtitleFailure.Quota)
        !file && (code == 401 || code == 403) -> fail(OpenSubtitleFailure.Key)
        else -> fail(if (file) OpenSubtitleFailure.File else OpenSubtitleFailure.Response)
    }

    private fun Response.boundedBytes(file: Boolean): ByteArray {
        val limit = if (file) 2L * 1024 * 1024 else 1024L * 1024
        val source = body.source()
        if (body.contentLength() > limit || source.request(limit + 1)) {
            fail(if (file) OpenSubtitleFailure.File else OpenSubtitleFailure.Response)
        }
        return source.readByteArray()
    }

    private fun HttpUrl.isDownload(): Boolean =
        isHttps && port == 443 && username.isEmpty() && password.isEmpty() &&
            (host == "opensubtitles.com" || host.endsWith(".opensubtitles.com")) && encodedPath.startsWith("/download/")

    private companion object {
        const val API = "https://api.opensubtitles.com/api/v1"
        const val PREFIX = "opensubtitles:v1:"
        val client by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}

private fun fail(reason: OpenSubtitleFailure): Nothing = throw OpenSubtitleException(reason)

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull

private fun JsonObject.label(key: String): String? =
    string(key)?.take(160)?.filterNot(Char::isISOControl)?.trim()?.takeIf(String::isNotEmpty)

private fun JsonObject.matches(query: OpenSubtitleQuery): List<OpenSubtitleMatch> {
    val language = string("language")?.lowercase() ?: return emptyList()
    if (language != query.language) return emptyList()
    val details = get("feature_details") as? JsonObject
    if (query.episode != null) {
        if (details?.number("episode_number")?.let { it != query.episode } == true ||
            details?.number("season_number")?.let { it != query.season } == true
        ) return emptyList()
    }
    val title = details?.label("movie_name") ?: details?.label("title")
    val files = get("files") as? JsonArray ?: return emptyList()
    return files.mapNotNull { item ->
        val file = item as? JsonObject ?: return@mapNotNull null
        val id = file.number("file_id")?.takeIf { it > 0 } ?: return@mapNotNull null
        val name = file.label("file_name") ?: label("release") ?: title ?: "#$id"
        OpenSubtitleMatch(id, name, title, language, number("download_count"))
    }
}
