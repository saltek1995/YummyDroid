package me.yummydroid.app.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

// YummyAnimeApiRequestFactory
internal enum class ApiWriteMethod {
    Post,
    Put,
    Patch,
    Delete,
}
internal class YummyAnimeApiRequestFactory(initialContentLanguage: ContentLanguage) {
    @Volatile
    private var contentLanguage: ContentLanguage = initialContentLanguage

    val locale: Locale
        get() = contentLanguage.locale

    fun updateContentLanguage(language: ContentLanguage) {
        contentLanguage = language
    }

    @PublishedApi
    internal fun get(
        path: String,
        params: List<Pair<String, String>>,
        authToken: String?,
    ): Request {
        val urlBuilder = "$API_BASE_URL$path".toHttpUrl().newBuilder()
        params.forEach { (key, value) ->
            if (value.isNotBlank() || (key == "q" && value.isNotEmpty())) urlBuilder.addQueryParameter(key, value)
        }
        return baseRequest(urlBuilder.build().toString(), authToken).get().build()
    }

    @PublishedApi
    internal fun write(
        method: ApiWriteMethod,
        path: String,
        authToken: String?,
        body: () -> RequestBody? = { null },
    ): Request {
        val request = baseRequest("$API_BASE_URL$path", authToken)
        val requestBody = body()
        return when (method) {
            ApiWriteMethod.Post -> request.post(requestBody ?: EMPTY_REQUEST_BODY)
            ApiWriteMethod.Put -> request.put(requestBody ?: EMPTY_REQUEST_BODY)
            ApiWriteMethod.Patch -> request.patch(requestBody ?: EMPTY_REQUEST_BODY)
            ApiWriteMethod.Delete -> requestBody?.let(request::delete) ?: request.delete()
        }.build()
    }

    @PublishedApi
    internal inline fun <reified B> jsonBody(body: B): RequestBody {
        val element = YUMMY_ANIME_API_JSON.encodeToJsonElement(body)
        return YUMMY_ANIME_API_JSON.encodeToString(JsonElement.serializer(), element)
            .toRequestBody(JSON_MEDIA_TYPE)
    }

    private fun baseRequest(url: String, authToken: String?): Request.Builder {
        return Request.Builder()
            .url(url)
            .header("Accept", "application/json, image/avif, image/webp")
            .header("Lang", contentLanguage.apiCode)
            .header("Vary", "json")
            .header("X-Application", API_APPLICATION_ID)
            .header("User-Agent", APP_USER_AGENT)
            .apply {
                if (!authToken.isNullOrBlank()) header("Authorization", "Bearer $authToken")
            }
    }
}

val YUMMY_ANIME_API_JSON = Json {
    coerceInputValues = true
    explicitNulls = false
    ignoreUnknownKeys = true
}

const val API_BASE_URL = "https://api.yani.tv"

private const val API_APPLICATION_ID = "wawegr8j13it4rdw"

private val EMPTY_REQUEST_BODY = ByteArray(0).toRequestBody(null)

@PublishedApi
internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
// YummyAnimeApiResponseReader
internal class YummyAnimeApiResponseReader(
    @PublishedApi internal val client: OkHttpClient,
) {
    @PublishedApi
    internal val captcha = CaptchaResponses()

    @PublishedApi
    internal suspend inline fun <reified T> read(request: Request): T {
        return client.withCancellableResponse(captcha.applyTo(request)) { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throwApiError(request, response.code, body)
            YUMMY_ANIME_API_JSON.decodeFromString<ApiEnvelope<T>>(body).response
        }
    }

    suspend fun isSuccessful(request: Request, confirm: (String) -> Boolean = { true }): Boolean {
        return client.withCancellableResponse(captcha.applyTo(request)) { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throwApiError(request, response.code, body)
            confirm(body)
        }
    }

    @PublishedApi
    internal fun throwApiError(request: Request, statusCode: Int, body: String): Nothing {
        val message = body.apiErrorMessage() ?: "YummyAnime API returned HTTP $statusCode"
        if (statusCode == 420) throw CaptchaRequiredException(message, request.captchaKey())
        throw ApiHttpException(statusCode, message)
    }

    private fun String.apiErrorMessage(): String? {
        return runCatching {
            val root = YUMMY_ANIME_API_JSON.parseToJsonElement(this).jsonObject
            root["error_title"]?.jsonPrimitive?.contentOrNull
                ?: root["error"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
    }
}

class ApiHttpException(
    val statusCode: Int,
    message: String,
) : IOException(message)
// YummyAnimeApiRuntime
open class YummyAnimeApiRuntime(
    client: OkHttpClient,
    initialContentLanguage: ContentLanguage = ContentLanguage.Russian,
) {
    internal val transport = YummyAnimeApiTransport(client, initialContentLanguage)
    private val catalog = YummyAnimeCatalogApi(transport)
    private val account = YummyAnimeAccountApi(transport)
    private val community = YummyAnimeCommunityApi(transport)
    private val notifications = YummyAnimeNotificationApi(transport)

    fun updateContentLanguage(language: ContentLanguage) = transport.updateContentLanguage(language)

    fun submitCaptchaResponse(challenge: CaptchaRequiredException, response: String) =
        transport.responses.captcha.submit(challenge, response)

    fun clearCaptchaResponse() = transport.responses.captcha.clear()

    suspend fun featuredAnime(
        limit: Int,
        offset: Int,
        filters: BrowseFilters,
        authToken: String? = null,
        ids: Set<Long> = emptySet(),
    ): List<Anime> = catalog.catalogPage(null, PageWindow(offset, limit), filters, authToken, ids)

    suspend fun search(
        query: String,
        limit: Int,
        offset: Int,
        filters: BrowseFilters,
        authToken: String? = null,
        ids: Set<Long> = emptySet(),
    ): List<Anime> = catalog.catalogPage(query, PageWindow(offset, limit), filters, authToken, ids)

    suspend fun searchHistory(query: String, filters: BrowseFilters, authToken: String?, ids: Set<Long>): List<Anime> {
        // An empty ids parameter requests the entire catalog. Some mirrors also ignore the scope.
        val requested = ids.filterTo(linkedSetOf()) { it > 0L }
        if (requested.isEmpty()) return emptyList()
        return catalog.searchAll(query, filters, authToken, requested).filter { it.id in requested }
    }

    suspend fun getFilterCatalog(): FilterCatalog = catalog.getFilterCatalog()

    suspend fun getAnime(animeId: Long, token: String? = null): AnimeDetails = catalog.getAnime(animeId, token)

    suspend fun getAnimeWithVideos(
        animeId: Long,
        token: String? = null,
    ): Pair<AnimeDetails, List<VideoVariant>> = catalog.getAnimeWithVideos(animeId, token)

    suspend fun getAnimeWithVideos(
        animeAlias: String,
        token: String? = null,
    ): Pair<AnimeDetails, List<VideoVariant>> = catalog.getAnimeWithVideos(animeAlias, token)

    suspend fun getVideos(animeId: Long, token: String? = null): List<VideoVariant> =
        catalog.getVideos(animeId, token)

    suspend fun getUserListAnimeIds(userId: Long, listId: Int, token: String): Set<Long> =
        account.getUserListAnimeIds(userId, listId, token)

    suspend fun getUserFavoriteAnimeIds(userId: Long, token: String): Set<Long> =
        account.getUserFavoriteAnimeIds(userId, token)

    suspend fun getUserAnimeMarks(userId: Long, token: String): Map<Long, UserAnimeMark> =
        account.getUserAnimeMarks(userId, token)

    suspend fun login(login: String, password: String, captchaResponse: String? = null): String =
        account.login(login, password, captchaResponse)

    suspend fun refreshToken(token: String): String = account.refreshToken(token)

    suspend fun getProfile(token: String): UserProfile = account.getProfile(token)

    suspend fun getAnimeMark(animeId: Long, token: String): UserAnimeMark = account.getAnimeMark(animeId, token)

    // A transfer checks one previewed row and writes it as a single operation relative
    // to other edits from this client. Never hold the lock while waiting for user input.
    private val markWrites = Mutex()
    internal suspend fun <T> editMark(action: suspend YummyAnimeAccountApi.() -> T): T =
        markWrites.withLock { account.action() }

    suspend fun setAnimeListMark(animeId: Long, mark: UserAnimeListMark, token: String): UserAnimeMark =
        editMark { setAnimeListMark(animeId, mark, token) }

    suspend fun removeAnimeListMark(animeId: Long, token: String): UserAnimeMark =
        editMark { removeAnimeListMark(animeId, token) }

    suspend fun setFavorite(animeId: Long, isFavorite: Boolean, token: String): UserAnimeMark =
        editMark { setFavorite(animeId, isFavorite, token) }

    suspend fun getWatchHistory(token: String, limit: Int = 100, offset: Int = 0): List<PlaybackProgress> =
        account.getWatchHistory(token, limit, offset)

    suspend fun saveWatchProgress(progress: PlaybackProgress, token: String): Boolean =
        account.saveWatchProgress(progress, token)

    suspend fun deleteWatchProgress(videoIds: List<Long>, token: String): Boolean =
        account.deleteWatchProgress(videoIds, token)

    suspend fun getSchedule(): List<ScheduleAnime> = catalog.getSchedule()

    suspend fun getCollections(offset: Int = 0, limit: Int = 24): List<AnimeCollectionSummary> =
        community.getCollections(offset, limit)

    suspend fun getCollection(id: Long): AnimeCollectionSummary = community.getCollection(id)

    internal suspend fun getCollectionDto(id: Long, token: String?) = community.getCollectionDto(id, token)

    suspend fun getAnimeCollections(
        animeId: Long,
        offset: Int = 0,
        limit: Int = 12,
    ): List<AnimeCollectionSummary> = community.getAnimeCollections(animeId, offset, limit)

    suspend fun getAnimeComments(
        animeId: Long, offset: Int = 0, limit: Int = 20,
        token: String? = null, sort: CommentSort = CommentSort.New,
    ): List<AnimeComment> = community.getAnimeComments(animeId, PageWindow(offset, limit), token, sort)

    suspend fun addAnimeComment(animeId: Long, text: String, token: String): AnimeComment? =
        community.addAnimeComment(animeId, text, token)

    suspend fun getAnimeRecommendations(animeId: Long, offset: Int = 0, limit: Int = 12): List<Anime> =
        community.getAnimeRecommendations(animeId, offset, limit)

    suspend fun getAnimeRatingSummary(animeId: Long): AnimeRatingSummary =
        community.getAnimeRatingSummary(animeId)

    suspend fun setAnimeRating(animeId: Long, rating: Int, token: String): AnimeRatingSummary =
        community.setAnimeRating(animeId, rating, token)

    suspend fun deleteAnimeRating(animeId: Long, token: String): AnimeRatingSummary =
        community.deleteAnimeRating(animeId, token)

    suspend fun subscribeVideo(videoId: Long, token: String): Boolean =
        notifications.subscribeVideo(videoId, token)

    suspend fun unsubscribeVideo(videoId: Long, token: String): Boolean =
        notifications.unsubscribeVideo(videoId, token)

    suspend fun deleteVideoSubscription(animeId: Long, subscriptionId: Long, token: String): Boolean =
        notifications.deleteVideoSubscription(animeId, subscriptionId, token)

    suspend fun getVideoSubscriptions(userId: Long, token: String): List<VideoSubscription> =
        notifications.getVideoSubscriptions(userId, token)

    suspend fun getProfileNotifications(
        token: String,
        types: List<String> = emptyList(),
        subTypes: List<String> = emptyList(),
        offset: Int = 0,
        limit: Int = 50,
    ): List<SiteNotification> =
        notifications.getProfileNotificationPage(token, PageWindow(offset, limit), types, subTypes).notifications

    suspend fun getProfileNotificationPage(token: String, offset: Int, limit: Int): ProfileNotificationPage =
        notifications.getProfileNotificationPage(token, PageWindow(offset, limit), emptyList(), emptyList())

    suspend fun markProfileNotificationsRead(token: String): Boolean =
        notifications.markProfileNotificationsRead(token)

    suspend fun markProfileNotificationRead(notificationId: Long, token: String): Boolean =
        notifications.markProfileNotificationRead(notificationId, token)

    suspend fun deleteProfileNotification(notificationId: Long, token: String): Boolean =
        notifications.deleteProfileNotification(notificationId, token)
}
// YummyAnimeApiTransport
internal val defaultYummyAnimeApiClient: OkHttpClient = OkHttpClient.Builder()
    .callTimeout(30, TimeUnit.SECONDS)
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .build()

internal class YummyAnimeApiTransport(
    client: OkHttpClient,
    initialContentLanguage: ContentLanguage,
) {
    @PublishedApi
    internal val requests = YummyAnimeApiRequestFactory(initialContentLanguage)

    @PublishedApi
    internal val responses = YummyAnimeApiResponseReader(client)

    val locale
        get() = requests.locale

    fun updateContentLanguage(language: ContentLanguage) = requests.updateContentLanguage(language)

    suspend inline fun <reified T> get(
        path: String,
        params: List<Pair<String, String>> = emptyList(),
        authToken: String? = null,
    ): T = read { requests.get(path, params, authToken) }

    suspend inline fun <reified T, reified B> post(
        path: String,
        body: B,
        authToken: String? = null,
    ): T = read {
        requests.write(ApiWriteMethod.Post, path, authToken) { requests.jsonBody(body) }
    }

    suspend fun postEmptySuccess(
        path: String, authToken: String, confirm: (String) -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val request = requests.write(ApiWriteMethod.Post, path, authToken)
        responses.isSuccessful(request, confirm)
    }

    suspend inline fun <reified T, reified B> put(
        path: String,
        body: B,
        authToken: String? = null,
    ): T = read {
        requests.write(ApiWriteMethod.Put, path, authToken) { requests.jsonBody(body) }
    }

    suspend inline fun <reified T, reified B> patch(path: String, body: B, authToken: String): T = read {
        requests.write(ApiWriteMethod.Patch, path, authToken) { requests.jsonBody(body) }
    }

    suspend inline fun <reified T> putEmpty(
        path: String,
        authToken: String? = null,
    ): T = read {
        requests.write(ApiWriteMethod.Put, path, authToken)
    }

    suspend fun putEmptySuccess(path: String, authToken: String? = null): Boolean = success {
        requests.write(ApiWriteMethod.Put, path, authToken)
    }

    suspend inline fun <reified T> delete(path: String, authToken: String? = null): T = read {
        requests.write(ApiWriteMethod.Delete, path, authToken)
    }

    suspend fun deleteSuccess(path: String, authToken: String? = null): Boolean = success {
        requests.write(ApiWriteMethod.Delete, path, authToken)
    }

    suspend inline fun <reified B> deleteSuccess(
        path: String,
        body: B,
        authToken: String? = null,
    ): Boolean = success {
        requests.write(ApiWriteMethod.Delete, path, authToken) { requests.jsonBody(body) }
    }

    @PublishedApi
    internal suspend inline fun <reified T> read(crossinline request: () -> Request): T {
        return withContext(Dispatchers.IO) { responses.read(request()) }
    }

    @PublishedApi
    internal suspend fun success(request: () -> Request): Boolean {
        return withContext(Dispatchers.IO) { responses.isSuccessful(request()) }
    }
}

data class HttpResponseSnapshot(
    val code: Int,
    val message: String,
    val headers: Map<String, String>,
    val mimeType: String?,
    val encoding: String,
    val body: ByteArray,
) {
    val isSuccessful: Boolean
        get() = code in 200..299

    fun bodyString(): String = body.toString(Charset.forName(encoding))


}

suspend fun OkHttpClient.readResponseSnapshot(
    url: String,
    headers: Map<String, String>,
): HttpResponseSnapshot {
    val request = Request.Builder()
        .url(url)
        .headers(headers.toOkHttpHeaders())
        .build()

    return withCancellableResponse(request) { response ->
        val responseBody = response.body
        val contentType = responseBody.contentType()
        HttpResponseSnapshot(
            code = response.code,
            message = response.message.ifBlank { "HTTP ${response.code}" },
            headers = response.headers.names().associateWith { name ->
                response.headers.values(name).joinToString(", ")
            },
            mimeType = contentType?.let { type -> "${type.type}/${type.subtype}" },
            encoding = contentType?.charset(StandardCharsets.UTF_8)?.name() ?: StandardCharsets.UTF_8.name(),
            body = responseBody.bytes(),
        )
    }
}

suspend fun OkHttpClient.awaitRequiredResponseBody(
    url: String,
    headers: Map<String, String>,
    errorMessage: (Int) -> String,
): String {
    val request = Request.Builder()
        .url(url)
        .headers(headers.toOkHttpHeaders())
        .build()
    return awaitRequiredResponseBody(request, errorMessage)
}

suspend fun OkHttpClient.awaitRequiredResponseBody(
    request: Request,
    errorMessage: (Int) -> String,
): String {
    return withCancellableResponse(request) { response ->
        val body = response.body.string()
        if (!response.isSuccessful || body.isBlank()) {
            throw IOException(errorMessage(response.code))
        }
        body
    }
}

abstract class HttpRequestPolicy : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<HttpRequestPolicy>
    abstract fun beforeRequest()
    abstract fun onResponse(statusCode: Int)
    open fun onResponse(statusCode: Int, headers: Map<String, List<String>>) = onResponse(statusCode)
}

/** Reads and closes a response on IO; cancellation closes the call and waits for the reader to exit. */
suspend fun <T> OkHttpClient.withCancellableResponse(
    request: Request,
    read: suspend (Response) -> T,
): T = withContext(Dispatchers.IO) {
    coroutineScope {
        val policy = coroutineContext[HttpRequestPolicy]
        if (policy is DownloadSourceRequestPolicy) AllohaDownloadPacer.shared.beforeRequest(request)
        // Another task may have received a refusal while this one waited for a slot.
        policy?.beforeRequest()
        val call = newCall(request)
        val finished = CompletableDeferred<Unit>()
        // Unconfined cancellation closes the socket even while this IO thread is blocked in read().
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                finished.await()
            } finally {
                if (!finished.isCompleted) call.cancel()
            }
        }
        try {
            ensureActive()
            call.execute().use { response ->
                policy?.onResponse(response.code, response.headers.toMultimap())
                read(response)
            }
        } catch (failure: Exception) {
            ensureActive()
            throw failure
        } finally {
            finished.complete(Unit)
        }
    }
}
