package me.yummydroid.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// ApiErrors
class CommittedMutationRefreshException(cause: Throwable) : IOException(cause.message, cause)

private suspend fun <T> refreshCommittedMutation(refresh: suspend () -> T): T = try {
    refresh()
} catch (failure: Throwable) {
    throw CommittedMutationRefreshException(failure)
}

fun Throwable.isUnauthorizedApiError(): Boolean {
    return this is ApiHttpException && statusCode in UNAUTHORIZED_STATUS_CODES
}

private val UNAUTHORIZED_STATUS_CODES = setOf(401, 403)
// AppUpdateInfo
data class AppUpdateInfo(
    val version: String,
    val title: String,
    val body: String,
    val pageUrl: String,
    val apkUrl: String,
    val publishedAt: String,
    val prerelease: Boolean = false,
    val apkSize: Long? = null,
    val apkSha256: String? = null,
) {
    val normalizedVersion: String
        get() = version.trim().removePrefix("v")
}
// GitHubUpdateChecker
enum class UpdatePackage { AndroidApk, WindowsX64 }

class UpdatePackageUnavailableException : IOException("No package for this platform in the stable release")

class GitHubUpdateChecker(
    private val owner: String = UPDATE_OWNER,
    private val repo: String = UPDATE_REPOSITORY,
    private val client: OkHttpClient = defaultClient,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    suspend fun latestRelease(target: UpdatePackage = UpdatePackage.AndroidApk): AppUpdateInfo = withContext(Dispatchers.IO) {
        // Consult the release list only if fetching or decoding the latest release fails.
        val releases = try {
            fetchReleases(fromList = false, target)
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            fetchReleases(fromList = true, target)
        }
        val stable = releases.filterNot { it.draft || it.prerelease || it.tagName != it.tagName.trim() }
            .mapNotNull { release -> release.tagName.updateVersion()?.let { it to release } }
        val latest = stable.mapNotNull { (version, release) ->
            val info = release.toUpdateInfo(owner, repo, target) ?: return@mapNotNull null
            version to info
        }.maxByOrNull { it.first }?.second
        if (latest != null) return@withContext latest
        if (target == UpdatePackage.WindowsX64 && stable.isNotEmpty() && stable.none { (_, release) ->
                release.assets.any { isWindowsUpdateName(release.tagName, it.name) }
            }) throw UpdatePackageUnavailableException()
        throw IOException("No compatible app release")
    }

    private suspend fun fetchReleases(fromList: Boolean, target: UpdatePackage): List<GitHubReleaseDto> {
        val endpoint = if (fromList) "releases?per_page=100" else "releases/latest"
        val request = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/$endpoint")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", if (target == UpdatePackage.AndroidApk) "YummyDroid Android" else "YummyDroid Windows")
            .build()

        return client.withCancellableResponse(request) { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub releases are unavailable: HTTP ${response.code}")
            }
            val body = response.body.string()
            try {
                if (fromList) json.decodeFromString<List<GitHubReleaseDto>>(body)
                else listOf(json.decodeFromString<GitHubReleaseDto>(body))
            } catch (failure: kotlinx.serialization.SerializationException) {
                throw IOException("Invalid GitHub releases response", failure)
            }
        }
    }

    private companion object {
        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val name: String = "",
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    val assets: List<GitHubReleaseAssetDto> = emptyList(),
)

@Serializable
private data class GitHubReleaseAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long? = null,
    val digest: String? = null,
)

private fun GitHubReleaseDto.toUpdateInfo(owner: String, repo: String, target: UpdatePackage): AppUpdateInfo? {
    val packageAsset = assets.firstOrNull { asset ->
        when (target) {
            UpdatePackage.AndroidApk -> asset.name == updateAssetName(tagName) &&
                asset.browserDownloadUrl == updateAssetUrl(tagName, owner, repo) &&
                (asset.size == null || asset.size > 0) &&
                (asset.digest == null || githubSha256.matches(asset.digest))
            UpdatePackage.WindowsX64 -> owner == UPDATE_OWNER && repo == UPDATE_REPOSITORY &&
                asset.name == asset.browserDownloadUrl.substringAfterLast('/') &&
                isProjectWindowsUpdateAsset(tagName, asset.browserDownloadUrl) &&
                asset.size != null && asset.size > 0 &&
                asset.digest != null && githubSha256.matches(asset.digest)
        }
    } ?: return null
    return AppUpdateInfo(
        version = tagName.ifBlank { name },
        title = name.ifBlank { tagName },
        body = body,
        pageUrl = htmlUrl,
        apkUrl = packageAsset.browserDownloadUrl,
        publishedAt = publishedAt,
        apkSize = packageAsset.size,
        apkSha256 = packageAsset.digest?.substringAfter(':')?.lowercase(),
    )
}
// YummyAnimeAccountApi
internal class YummyAnimeAccountApi(
    private val transport: YummyAnimeApiTransport,
) {
    suspend fun getUserAnimeMarks(userId: Long, token: String): Map<Long, UserAnimeMark> {
        val records = transport.get<List<UserListAnimeDto>>(
            path = "/users/$userId/lists",
            authToken = token,
        )
        return buildMap {
            for (record in records) {
                if (record.animeId <= 0) continue
                val list = record.user?.list ?: continue
                val previous = get(record.animeId)
                val mark = UserAnimeMark(
                    list = UserAnimeListMark.fromId(list.list?.id) ?: previous?.list,
                    isFavorite = list.isFavorite || previous?.isFavorite == true,
                )
                if (mark.list != null || mark.isFavorite) put(record.animeId, mark)
            }
        }
    }

    suspend fun getUserListAnimeIds(userId: Long, listId: Int, token: String): Set<Long> {
        return transport.get<List<UserListAnimeDto>>(
            path = "/users/$userId/lists/$listId",
            authToken = token,
        ).positiveAnimeIds()
    }

    suspend fun getUserFavoriteAnimeIds(userId: Long, token: String): Set<Long> {
        return transport.get<List<UserListAnimeDto>>(
            path = "/users/$userId/lists",
            authToken = token,
        ).filter { it.user?.list?.isFavorite == true }
            .positiveAnimeIds()
    }

    suspend fun login(login: String, password: String, captchaResponse: String?): String {
        val response = transport.post<LoginResponseDto, LoginRequestDto>(
            path = "/profile/login",
            body = LoginRequestDto(
                login = login,
                password = password,
                needJson = true,
                recaptchaResponse = captchaResponse,
            ),
        )
        if (!response.success || response.token.isBlank()) throw IOException("Could not sign in")
        return response.token
    }

    suspend fun refreshToken(token: String): String {
        return transport.get<TokenResponseDto>(
            path = "/profile/token",
            authToken = token,
        ).token.takeIf { it.isNotBlank() }
            ?: throw IOException("Could not refresh token")
    }

    suspend fun getProfile(token: String): UserProfile {
        return transport.get<ProfileDto>(path = "/profile", authToken = token).toUserProfile()
    }

    suspend fun getAnimeMark(animeId: Long, token: String): UserAnimeMark {
        return transport.get<UserAnimeMarkDto>(
            path = "/anime/$animeId/list",
            authToken = token,
        ).toUserAnimeMark()
    }

    suspend fun setAnimeListMark(animeId: Long, mark: UserAnimeListMark, token: String): UserAnimeMark {
        transport.put<JsonElement, SetAnimeListRequestDto>(
            path = "/anime/$animeId/list",
            body = SetAnimeListRequestDto(
                list = mark.id,
                date = System.currentTimeMillis() / 1000L,
            ),
            authToken = token,
        )
        return refreshCommittedMutation { getAnimeMark(animeId, token) }
    }

    suspend fun removeAnimeListMark(animeId: Long, token: String): UserAnimeMark {
        transport.delete<JsonElement>(path = "/anime/$animeId/list", authToken = token)
        return refreshCommittedMutation { getAnimeMark(animeId, token) }
    }

    suspend fun setFavorite(animeId: Long, isFavorite: Boolean, token: String): UserAnimeMark {
        if (isFavorite) {
            transport.put<JsonElement, FavoriteRequestDto>(
                path = "/anime/$animeId/list/fav",
                body = FavoriteRequestDto(date = System.currentTimeMillis() / 1000L),
                authToken = token,
            )
        } else {
            transport.delete<JsonElement>(path = "/anime/$animeId/list/fav", authToken = token)
        }
        return refreshCommittedMutation { getAnimeMark(animeId, token) }
    }

    suspend fun getWatchHistory(token: String, limit: Int, offset: Int): List<PlaybackProgress> {
        return transport.get<List<WatchHistoryDto>>(
            path = "/video/watch-history",
            params = listOf(
                "limit" to limit.coerceIn(0, 100).toString(),
                "offset" to offset.coerceIn(0, 100_000).toString(),
            ),
            authToken = token,
        ).map {
            // Silently dropping a malformed row would authorize replacing the cache with a partial snapshot.
            it.toPlaybackProgress() ?: throw IOException("Invalid watch history page")
        }
    }

    suspend fun saveWatchProgress(progress: PlaybackProgress, token: String): Boolean {
        if (progress.videoId <= 0L) return false
        val positionSeconds = progress.positionMs.toWholeSeconds()
        return transport.put(
            path = "/video/${progress.videoId}",
            body = SetVideoWatchRequestDto(
                time = positionSeconds,
                duration = progress.durationMs.toWholeSeconds(),
                date = (progress.updatedAtMs / 1000L).coerceAtLeast(0L),
                times = listOf(positionSeconds).filter { it > 0 },
            ),
            authToken = token,
        )
    }

    suspend fun deleteWatchProgress(videoIds: List<Long>, token: String): Boolean {
        val normalizedIds = videoIds.filter { it > 0L }.distinct()
        if (normalizedIds.isEmpty()) return true
        return transport.deleteSuccess(
            path = "/video",
            body = DeleteVideoWatchRequestDto(videoIds = normalizedIds),
            authToken = token,
        )
    }

    private fun List<UserListAnimeDto>.positiveAnimeIds(): Set<Long> {
        return mapNotNull { it.animeId.takeIf { animeId -> animeId > 0 } }.toSet()
    }
}
// YummyAnimeApi
class YummyAnimeApi(
    client: OkHttpClient = defaultYummyAnimeApiClient,
    initialContentLanguage: ContentLanguage = ContentLanguage.Russian,
) : YummyAnimeApiRuntime(client, initialContentLanguage)

// YummyAnimeCatalogApi
internal class YummyAnimeCatalogApi(
    private val transport: YummyAnimeApiTransport,
) {
    suspend fun featuredAnime(
        limit: Int,
        offset: Int,
        filters: BrowseFilters,
        authToken: String?,
        ids: Set<Long>,
    ): List<Anime> {
        return loadAnime(
            filters.toAnimeQueryParams(
                query = null,
                limit = limit,
                offset = offset,
                ids = ids,
            ),
            authToken,
        )
    }

    suspend fun search(
        query: String,
        limit: Int,
        offset: Int,
        filters: BrowseFilters,
        authToken: String?,
        ids: Set<Long>,
    ): List<Anime> {
        return loadAnime(
            filters.toAnimeQueryParams(
                query = query,
                limit = limit,
                offset = offset,
                ids = ids,
            ),
            authToken,
        )
    }

    suspend fun searchAll(query: String, filters: BrowseFilters, authToken: String?, ids: Set<Long>): List<Anime> {
        // History needs every matching ID. Independent random server pages can
        // omit matches, so fetch that one mode deterministically and shuffle once.
        val sourceFilters = if (filters.sort == AnimeSort.Random) filters.copy(sort = AnimeSort.Id, sortForward = false) else filters
        val results = linkedMapOf<Long, AnimeDto>()
        var offset = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = transport.get<List<AnimeDto>>(
                path = "/anime",
                params = sourceFilters.toAnimeQueryParams(query, 100, offset, ids),
                authToken = authToken,
            )
            val previousSize = results.size
            page.forEach { results[it.animeId] = it }
            if (page.size < 100) break
            offset += page.size
            check(results.size > previousSize && offset <= 20_000) { "Search pagination did not complete" }
        }
        currentCoroutineContext().ensureActive()
        val animes = results.values.map { it.toAnime() }
        return if (filters.sort == AnimeSort.Random) animes.shuffled() else animes
    }

    suspend fun getFilterCatalog(): FilterCatalog {
        return transport.get<CatalogDto>(path = "/anime/catalog")
            .toFilterCatalog(transport.locale)
    }

    suspend fun getAnime(animeId: Long, token: String?): AnimeDetails {
        return transport.get<AnimeDto>(path = "/anime/$animeId", authToken = token)
            .toDetails(transport.locale)
    }

    suspend fun getAnimeWithVideos(
        animeId: Long,
        token: String?,
    ): Pair<AnimeDetails, List<VideoVariant>> {
        return getAnimeWithVideos(animeId.toString(), token)
    }

    suspend fun getAnimeWithVideos(
        animeAlias: String,
        token: String?,
    ): Pair<AnimeDetails, List<VideoVariant>> {
        val anime = loadAnimeWithVideos(animeAlias, token)
        return anime.toDetails(transport.locale) to anime.videosWithSubscriptions(token)
    }

    suspend fun getVideos(animeId: Long, token: String?): List<VideoVariant> {
        return loadAnimeWithVideos(animeId.toString(), token)
            .videosWithSubscriptions(token)
    }

    private suspend fun AnimeDto.videosWithSubscriptions(token: String?): List<VideoVariant> {
        val variants = toVideoVariants()
        if (token.isNullOrBlank() || animeId <= 0 || variants.isEmpty() ||
            user?.list?.isSubscribed != true || variants.any { it.subscribed }
        ) return variants

        // Some responses only flag the title. Resolve its voices once, never once per episode.
        val subscriptions = try {
            val entries = transport.get<List<SubscriptionDataDto>>(
                path = "/anime/$animeId/subscriptions",
                authToken = token,
            )
            SubscriptionDto(animeId = animeId, subs = entries).toVideoSubscriptions()
        } catch (failure: Exception) {
            failure.throwIfCancellation()
            if (failure.isUnauthorizedApiError() || failure is CaptchaRequiredException) throw failure
            // A failed optional lookup must not block opening the title.
            return variants
        }
        val active = mutableMapOf<Pair<String, String>, Boolean>()
        return variants.map { video ->
            val subscribed = active.getOrPut(video.subscriptionSourceKey) { subscriptions.any { it.matchesVideo(video) } }
            if (subscribed) video.copy(subscribed = true) else video
        }
    }

    suspend fun getSchedule(): List<ScheduleAnime> {
        return transport.get<List<ScheduleAnimeDto>>(path = "/anime/schedule")
            .mapNotNull { it.toScheduleAnime() }
    }

    private suspend fun loadAnime(params: List<Pair<String, String>>, authToken: String?): List<Anime> {
        return transport.get<List<AnimeDto>>(
            path = "/anime",
            params = params,
            authToken = authToken,
        ).map { it.toAnime() }
    }

    private suspend fun loadAnimeWithVideos(animeReference: String, token: String?): AnimeDto {
        return transport.get(
            path = "/anime/$animeReference",
            params = listOf("need_videos" to "true"),
            authToken = token,
        )
    }
}
// YummyAnimeCommunityApi
internal class YummyAnimeCommunityApi(
    private val transport: YummyAnimeApiTransport,
) {
    suspend fun getCollections(offset: Int, limit: Int): List<AnimeCollectionSummary> {
        return loadCollections(
            path = "/collection",
            offset = offset,
            limit = limit,
        )
    }

    suspend fun getCollection(id: Long): AnimeCollectionSummary =
        getCollectionDto(id, null).toAnimeCollectionSummary()

    suspend fun getCollectionDto(id: Long, token: String?): CollectionDto {
        val pageSize = 100
        suspend fun page(offset: Int) = transport.get<CollectionDto>(
            path = "/collection/$id",
            authToken = token,
            params = listOf("limit" to pageSize.toString(), "offset" to offset.toString()),
        )
        val first = page(0)
        check(first.id == id && (token != null || first.isPublic != false))
        val firstEntries = first.animes ?: return first.copy(entriesComplete = false)
        val items = firstEntries.associateByTo(linkedMapOf(), AnimeDto::animeId)
        val total = first.count?.takeIf { it >= 0 }
        var offset = firstEntries.size
        var received = firstEntries.size
        var complete = true
        var conflictingTotals = false
        while (received > 0 && (if (total != null && total > 0) items.size < total else received >= pageSize)) {
            currentCoroutineContext().ensureActive()
            val next = page(offset)
            check(next.id == id && (next.owner == null || next.owner.id == first.owner?.id))
            check(next.isPublic != false || first.isPublic == false)
            if (next.count != null && next.count != total) conflictingTotals = true
            val entries = next.animes
            if (entries == null) {
                complete = false
                break
            }
            received = entries.size
            if (received == 0) break
            val before = items.size
            entries.associateByTo(items, AnimeDto::animeId)
            if (items.size == before) {
                // A server ignoring offset can repeat a full page even when it omits the total.
                complete = false
                break
            }
            offset += received
        }
        val entriesComplete = complete && !conflictingTotals && (total == null || total == items.size)
        return first.copy(
            animes = items.values.toList(),
            count = if (entriesComplete) items.size else total.takeUnless { conflictingTotals },
            entriesComplete = entriesComplete,
        )
    }

    suspend fun getAnimeCollections(animeId: Long, offset: Int, limit: Int): List<AnimeCollectionSummary> {
        return loadCollections(
            path = "/anime/$animeId/collections",
            offset = offset,
            limit = limit,
        )
    }

    suspend fun getAnimeComments(
        animeId: Long, offset: Int, limit: Int, token: String?, sort: CommentSort,
    ): List<AnimeComment> {
        return transport.get<CommentsResponseDto>(
            path = "/comments/anime/$animeId",
            authToken = token,
            params = listOf(
                "limit" to limit.coerceIn(1, 50).toString(),
                "skip" to offset.coerceAtLeast(0).toString(),
                "sort" to sort.value,
            ),
        ).comments.map { it.toAnimeComment() }
    }

    suspend fun addAnimeComment(animeId: Long, text: String, token: String): AnimeComment? {
        val trimmedText = text.trim()
        require(animeId > 0 && trimmedText.isNotBlank() && token.isNotBlank())
        val response = transport.post<JsonElement, CommentRequestDto>(
            path = "/comments/anime/$animeId",
            body = CommentRequestDto(text = trimmedText),
            authToken = token,
        )
        if (response == JsonPrimitive(true)) return null
        val fields = checkNotNull(response as? JsonObject)
        val success = fields["success"]
        check(success == null || success == JsonPrimitive(true))
        // A bare acknowledgement needs a refresh. Never treat a malformed row as an acknowledgement.
        if (success != null && fields.keys.none { it in setOf("comment", "id", "text", "body") }) return null
        return checkNotNull(fields.toAnimeCommentOrNull())
    }

    suspend fun getAnimeRecommendations(animeId: Long, offset: Int, limit: Int): List<Anime> {
        return transport.get<List<AnimeDto>>(
            path = "/anime/$animeId/recommendations",
            params = listOf(
                "limit" to limit.coerceIn(1, 100).toString(),
                "offset" to offset.coerceAtLeast(0).toString(),
                "from_ai" to "true",
            ),
        ).map { it.toAnime() }
    }

    suspend fun getAnimeRatingSummary(animeId: Long): AnimeRatingSummary {
        val buckets = transport.get<List<RatingBucketDto>>(path = "/anime/$animeId/rates")
            .mapNotNull { it.toAnimeRatingBucket() }
        return AnimeRatingSummary(buckets = buckets)
    }

    suspend fun setAnimeRating(animeId: Long, rating: Int, token: String): AnimeRatingSummary {
        transport.put<JsonElement, RateRequestDto>(
            path = "/anime/$animeId/rate",
            body = RateRequestDto(rate = rating.coerceIn(1, 10)),
            authToken = token,
        )
        return refreshCommittedMutation { getAnimeRatingSummary(animeId) }
    }

    suspend fun deleteAnimeRating(animeId: Long, token: String): AnimeRatingSummary {
        transport.delete<JsonElement>(path = "/anime/$animeId/rate", authToken = token)
        return refreshCommittedMutation { getAnimeRatingSummary(animeId) }
    }

    private suspend fun loadCollections(
        path: String,
        offset: Int,
        limit: Int,
    ): List<AnimeCollectionSummary> {
        return transport.get<List<CollectionDto>>(
            path = path,
            params = listOf(
                "limit" to limit.coerceIn(1, 100).toString(),
                "offset" to offset.coerceAtLeast(0).toString(),
            ),
        ).map { it.toAnimeCollectionSummary() }
    }
}
// YummyAnimeNotificationApi
internal class YummyAnimeNotificationApi(
    private val transport: YummyAnimeApiTransport,
) {
    suspend fun subscribeVideo(videoId: Long, token: String): Boolean {
        return transport.putEmpty<JsonElement>(
            path = "/video/$videoId/subscribe",
            authToken = token,
        ).confirmsSubscription(expected = true)
    }

    suspend fun unsubscribeVideo(videoId: Long, token: String): Boolean {
        return transport.delete<JsonElement>(
            path = "/video/$videoId/subscribe",
            authToken = token,
        ).confirmsSubscription(expected = false)
    }

    // Current responses report the resulting state. Legacy booleans reported success.
    private fun JsonElement.confirmsSubscription(expected: Boolean): Boolean {
        val flag = if (this is JsonObject) this["subscribed"] else this
        if (flag !is JsonPrimitive || flag.isString) return false
        val value = flag.booleanOrNull ?: return false
        return if (this is JsonObject) value == expected else value
    }

    suspend fun deleteVideoSubscription(animeId: Long, subscriptionId: Long, token: String): Boolean {
        require(animeId > 0 && subscriptionId > 0)
        return transport.delete<DeletedSubscriptionDto>(
            path = "/anime/$animeId/subscriptions/$subscriptionId",
            authToken = token,
        ).deleted == 1
    }

    suspend fun getVideoSubscriptions(userId: Long, token: String): List<VideoSubscription> {
        return transport.get<List<SubscriptionDto>>(
            path = "/users/$userId/lists/6",
            authToken = token,
        ).flatMap { item ->
            if (item.sub == null && item.subs == null) {
                throw kotlinx.serialization.SerializationException("Missing subscription data")
            }
            item.toVideoSubscriptions()
        }
    }

    suspend fun getProfileNotifications(
        token: String,
        types: List<String>,
        subTypes: List<String>,
        offset: Int,
        limit: Int,
    ): List<SiteNotification> = getProfileNotificationPage(token, types, subTypes, offset, limit).notifications

    suspend fun getProfileNotificationPage(
        token: String,
        types: List<String>,
        subTypes: List<String>,
        offset: Int,
        limit: Int,
    ): ProfileNotificationPage {
        val rows = transport.get<List<NotificationDto>>(
            path = "/profile/notifications",
            params = notificationParams(types, subTypes, offset, limit),
            authToken = token,
        )
        return ProfileNotificationPage(rows.mapNotNull { it.toSiteNotification() }, rows.size)
    }

    suspend fun markProfileNotificationsRead(token: String): Boolean {
        return transport.postEmptySuccess(
            path = "/profile/notifications/read",
            authToken = token,
            confirm = ::confirmsRead,
        )
    }

    suspend fun markProfileNotificationRead(notificationId: Long, token: String): Boolean {
        if (notificationId <= 0L) return false
        return transport.postEmptySuccess(
            path = "/profile/notifications/$notificationId/read",
            authToken = token,
            confirm = ::confirmsRead,
        )
    }

    private fun confirmsRead(body: String): Boolean {
        // These endpoints can return an empty 2xx, or explicitly acknowledge or reject a read.
        if (body.isBlank()) return true
        val json = YUMMY_ANIME_API_JSON.parseToJsonElement(body)
        val flag = if (json is JsonObject) json["response"] else json
        return flag == JsonPrimitive(true)
    }

    suspend fun deleteProfileNotification(notificationId: Long, token: String): Boolean {
        if (notificationId <= 0L) return false
        return transport.delete<Boolean>(
            path = "/profile/notifications/$notificationId",
            authToken = token,
        )
    }

    private fun notificationParams(
        types: List<String>,
        subTypes: List<String>,
        offset: Int,
        limit: Int,
    ): List<Pair<String, String>> = buildList {
        types.forEach { add("type" to it) }
        subTypes.forEach { add("sub_type" to it) }
        add("offset" to offset.coerceAtLeast(0).toString())
        add("limit" to limit.coerceIn(1, 100).toString())
    }
}
