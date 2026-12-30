package me.yummydroid.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

fun Context.hasInternetConnection(): Boolean {
    val connectivity = getSystemService(ConnectivityManager::class.java) ?: return false
    val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

// A response may only populate the language/account/cache generation that issued it.
private class RepositoryContentRequest(
    private val repository: YummyAnimeRepository,
    val language: ContentLanguage,
    val revision: Long,
    private val session: ClientAuthSession?,
    val cacheGeneration: Long?,
) {
    val token: String? get() = session?.token
    val userId: Long? get() = session?.profile?.id

    fun publish(action: () -> Unit) = synchronized(repository.contentContextLock) {
        if (repository.contentRevision != revision) return@synchronized
        val publish = {
            val cache = repository.contentCache
            if (cache != null && cacheGeneration != null) cache.publishIfCurrent(cacheGeneration, action) else action()
        }
        val auth = repository.authStorage
        if (auth == null) publish() else auth.withSession(session, publish)
        Unit
    }
}

private fun YummyAnimeRepository.contentRequest(): RepositoryContentRequest = synchronized(contentContextLock) {
    RepositoryContentRequest(this, contentLanguage, contentRevision, authStorage?.readSession(), contentCache?.generation())
}

// RepositoryAccountData
internal fun YummyAnimeRepository.rejectSession(
    session: ClientAuthSession,
    rejected: RejectedSession,
    onRejected: (RejectedSession) -> Unit,
) {
    val storage = authStorage ?: return
    synchronized(contentContextLock) {
        val removed = storage.withSession(session) {
            storage.clear()
            onRejected(rejected)
        }
        if (removed) invalidateAccountContent()
    }
}

// Check the existing credential without rotating it or overwriting local profile counters.
private suspend fun YummyAnimeRepository.repositoryVerifyProfileSession(
    expectedProfileId: Long,
    onRejected: (RejectedSession) -> Unit,
) = withContext(Dispatchers.IO) {
    val session = authStorage?.readSession() ?: return@withContext
    if (session.profile.id != expectedProfileId) return@withContext
    api.recheckClientSession(session.token, expectedProfileId, connected = isNetworkAvailable) { rejected, _ ->
        rejectSession(session, rejected, onRejected)
    }
}

internal suspend fun YummyAnimeRepository.repositoryRestoreProfile(onRejected: (RejectedSession) -> Unit): UserProfile? =
    withContext(Dispatchers.IO) {
        val storage = authStorage ?: return@withContext null
        val token = storage.readToken() ?: run {
            storage.clearIfToken(null)
            return@withContext storage.readProfile()
        }
        val cachedProfile = storage.readProfile()
        if (cachedProfile == null && !isNetworkAvailable()) return@withContext null
        val restored = api.resolveClientSession(
            token, cachedProfile?.id, cachedProfile, connected = isNetworkAvailable, commitRotation = storage::refreshToken,
        ) ?: return@withContext storage.readProfile()
        restored.finish(
            reject = { result, rejected ->
                if (storage.clearIfToken(restored.token)) {
                    rejected?.let(onRejected)
                    throw result.failure
                }
                storage.readProfile()
            },
            unavailable = { failure ->
                if (storage.readToken() == restored.token) throw failure
                storage.readProfile()
            },
        ) { profile, verified ->
            val current = if (verified) storage.refreshProfile(restored.token, profile)
                else storage.readToken() == restored.token
            if (current) profile else storage.readProfile()
        }
    }

internal suspend fun YummyAnimeRepository.repositorySignIn(
    beforeCommit: () -> Unit,
    savedAccounts: SavedAccounts? = null,
    remember: Boolean = false,
    authenticate: suspend () -> ClientAuthSession,
): UserProfile = withContext(Dispatchers.IO) {
    if (!isNetworkAvailable()) throw SignInOfflineException()
    val storage = authStorage
    if (remember && (storage == null || savedAccounts == null)) throw IOException("Account storage is unavailable.")
    val previous = storage?.readSession()
    val session = authenticate()
    val loginJob = currentCoroutineContext()
    loginJob.ensureActive()
    synchronized(contentContextLock) {
        val saved = storage?.withSession(previous) {
            val commit = {
                loginJob.ensureActive()
                beforeCommit()
            }
            if (savedAccounts != null) savedAccounts.completeLogin(storage, session, remember, commit)
            else storage.saveSession(session.token, session.profile, temporaryLogin = true, beforeCommit = commit)
        }
        if (saved == false) throw IOException("Account session changed. Please retry.")
        invalidateAccountContent()
    }
    session.profile
}

internal suspend fun YummyAnimeRepository.repositoryGetAnimeMark(
    animeId: Long,
): UserAnimeMark? = withContext(Dispatchers.IO) {
    val token = authStorage?.readToken() ?: return@withContext null
    api.getAnimeMark(animeId, token)
}

internal suspend fun YummyAnimeRepository.repositoryGetUserAnimeMarks(
    userId: Long,
): Map<Long, UserAnimeMark> = withContext(Dispatchers.IO) {
    val session = authStorage?.readSession() ?: throw IOException("Account session changed. Please retry.")
    if (session.profile.id != userId) throw IOException("Account session changed. Please retry.")
    val marks = api.accountMarks(userId, session.token)
    currentCoroutineContext().ensureActive()
    if (authStorage.withSession(session) {} != true) throw IOException("Account session changed. Please retry.")
    marks
}

// RepositoryAnimeDetailsData
class OfflineTitleUnavailableException : IOException("Anime is not saved on this device")

private suspend fun YummyAnimeRepository.repositoryGetAnimeWithVideos(
    cachedAnimeId: Long?,
    deferOfflineCache: Boolean,
    fetch: suspend (String?) -> Pair<AnimeDetails, List<VideoVariant>>,
): RepositoryContent<Pair<AnimeDetails, List<VideoVariant>>> = withContext(Dispatchers.IO) {
    val request = contentRequest()
    if (!isNetworkAvailable()) {
        return@withContext getOfflineAnimeWithVideos(cachedAnimeId ?: 0L)
    }
    // Validate registered files, but leave directory cleanup to offline maintenance.
    var offline = cachedAnimeId?.let { offlineStorage?.read(it, cleanup = false) }
    if (cachedAnimeId != null) {
        contentCache?.readAnimeWithVideos(
            language = request.language,
            userId = request.userId,
            animeId = cachedAnimeId,
        )?.let { cached ->
            return@withContext RepositoryContent(cached.details to applyCachedSourceQualities(
                cached.videos.withOfflineDownloads(offline?.videos.orEmpty()),
            ))
        }
    }

    try {
        val (details, videos) = fetch(request.token)
        if (cachedAnimeId != details.id) offline = offlineStorage?.read(details.id, cleanup = false)
        val mergedVideos = applyCachedSourceQualities(
            videos.withOfflineDownloads(offline?.videos.orEmpty()),
        )
        request.publish {
            request.userId?.let { subscriptionState?.rememberVideos(it, videos) }
            contentCache?.saveAnimeWithVideos(
                language = request.language,
                userId = request.userId,
                animeId = details.id,
                value = CachedAnimeWithVideos(
                    details = details,
                    videos = mergedVideos.map { it.withoutOfflinePlayback() },
                ),
            )
            if (!deferOfflineCache) offlineStorage?.saveAnime(details, mergedVideos)
        }
        RepositoryContent(
            details to mergedVideos,
            cacheAfterLoad = if (deferOfflineCache) {
                { request.publish { offlineStorage?.saveAnime(details, mergedVideos) } }
            } else null,
        )
    } catch (throwable: Throwable) {
        throwable.throwIfCancellation()
        if (!throwable.isOfflineTransportFailure()) throw throwable
        offline?.let {
            RepositoryContent(it.details to overlayOfflineSubscriptions(it.videos), offlineFallback = true)
        } ?: throw throwable
    }
}

internal suspend fun YummyAnimeRepository.repositoryGetAnime(
    animeId: Long,
): AnimeDetails = withContext(Dispatchers.IO) {
    val request = contentRequest()
    contentCache?.readAnimeWithVideos(
        language = request.language,
        userId = request.userId,
        animeId = animeId,
    )?.details?.let { return@withContext it }

    try {
        api.getAnime(animeId, request.token)
    } catch (throwable: Throwable) {
        throwable.throwIfCancellation()
        offlineStorage?.read(animeId)?.details ?: throw throwable
    }
}

internal suspend fun YummyAnimeRepository.repositoryGetAnimeOnline(
    animeId: Long,
): AnimeDetails = withContext(Dispatchers.IO) {
    api.getAnime(animeId, authStorage?.readToken())
}

internal suspend fun YummyAnimeRepository.repositoryGetVideos(
    animeId: Long,
): List<VideoVariant> = withContext(Dispatchers.IO) {
    val request = contentRequest()
    val offline = offlineStorage?.read(animeId)
    contentCache?.readVideos(
        language = request.language,
        userId = request.userId,
        animeId = animeId,
    )?.let { cached ->
        val merged = offline?.let { entry ->
            cached.withOfflineDownloads(entry.videos)
        } ?: cached
        return@withContext applyCachedSourceQualities(merged)
    }
    contentCache?.readAnimeWithVideos(
        language = request.language,
        userId = request.userId,
        animeId = animeId,
    )?.let { cached ->
        return@withContext applyCachedSourceQualities(
            cached.videos.withOfflineDownloads(offline?.videos.orEmpty()),
        )
    }

    try {
        val videos = api.getVideos(animeId, request.token)
        val mergedVideos = offline?.let { entry ->
            videos.withOfflineDownloads(entry.videos)
        } ?: videos
        val cachedQualities = applyCachedSourceQualities(mergedVideos)
        request.publish {
            request.userId?.let { subscriptionState?.rememberVideos(it, videos) }
            contentCache?.saveVideos(
                language = request.language,
                userId = request.userId,
                animeId = animeId,
                videos = cachedQualities.map { it.withoutOfflinePlayback() },
            )
        }
        cachedQualities
    } catch (throwable: Throwable) {
        throwable.throwIfCancellation()
        offline?.videos?.let(::overlayOfflineSubscriptions) ?: throw throwable
    }
}

// RepositoryCatalogData
internal fun YummyAnimeRepository.repositoryUpdateContentLanguage(language: ContentLanguage) {
    synchronized(contentContextLock) {
        if (contentLanguage != language) {
            contentRevision += 1L
        }
        contentLanguage = language
        api.updateContentLanguage(language)
    }
}

private suspend fun YummyAnimeRepository.loadRepositoryAnimePage(
    page: CatalogPageRequest,
    expectedOwner: Long? = null,
): RepositoryContent<List<Anime>> {
    val request = contentRequest()
    // The profile may have changed before this page's IO coroutine was dispatched.
    if (expectedOwner != null && request.userId != expectedOwner) throw IOException("Account session changed. Please retry.")
    val result = page.loadCatalogPage(
        saved = { offlineStorage?.readAll().orEmpty() },
        connected = { isNetworkAvailable() },
    ) {
        api.viewerCatalogPage(
            page, request.token, request.userId,
            restrictToMarks = expectedOwner != null,
            readCache = { readCachedAnimePage(request, it) },
            saveCache = { window, raw -> request.publish { saveCachedAnimePage(request, window, raw) } },
        )
    }
    if (expectedOwner != null && authStorage?.tokenForProfile(expectedOwner) != request.token) {
        throw IOException("Account session changed. Please retry.")
    }
    return result
}

internal suspend fun <T> YummyAnimeRepository.mutateAnimeMarks(
    expectedOwner: Long? = authStorage?.readProfile()?.id,
    action: suspend (String) -> T,
): T {
    return withContext(Dispatchers.IO) {
        val session = authStorage?.readSession()
        if (session?.profile?.id != expectedOwner) throw IOException("Account session changed. Please retry.")
        val token = session?.token ?: requireToken()
        fun invalidate(notify: Boolean): Boolean = synchronized(contentContextLock) {
            val update = {
                marksRevision += 1L
                if (notify) markContentRevision.value = AnimeMarksChange(marksRevision, session?.profile?.id)
            }
            authStorage?.withSession(session, update) ?: run { update(); true }
        }
        if (!invalidate(notify = false)) throw IOException("Account session changed. Please retry.")
        try {
            action(token)
        } finally {
            // A committed write may be followed by a failed/cancelled mark refresh.
            invalidate(notify = true)
        }
    }
}

internal suspend fun <T> YummyAnimeRepository.mutateAccountContent(
    expectedOwner: Long? = authStorage?.readProfile()?.id,
    onSuccess: (ClientAuthSession?, T) -> Unit = { _, _ -> },
    action: suspend (String) -> T,
): T {
    return withContext(Dispatchers.IO) {
        val session = authStorage?.readSession()
        if (session?.profile?.id != expectedOwner) throw IOException("Account session changed. Please retry.")
        val token = session?.token ?: requireToken()
        if (authStorage != null && !authStorage.withSession(session) {}) throw IOException("Account session changed. Please retry.")
        invalidateAccountContent(notifyRuntime = false)
        var invalidatedAfterWrite = false
        try {
            action(token).also { result ->
                synchronized(contentContextLock) {
                    // Invalidate in the same critical section as account-state publication;
                    // an in-flight GET must not restore its pre-write subscription flags.
                    invalidateAccountContent()
                    invalidatedAfterWrite = true
                    if (authStorage == null) onSuccess(session, result)
                    else authStorage.withSession(session) { onSuccess(session, result) }
                }
            }
        } finally {
            // An acknowledged write can be followed by a failed or cancelled refresh.
            if (!invalidatedAfterWrite) invalidateAccountContent()
        }
    }
}

internal fun YummyAnimeRepository.overlayOfflineSubscriptionGroups(
    groups: List<List<VideoVariant>>,
): List<List<VideoVariant>> {
    val userId = authStorage?.readSession()?.profile?.id
    return subscriptionState?.overlayAll(userId, groups) ?: groups.map { videos ->
        videos.map { it.copy(subscribed = false) }
    }
}

internal fun YummyAnimeRepository.overlayOfflineSubscriptions(videos: List<VideoVariant>): List<VideoVariant> =
    overlayOfflineSubscriptionGroups(listOf(videos)).single()

private fun YummyAnimeRepository.readCachedAnimePage(
    request: RepositoryContentRequest,
    page: CatalogPageRequest,
): List<Anime>? {
    val cache = contentCache ?: return null
    val query = page.query
    return if (query == null) {
        cache.readFeatured(request.language, request.userId, page.filters, page.offset, page.limit, page.includedIds)
    } else {
        cache.readSearch(request.language, request.userId, query, page.filters, page.offset, page.limit, page.includedIds)
    }
}

private fun YummyAnimeRepository.saveCachedAnimePage(
    request: RepositoryContentRequest,
    page: CatalogPageRequest,
    animes: List<Anime>,
) {
    val cache = contentCache ?: return
    val query = page.query
    if (query == null) {
        cache.saveFeatured(request.language, request.userId, page.filters, page.offset, page.limit, animes, page.includedIds)
    } else {
        cache.saveSearch(request.language, request.userId, query, page.filters, page.offset, page.limit, animes, page.includedIds)
    }
}

internal suspend fun YummyAnimeRepository.repositoryGetFilterCatalog(): FilterCatalog =
    withContext(Dispatchers.IO) {
        val request = contentRequest()
        contentCache?.readFilterCatalog(request.language)?.let { return@withContext it }
        if (!isNetworkAvailable()) return@withContext FilterCatalog()
        api.getFilterCatalog().also { catalog ->
            request.publish { contentCache?.saveFilterCatalog(request.language, catalog) }
        }
    }

internal suspend fun YummyAnimeRepository.repositoryGetSchedule(): List<ScheduleAnime> =
    withContext(Dispatchers.IO) {
        val request = contentRequest()
        contentCache?.readSchedule(request.language)?.let { return@withContext it }
        if (!isNetworkAvailable()) return@withContext emptyList()
        api.getSchedule().also { schedule ->
            request.publish { contentCache?.saveSchedule(request.language, schedule) }
        }
    }

// RepositoryCommunityData
internal suspend fun YummyAnimeRepository.repositoryGetCollections(
    offset: Int,
    limit: Int,
): List<AnimeCollectionSummary> = withContext(Dispatchers.IO) {
    api.getCollections(offset = offset, limit = limit)
}

internal suspend fun YummyAnimeRepository.repositoryGetCollection(
    id: Long,
): AnimeCollectionSummary = withContext(Dispatchers.IO) {
    api.getCollection(id)
}

internal suspend fun YummyAnimeRepository.repositoryGetAnimeCollections(
    animeId: Long,
    offset: Int,
    limit: Int,
): List<AnimeCollectionSummary> = withContext(Dispatchers.IO) {
    api.getAnimeCollections(animeId, offset, limit)
}

internal suspend fun YummyAnimeRepository.repositoryGetAnimeComments(
    animeId: Long,
    offset: Int,
    limit: Int,
    sort: CommentSort = CommentSort.New,
): List<AnimeComment> = withContext(Dispatchers.IO) {
    api.getAnimeComments(animeId, offset, limit, authStorage?.readToken(), sort)
}

internal suspend fun YummyAnimeRepository.repositoryGetAnimeRecommendations(
    animeId: Long,
): List<Anime> = withContext(Dispatchers.IO) {
    api.getAnimeRecommendations(animeId)
}

internal suspend fun YummyAnimeRepository.repositoryGetAnimeRatingSummary(
    animeId: Long,
): AnimeRatingSummary = withContext(Dispatchers.IO) {
    api.getAnimeRatingSummary(animeId)
}

internal suspend fun YummyAnimeRepository.repositorySubscribeVideo(
    videoId: Long,
): Boolean = mutateAccountContent(onSuccess = { session, success ->
    if (success && session != null) subscriptionState?.setSubscribed(session.profile.id, videoId, true)
}) { token -> api.subscribeVideo(videoId, token) }

internal suspend fun YummyAnimeRepository.repositoryUnsubscribeVideo(
    videoId: Long,
): Boolean = mutateAccountContent(onSuccess = { session, success ->
    if (success && session != null) subscriptionState?.setSubscribed(session.profile.id, videoId, false)
}) { token -> api.unsubscribeVideo(videoId, token) }

internal suspend fun YummyAnimeRepository.repositoryDeleteVideoSubscription(
    subscription: VideoSubscription,
): Boolean = mutateAccountContent(onSuccess = { session, success ->
    if (success && session != null) subscriptionState?.removeSubscription(session.profile.id, subscription)
}) { token -> api.deleteVideoSubscription(subscription.animeId, subscription.subscriptionId, token) }

internal suspend fun YummyAnimeRepository.repositoryGetVideoSubscriptions(
    userId: Long,
): List<VideoSubscription> = withContext(Dispatchers.IO) {
    val request = contentRequest()
    val token = request.token ?: requireToken()
    api.resolvedVideoSubscriptions(userId, token).also { resolved ->
        request.publish { if (request.userId == userId) subscriptionState?.rememberSubscriptions(userId, resolved) }
    }
}

internal suspend fun YummyAnimeRepository.repositoryGetNewEpisodeNotifications(
    limit: Int,
): List<SiteNotification> {
    return repositoryGetProfileNotifications(
        types = listOf("anime_episode"),
        subTypes = listOf("new_episode"),
        offset = 0,
        limit = limit,
    )
}

internal suspend fun YummyAnimeRepository.repositoryGetProfileNotifications(
    types: List<String>,
    subTypes: List<String>,
    offset: Int,
    limit: Int,
): List<SiteNotification> = withContext(Dispatchers.IO) {
    api.getProfileNotifications(
        token = requireToken(),
        types = types,
        subTypes = subTypes,
        offset = offset,
        limit = limit,
    )
}

internal suspend fun YummyAnimeRepository.repositoryMarkProfileNotificationsRead(): Boolean =
    withContext(Dispatchers.IO) {
        api.markProfileNotificationsRead(requireToken())
    }

internal suspend fun YummyAnimeRepository.repositorySynchronizeProfileNotifications(
    limit: Int,
    onNotifications: (UserProfile, List<SiteNotification>) -> Unit,
    onUnauthorized: (RejectedSession) -> Unit,
): Unit = withContext(Dispatchers.IO) {
    val storage = authStorage ?: return@withContext
    val session = storage.readSession() ?: return@withContext
    val notifications = try {
        api.getProfileNotificationPage(session.token, 0, limit)
            .merge(emptyList(), session.profile.unreadNotifications, 0, limit)
    } catch (failure: Throwable) {
        currentCoroutineContext().ensureActive()
        failure.throwIfCancellation()
        if (!failure.isSessionRejected()) throw failure
        rejectSession(session, RejectedSession(session.profile.id, session.token), onUnauthorized)
        return@withContext
    }
    currentCoroutineContext().ensureActive()
    storage.withSession(session) {
        val profile = session.profile.copy(unreadNotifications = notifications.unread ?: session.profile.unreadNotifications)
        onNotifications(profile, notifications.notifications)
    }
}

internal suspend fun YummyAnimeRepository.repositoryMarkProfileNotificationRead(
    notificationId: Long,
): Boolean = withContext(Dispatchers.IO) {
    api.markProfileNotificationRead(notificationId, requireToken())
}

internal suspend fun YummyAnimeRepository.repositoryDeleteProfileNotification(
    notificationId: Long,
): Boolean = withContext(Dispatchers.IO) {
    api.deleteProfileNotification(notificationId, requireToken())
}

// RepositoryVideoSources
internal suspend fun YummyAnimeRepository.repositoryResolveVideoStream(
    video: VideoVariant,
    preferredQuality: PreferredQuality,
    waitForRuntimeSubtitles: Boolean,
): ResolvedVideoStream {
    video.offlinePlayback(preferredQuality)?.let { return it.stream }
    return repositoryResolveNetworkStream(video, preferredQuality, waitForRuntimeSubtitles, screenHeightPx = null)
}

private suspend fun YummyAnimeRepository.repositoryResolveNetworkStream(
    video: VideoVariant,
    preferredQuality: PreferredQuality,
    waitForRuntimeSubtitles: Boolean,
    screenHeightPx: Int?,
): ResolvedVideoStream {
    val request = withContext(Dispatchers.IO) { contentRequest() }
    return videoStreamResolver.resolve(
        video = video,
        preferredQuality = preferredQuality,
        waitForRuntimeSubtitles = waitForRuntimeSubtitles,
        screenHeightPx = screenHeightPx,
    ).also { stream ->
        withContext(Dispatchers.IO) {
            runCatching { request.publish { sourceQualityCache?.save(video, stream) } }
        }
    }
}

private suspend fun YummyAnimeRepository.probeDownloadSource(
    video: VideoVariant,
    quality: PreferredQuality,
): ResolvedVideoStream = withDownloadSource(video) {
    repositoryResolveVideoStream(video, quality, waitForRuntimeSubtitles = false)
        .withDownloadFileHeight(video, downloadClient)
}

internal suspend fun YummyAnimeRepository.repositoryResolveBestPlaybackSource(
    candidates: List<VideoVariant>,
    preferredQuality: PreferredQuality,
    metadataCandidates: List<VideoVariant>,
    waitForRuntimeSubtitles: Boolean,
    screenHeightPx: Int? = null,
): ResolvedPlayback = playbackSourceResolver { screenHeightPx }.resolveBestPlayback(
    candidates, preferredQuality, metadataCandidates, waitForRuntimeSubtitles,
)

internal suspend fun YummyAnimeRepository.repositoryResolvePlaybackMetadata(
    playback: ResolvedPlayback,
    metadataCandidates: List<VideoVariant>,
    preferredQuality: PreferredQuality,
    screenHeightPx: Int? = null,
): ResolvedPlayback = playbackSourceResolver { screenHeightPx }.resolvePlaybackMetadata(
    playback, metadataCandidates, preferredQuality,
)

internal suspend fun YummyAnimeRepository.repositoryResolveDownloadPlaybacks(
    requested: VideoVariant,
    videos: List<VideoVariant>,
    preferredQuality: PreferredQuality,
): List<ResolvedPlayback> = resolveDownloadPlaybacks(
    requested = requested,
    videos = videos,
    applyCachedQualities = this::applyCachedSourceQualities,
    preferredQuality = preferredQuality,
    waitingFor = { downloadSourceCooldowns?.waitingFor(it) },
) { candidate, quality ->
    withDownloadSource(candidate) {
        repositoryResolveVideoStream(candidate, quality, waitForRuntimeSubtitles = true)
            .withDownloadFileHeight(candidate, downloadClient)
            .withSourceSubtitleVideo(candidate)
    }
}

fun YummyAnimeRepository.playbackSourceResolver(screenHeightPx: () -> Int?): PlaybackSourceResolver =
    PlaybackSourceResolver { video, quality, waitForRuntimeSubtitles ->
        repositoryResolveNetworkStream(video, quality, waitForRuntimeSubtitles, screenHeightPx())
    }

// YummyAnimeRepositoryFacade
data class AnimeMarksChange(val revision: Long = 0L, val userId: Long? = null)

class YummyAnimeRepository(
    internal val api: YummyAnimeApi = YummyAnimeApi(),
    context: Context? = null,
    internal val siteDomainResolver: SiteDomainResolver = SiteDomainResolver(),
    internal val videoStreamResolver: VideoStreamResolver = VideoStreamResolver(
        context = context,
        siteDomainResolver = siteDomainResolver,
    ),
    internal val authStorage: AuthStorage? = null,
    internal val downloadBandwidthLimiter: DownloadBandwidthLimiter = NoOpDownloadBandwidthLimiter,
    internal val contentCache: AnimeContentCacheStorage? = context?.let(::AnimeContentCacheStorage),
    internal val downloadSourceCooldowns: DownloadSourceCooldowns? = context?.let(::DownloadSourceCooldowns),
    val isNetworkAvailable: () -> Boolean = { context?.hasInternetConnection() ?: true },
    internal val subscriptionState: AccountVideoSubscriptionStorage? = context?.let(::AccountVideoSubscriptionStorage),
    internal val offlineStorage: OfflineAnimeStorage? = context?.let(::OfflineAnimeStorage),
    communityVoteDirectory: File? = context?.applicationContext?.noBackupFilesDir?.resolve("community-votes"),
) {
    val communityVotes = CommunityVotes(this, communityVoteDirectory)
    internal val sourceQualityCache = context?.let(::SourceQualityCacheStorage)
    internal val contentContextLock = Any()
    internal var contentRevision = 0L
    internal var marksRevision = 0L
    internal val markContentRevision = MutableStateFlow(AnimeMarksChange())
    val animeMarksChanges: StateFlow<AnimeMarksChange> = markContentRevision.asStateFlow()
    private val accountContentRevision = MutableStateFlow(0L)
    val accountContentChanges: StateFlow<Long> = accountContentRevision.asStateFlow()

    internal fun invalidateAccountContent(notifyRuntime: Boolean = true) = synchronized(contentContextLock) {
        contentRevision += 1L
        contentCache?.invalidateAccountContent()
        if (notifyRuntime) accountContentRevision.value += 1L
    }

    @Volatile
    internal var contentLanguage: ContentLanguage = ContentLanguage.Russian

    internal val downloadClient = publicVideoDownloadClient()

    fun updateContentLanguage(language: ContentLanguage) {
        repositoryUpdateContentLanguage(language)
    }

    /** Explicit refresh invalidates API snapshots and prevents older requests from repopulating them. */
    suspend fun invalidateContentCacheForRefresh() = withContext(Dispatchers.IO) {
        synchronized(contentContextLock) {
            contentRevision += 1L
            contentCache?.clear()
            Unit
        }
    }

    suspend fun catalogPage(request: CatalogPageRequest): RepositoryContent<List<Anime>> =
        withContext(Dispatchers.IO) { loadRepositoryAnimePage(request) }

    suspend fun getFeatured(
        filters: BrowseFilters,
        offset: Int = 0,
        limit: Int = REPOSITORY_PAGE_SIZE,
    ): RepositoryContent<List<Anime>> = catalogPage(CatalogPageRequest(null, filters, offset, limit))

    suspend fun getLibraryPage(
        profileId: Long,
        filters: BrowseFilters,
        offset: Int,
        limit: Int,
    ): RepositoryContent<List<Anime>> = withContext(Dispatchers.IO) {
        require(profileId > 0 && filters.userMarks.isNotEmpty())
        loadRepositoryAnimePage(CatalogPageRequest(null, filters, offset, limit), expectedOwner = profileId)
    }

    suspend fun search(
        query: String,
        filters: BrowseFilters,
        offset: Int = 0,
        limit: Int = REPOSITORY_PAGE_SIZE,
    ): RepositoryContent<List<Anime>> = catalogPage(CatalogPageRequest(query, filters, offset, limit))

    suspend fun getFilterCatalog(): FilterCatalog = repositoryGetFilterCatalog()

    suspend fun filterHistory(ids: Set<Long>, query: String, filters: BrowseFilters): List<Anime> =
        withContext(Dispatchers.IO) {
            val request = contentRequest()
            api.filterViewerHistory(ids, query, filters, request.token, request.userId, isNetworkAvailable()) {
                offlineStorage?.readAll().orEmpty()
            }
        }

    suspend fun getOfflineAnimeWithVideos(animeId: Long): RepositoryContent<Pair<AnimeDetails, List<VideoVariant>>> =
        withContext(Dispatchers.IO) {
            val entry = offlineStorage?.read(animeId, cleanup = false) ?: throw OfflineTitleUnavailableException()
            RepositoryContent(entry.details to overlayOfflineSubscriptions(entry.videos), offlineFallback = true)
        }

    suspend fun getAnimeWithVideos(
        animeId: Long,
        deferOfflineCache: Boolean = false,
    ): RepositoryContent<Pair<AnimeDetails, List<VideoVariant>>> = repositoryGetAnimeWithVideos(animeId, deferOfflineCache) { token ->
        api.titleWithVideos(animeId, token)
    }

    suspend fun getAnimeWithVideos(
        animeAlias: String,
        deferOfflineCache: Boolean = false,
    ): RepositoryContent<Pair<AnimeDetails, List<VideoVariant>>> = repositoryGetAnimeWithVideos(null, deferOfflineCache) { token ->
        api.getAnimeWithVideos(animeAlias, token)
    }

    suspend fun getAnime(animeId: Long): AnimeDetails = repositoryGetAnime(animeId)

    suspend fun getAnimeOnline(animeId: Long): AnimeDetails = repositoryGetAnimeOnline(animeId)

    suspend fun getVideos(animeId: Long): List<VideoVariant> = repositoryGetVideos(animeId)

    /** A retry needs current online addresses. Local files only annotate variants still offered by the site. */
    suspend fun refreshDownloadTitle(
        animeId: Long,
        expectedProfileId: Long?,
    ): Pair<AnimeDetails, List<VideoVariant>> = withContext(Dispatchers.IO) {
        val session = authStorage?.readSession()
        fun checkOwner() {
            if (session?.profile?.id != expectedProfileId || authStorage?.withSession(session) {} == false) {
                throw CancellationException("Download account changed")
            }
        }
        checkOwner()
        if (!isNetworkAvailable()) throw IOException("Network unavailable")
        val (details, videos) = api.titleWithVideos(animeId, session?.token)
        currentCoroutineContext().ensureActive()
        checkOwner()
        val offline = offlineStorage?.read(animeId, cleanup = false)
        details to videos.withOfflineDownloads(offline?.videos.orEmpty())
    }

    suspend fun getSchedule(): List<ScheduleAnime> = repositoryGetSchedule()

    suspend fun getCollections(
        offset: Int = 0,
        limit: Int = REPOSITORY_PAGE_SIZE,
    ): List<AnimeCollectionSummary> = repositoryGetCollections(offset, limit)

    suspend fun getCollection(id: Long): AnimeCollectionSummary = repositoryGetCollection(id)

    suspend fun getAnimeCollections(
        animeId: Long,
        offset: Int = 0,
        limit: Int = 24,
    ): List<AnimeCollectionSummary> = repositoryGetAnimeCollections(animeId, offset, limit)

    suspend fun getSortedComments(animeId: Long, sort: CommentSort, offset: Int, limit: Int): List<AnimeComment> =
        repositoryGetAnimeComments(animeId, offset, limit, sort)

    suspend fun getAnimeComments(
        animeId: Long,
        offset: Int = 0,
        limit: Int = 20,
    ): List<AnimeComment> = repositoryGetAnimeComments(animeId, offset, limit)

    suspend fun addAnimeComment(profileId: Long, animeId: Long, text: String): AnimeComment? =
        commentBackend(profileId).post(CommentTarget.Anime, animeId, text)

    suspend fun getAnimeRecommendations(animeId: Long): List<Anime> =
        repositoryGetAnimeRecommendations(animeId)

    suspend fun getAnimeRatingSummary(animeId: Long): AnimeRatingSummary =
        repositoryGetAnimeRatingSummary(animeId)

    val titleRatingActions = TitleRatingActions { id, rating ->
        mutateAccountContent { token -> api.writeTitleRating(id, rating, token) }
    }

    suspend fun setAnimeRating(animeId: Long, rating: Int): AnimeRatingSummary =
        titleRatingActions.write(animeId, rating)

    suspend fun deleteAnimeRating(animeId: Long): AnimeRatingSummary =
        titleRatingActions.write(animeId, null)

    suspend fun subscribeVideo(videoId: Long): Boolean = repositorySubscribeVideo(videoId)

    suspend fun unsubscribeVideo(videoId: Long): Boolean = repositoryUnsubscribeVideo(videoId)

    suspend fun deleteVideoSubscription(subscription: VideoSubscription): Boolean =
        repositoryDeleteVideoSubscription(subscription)

    suspend fun getVideoSubscriptions(userId: Long): List<VideoSubscription> =
        repositoryGetVideoSubscriptions(userId)

    suspend fun getNewEpisodeNotifications(limit: Int = 50): List<SiteNotification> =
        repositoryGetNewEpisodeNotifications(limit)

    suspend fun getProfileNotifications(
        types: List<String> = emptyList(),
        subTypes: List<String> = emptyList(),
        offset: Int = 0,
        limit: Int = 50,
    ): List<SiteNotification> = repositoryGetProfileNotifications(types, subTypes, offset, limit)

    suspend fun markProfileNotificationsRead(): Boolean = repositoryMarkProfileNotificationsRead()

    // Callbacks publish local effects atomically with the session check; they must not block on network I/O.
    suspend fun synchronizeProfileNotifications(
        limit: Int = 50,
        onNotifications: (UserProfile, List<SiteNotification>) -> Unit,
        onUnauthorized: (RejectedSession) -> Unit,
    ) = repositorySynchronizeProfileNotifications(limit, onNotifications, onUnauthorized)

    suspend fun markProfileNotificationRead(notificationId: Long): Boolean =
        repositoryMarkProfileNotificationRead(notificationId)

    suspend fun deleteProfileNotification(notificationId: Long): Boolean =
        repositoryDeleteProfileNotification(notificationId)

    suspend fun resolveVideoStream(
        video: VideoVariant,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        waitForRuntimeSubtitles: Boolean = true,
    ): ResolvedVideoStream = repositoryResolveVideoStream(
        video = video,
        preferredQuality = preferredQuality,
        waitForRuntimeSubtitles = waitForRuntimeSubtitles,
    )

    suspend fun resolveAvailableDownloadQualities(
        requested: VideoVariant,
        videos: List<VideoVariant>,
        allEpisodes: Boolean,
    ): List<PreferredQuality> = withContext(Dispatchers.IO) {
        resolveAvailableDownloadQualities(
            requested = requested,
            videos = applyCachedSourceQualities(videos),
            allEpisodes = allEpisodes,
            waitingFor = { downloadSourceCooldowns?.waitingFor(it) },
            resolve = this@YummyAnimeRepository::probeDownloadSource,
        )
    }

    suspend fun resolveSampledDownloadQualities(
        voiceKeys: Set<String>,
        videos: List<VideoVariant>,
    ): Map<String, List<PreferredQuality>> = withContext(Dispatchers.IO) {
        resolveSampledDownloadQualities(
            voiceKeys = voiceKeys,
            videos = applyCachedSourceQualities(videos),
            waitingFor = { downloadSourceCooldowns?.waitingFor(it) },
            resolve = this@YummyAnimeRepository::probeDownloadSource,
        )
    }

    val offlineContentChanges: StateFlow<Long> = offlineStorage?.changes ?: MutableStateFlow(0L)

    suspend fun offlineInventory(): List<OfflineAnimeEntry> = withContext(Dispatchers.IO) {
        offlineStorage?.readAll().orEmpty()
    }

    suspend fun offlineAnime(): List<OfflineAnimeEntry> = repositoryOfflineAnime()

    suspend fun deleteOfflineVideo(
        animeId: Long,
        videoId: Long,
        playbackUrl: String? = null,
    ) = repositoryDeleteOfflineVideo(animeId, videoId, playbackUrl)

    suspend fun deleteOfflineAnime(animeId: Long) = repositoryDeleteOfflineAnime(animeId)

    suspend fun clearAppContentCache(
        playbackProgressStorage: PlaybackProgressStorage,
    ) = repositoryClearAppContentCache(playbackProgressStorage)

    suspend fun downloadVideo(
        details: AnimeDetails,
        videos: List<VideoVariant>,
        video: VideoVariant,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        onProgress: (VideoVariant, DownloadProgressInfo) -> Unit,
        isCancelled: () -> Boolean = { false },
        deletePartialOnCancel: () -> Boolean = { true },
    ): VideoVariant = repositoryDownloadVideo(
        details = details,
        videos = videos,
        video = video,
        preferredQuality = preferredQuality,
        onProgress = onProgress,
        isCancelled = isCancelled,
        deletePartialOnCancel = deletePartialOnCancel,
    )

    fun cachedSiteBaseUrl(): String = siteDomainResolver.cachedOrDefaultBaseUrl()

    suspend fun activeSiteBaseUrl(): String = siteDomainResolver.activeBaseUrl()

    suspend fun checkReachableSiteBaseUrl(): String? = siteDomainResolver.checkReachableBaseUrl()

    suspend fun resolveBestPlaybackSource(
        candidates: List<VideoVariant>,
        preferredQuality: PreferredQuality,
        metadataCandidates: List<VideoVariant> = candidates,
        waitForRuntimeSubtitles: Boolean = true,
        screenHeightPx: Int? = null,
    ): ResolvedPlayback = repositoryResolveBestPlaybackSource(
        candidates = candidates,
        preferredQuality = preferredQuality,
        metadataCandidates = metadataCandidates,
        waitForRuntimeSubtitles = waitForRuntimeSubtitles,
        screenHeightPx = screenHeightPx,
    )

    suspend fun resolvePlaybackMetadata(
        playback: ResolvedPlayback,
        metadataCandidates: List<VideoVariant>,
        preferredQuality: PreferredQuality,
        screenHeightPx: Int? = null,
    ): ResolvedPlayback = repositoryResolvePlaybackMetadata(
        playback = playback,
        metadataCandidates = metadataCandidates,
        preferredQuality = preferredQuality,
        screenHeightPx = screenHeightPx,
    )

    fun cachedProfile(): UserProfile? = authStorage?.readProfile()

    suspend fun restoreProfile(onRejected: (RejectedSession) -> Unit = {}): UserProfile? = repositoryRestoreProfile(onRejected)

    suspend fun verifyProfileSession(expectedProfileId: Long, onRejected: (RejectedSession) -> Unit) =
        repositoryVerifyProfileSession(expectedProfileId, onRejected)

    suspend fun login(
        login: String,
        password: String,
        captchaResponse: String? = null,
        savedAccounts: SavedAccounts? = null,
        remember: Boolean = false,
        beforeCommit: () -> Unit = {},
    ): UserProfile = repositorySignIn(beforeCommit, savedAccounts, remember) {
        api.signInWithPassword(login, password, captchaResponse)
    }

    fun submitCaptchaResponse(challenge: CaptchaRequiredException, response: String) {
        api.submitCaptchaResponse(challenge, response)
    }

    fun clearCaptchaResponse() = api.clearCaptchaResponse()

    fun logout() {
        authStorage?.clear()
        invalidateAccountContent()
    }

    fun logoutProfile(profileId: Long) {
        if (authStorage?.clearProfile(profileId) == true) invalidateAccountContent()
    }

    val titleMarkActions = TitleMarkActions(
        load = { id -> repositoryGetAnimeMark(id) },
        write = { id, intent -> mutateAnimeMarks { token -> api.writeTitleMark(id, intent, token) } },
    )

    suspend fun getAnimeMark(animeId: Long): UserAnimeMark? = titleMarkActions.load(animeId)

    suspend fun setAnimeListMark(
        animeId: Long,
        mark: UserAnimeListMark,
    ): UserAnimeMark = titleMarkActions.write(animeId, MarkIntent.ListMark(mark))

    suspend fun removeAnimeListMark(animeId: Long): UserAnimeMark =
        titleMarkActions.write(animeId, MarkIntent.ListMark(null))

    suspend fun setFavorite(animeId: Long, isFavorite: Boolean): UserAnimeMark =
        titleMarkActions.write(animeId, MarkIntent.Favorite(isFavorite))

    suspend fun getUserAnimeMarks(userId: Long): Map<Long, UserAnimeMark> =
        repositoryGetUserAnimeMarks(userId)

    suspend fun getCachedUserAnimeMarks(userId: Long): Map<Long, UserAnimeMark>? = withContext(Dispatchers.IO) {
        contentCache?.readUserAnimeMarks(userId)
    }

    fun cacheUserAnimeMarks(userId: Long, marks: Map<Long, UserAnimeMark>) {
        synchronized(contentContextLock) {
            val session = authStorage?.readSession() ?: return
            if (session.profile.id == userId) authStorage.withSession(session) {
                contentCache?.saveUserAnimeMarks(userId, marks)
            }
        }
    }

    suspend fun getWatchHistory(
        limit: Int = 100,
        offset: Int = 0,
    ): List<PlaybackProgress> = withContext(Dispatchers.IO) {
        api.getWatchHistory(requireToken(), limit, offset)
    }

    suspend fun saveProfileProgress(profileId: Long, progress: PlaybackProgress): Boolean = withContext(Dispatchers.IO) {
        val token = authStorage?.tokenForProfile(profileId) ?: return@withContext false
        api.saveWatchProgress(progress, token)
    }

    suspend fun deleteProfileProgress(profileId: Long, videoIds: List<Long>): Boolean = withContext(Dispatchers.IO) {
        val token = authStorage?.tokenForProfile(profileId) ?: return@withContext false
        api.deleteWatchProgress(videoIds, token)
    }

    internal fun requireToken(): String {
        return authStorage?.readToken() ?: error("Sign in is required")
    }

    internal fun applyCachedSourceQualities(videos: List<VideoVariant>): List<VideoVariant> {
        return sourceQualityCache?.applyTo(videos) ?: videos
    }

}

internal const val REPOSITORY_PAGE_SIZE = CatalogPageRequest.DEFAULT_LIMIT
