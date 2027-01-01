package me.yummydroid.app

import android.app.Application
import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.hasInternetConnection
import org.robolectric.Shadows.shadowOf

internal fun withOfflineRuntime(
    app: Application,
    initial: YummyDroidUiState,
    test: suspend OfflineRuntimeFixture.() -> Unit,
) {
    shadowOf(checkNotNull(app.getSystemService(ConnectivityManager::class.java))).clearAllNetworks()
    check(!app.hasInternetConnection())
    DownloadCenter.switchAccount(app, initial.auth.profile?.id)
    runBlocking { OfflineRuntimeFixture(app, this, initial).test() }
}

internal class OfflineRuntimeFixture(app: Application, scope: CoroutineScope, initial: YummyDroidUiState) {
    var state = initial
    val notices = mutableListOf<String>()
    var refreshes = 0
    val maintenance = SerialStateOperationCoordinator()
    val progress = PlaybackProgressStorage(app)
    val history = HistoryAnimeCacheStorage(app)
    private val browse = BrowseContentCoordinator(
        scope = scope,
        currentState = { state },
        updateState = { state = it(state) },
        fetchPage = { error("Unexpected catalog request") },
        fetchSchedule = { error("Unexpected schedule request") },
        fetchOfflineEntries = { OfflineAnimeStorage(app).readAll() },
        watchHistoryCoordinator = watchHistoryCoordinator(mutableListOf()),
        requestCaptchaRetry = { _, _ -> false },
        historyUnavailableMessage = { "Offline" },
        monotonicClockMs = { 1L },
    )
    val runtime = OfflineContentRuntime(
        application = app,
        scope = scope,
        repository = YummyAnimeRepository(context = app, isNetworkAvailable = { false }),
        playbackProgressStorage = progress,
        historyAnimeCacheStorage = history,
        cacheMaintenanceOperations = maintenance,
        detailsLoadOperations = LatestStateOperationCoordinator(),
        playbackProgressOperations = ClientProgressDelivery(),
        playbackHistoryOperations = LatestStateOperationCoordinator(),
        browseContentCoordinator = browse,
        currentState = { state },
        updateState = { state = it(state) },
        clearDetailsRouteCache = {},
        refresh = { refreshes++ },
        showNotice = { notices += it },
        stringResource = app::getString,
    )
}
