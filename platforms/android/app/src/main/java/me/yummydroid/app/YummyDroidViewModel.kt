package me.yummydroid.app

import me.yummydroid.app.data.SiteHistoryMode
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.StateFlow
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant

// ViewModelConstants
internal const val AUTH_REQUIRED_ERROR_KEY = "auth_required"

// YummyDroidViewModelFacade
class YummyDroidViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val runtime = YummyDroidRuntime(application, viewModelScope)
    val lastVerifiedSite get() = runtime.lastVerifiedSite

    val uiState: StateFlow<YummyDroidUiState> = runtime.uiState

    fun setAppForeground(foreground: Boolean) = runtime.setAppForeground(foreground)

    internal fun setPlaybackScreenHeightPx(height: Int) {
        runtime.playbackScreenHeightPx = height.takeIf { it > 0 }
    }

    fun refresh() = runtime.refresh()
    fun retrySimilarTitles() = runtime.retrySimilarTitles()

    fun refreshOfflineDownloads() = runtime.refreshOfflineDownloads()

    fun refreshFilterCatalog() = runtime.refreshFilterCatalog()

    fun updateSearchQuery(query: String) = runtime.updateSearchQuery(query)

    fun editSearchHistory(query: String, catalog: Boolean, restoreAt: Int?) = runtime.editSearchHistory(query, catalog, restoreAt)
    fun submitSearchQuery(query: String) = runtime.submitSearchQuery(query)

    fun selectSearchHistoryQuery(query: String) = runtime.selectSearchHistoryQuery(query)

    fun updateFilters(filters: BrowseFilters) = runtime.updateFilters(filters)

    fun resetFilters() = runtime.resetFilters()

    fun updateSettings(settings: AppSettings) = runtime.updateSettings(settings)

    internal val updates get() = runtime.updates

    fun selectBrowseSection(section: BrowseSection) = runtime.selectBrowseSection(section)

    internal val communityRepository get() = runtime.repository
    internal fun loadLibraryHistory(force: Boolean) = runtime.loadLibraryHistory(force)
    internal fun onProfileSaved(profile: me.yummydroid.app.data.UserProfile) = runtime.onProfileSaved(profile)
    internal fun onSessionActivated(profile: me.yummydroid.app.data.UserProfile) = runtime.onSessionActivated(profile)
    internal fun onSessionEnded(profileId: Long) = runtime.onSessionEnded(profileId)
    internal fun verifyYummyIdSession() = runtime.verifyYummyIdSession()
    internal fun retryAccountEdits() = runtime.retryAccountEdits()
    internal fun setEpisodesWatched(videos: List<VideoVariant>, watched: Boolean) = runtime.setEpisodesWatched(videos, watched)
    internal val onLibraryIndex get() = runtime.onLibraryIndex
    internal fun onLibraryMarkChanged(profileId: Long, animeId: Long, mark: me.yummydroid.app.data.UserAnimeMark) =
        runtime.onLibraryMarkChanged(profileId, animeId, mark)
    internal fun onMessagesRead(profileId: Long, count: Int) = runtime.onMessagesRead(profileId, count)
    internal fun onCommentAdded(animeId: Long, comment: me.yummydroid.app.data.AnimeComment) =
        runtime.onCommentAdded(animeId, comment)
    internal fun onCommentChanged(animeId: Long, comment: me.yummydroid.app.data.AnimeComment) =
        runtime.onCommentChanged(animeId, comment)

    fun openTitleCatalog(animeId: Long, filters: BrowseFilters) = runtime.openTitleCatalog(animeId, filters)

    fun resumeFromShelf(animeId: Long) = runtime.resumeFromShelf(animeId)

    fun openAnime(animeId: Long, pushCurrent: Boolean = true, reload: Boolean = false) {
        runtime.openAnime(animeId, pushCurrent, reload)
    }

    fun openAnime(target: AnimeOpenTarget, pushCurrent: Boolean = true, reload: Boolean = false) {
        runtime.openAnime(target, pushCurrent, reload)
    }

    fun selectVideoGroup(groupKey: String) = runtime.selectVideoGroup(groupKey)

    fun downloadVideoForOffline(
        video: VideoVariant,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
    ) = runtime.downloadVideoForOffline(video, preferredQuality)

    suspend fun resolveAvailableDownloadQualities(
        video: VideoVariant,
        videos: List<VideoVariant>,
        allEpisodes: Boolean,
    ): List<PreferredQuality> = runtime.resolveAvailableDownloadQualities(video, videos, allEpisodes)

    suspend fun resolveSampledDownloadQualities(
        selectedVoiceKeys: Set<String>,
        videos: List<VideoVariant>,
    ): Map<String, List<PreferredQuality>> = runtime.resolveSampledDownloadQualities(selectedVoiceKeys, videos)

    fun downloadAllVideosForOffline(plan: DownloadPlan) = runtime.downloadAllVideosForOffline(plan)

    fun deleteOfflineVideo(animeId: Long, videoId: Long, playbackUrl: String? = null) {
        runtime.deleteOfflineVideo(animeId, videoId, playbackUrl)
    }

    fun deleteOfflineAnime(animeId: Long) = runtime.deleteOfflineAnime(animeId)

    fun refreshAppContentCacheSize() = runtime.refreshAppContentCacheSize()

    fun clearAppContentCache() = runtime.clearAppContentCache()

    fun clearDownloadHistory() = runtime.clearDownloadHistory()

    fun cancelDownload(taskId: Long) = runtime.cancelDownload(taskId)

    fun pauseDownload(taskId: Long) = runtime.pauseDownload(taskId)

    fun resumeDownload(taskId: Long) = runtime.resumeDownload(taskId)

    fun loadMoreAnime() = runtime.loadMoreAnime()

    fun playVideo(video: VideoVariant) = runtime.playVideo(video)

    fun playVideo(video: VideoVariant, animeTitle: String, startPositionMs: Long = 0L) =
        runtime.playVideo(video, animeTitle, startPositionMs)

    fun playVideoAt(video: VideoVariant, startPositionMs: Long) = runtime.playVideoAt(video, startPositionMs)

    fun selectPlayerVideo(change: me.yummydroid.app.player.PlayerSelection) = runtime.selectPlayerVideo(change)
    fun selectFrameSelection(change: me.yummydroid.app.player.PlayerSelection, generation: Long) =
        runtime.selectFrameSelection(change, generation)

    fun choosePlayerResumePosition(startPositionMs: Long) = runtime.choosePlayerResumePosition(startPositionMs)

    fun consumePlayerNotice(id: Long) = runtime.consumePlayerNotice(id)

    fun fallbackPlaybackSource(
        failedVideo: VideoVariant,
        playbackPositionMs: Long,
        failure: PlaybackFailure,
    ) = runtime.fallbackPlaybackSource(failedVideo, playbackPositionMs, failure)

    fun confirmPlaybackSource(video: VideoVariant) = runtime.confirmPlaybackSource(video)

    fun handlePlaybackEnded(video: VideoVariant) = runtime.handlePlaybackEnded(video)

    fun confirmNextTitleSuggestion(requestId: Long) { runtime.confirmNextTitleSuggestion(requestId) }
    fun dismissNextTitleSuggestion(requestId: Long) { runtime.dismissNextTitleSuggestion(requestId) }

    fun updatePendingPlaybackIntent(video: VideoVariant, playWhenReady: Boolean) {
        runtime.updatePendingPlaybackIntent(video, playWhenReady)
    }

    fun updatePendingPlaybackPosition(video: VideoVariant, positionMs: Long) {
        runtime.updatePendingPlaybackPosition(video, positionMs)
    }

    fun updatePendingRecoveryIntent(video: VideoVariant, playWhenReady: Boolean) {
        runtime.updatePendingRecoveryIntent(video, playWhenReady)
    }

    fun updatePendingRecoveryPosition(video: VideoVariant, positionMs: Long) {
        runtime.updatePendingRecoveryPosition(video, positionMs)
    }

    fun savePlaybackProgress(video: VideoVariant, positionMs: Long, durationMs: Long) {
        runtime.savePlaybackProgress(video, positionMs, durationMs)
    }

    fun savePlaybackCheckpoint(checkpoint: PlaybackCheckpoint) = runtime.savePlaybackCheckpoint(checkpoint)

    fun resetAnimeWatchProgress(animeId: Long) = runtime.resetAnimeWatchProgress(animeId)

    fun retryMetadata() = runtime.retryMetadata()
    fun retryVideo() = runtime.retryVideo()

    fun requestCaptchaRetry(failure: Throwable, retry: suspend () -> Unit) = runtime.requestScreenVerification(failure, retry)

    fun submitCaptchaResponse(captchaResponse: String) = runtime.submitCaptchaResponse(captchaResponse)

    fun cancelCaptchaChallenge(error: String?) = runtime.cancelCaptchaChallenge(error)

    fun login(login: String, password: String, remember: Boolean = false) {
        runtime.login(login, password, remember)
    }

    fun loginWithPasskey(request: PasskeyLogin) = runtime.loginWithPasskey(request)

    fun cancelLogin() = runtime.cancelLogin()

    fun logout() = runtime.logout()

    fun setHistoryMode(expected: ContentContext, mode: SiteHistoryMode) = runtime.setHistoryMode(expected, mode)
    fun clearHistory(expected: ContentContext) = runtime.clearHistory(expected)

    fun answerGuestHistory(offer: LocalWatchHistoryMergePrompt, accept: Boolean) =
        runtime.answerGuestHistory(offer, accept)

    fun selectAnimeListMark(mark: UserAnimeListMark?) = runtime.selectAnimeListMark(mark)

    fun toggleFavorite() = runtime.toggleFavorite()

    fun navigateBack() = runtime.navigateBack()


    fun setAnimeRating(rating: Int?) = runtime.setAnimeRating(rating)

    fun refreshVideoSubscriptions() = runtime.refreshVideoSubscriptions()

    fun refreshProfileNotifications() = runtime.refreshProfileNotifications()

    fun loadMoreProfileNotifications() = runtime.loadMoreProfileNotifications()

    fun markProfileNotificationRead(notification: SiteNotification) {
        runtime.markProfileNotificationRead(notification)
    }

    fun markAllProfileNotificationsRead() = runtime.markAllProfileNotificationsRead()

    fun deleteProfileNotification(notification: SiteNotification) {
        runtime.deleteProfileNotification(notification)
    }

    fun deleteSelectedProfileNotifications(profileId: Long, ids: Set<Long>, onRemaining: (Set<Long>) -> Unit) {
        runtime.deleteSelectedProfileNotifications(profileId, ids, onRemaining)
    }

    fun addAnimeComment(text: String) = runtime.addAnimeComment(text)

    fun toggleVideoSubscription(video: VideoVariant) = runtime.toggleVideoSubscription(video)

    fun togglePlayerVideoSubscription(video: VideoVariant) = runtime.togglePlayerVideoSubscription(video)

    fun unsubscribeVideoSubscription(subscription: VideoSubscription) {
        runtime.unsubscribeVideoSubscription(subscription)
    }
}
