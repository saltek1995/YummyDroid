package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

@Composable
internal fun ProfileNavigationFixture(
    repository: YummyAnimeRepository,
    profile: UserProfile?,
    language: ContentLanguage,
    offline: Boolean = false,
    entry: ProfileArea? = null,
    appearance: AppAppearance = AppAppearance.Classic,
    modal: YummyDroidAppModalState? = null,
) {
    val state = remember(profile, offline) {
        YummyDroidUiState(auth = AuthUiState(profile), schedule = LoadState.Ready(emptyList()),
            forcedOfflineMode = offline, offlineEntries = LoadState.Ready(emptyList()))
    }
    val actions = remember(repository) { noOpActions(repository = repository) }
    val community = remember(repository, profile) {
        CommunityContext(repository, profile, actions.onMessagesRead, actions.onCommentAdded, actions.onCommentChanged)
    }
    var open by remember { mutableStateOf(true) }
    CompositionLocalProvider(
        LocalCommunity provides community.takeUnless { offline },
        LocalViewerId provides profile?.id,
        LocalAppNavigationController provides remember { AppNavigationController() },
        LocalUiLanguage provides language,
    ) {
        YummyDroidTheme {
            AppAppearanceTheme(appearance) {
                YummyDroidAppDialogHost(
                    state,
                    YummyDroidAppDialogRuntime(
                        context = LocalContext.current,
                        actions = actions,
                        openProfileNotificationsRequest = 0,
                        loginDialogOpen = false,
                        profileDialogOpen = modal?.profileDialogOpen ?: open,
                        profileEntry = modal?.profileEntry ?: entry,
                        profileVisit = modal?.profileVisit.orEmpty(),
                        hasSubscriptionReturn = modal?.hasSubscriptionReturn == true,
                        onOpenSubscribedAnime = { modal?.openSubscribedAnime(state, it) },
                        settingsDialogOpen = false,
                        pendingUpdate = null,
                        onLoginDialogOpenChange = {},
                        onProfileDialogOpenChange = { if (modal != null) modal.profileDialogOpen = it else open = it },
                        onSettingsDialogOpenChange = {},
                        onAutoUpdatePromptDismissed = {},
                    ),
                )
            }
        }
    }
}

internal fun profileNavigationApi(respond: (Request) -> String): YummyAnimeApi {
    val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        request.profileResponse(respond(request))
    }.build()
    return YummyAnimeApi(client)
}

private fun Request.profileResponse(payload: String): Response = Response.Builder()
    .request(this)
    .protocol(Protocol.HTTP_1_1)
    .code(200)
    .message("OK")
    .body("""{"response":$payload}""".toResponseBody())
    .build()
