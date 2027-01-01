package me.yummydroid.app.ui

import me.yummydroid.app.AnimeOpenTarget
import me.yummydroid.app.InputActionEvent

internal fun noOpActions(
    refresh: () -> Unit = {},
    resume: (Long) -> Unit = {},
    register: (((InputActionEvent) -> Boolean)?) -> Unit = {},
    exit: () -> Unit = {},
    repository: me.yummydroid.app.data.YummyAnimeRepository? = null,
    openAnime: (Long) -> Unit = {},
    openAnimeTarget: (AnimeOpenTarget) -> Unit = {},
    refreshOfflineDownloads: () -> Unit = {},
    selection: (me.yummydroid.app.player.PlayerSelection) -> Unit = {},
    progress: (me.yummydroid.app.data.VideoVariant, Long, Long) -> Unit = { _, _, _ -> },
    back: () -> Unit = {},
) = YummyDroidAppActions(
    communityRepository = repository,
    onQueryChange = {}, onSearchSubmitted = {}, onSearchHistorySelected = {}, onRefresh = refresh, onResumeFromShelf = resume, onRefreshFilterCatalog = {}, onLoadMoreAnime = {},
    onBrowseSectionChange = {}, onFiltersChange = {}, onResetFilters = {}, onSettingsChange = {}, onOpenAnime = openAnime, onOpenAnimeTarget = openAnimeTarget,
    onTitleCatalog = { _, _ -> null },
    onSelectVideoGroup = {}, onPlayVideo = {}, onPlayVideoAt = { _, _ -> },
    onSelection = selection, onChoosePlayerResumePosition = {}, onRetryVideo = {},
    onPlaybackFailed = { _, _, _ -> }, onPlaybackStarted = {}, onPlaybackEnded = {}, onPlaybackProgress = progress,
    onResetAnimeWatchProgress = {}, onEnterPictureInPicture = {}, onLogin = { _, _, _ -> }, onCaptchaSolved = {}, onCaptchaCanceled = {},
    onLogout = {}, onGuestHistoryAnswer = { _, _ -> }, onSelectAnimeListMark = {},
    onToggleFavorite = {}, onSetAnimeRating = {}, onAddAnimeComment = {}, onToggleVideoSubscription = {},
    onTogglePlayerVideoSubscription = {}, onUnsubscribeVideoSubscription = {}, onRefreshVideoSubscriptions = {}, onRefreshProfileNotifications = {},
    onMarkProfileNotificationRead = {}, onMarkAllProfileNotificationsRead = {}, onDeleteProfileNotification = {},
    onResolveSampledDownloadQualities = { _, _ -> emptyMap() }, onDownloadAllVideos = {}, onDeleteOfflineVideo = { _, _, _ -> },
    onDeleteOfflineAnime = {}, onClearAppContentCache = {}, onRefreshAppContentCacheSize = {}, onRefreshOfflineDownloads = refreshOfflineDownloads,
    onClearDownloadHistory = {}, onCancelDownload = {}, onPauseDownload = {}, onResumeDownload = {}, onCheckForUpdates = {},
    onConsumePlayerNotice = {}, onBack = back, onExitApp = exit, onProfileNotificationsRequestConsumed = {}, registerInputActionHandler = register,
)
