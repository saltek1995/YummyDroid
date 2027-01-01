package me.yummydroid.app.ui

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.edit
import androidx.core.util.Consumer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.AppRoute
import me.yummydroid.app.ClientStartup
import me.yummydroid.app.EXTRA_VIDEO_URL
import me.yummydroid.app.MainActivityRequest
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.SavedAccounts
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.toMainActivityRequest

private const val ASK_ON_LAUNCH = "ask_on_launch"

private fun Context.viewerPreferences() =
    applicationContext.getSharedPreferences("yummydroid_viewer_choice", Context.MODE_PRIVATE)

internal var Context.askViewerOnLaunch: Boolean
    get() = viewerPreferences().getBoolean(ASK_ON_LAUNCH, false)
    set(value) = viewerPreferences().edit { putBoolean(ASK_ON_LAUNCH, value) }

@Composable
internal fun StartupViewerSetting() {
    val context = LocalContext.current
    var checked by remember(context) { mutableStateOf(context.askViewerOnLaunch) }
    SettingsSwitchRow(uiText(R.string.startup_viewer_setting), checked) {
        checked = it
        context.askViewerOnLaunch = it
    }
}

internal fun Intent?.isViewerLauncherIntent(): Boolean {
    if (this == null || action != Intent.ACTION_MAIN || carriesViewerTarget()) return false
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return false
    if (!hasCategory(Intent.CATEGORY_LAUNCHER) && !hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)) return false
    return !toMainActivityRequest().hasDestination()
}

private fun Intent.carriesViewerTarget() =
    data != null || type != null || clipData != null || selector != null || hasExtra(EXTRA_VIDEO_URL)

private fun MainActivityRequest.hasDestination() =
    openProfileNotifications || openSearch || searchQuery != null || video != null || animeTarget != null || linkedContent != null

/** Activity-scoped so recreation or returning home cannot start a second choice. */
internal class StartupViewerModel(eligible: Boolean) : ViewModel() {
    enum class Phase { Pending, Showing, Finished }

    var phase by mutableStateOf(if (eligible) Phase.Pending else Phase.Finished)
        private set

    fun finish() {
        phase = Phase.Finished
    }

    suspend fun update(
        blocked: Boolean,
        loading: Boolean,
        focused: Boolean,
        hasSavedAccounts: suspend () -> Boolean,
    ) {
        if (blocked) {
            finish()
            return
        }
        if (phase != Phase.Pending || loading || !focused) return
        val saved = hasSavedAccounts()
        // A new intent can take ownership while the account list is being read.
        if (phase == Phase.Pending) phase = if (saved) Phase.Showing else Phase.Finished
    }
}

internal fun YummyDroidUiState.clientStartup(
    blocked: Boolean, choosing: Boolean = false, focused: Boolean = true,
) = ClientStartup(
    section = homeSection, viewer = auth.profile?.id, offline = forcedOfflineMode,
    authFailed = auth.error != null, restoring = auth.loading, choosing = choosing, focused = focused,
    interrupted = blocked || route != AppRoute.Home || canNavigateBack,
)

@Composable
internal fun StartupViewerChooser(
    state: YummyDroidUiState,
    actions: YummyDroidAppActions,
    modalState: YummyDroidAppModalState,
    blocked: Boolean,
) {
    val context = LocalContext.current
    if (!context.isTelevisionDevice()) return
    val activity = context.findActivity() as? ComponentActivity ?: return
    val repository = actions.communityRepository ?: return
    val model = viewModel<StartupViewerModel>(viewModelStoreOwner = activity) {
        StartupViewerModel(activity.intent.isViewerLauncherIntent() && context.askViewerOnLaunch)
    }
    if (model.phase == StartupViewerModel.Phase.Finished) return

    val interrupted = observeStartupViewer(activity, model, state, blocked)
    if (model.phase != StartupViewerModel.Phase.Showing || interrupted || state.auth.loading) return
    SavedAccountsDialog(
        repository = repository,
        profile = state.auth.profile,
        onSignedIn = actions.onSessionActivated,
        onAddAccount = {
            model.finish()
            modalState.openLogin()
        },
        onDismiss = model::finish,
        choosingViewer = true,
    )
}

@Composable
private fun observeStartupViewer(
    activity: ComponentActivity,
    model: StartupViewerModel,
    state: YummyDroidUiState,
    blocked: Boolean,
): Boolean {
    val context = LocalContext.current
    DisposableEffect(activity, model) {
        val listener = Consumer<Intent> { if (!it.isViewerLauncherIntent()) model.finish() }
        activity.addOnNewIntentListener(listener)
        onDispose { activity.removeOnNewIntentListener(listener) }
    }
    val navigation = LocalAppNavigationController.current
    val view = LocalView.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val interrupted = state.clientStartup(
        blocked || LocalLinkedContent.current != null ||
            navigation.activeModalInputActionHandler(AppScreenKey.Home, null) != null,
    ).blocked
    LaunchedEffect(model, interrupted, state.auth.loading, focused) {
        model.update(interrupted, state.auth.loading, focused) {
            val saved = withContext(Dispatchers.IO) { SavedAccounts(context).profiles().isNotEmpty() }
            saved && navigation.ownsFocus(view)
        }
    }
    return interrupted
}
