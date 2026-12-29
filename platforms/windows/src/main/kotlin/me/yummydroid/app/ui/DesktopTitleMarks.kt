package me.yummydroid.app.ui

import me.yummydroid.app.data.isOfflineTransportFailure
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import me.yummydroid.app.AnimeRatingCoordinator
import me.yummydroid.app.CaptchaRetry
import me.yummydroid.app.R
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.CommittedMutationRefreshException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.offlineAction
import me.yummydroid.app.data.overlayMark
import me.yummydroid.app.data.overlayRating
import me.yummydroid.app.ClientTitleMarkPhase
import me.yummydroid.app.ClientTitleMarkUpdate
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.MarkIntent
import me.yummydroid.app.data.TitleRatingActions
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.isUnauthorizedApiError
import me.yummydroid.app.data.normalizedRating

@Composable
internal fun rememberDesktopTitleMarks(
    api: YummyAnimeApi,
    token: String?,
    info: AnimeDetails,
    onLibraryChanged: () -> Unit,
    onRatingChanged: (Int?, Double?) -> Unit,
    account: DesktopAccountEdits?,
    offline: Boolean = false,
): DesktopTitleMarks? {
    if (token.isNullOrBlank() || account == null) return null
    val libraryChanged by rememberUpdatedState(onLibraryChanged)
    val ratingChanged by rememberUpdatedState(onRatingChanged)
    val challenge = LocalCaptchaRetry.current
    val language = LocalUiLanguage.current
    val state = remember(api, token, info.id, language, challenge, account, offline) {
        DesktopTitleMarks(
            api, token, info.id, info.userRating, info.rating,
            challenge = challenge, language = language, account = account, offline = offline,
            onLibraryChanged = { libraryChanged() },
            onRatingChanged = { rating, average -> ratingChanged(rating, average) },
        )
    }
    DisposableEffect(state) { onDispose { state.dispose() } }
    LaunchedEffect(state) { state.load() }
    return state
}

internal class DesktopTitleMarks(
    api: YummyAnimeApi,
    token: String,
    val animeId: Long,
    initialRating: Int?,
    initialAverage: Double?,
    private val onLibraryChanged: () -> Unit,
    private val onRatingChanged: (Int?, Double?) -> Unit,
    private val challenge: CaptchaRetry? = null,
    private val language: ContentLanguage = ContentLanguage.Russian,
    private val account: DesktopAccountEdits,
    private val offline: Boolean = false,
) {
    private var disposed = false
    private val marks = account.marks
    private var offlineMarks = offline
    private val ratings = AnimeRatingCoordinator(
        ratings = TitleRatingActions(api, token),
        fetchUserRating = { api.getAnime(it, token).userRating },
        initialRatings = mapOf(animeId to initialRating),
    )
    private enum class Operation { Load, Save }
    private var pending by mutableStateOf<Operation?>(null)
    val busy get() = pending != null
    val saving get() = pending == Operation.Save

    private var visibleMark by mutableStateOf<UserAnimeMark?>(null)
    private var visibleRating by mutableStateOf(initialRating)
    private val ratingWrite = Mutex()
    val mark get() = account.pending.overlayMark(animeId, visibleMark ?: account.cached(animeId))
    val rating get() = account.pending.overlayRating(animeId, visibleRating)
    var average by mutableStateOf(initialAverage)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    fun dispose() {
        disposed = true
        if (account.editor === this) {
            account.editor = null
            marks.cancelLoad()
        }
        ratings.clear()
    }

    suspend fun load() = request(Operation.Load) {
        account.editor = this
        // The controller can discard a reply when connectivity changes during the read.
        if (!offline && marks.load(animeId) && account.canSend()) return@request
        offlineMarks = true
        visibleMark = visibleMark ?: account.cached(animeId) ?: UserAnimeMark()
    }

    suspend fun selectList(list: UserAnimeListMark?) = changeMark(MarkIntent.ListMark(list))

    suspend fun setFavorite(favorite: Boolean) = changeMark(MarkIntent.Favorite(favorite))

    suspend fun toggleFavorite() {
        val current = mark ?: return
        changeMark(MarkIntent.Favorite(!current.isFavorite), toggle = true)
    }

    private suspend fun changeMark(intent: MarkIntent, toggle: Boolean = false) = request(Operation.Save) {
        notice = null
        val baseline = mark ?: return@request
        val deferred = account.defer(animeId, baseline, offlineMarks) { id, current ->
            if (toggle) OfflineAccountAction.Favorite(id, !current.isFavorite) else intent.offlineAction(id)
        }
        if (!deferred) {
            if (toggle) marks.toggleFavorite(animeId) else marks.select(animeId, intent)
        }
        account.awaitWrites()
    }

    internal fun applyMark(update: ClientTitleMarkUpdate<Unit>) {
        if (disposed) return
        val failure = update.failure
        val committed = update.phase == ClientTitleMarkPhase.Committed
        notice = when {
            failure == null -> null
            committed -> savedNotice
            update.requestVerification(challenge) -> null
            else -> requestError(failure)
        }
        if (update.phase == ClientTitleMarkPhase.Reconciled) {
            visibleMark = update.confirmed.readyDataOrNull()
            return
        }
        if (update.phase == ClientTitleMarkPhase.Loaded) {
            offlineMarks = offline || failure?.isOfflineTransportFailure() == true
            if (offlineMarks) visibleMark = account.cached(animeId) ?: UserAnimeMark()
        }
        if (!update.updatesCards || (update.phase == ClientTitleMarkPhase.Loaded && failure != null)) return
        val confirmed = update.confirmed.readyDataOrNull() ?: return
        visibleMark = update.projected.readyDataOrNull() ?: confirmed
    }

    suspend fun rate(value: Int?) {
        if (value == rating || value != value.normalizedRating()) return
        request(Operation.Save) {
            notice = null
            val action = OfflineAccountAction.Rating(animeId, value)
            if (account.defer(animeId, mark ?: UserAnimeMark(), offline) { _, _ -> action }) {
                account.awaitWrites()
                return@request
            }
            ratingWrite.withLock {
                val staged = ratings.stage(animeId, value)
                visibleRating = staged.optimisticRating
                try {
                    ratings.deliver(
                        staged,
                        active = { !disposed && account.active() },
                        onSuccess = { update ->
                            average = update.summary.average
                            visibleRating = update.userRating
                            onRatingChanged(rating, average)
                            onLibraryChanged()
                        },
                        onFailure = { failure, confirmed ->
                            visibleRating = confirmed
                            if (failure is CommittedMutationRefreshException) {
                                notice = savedNotice
                                onRatingChanged(rating, average)
                                onLibraryChanged()
                            } else if (!account.deferFailure(action, failure)) notice = requestError(failure)
                        },
                    )
                } finally {
                    if (!disposed) visibleRating = ratings.snapshot()[animeId]
                }
            }
            account.awaitWrites()
        }
    }

    internal suspend fun awaitRating() = ratingWrite.withLock { }

    internal suspend fun applyRating(value: Int?) {
        visibleRating = ratings.effectiveRating(animeId, value, trustRemote = true)
    }

    private val savedNotice = "Изменение сохранено. Не удалось обновить данные сайта."

    private fun requestError(failure: Throwable) = when {
        failure is CaptchaRequiredException -> desktopText(language, R.string.desktop_captcha_required)
        failure.isUnauthorizedApiError() -> "Войдите в аккаунт заново."
        else -> "Не удалось связаться с сайтом. Попробуйте ещё раз."
    }

    private suspend fun request(operation: Operation, action: suspend () -> Unit) {
        if (busy || disposed || !account.active()) return
        pending = operation
        try {
            action()
        } finally {
            pending = null
        }
    }
}

@Composable
internal fun DesktopStatusDialog(site: DesktopTitleMarks, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    ClientTitleStatusDialog(
        current = site.mark?.list,
        busy = site.busy,
        saving = site.saving,
        notice = site.notice,
        waitForSave = true,
        retry = if (site.mark == null) ({ scope.launch { site.load() } }) else null,
        select = { choice ->
            scope.launch {
                site.selectList(choice)
                if (site.notice == null && site.mark?.list == choice) onDismiss()
            }
        },
        dismiss = onDismiss,
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun DesktopRatingDialog(site: DesktopTitleMarks, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    ClientTitleRatingDialog(
        selected = site.rating,
        busy = site.busy,
        saving = site.saving,
        notice = site.notice,
        onDismiss = onDismiss,
        onSelected = { value ->
            scope.launch {
                if (site.busy || value == site.rating) return@launch
                site.rate(value)
                if (site.notice == null && site.rating == value) onDismiss()
            }
        },
    ) { initial ->
        val target: TitleRatingTarget = { value, hover ->
            Modifier.navigationEntryFocus(value == initial)
                .onPointerEvent(PointerEventType.Enter) { hover(true) }
                .onPointerEvent(PointerEventType.Move) { hover(true) }
                .onPointerEvent(PointerEventType.Exit) { hover(false) }
        }
        target
    }
}
