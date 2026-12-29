package me.yummydroid.app.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.util.Consumer
import androidx.lifecycle.viewmodel.compose.viewModel
import me.yummydroid.app.AppRoute
import me.yummydroid.app.ClientStartup
import me.yummydroid.app.PersonalFeedStorage
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.contentContext
import me.yummydroid.app.isTelevisionDevice

internal val LocalPersonalFeedOpen = compositionLocalOf<MutableState<Boolean>?> { null }

// Runtime objects are recreated with the Activity. Use only stable values in the saved-state key.
@Composable
private fun <T> withFeedSession(state: YummyDroidUiState, content: @Composable () -> T): T {
    val session = state.contentContext()
    return key(session.profileId, session.sessionRevision, session.language.name, session.offline) { content() }
}

@Composable
internal fun rememberPersonalFeedOpen(state: YummyDroidUiState): MutableState<Boolean> =
    withFeedSession(state) { rememberSaveable { mutableStateOf(false) } }

@Composable
internal fun PersonalFeedHost(
    state: YummyDroidUiState,
    actions: YummyDroidAppActions,
    modal: YummyDroidAppModalState,
    blocked: Boolean,
) {
    val open = LocalPersonalFeedOpen.current ?: return
    val returnToMenu = LocalSiteMenuReturn.current
    var openedOnLaunch by withFeedSession(state) { rememberSaveable { mutableStateOf(false) } }
    fun closeFeed() {
        open.value = false
        openedOnLaunch = false
    }
    val context = LocalContext.current
    val activity = context.findActivity() as? ComponentActivity
    val repository = LocalCommunity.current?.repository
    val storage = remember(context) { PersonalFeedStorage(context) }
    // This lives above the pager and account keys. Returning from a title cannot restart the feed.
    var pending by rememberSaveable { mutableStateOf(activity?.intent.isViewerLauncherIntent()) }
    val interrupted = blocked || repository == null || state.forcedOfflineMode ||
        state.route != AppRoute.Home || LocalLinkedContent.current != null
    if (activity != null && (pending || open.value)) {
        DisposableEffect(activity, open) {
            val listener = Consumer<Intent> {
                if (!it.isViewerLauncherIntent()) {
                    pending = false
                    closeFeed()
                }
            }
            activity.addOnNewIntentListener(listener)
            onDispose { activity.removeOnNewIntentListener(listener) }
        }
    }
    if (pending && activity != null) {
        // StartupViewerChooser is composed first. Wait for its account selection before reading preferences.
        val choosing = if (context.isTelevisionDevice() && actions.communityRepository != null) {
            viewModel<StartupViewerModel>(viewModelStoreOwner = activity) {
                StartupViewerModel(activity.intent.isViewerLauncherIntent() && context.askViewerOnLaunch)
            }.phase != StartupViewerModel.Phase.Finished
        } else false
        val startup = state.clientStartup(interrupted || open.value, choosing, LocalWindowInfo.current.isWindowFocused)
        val navigation = LocalAppNavigationController.current
        LaunchedEffect(open, startup) {
            val result = startup.prepareFeed(storage::openFeedOnLaunch) {
                pending && navigation.activeModalInputActionHandler(AppScreenKey.Home, null) == null
            }.finish()
            if (result == ClientStartup.Feed.Open) {
                openedOnLaunch = true
                open.value = true
            }
            if (result != ClientStartup.Feed.Wait) pending = false
        }
    }
    if (!open.value) return
    if (interrupted) {
        LaunchedEffect(open) { closeFeed() }
        return
    }
    val pages = LocalCatalogNavigation.current
    if (pages != null) {
        LaunchedEffect(open) {
            pages.open(CatalogTarget.Feed, origin = if (openedOnLaunch) CatalogOrigin.Parent else CatalogOrigin.Menu)
            closeFeed()
        }
        return
    }
    withFeedSession(state) {
        PersonalFeedDialog(
            state = state,
            repository = repository,
            storage = storage,
            loadHistory = actions.onLoadLibraryHistory,
            onOpenAnime = {
                closeFeed()
                actions.onOpenAnime(it)
            },
            onSignIn = {
                closeFeed()
                modal.openLogin()
            },
            onOpenPrimary = {
                closeFeed()
                actions.onBrowseSectionChange(it)
            },
            onDismiss = {
                if (!openedOnLaunch) returnToMenu?.value = SiteMenuAction.Home
                closeFeed()
            },
        )
    }
}
