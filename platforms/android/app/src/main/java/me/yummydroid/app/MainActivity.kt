package me.yummydroid.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import com.hcaptcha.sdk.HCaptcha
import com.hcaptcha.sdk.HCaptchaConfig
import com.hcaptcha.sdk.HCaptchaException
import com.hcaptcha.sdk.HCaptchaSize
import com.hcaptcha.sdk.HCaptchaTheme
import com.hcaptcha.sdk.HCaptchaTokenResponse
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.ui.LinkedContentProvider
import me.yummydroid.app.ui.YummyDroidApp
import me.yummydroid.app.ui.YummyDroidAppActions
import me.yummydroid.app.ui.theme.YummyDroidTheme

// HCaptchaActivity
class HCaptchaActivity : FragmentActivity() {
    private val hCaptcha by lazy { HCaptcha.getClient(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.hideAppSystemBars()
        val config = HCaptchaConfig.builder()
            .siteKey(SITE_KEY)
            .size(HCaptchaSize.NORMAL)
            .theme(HCaptchaTheme.DARK)
            .locale("ru")
            .build()

        hCaptcha.addOnSuccessListener { response: HCaptchaTokenResponse ->
            response.markUsed()
            setResult(
                Activity.RESULT_OK,
                Intent().putExtra(EXTRA_CAPTCHA_TOKEN, response.tokenResult),
            )
            finish()
        }
        hCaptcha.addOnFailureListener { error: HCaptchaException ->
            setResult(
                Activity.RESULT_CANCELED,
                Intent().putExtra(EXTRA_CAPTCHA_ERROR, error.message),
            )
            finish()
        }
        hCaptcha.setup(config).verifyWithHCaptcha()
    }

    override fun onDestroy() {
        hCaptcha.removeAllListeners()
        hCaptcha.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CAPTCHA_TOKEN = "captcha_token"
        const val EXTRA_CAPTCHA_ERROR = "captcha_error"
        private const val SITE_KEY = "b1847961-208e-4a90-9671-1e6bba9e0b36"
    }
}
// MainActivity
class MainActivity : MainActivityRuntime()

// MainActivityRuntime
abstract class MainActivityRuntime : FragmentActivity() {
    private var pendingLocalCast: (() -> Unit)? = null
    private val localCastPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val resume = pendingLocalCast ?: return@registerForActivityResult
        pendingLocalCast = null
        if (granted) {
            resume()
        } else {
            android.widget.Toast.makeText(this, R.string.cast_local_permission_denied, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    @androidx.annotation.RequiresApi(37)
    internal fun requestLocalCastPermission(onGranted: () -> Unit) {
        if (pendingLocalCast != null || !canLaunchSystemUi()) return
        pendingLocalCast = onGranted
        localCastPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    private val inputRouter = MainActivityInputRouter(onKeyBackHandled = { window.restoreFullscreenAfterBack(this) })
    private val windowController by lazy(LazyThreadSafetyMode.NONE) {
        MainActivityWindowController(this)
    }
    private val pictureInPictureController by lazy(LazyThreadSafetyMode.NONE) {
        MainActivityPictureInPictureController(this) { isPlayerRoute }
    }
    private var viewModelRef: YummyDroidViewModel? = null
    internal var isPlayerRoute = false
        private set
    private var isPlayerPictureInPicture by mutableStateOf(false)
    private var pendingNavigationRequest by mutableStateOf<MainActivityRequest?>(null)
    private var pendingSystemSearchQuery by mutableStateOf<String?>(null)
    private var pendingSearchShortcut = false
    private var pendingProfileNotificationsOpenRequest by mutableLongStateOf(0L)
    private lateinit var attachedSettings: AppSettings
    private lateinit var attachedUiLanguage: ContentLanguage

    override fun attachBaseContext(newBase: Context) {
        attachedSettings = AppSettingsStorage(newBase).read()
        attachedUiLanguage = attachedSettings.uiLanguage
        super.attachBaseContext(
            newBase.withAppUiConfiguration(
                interfaceScale = attachedSettings.interfaceScale,
                uiLanguage = attachedUiLanguage,
                interfaceMode = attachedSettings.interfaceMode,
            ),
        )
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val playerActive = isPlayerRoute && !isPlayerPictureInPicture
        val tvNavigation = !isPlayerPictureInPicture && event.isTvBack(window.decorView)
        inputRouter.interceptKeyEvent(event, playerActive, tvNavigation)?.let { return it }
        return inputRouter.finishSystemDispatch(event, super.dispatchKeyEvent(event))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        inputRouter.recordTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        return inputRouter.consumeGenericMotionEvent(event, ::dispatchKeyEvent) || super.dispatchGenericMotionEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        applyCurrentWindowMode()
        requestNotificationPermissionIfNeeded()
        DownloadCenter.initialize(applicationContext)
        pictureInPictureController.start()
        observeUiSettings()

        handleIncomingIntent(intent)

        setContent {
            FullscreenBackHandler(window, onBack = inputRouter::handleBackPressed)
            MainActivityContent(
                navigationRequest = pendingNavigationRequest,
                systemSearchQuery = pendingSystemSearchQuery,
                profileNotificationsOpenRequest = pendingProfileNotificationsOpenRequest,
                isInPictureInPicture = isPlayerPictureInPicture,
                canUsePictureInPicture = pictureInPictureController.isSupported(),
                onViewModelAvailable = ::handleViewModelAvailable,
                consumeNavigationRequest = ::consumeNavigationRequest,
                onSystemSearchConsumed = { pendingSystemSearchQuery = null },
                onPlayerRouteChanged = ::handlePlayerRouteChanged,
                onSettingsChange = ::handleSettingsChange,
                onEnterPictureInPicture = pictureInPictureController::enter,
                onExitApp = ::finish,
                onProfileNotificationsRequestConsumed = {
                    pendingProfileNotificationsOpenRequest = 0L
                },
                registerInputActionHandler = inputRouter::setHandler,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        viewModelRef?.setAppForeground(true)
    }

    override fun onResume() {
        super.onResume()
        viewModelRef?.setPlaybackScreenHeightPx(playbackScreenHeightPx(this))
        DownloadCenter.resumeWaitingForAllowedNetwork(this, includeInterrupted = true)
        UpdateInstallLauncher.startPendingInstallIfAllowed(this)
        window.decorView.post(::applyCurrentWindowMode)
    }

    override fun onStop() {
        viewModelRef?.setAppForeground(false)
        PlayerPipController.pauseOnActivityStop(
            isPlayerRoute = isPlayerRoute,
            isChangingConfigurations = isChangingConfigurations,
        )
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) inputRouter.cancelPendingKeys()
        if (hasFocus) {
            window.decorView.post(::applyCurrentWindowMode)
            showSearchShortcutIfReady()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        viewModelRef?.setPlaybackScreenHeightPx(playbackScreenHeightPx(this))
        window.decorView.post(::applyCurrentWindowMode)
    }

    override fun onDestroy() {
        pictureInPictureController.stop()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent) {
        val request = intent.toMainActivityRequest()
        pendingSystemSearchQuery = request.searchQuery
        pendingSearchShortcut = request.openSearch
        if (pendingSearchShortcut) {
            pendingNavigationRequest = null
            showSearchShortcutIfReady()
            return
        }
        if (request.openProfileNotifications) {
            requestOpenProfileNotifications()
        }
        when {
            request.openProfileNotifications || request.searchQuery != null -> pendingNavigationRequest = null
            request.video != null || request.animeTarget != null || request.linkedContent != null ->
                pendingNavigationRequest = request
        }
    }

    private fun canLaunchSystemUi() = !isFinishing && !isDestroyed

    private fun showSearchShortcutIfReady() {
        if (!pendingSearchShortcut || !hasWindowFocus() || !canLaunchSystemUi()) return
        pendingSearchShortcut = false
        // Android TV omits the local search dialog and exposes suggestions through global search.
        startSearch(null, false, null, isTelevisionDevice())
    }

    private fun consumeNavigationRequest(request: MainActivityRequest): Boolean {
        if (pendingNavigationRequest !== request) return false
        pendingNavigationRequest = null
        return true
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pictureInPictureController.shouldEnterOnUserLeaveHint(Build.VERSION.SDK_INT)) {
            pictureInPictureController.enter(showMessage = false)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isPlayerPictureInPicture = isInPictureInPictureMode
        PlayerPipController.setPictureInPictureMode(isInPictureInPictureMode)
        if (!isPlayerRoute) return

        if (!isInPictureInPictureMode) {
            window.decorView.post {
                applyCurrentWindowMode()
                window.decorView.requestLayout()
            }
        }
        pictureInPictureController.updateParams()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (
            requestCode == NOTIFICATION_PERMISSION_REQUEST_CODE &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        ) {
            val unreadCount = viewModelRef?.uiState?.value?.auth?.profile?.unreadNotifications ?: 0
            SubscriptionNotificationBadge.update(this, unreadCount)
            SubscriptionNotificationScheduler.configureFromStoredStateAsync(
                context = this,
                runImmediately = true,
            )
        }
    }

    private fun handlePlayerRouteChanged(playerRoute: Boolean) {
        isPlayerRoute = playerRoute
        applyCurrentWindowMode()
        pictureInPictureController.updateParams()
        if (!playerRoute) {
            PlayerPipController.setPictureInPictureMode(false)
        }
    }

    private fun handleViewModelAvailable(viewModel: YummyDroidViewModel) {
        if (viewModelRef !== viewModel) viewModel.setPlaybackScreenHeightPx(playbackScreenHeightPx(this))
        viewModelRef = viewModel
        viewModel.setAppForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    private fun handleSettingsChange(updatedSettings: AppSettings) {
        viewModelRef?.updateSettings(updatedSettings)
    }

    private fun observeUiSettings() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppSettingsStorage(this@MainActivityRuntime).observe()
                    .flowOn(Dispatchers.IO)
                    .first { it.requiresActivityRecreation(attachedSettings, attachedUiLanguage) }
                if (!isFinishing) recreate()
            }
        }
    }

    private fun applyCurrentWindowMode() {
        windowController.applyCurrentMode(
            isPlayerRoute = isPlayerRoute,
            isInPictureInPictureMode = isInPictureInPictureMode,
        )
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST_CODE)
    }

    private fun requestOpenProfileNotifications() {
        pendingProfileNotificationsOpenRequest = SystemClock.uptimeMillis()
            .coerceAtLeast(pendingProfileNotificationsOpenRequest + 1L)
    }

    private companion object {
        const val NOTIFICATION_PERMISSION_REQUEST_CODE = 9105
    }
}
// MainActivityWindowController
internal class MainActivityWindowController(
    private val activity: ComponentActivity,
) {
    @Suppress("DEPRECATION")
    fun applyCurrentMode(
        isPlayerRoute: Boolean,
        isInPictureInPictureMode: Boolean,
    ) {
        if (isInPictureInPictureMode) return
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val attributes = window.attributes
        val television = activity.isTelevisionDevice()
        if (television) attributes.preferredRefreshRate = if (isPlayerRoute) 0f else APP_CONTENT_FRAME_RATE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.attributes = attributes
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        window.hideAppSystemBars(activity, isPlayerRoute)
        // A fold can replace the display without recreating the activity.
        window.decorView.requestApplyInsets()
    }
}

internal data class PhoneLayout(val smallestWidthDp: Int, val television: Boolean)

// A side swipe can reveal *both* transient bars when navigation is hidden. Android
// still reports hidden insets during that overlay, so a hide after Back is too late.
internal fun keepPhoneGestureBar(
    layout: PhoneLayout,
    player: Boolean,
    gestures: Insets,
    tappable: Insets,
): Boolean = !layout.television && !player && layout.smallestWidthDp in 1 until 600 &&
    tappable.bottom == 0 && (gestures.left > tappable.left || gestures.right > tappable.right)

internal fun Activity.usesPhoneGestureBar(player: Boolean): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    // Floating dialogs may not reach either edge. Read the host's unscaled geometry
    // and stable insets even while leaving immersive playback or dismissing the IME.
    val insets = ViewCompat.getRootWindowInsets(window.decorView)
        ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsCompat.toWindowInsetsCompat(windowManager.currentWindowMetrics.windowInsets)
        } else return false
    return keepPhoneGestureBar(
        layout = PhoneLayout(
            smallestWidthDp = applicationContext.resources.configuration.smallestScreenWidthDp,
            television = isTelevisionDevice(),
        ),
        player = player,
        gestures = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemGestures()),
        tappable = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.tappableElement()),
    )
}

@Suppress("DEPRECATION")
internal fun Window.hideAppSystemBars(
    host: Activity? = null,
    player: Boolean = (host as? MainActivityRuntime)?.isPlayerRoute == true,
) {
    val controller = WindowCompat.getInsetsController(this, decorView)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (host?.usesPhoneGestureBar(player) == true) {
        navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isNavigationBarContrastEnforced = false
        controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.show(WindowInsetsCompat.Type.navigationBars())
    } else {
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

// Back can change a screen without a focus or lifecycle transition. Let Android finish
// the gesture, then restore only the window that still owns focus.
internal fun Window.restoreFullscreenAfterBack(host: Activity) {
    val root = decorView
    if (!root.isAttachedToWindow || host.isTelevisionDevice()) return
    root.postOnAnimation {
        if (root.canRestoreFullscreen(host)) hideAppSystemBars(host)
    }
}

private fun View.canRestoreFullscreen(host: Activity): Boolean =
    isAttachedToWindow && hasWindowFocus() && !host.isFinishing && !host.isDestroyed && !host.isInPictureInPictureMode &&
        ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) != true

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FullscreenBackHandler(window: Window?, enabled: Boolean = true, onBack: () -> Unit) {
    val host = LocalActivity.current
    BackHandler(enabled) {
        onBack()
        if (host != null) window?.restoreFullscreenAfterBack(host)
    }
    if (!enabled || window == null || host == null) return
    if (host.isTelevisionDevice()) return
    // The IME consumes the first Back itself. Observe its dismissal without intercepting it.
    if (WindowInsets.isImeVisible) {
        DisposableEffect(window) {
            onDispose { window.restoreFullscreenAfterBack(host) }
        }
    }
}

private const val APP_CONTENT_FRAME_RATE = 60f


// MainActivityContent
@Composable
internal fun MainActivityContent(
    navigationRequest: MainActivityRequest?,
    systemSearchQuery: String?,
    profileNotificationsOpenRequest: Long,
    isInPictureInPicture: Boolean,
    canUsePictureInPicture: Boolean,
    onViewModelAvailable: (YummyDroidViewModel) -> Unit,
    consumeNavigationRequest: (MainActivityRequest) -> Boolean,
    onSystemSearchConsumed: () -> Unit,
    onPlayerRouteChanged: (Boolean) -> Unit,
    onSettingsChange: (AppSettings) -> Unit,
    onEnterPictureInPicture: () -> Unit,
    onExitApp: () -> Unit,
    onProfileNotificationsRequestConsumed: () -> Unit,
    registerInputActionHandler: (((InputActionEvent) -> Boolean)?) -> Unit,
) {
    val context = LocalContext.current
    val viewModel: YummyDroidViewModel = viewModel()
    onViewModelAvailable(viewModel)
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    MainActivityEffects(
        navigationRequest = navigationRequest,
        systemSearchQuery = systemSearchQuery,
        state = state,
        viewModel = viewModel,
        context = context,
        consumeNavigationRequest = consumeNavigationRequest,
        onSystemSearchConsumed = onSystemSearchConsumed,
        onPlayerRouteChanged = onPlayerRouteChanged,
    )

    val appActions = remember(viewModel) {
        createMainActivityAppActions(
            viewModel = viewModel,
            onSettingsChange = onSettingsChange,
            onEnterPictureInPicture = onEnterPictureInPicture,
            onExitApp = onExitApp,
            onProfileNotificationsRequestConsumed = onProfileNotificationsRequestConsumed,
            registerInputActionHandler = registerInputActionHandler,
        )
    }

    YummyDroidTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            LinkedContentProvider(
                request = navigationRequest.takeUnless { isInPictureInPicture },
                state = viewModel.uiState,
                consume = consumeNavigationRequest,
                actions = appActions,
                play = viewModel::playVideo,
            ) {
                YummyDroidApp(
                    state = state,
                    isInPictureInPicture = isInPictureInPicture,
                    canUsePictureInPicture = canUsePictureInPicture,
                    openProfileNotificationsRequest = profileNotificationsOpenRequest,
                    actions = appActions,
                )
            }
        }
    }
}

@Composable
private fun MainActivityEffects(
    navigationRequest: MainActivityRequest?,
    systemSearchQuery: String?,
    state: YummyDroidUiState,
    viewModel: YummyDroidViewModel,
    context: Context,
    consumeNavigationRequest: (MainActivityRequest) -> Boolean,
    onSystemSearchConsumed: () -> Unit,
    onPlayerRouteChanged: (Boolean) -> Unit,
) {
    LaunchedEffect(navigationRequest) {
        if (navigationRequest == null || navigationRequest.linkedContent != null ||
            !consumeNavigationRequest(navigationRequest)
        ) return@LaunchedEffect
        if (navigationRequest.video != null) {
            viewModel.playVideo(navigationRequest.video, navigationRequest.animeTitle)
        } else {
            navigationRequest.animeTarget?.let { viewModel.openAnime(it) }
        }
    }

    LaunchedEffect(systemSearchQuery) {
        val query = systemSearchQuery?.trim().orEmpty()
        if (query.isNotBlank()) {
            viewModel.selectBrowseSection(BrowseSection.Catalog)
            viewModel.updateSearchQuery(query)
            onSystemSearchConsumed()
        }
    }

    LaunchedEffect(state.route) {
        onPlayerRouteChanged(state.route is AppRoute.Player)
    }

    LaunchedEffect(state.auth.profile?.id, state.settings.notificationsEnabled) {
        SubscriptionNotificationScheduler.configureAsync(
            context = context,
            enabled = state.settings.notificationsEnabled && state.auth.profile != null,
        )
    }
}

private fun createMainActivityAppActions(
    viewModel: YummyDroidViewModel,
    onSettingsChange: (AppSettings) -> Unit,
    onEnterPictureInPicture: () -> Unit,
    onExitApp: () -> Unit,
    onProfileNotificationsRequestConsumed: () -> Unit,
    registerInputActionHandler: (((InputActionEvent) -> Boolean)?) -> Unit,
): YummyDroidAppActions {
    return YummyDroidAppActions(
        onQueryChange = viewModel::updateSearchQuery,
        onEditSearchHistory = viewModel::editSearchHistory,
        onSearchSubmitted = viewModel::submitSearchQuery,
        onSearchHistorySelected = viewModel::selectSearchHistoryQuery,
        onRefresh = viewModel::refresh,
        onRetrySimilar = viewModel::retrySimilarTitles,
        onRefreshFilterCatalog = viewModel::refreshFilterCatalog,
        onLoadMoreAnime = viewModel::loadMoreAnime,
        onBrowseSectionChange = viewModel::selectBrowseSection,
        onFiltersChange = viewModel::updateFilters,
        onResetFilters = viewModel::resetFilters,
        onSettingsChange = onSettingsChange,
        onOpenAnime = viewModel::openAnime,
        onResumeFromShelf = viewModel::resumeFromShelf,
        onOpenAnimeTarget = viewModel::openAnime,
        onTitleCatalog = viewModel::openTitleCatalog,
        onSelectVideoGroup = viewModel::selectVideoGroup,
        onPlayVideo = viewModel::playVideo,
        onPlayVideoAt = viewModel::playVideoAt,
        onSelection = viewModel::selectPlayerVideo,
        onFrameSelection = viewModel::selectFrameSelection,
        onChoosePlayerResumePosition = viewModel::choosePlayerResumePosition,
        onRetryVideo = viewModel::retryVideo,
        onRetryMetadata = viewModel::retryMetadata,
        lastVerifiedSite = viewModel.lastVerifiedSite,
        onPlaybackFailed = viewModel::fallbackPlaybackSource,
        onPlaybackStarted = viewModel::confirmPlaybackSource,
        onPlaybackEnded = viewModel::handlePlaybackEnded,
        onPlaybackProgress = viewModel::savePlaybackProgress,
        onPlaybackCheckpoint = viewModel::savePlaybackCheckpoint,
        onPlaybackSeek = viewModel::updatePendingRecoveryPosition,
        onPlaybackIntentChanged = viewModel::updatePendingRecoveryIntent,
        onPlayerControlIntentChanged = viewModel::updatePendingPlaybackIntent,
        onPlayerControlSeek = viewModel::updatePendingPlaybackPosition,
        onConfirmNextTitle = viewModel::confirmNextTitleSuggestion,
        onDismissNextTitle = viewModel::dismissNextTitleSuggestion,
        onResetAnimeWatchProgress = viewModel::resetAnimeWatchProgress,
        onEnterPictureInPicture = onEnterPictureInPicture,
        onLogin = viewModel::login,
        onPasskeyLogin = viewModel::loginWithPasskey,
        onCancelLogin = viewModel::cancelLogin,
        onCaptchaRetry = viewModel::requestCaptchaRetry,
        onCaptchaSolved = viewModel::submitCaptchaResponse,
        onCaptchaCanceled = viewModel::cancelCaptchaChallenge,
        onLogout = viewModel::logout,
        onHistoryModeChange = viewModel::setHistoryMode,
        onClearHistory = viewModel::clearHistory,
        onGuestHistoryAnswer = viewModel::answerGuestHistory,
        communityRepository = viewModel.communityRepository,
        onLoadLibraryHistory = viewModel::loadLibraryHistory,
        onProfileSaved = viewModel::onProfileSaved,
        onSessionActivated = viewModel::onSessionActivated,
        onSessionEnded = viewModel::onSessionEnded,
        onYummyIdReturn = viewModel::verifyYummyIdSession,
        onRetryAccountEdits = viewModel::retryAccountEdits,
        onSetEpisodesWatched = viewModel::setEpisodesWatched,
        onLibraryIndex = viewModel.onLibraryIndex,
        onLibraryMarkChanged = viewModel::onLibraryMarkChanged,
        onMessagesRead = viewModel::onMessagesRead,
        onCommentAdded = viewModel::onCommentAdded,
        onCommentChanged = viewModel::onCommentChanged,
        onSelectAnimeListMark = viewModel::selectAnimeListMark,
        onToggleFavorite = viewModel::toggleFavorite,
        onSetAnimeRating = viewModel::setAnimeRating,
        onAddAnimeComment = viewModel::addAnimeComment,
        onToggleVideoSubscription = viewModel::toggleVideoSubscription,
        onTogglePlayerVideoSubscription = viewModel::togglePlayerVideoSubscription,
        onUnsubscribeVideoSubscription = viewModel::unsubscribeVideoSubscription,
        onRefreshVideoSubscriptions = viewModel::refreshVideoSubscriptions,
        onRefreshProfileNotifications = viewModel::refreshProfileNotifications,
        onLoadMoreProfileNotifications = viewModel::loadMoreProfileNotifications,
        onMarkProfileNotificationRead = viewModel::markProfileNotificationRead,
        onMarkAllProfileNotificationsRead = viewModel::markAllProfileNotificationsRead,
        onDeleteProfileNotification = viewModel::deleteProfileNotification,
        onDeleteSelectedProfileNotifications = viewModel::deleteSelectedProfileNotifications,
        onResolveSampledDownloadQualities = viewModel::resolveSampledDownloadQualities,
        onDownloadAllVideos = viewModel::downloadAllVideosForOffline,
        onDeleteOfflineVideo = viewModel::deleteOfflineVideo,
        onDeleteOfflineAnime = viewModel::deleteOfflineAnime,
        onClearAppContentCache = viewModel::clearAppContentCache,
        onRefreshAppContentCacheSize = viewModel::refreshAppContentCacheSize,
        onRefreshOfflineDownloads = viewModel::refreshOfflineDownloads,
        onClearDownloadHistory = viewModel::clearDownloadHistory,
        onCancelDownload = viewModel::cancelDownload,
        onPauseDownload = viewModel::pauseDownload,
        onResumeDownload = viewModel::resumeDownload,
        onCheckForUpdates = viewModel.updates::checkManually,
        onCloseUpdateCheck = viewModel.updates::closeManual,
        onDismissUpdatePrompt = viewModel.updates::dismissPrompt,
        onConsumePlayerNotice = viewModel::consumePlayerNotice,
        onBack = viewModel::navigateBack,
        onExitApp = onExitApp,
        onProfileNotificationsRequestConsumed = onProfileNotificationsRequestConsumed,
        registerInputActionHandler = registerInputActionHandler,
    )
}
// MainActivityInputRouter
internal class MainActivityInputRouter(
    private val onKeyBackHandled: () -> Unit = {},
    uptimeMillis: () -> Long = SystemClock::uptimeMillis,
) {
    private var handler: ((InputActionEvent) -> Boolean)? = null
    private val motion = MotionNavigation(uptimeMillis)
    private var hadPointerInputSinceNavigation = false
    private val keys = NavigationKeys()

    fun setHandler(updatedHandler: ((InputActionEvent) -> Boolean)?) {
        if (handler !== updatedHandler) cancelPendingKeys()
        handler = updatedHandler
    }

    fun cancelPendingKeys() = keys.cancelPending()

    fun interceptKeyEvent(event: KeyEvent, playerActive: Boolean = false, tvNavigation: Boolean = false): Boolean? {
        val target = when {
            handler == null -> null
            playerActive -> NavigationKeys.BackTarget.Player
            tvNavigation -> NavigationKeys.BackTarget.Television
            else -> null
        }
        return keys.intercept(event, target) { action ->
            val handled = dispatchAction(event, action)
            if (handled && action == InputAction.Back) onKeyBackHandled()
            if (MainActivityInputPolicy.resetsPointerInputNavigation(action)) {
                hadPointerInputSinceNavigation = false
            }
            handled
        }
    }

    fun finishSystemDispatch(event: KeyEvent, handledBySystem: Boolean): Boolean {
        // An edge is not lost focus. Never replay an unhandled arrow as a restore command.
        return handledBySystem || (event.action == KeyEvent.ACTION_DOWN &&
            MainActivityInputPolicy.isDirectionalAction(inputActionForKeyCode(event.keyCode)))
    }

    fun recordTouchEvent(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelPendingKeys()
            hadPointerInputSinceNavigation = true
        }
    }

    fun consumeGenericMotionEvent(event: MotionEvent, dispatchKey: (KeyEvent) -> Boolean): Boolean =
        motion.dispatch(event, dispatchKey)

    fun handleBackPressed() {
        cancelPendingKeys()
        handler?.invoke(InputActionEvent(InputAction.Back, followsPointerInput = hadPointerInputSinceNavigation))
    }

    private fun dispatchAction(event: KeyEvent, action: InputAction): Boolean {
        return handler?.invoke(
            InputActionEvent(
                action = action,
                repeatCount = event.repeatCount,
                followsPointerInput = hadPointerInputSinceNavigation,
            ),
        ) == true
    }
}

private class MotionNavigation(private val uptimeMillis: () -> Long) {
    private var lastMotionNavigationAt = 0L

    fun dispatch(event: MotionEvent, dispatchKey: (KeyEvent) -> Boolean): Boolean {
        val action = motionAction(event) ?: return false
        val keyCode = action.directionalKeyCode ?: return false
        val now = uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        val handled = dispatchKey(down)
        dispatchKey(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
        return handled
    }

    private fun motionAction(event: MotionEvent): InputAction? {
        if (event.action != MotionEvent.ACTION_MOVE || !event.hasNavigationSource()) return null
        val now = uptimeMillis()
        if (now - lastMotionNavigationAt < MOTION_NAVIGATION_THROTTLE_MILLIS) return null
        val inputAction = MainActivityInputPolicy.actionForAxes(
            hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X),
            hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y),
            x = event.getAxisValue(MotionEvent.AXIS_X),
            y = event.getAxisValue(MotionEvent.AXIS_Y),
        )
        if (inputAction != null) {
            lastMotionNavigationAt = now
        }
        return inputAction
    }

    private fun MotionEvent.hasNavigationSource(): Boolean {
        return (source and InputDevice.SOURCE_CLASS_JOYSTICK) != 0 ||
            (source and InputDevice.SOURCE_DPAD) != 0 ||
            (source and InputDevice.SOURCE_GAMEPAD) != 0
    }
}

internal object MainActivityInputPolicy {
    fun actionForAxes(
        hatX: Float,
        hatY: Float,
        x: Float,
        y: Float,
    ): InputAction? {
        return when {
            hatX <= -HAT_AXIS_THRESHOLD || x <= -STICK_AXIS_THRESHOLD -> InputAction.Left
            hatX >= HAT_AXIS_THRESHOLD || x >= STICK_AXIS_THRESHOLD -> InputAction.Right
            hatY <= -HAT_AXIS_THRESHOLD || y <= -STICK_AXIS_THRESHOLD -> InputAction.Up
            hatY >= HAT_AXIS_THRESHOLD || y >= STICK_AXIS_THRESHOLD -> InputAction.Down
            else -> null
        }
    }

    fun resetsPointerInputNavigation(action: InputAction): Boolean {
        return action in pointerResetActions
    }

    fun isDirectionalAction(action: InputAction?): Boolean {
        return action in directionalActions
    }

    private val pointerResetActions = setOf(
        InputAction.Up,
        InputAction.Down,
        InputAction.Left,
        InputAction.Right,
        InputAction.Confirm,
    )
    private val directionalActions = setOf(
        InputAction.Up,
        InputAction.Down,
        InputAction.Left,
        InputAction.Right,
    )
}

private const val MOTION_NAVIGATION_THROTTLE_MILLIS = 180L
private const val HAT_AXIS_THRESHOLD = 0.5f
private const val STICK_AXIS_THRESHOLD = 0.65f
// MainActivityRequest
internal class MainActivityRequest(
    val searchQuery: String? = null,
    val openSearch: Boolean = false,
    val openProfileNotifications: Boolean = false,
    val animeTarget: AnimeOpenTarget? = null,
    val animeTitle: String = "",
    val video: VideoVariant? = null,
    val linkedContent: LinkedContent? = null,
)

internal fun Intent.toMainActivityRequest(): MainActivityRequest {
    if (action == ACTION_OPEN_SEARCH) return MainActivityRequest(openSearch = true)
    if (action == Intent.ACTION_SEARCH) {
        return MainActivityRequest(searchQuery = getStringExtra(SearchManager.QUERY)?.trim()?.takeIf { it.isNotBlank() })
    }
    if (action == Intent.ACTION_VIEW) {
        return requestForAppLink(dataString)
    }
    val smokeVideo = castSmokeVideo()
    return MainActivityRequest(
        openProfileNotifications = requestsProfileNotifications(),
        animeTarget = extras.animeTargetExtra(),
        animeTitle = if (smokeVideo != null) "Cast receiver UI" else "",
        video = smokeVideo,
    )
}

private fun Bundle?.animeTargetExtra(): AnimeOpenTarget? {
    return this?.getLong(EXTRA_ANIME_ID, 0L)?.takeIf { it > 0L }?.let { AnimeOpenTarget(animeId = it) }
}

// The exported activity must never turn arbitrary extras into a stream. The debug-only
// Cast receiver smoke test uses one fixed fixture and does not send an ACTION_VIEW.
private fun Intent.castSmokeVideo(): VideoVariant? {
    if (!BuildConfig.DEBUG || data != null) return null
    if (action != null && action != Intent.ACTION_MAIN) return null
    val fixture = "https://storage.googleapis.com/shaka-demo-assets/angel-one-hls/hls.m3u8"
    if (extras?.getString(EXTRA_VIDEO_URL) != fixture) return null
    return VideoVariant(
        id = 90001L,
        animeId = 90000L,
        player = "Cast",
        dubbing = "Test",
        episode = "1",
        url = fixture,
        index = 1,
        durationSeconds = null,
        views = 0L,
    )
}

private const val EXTRA_ANIME_ID = "anime_id"
internal const val EXTRA_VIDEO_URL = "video_url"
