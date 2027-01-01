package me.yummydroid.app

import android.app.Application
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.SavedAccounts
import me.yummydroid.app.data.SignInOfflineException
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.isSessionRejected
import me.yummydroid.app.data.withRejectedSessionCleanup

// AuthStateRuntime
internal class AuthStateRuntime(
    private val application: Application,
    private val scope: CoroutineScope,
    private val repository: YummyAnimeRepository,
    private val authOperations: LatestStateOperationCoordinator,
    private val playbackProgressOperations: ClientProgressDelivery,
    private val playbackHistoryOperations: LatestStateOperationCoordinator,
    private val animeRatingCoordinator: AnimeRatingCoordinator,
    private val animeRatingStateRuntime: AnimeRatingStateRuntime,
    private val videoSubscriptionStateCoordinator: VideoSubscriptionStateCoordinator,
    private val animeMarkCoordinator: AnimeMarkCoordinator,
    private val playbackHistoryStateRuntime: PlaybackHistoryStateRuntime,
    private val profileNotificationStateRuntime: ProfileNotificationStateRuntime,
    private val browseContentCoordinator: BrowseContentCoordinator,
    private val detailsLoadOperations: LatestStateOperationCoordinator,
    private val detailsExtrasOperations: LatestStateOperationCoordinator,
    private val commentMutations: SerialStateOperationCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val onViewerChanged: () -> Unit,
    private val clearDetailsRouteCache: () -> Unit,
    private val loadAnimeDetails: (Long) -> Unit,
    private val loadAnimeExtras: (Long) -> Unit,
    private val enterLoginAndPasswordMessage: () -> String,
    private val offlineLoginMessage: () -> String,
    private val passkeyMessage: (Int) -> String = { application.getString(it) },
) {
    private val verification = ClientVerification<LoginAttempt>(
        scope, repository::submitCaptchaResponse, repository::clearCaptchaResponse,
    ) { failure, nonce ->
        updateState {
            it.copy(auth = it.auth.copy(loading = false, error = failure.userMessage(), captchaRequestNonce = nonce))
        }
    }
    private var pendingLogin: LoginAttempt? = null
    private val savedAccounts by lazy { SavedAccounts(application) }
    private val exit = SessionExit(scope)

    fun submitCaptchaResponse(captchaResponse: String) {
        updateState { it.copy(auth = it.auth.copy(captchaRequestNonce = 0L)) }
        verification.answer(captchaResponse)
    }

    fun cancelCaptchaChallenge(error: String?) {
        verification.cancel()
        updateState {
            it.copy(
                auth = it.auth.copy(
                    loading = false,
                    error = error?.takeIf { message -> message.isNotBlank() },
                    captchaRequestNonce = 0L,
                ),
            )
        }
    }

    fun requestScreenVerification(failure: Throwable, resume: suspend () -> Unit) =
        verification.requestFromScreen(failure, resume)

    fun requestCaptchaRetry(throwable: Throwable, action: suspend () -> Unit): Boolean =
        verification.request(throwable, resume = action)

    fun login(login: String, password: String, remember: Boolean = false) {
        val normalizedLogin = login.trim()
        startLogin(
            missingInput = !hasLoginCredentials(normalizedLogin, password),
            retryAfterCaptcha = { login(normalizedLogin, password, remember) },
        ) { beforeCommit ->
            repository.login(normalizedLogin, password, savedAccounts = savedAccounts, remember = remember, beforeCommit = beforeCommit)
        }
    }

    fun loginWithPasskey(request: PasskeyLogin) {
        // An assertion belongs to one challenge. A new attempt always requires a fresh user action.
        startLogin(errorMessage = { it.passkeyErrorMessage(passkeyMessage) }) { beforeCommit ->
            request.signIn(repository, beforeCommit)
        }
    }

    private fun startLogin(
        missingInput: Boolean = false,
        retryAfterCaptcha: (() -> Unit)? = null,
        errorMessage: (Throwable) -> String? = { it.userMessage() },
        authenticate: suspend (beforeCommit: () -> Unit) -> UserProfile,
    ) {
        // A second button/IME event can arrive before Compose disables the form.
        if (pendingLogin?.job?.isActive == true) return
        if (verification.owner != null) verification.cancel()
        val attempt = LoginAttempt()
        pendingLogin = attempt
        val deferred = exit.defer {
            if (pendingLogin === attempt) startLogin(missingInput, retryAfterCaptcha, errorMessage, authenticate)
        }
        if (deferred) return
        if (missingInput) {
            updateState { it.copy(auth = it.auth.copy(error = enterLoginAndPasswordMessage())) }
            return
        }

        updateState { it.copy(auth = it.auth.copy(loading = true, error = null)) }
        attempt.job = authOperations.launchLatest(scope) { lease ->
            runCatching { authenticate(attempt::beforeCommit) }
                .onSuccess { profile ->
                    if (!lease.isCurrent) return@onSuccess
                    pendingLogin = null
                    publishSession(profile, ViewerActivation.Interactive, refreshSaved = false)
                }
                .onFailure { throwable ->
                    handleLoginFailure(lease, attempt, throwable, retryAfterCaptcha, errorMessage)
                }
        }
    }

    private fun handleLoginFailure(
        lease: StateOperationLease,
        attempt: LoginAttempt,
        throwable: Throwable,
        retryAfterCaptcha: (() -> Unit)?,
        errorMessage: (Throwable) -> String?,
    ) {
        if (throwable is CancellationException) throw throwable
        if (!lease.isCurrent || pendingLogin !== attempt) return
        val retrying = retryAfterCaptcha != null && throwable.loginVerification(
            request = { failure, resume -> verification.request(failure, attempt, resume) },
            isCurrent = { pendingLogin === attempt },
            repeatLogin = retryAfterCaptcha,
        ) == LoginVerification.AwaitingAnswer
        if (retrying) return
        val message = if (throwable is SignInOfflineException) offlineLoginMessage() else errorMessage(throwable)
        updateState { it.copy(auth = it.auth.copy(loading = false, error = message)) }
    }

    fun cancelLogin() {
        val attempt = pendingLogin ?: return
        if (!attempt.cancel()) return
        pendingLogin = null
        if (verification.owner === attempt) verification.cancel()
        updateState { it.copy(auth = it.auth.copy(loading = false, error = null, captchaRequestNonce = 0L)) }
    }

    // Both TV approval and the saved-account chooser have already validated and stored the session.
    fun activateSession(profile: UserProfile) {
        if (exit.defer { activateSession(profile) }) return
        // An old chooser or TV callback must not cancel an in-flight sign-in or startup restore.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val previous = authOperations.awaitCurrentOperation()
            if (!previous.isCurrent) return@launch
            val stored = readCachedProfile()
            if (!previous.isCurrent || stored?.id != profile.id) return@launch
            authOperations.launchLatest(scope) { publishSession(stored, ViewerActivation.Interactive) }
        }
    }

    private suspend fun publishSession(profile: UserProfile, origin: ViewerActivation, refreshSaved: Boolean = true) {
        val previous = currentState()
        switchViewer(profile, origin)
        if (refreshSaved) refreshRememberedAccount()
        animeRatingCoordinator.restore(profile.id)
        ensureRestoredVisibleContent(previous.contentContext())
        playbackHistoryStateRuntime.syncPlaybackHistoryFromSite()
        videoSubscriptionStateCoordinator.synchronize()
    }

    // Keep ownership and the UI update together. A suspended restore can be superseded,
    // leaving a visible player whose history owner and resolution have already been reset.
    private fun switchViewer(profile: UserProfile?, activation: ViewerActivation) {
        val historyMode = playbackHistoryStateRuntime.historyMode(profile?.id)
        activateClientViewer(
            previous = currentState().auth.profile?.id,
            profile = profile,
            activation = activation,
            history = playbackHistoryStateRuntime.historySession,
            readSiteHistory = historyMode.receive,
            retireSession = ::cancelAccountWork,
            changeOwner = { onViewerChanged() },
            bindHistory = { owner, cached ->
                playbackHistoryStateRuntime.switchProfile(owner, restoreCachedSession = cached)
            },
            bindDownloads = { DownloadCenter.switchAccount(application, it) },
        ) { auth, downloads ->
            updateState { state ->
                val next = when {
                    auth.loading -> state.copy(auth = auth)
                    profile != null -> state.withSignedInProfile(profile)
                    else -> state.withEndedProfileSession(state.settings)
                }
                next.copy(downloadQueue = downloads, historyMode = historyMode)
            }
        }
    }

    private fun refreshRememberedAccount() {
        scope.launch(Dispatchers.IO) { savedAccounts.refreshCurrent() }
    }

    fun verifyYummyIdSession() {
        val state = currentState()
        val profileId = state.auth.profile?.id ?: return
        if (state.forcedOfflineMode || state.auth.loading || authOperations.isActive) return
        authOperations.launchLatest(scope) { lease ->
            withContext(Dispatchers.IO) {
                repository.withRejectedSessionCleanup(savedAccounts, deviceSessionTransfer(application)) { reject ->
                    repository.verifyProfileSession(profileId, reject)
                }
            }
            // A background notification check may already have cleared the same session.
            if (lease.isCurrent) endRejectedSessionIfAbsent(profileId)
        }
    }

    suspend fun onBackgroundSessionRejected(profileId: Long) {
        authOperations.awaitIdle()
        if (!authOperations.isActive && !currentState().auth.loading) endRejectedSessionIfAbsent(profileId)
    }

    private suspend fun endRejectedSessionIfAbsent(profileId: Long) {
        val before = currentState()
        if (before.auth.profile?.id != profileId) return
        val absent = withContext(Dispatchers.IO) { repository.cachedProfile() == null }
        if (absent && currentState().canEndRejectedSession(profileId, before.contentSessionRevision)) {
            endProfileSession()
            reloadGuestContent()
        }
    }

    fun logout() {
        val outgoing = currentState().auth.profile?.id ?: return
        exit.start {
            cancelLogin()
            authOperations.cancel()
            updateState { it.copy(auth = it.auth.copy(loading = true, error = null)) }
            authOperations.awaitIdle()
            withContext(Dispatchers.IO) {
                savedAccounts.forget(outgoing)
                repository.logoutProfile(outgoing)
                deviceSessionTransfer(application).invalidate(outgoing)
            }
            if (scope.isActive) {
                endProfileSession()
                reloadGuestContent()
            }
        }
    }

    private fun endProfileSession() {
        switchViewer(null, ViewerActivation.Interactive)
    }

    private fun cancelAccountWork() {
        browseContentCoordinator.cancelHistoryRequests()
        verification.cancel()
        videoSubscriptionStateCoordinator.cancelPendingOperations()
        animeMarkCoordinator.clear()
        playbackProgressOperations.cancelAll()
        playbackHistoryOperations.cancel()
        animeRatingCoordinator.clear()
        animeRatingStateRuntime.cancel()
        clearDetailsRouteCache()
        profileNotificationStateRuntime.cancel()
        detailsLoadOperations.cancel()
        detailsExtrasOperations.cancel()
        commentMutations.cancel()
        playbackHistoryStateRuntime.clearProfileState()
        SubscriptionNotificationScheduler.cancel(application)
    }

    fun authenticatedDetailsAnimeIdOrNull(): Long? {
        val animeId = (currentState().route as? AppRoute.Details)?.animeId ?: return null
        if (currentState().auth.profile == null) {
            updateState { it.copy(auth = it.auth.copy(error = AUTH_REQUIRED_ERROR_KEY)) }
            return null
        }
        return animeId
    }

    fun restoreProfile() {
        updateState { it.copy(auth = it.auth.copy(loading = true)) }
        authOperations.launchLatest(scope) { lease ->
            val cachedProfile = readCachedProfile()
            if (!lease.isCurrent) return@launchLatest
            val previousContext = currentState().contentContext()
            switchViewer(cachedProfile, ViewerActivation.Cached)
            animeRatingCoordinator.restore(cachedProfile?.id)
            if (!lease.isCurrent) return@launchLatest
            ensureRestoredVisibleContent(previousContext)
            if (cachedProfile != null) {
                videoSubscriptionStateCoordinator.synchronize()
                playbackHistoryStateRuntime.syncPlaybackHistoryFromSite()
            }
            runCatching {
                repository.withRejectedSessionCleanup(savedAccounts, deviceSessionTransfer(application)) { reject ->
                    repository.restoreProfile(reject)
                }
            }
                .onSuccess { profile ->
                    if (!lease.isCurrent) return@onSuccess
                    applyRestoredProfile(profile, cachedProfile)
                }
                .onFailure { throwable -> handleRestoreFailure(lease, cachedProfile, throwable) }
        }
    }

    private suspend fun readCachedProfile(): UserProfile? = try {
        withContext(Dispatchers.IO) { repository.cachedProfile() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null // A damaged local profile cannot be activated and must not block startup.
    }

    private fun handleRestoreFailure(lease: StateOperationLease, cachedProfile: UserProfile?, throwable: Throwable) {
        if (throwable is CancellationException) throw throwable
        if (!lease.isCurrent) return
        if (throwable.isSessionRejected()) {
            if (!lease.isCurrent) return
            endProfileSession()
            reloadGuestContent()
        } else {
            updateState { it.copy(auth = AuthUiState(profile = cachedProfile, error = throwable.userMessage())) }
        }
    }

    private suspend fun applyRestoredProfile(profile: UserProfile?, cachedProfile: UserProfile?) {
        if (profile?.id != cachedProfile?.id) {
            if (profile != null) publishSession(profile, ViewerActivation.Restored)
            else {
                endProfileSession()
                reloadGuestContent()
            }
            return
        }
        if (profile != null) refreshRememberedAccount()
        val previousContext = currentState().contentContext()
        updateState {
            it.copy(
                auth = AuthUiState(profile = profile),
                localWatchHistoryMergePrompt = null,
                playbackHistoryLoading = profile != null && it.playbackHistoryLoading,
            )
        }
        ensureRestoredVisibleContent(previousContext)
        if (profile == null) {
            videoSubscriptionStateCoordinator.synchronize()
            playbackHistoryStateRuntime.clearProfileState()
            return
        }
        if (!playbackHistoryOperations.isActive) {
            playbackHistoryStateRuntime.syncPlaybackHistoryFromSite()
        }
        if (currentState().globalSubscriptions.error != null) {
            videoSubscriptionStateCoordinator.synchronize()
        }
    }

    private fun ensureRestoredVisibleContent(previousContext: ContentContext) =
        currentState().ensureRestoredVisibleContent(previousContext,
            ensureBrowseLoaded = browseContentCoordinator::ensureLoaded,
            loadAnimeDetails = loadAnimeDetails,
        )

    private fun reloadGuestContent() {
        browseContentCoordinator.reload()
        (currentState().route as? AppRoute.Details)?.let { loadAnimeDetails(it.animeId) }
    }

    fun isActiveProfile(profileId: Long): Boolean {
        val current = currentState()
        return !current.forcedOfflineMode && current.auth.profile?.id == profileId
    }
}

// Back can cancel a sign-in up to the last check before storage writes the new session.
// Once committed, dismissing the dialog must let the runtime finish publishing that viewer.
internal class LoginAttempt {
    private val pending = AtomicBoolean(true)
    var job: Job? = null

    fun beforeCommit() {
        if (!pending.compareAndSet(true, false)) throw CancellationException("Sign-in cancelled")
    }

    fun cancel(): Boolean {
        if (!pending.compareAndSet(true, false)) return false
        job?.cancel()
        return true
    }
}

// Sign out is a barrier. Starting another sign-in must never replace a pending credential removal.
internal class SessionExit(private val scope: CoroutineScope) {
    private var completion: CompletableDeferred<Unit>? = null

    fun start(revoke: suspend () -> Unit) {
        if (completion != null) return
        val done = CompletableDeferred<Unit>()
        completion = done
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) { revoke() }
            } finally {
                completion = null
                done.complete(Unit)
            }
        }
    }

    fun defer(action: () -> Unit): Boolean {
        val done = completion ?: return false
        scope.launch {
            done.await()
            action()
        }
        return true
    }
}

internal fun YummyDroidUiState.canEndRejectedSession(profileId: Long, revision: Long): Boolean =
    !auth.loading && auth.profile?.id == profileId && contentSessionRevision == revision

internal fun YummyDroidUiState.withSignedInProfile(profile: UserProfile): YummyDroidUiState = copy(
    auth = AuthUiState(profile = profile),
    contentSessionRevision = contentSessionRevision + 1L,
    localWatchHistoryMergePrompt = null,
)

internal fun YummyDroidUiState.ensureRestoredVisibleContent(
    previousContext: ContentContext,
    ensureBrowseLoaded: (BrowseSection) -> Unit,
    loadAnimeDetails: (Long) -> Unit,
) {
    // Restoration races with the visible content request. A changed context invalidates
    // its response; restart Details too, but keep an unchanged account's current request.
    route.restoreVisibleContent(homeSection, contentContext() != previousContext, ensureBrowseLoaded, loadAnimeDetails)
}

internal fun YummyDroidUiState.withEndedProfileSession(settings: AppSettings): YummyDroidUiState = copy(
    contentSessionRevision = contentSessionRevision + if (auth.profile != null) 1L else 0L,
    detailsContentContext = null,
    details = LoadState.Loading,
    videos = LoadState.Loading,
    detailsExtras = LoadState.Loading,
    selectedVideoGroup = null,
    auth = AuthUiState(),
    commentSubmission = null,
    animeMark = LoadState.Ready(null),
    globalSubscriptions = SubscriptionInboxState(),
    profileNotifications = LoadState.Ready(emptyList()),
    profileNotificationPaging = PagingUiState(canLoadMore = false),
    localWatchHistoryMergePrompt = null,
    playbackHistoryLoading = false,
    filters = filters.copy(userMarks = emptySet()),
    settings = settings,
)
