package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.ClientAccountRequests
import me.yummydroid.app.data.ClientPasswordSession
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.YummyAnimeApi

@Composable
internal fun DesktopAccountForms(
    api: YummyAnimeApi,
    mode: AccountFormMode,
    token: String?,
    viewerId: Long?,
    onPasswordChanged: suspend (String?) -> Boolean,
    onDismiss: (String?) -> Unit,
    initialEmail: String = "",
) = key(api, mode, token, viewerId) {
    val commit = rememberUpdatedState(onPasswordChanged)
    val requests = remember {
        ClientAccountRequests(api) {
            token?.let { ClientPasswordSession(it, commit.value) { commit.value(null) } }
        }
    }
    CompositionLocalProvider(LocalArticleScroll provides null) {
        ClientAccountDialog(
            mode = mode,
            requests = requests,
            sessionAvailable = !token.isNullOrBlank() && viewerId != null && viewerId > 0,
            onDismiss = onDismiss,
            initialEmail = initialEmail,
            onOpenSite = { path ->
                withContext(Dispatchers.IO) { Desktop.getDesktop().browse(URI(sitePageUrl(DEFAULT_SITE_BASE_URL, path))) }
            },
        )
    }
}
