package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalWindowInfo
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.LoginVerification
import me.yummydroid.app.loginVerification
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile

@Composable
internal fun DesktopProfile(
    profile: UserProfile?,
    signInNotice: String?,
    onLogout: suspend () -> Unit,
    onPage: (ClientAccountPage) -> Unit,
    onDismiss: () -> Unit,
    preferred: ProfileMenuEntry = ProfileMenuEntry.Library,
    openBrowser: (String) -> Unit = { url -> Desktop.getDesktop().browse(URI(url)) },
    onSiteReturn: () -> Unit = {},
    menuScroll: ScrollState? = null,
) = key(profile?.id) {
    val language = LocalUiLanguage.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun save(action: suspend () -> Unit) {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: DesktopAccountProblem) {
                error = problem.message
            } catch (_: Exception) {
                error = desktopText(language, R.string.saved_accounts_switch_error)
            } finally {
                saving = false
            }
        }
    }

    fun dismiss() {
        if (!saving) onDismiss()
    }

    val window = LocalWindowInfo.current
    var visit by remember { mutableStateOf<Job?>(null) }
    fun openYummyId(url: String) {
        visit?.cancel()
        error = null
        visit = scope.launch {
            try {
                browseYummyIdAccount(url, openBrowser) { window.isWindowFocused }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = desktopText(language, R.string.window_open_failed)
                return@launch
            }
            onSiteReturn()
        }
    }

    ClientProfileRoot(
        menu = ProfileMenuModel(profile, ProfilePairing.ShowCode),
        scroll = menuScroll ?: rememberScrollState(),
        preferred = preferred,
        onOpenPage = onPage,
        onOpenSite = {
            profile?.let { user ->
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { openBrowser(user.siteProfileUrl(DEFAULT_SITE_BASE_URL)) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = desktopText(language, R.string.ui_could_not_open_the_site)
                    }
                }
            }
        },
        onLogout = { save(onLogout) },
        onDismiss = ::dismiss,
        enabled = !saving,
        signInNotice = signInNotice,
        error = error,
        onYummyId = ::openYummyId,
    )
}

internal suspend fun browseYummyIdAccount(
    url: String, openBrowser: (String) -> Unit, isWindowFocused: () -> Boolean,
) = coroutineScope {
    // Windows may transfer focus before Desktop.browse returns. Observe both edges from the start.
    val returned = launch(start = CoroutineStart.UNDISPATCHED) {
        snapshotFlow(isWindowFocused).dropWhile { it }.first { it }
    }
    withContext(Dispatchers.IO) { openBrowser(url) }
    returned.join()
}

@Composable
internal fun DesktopLoginDialog(
    state: DesktopState, route: ClientAccountPage.SignIn, onPage: (ClientAccountPage) -> Unit, onDismiss: () -> Unit,
) = key(state, state.sessionRevision) {
    val scope = rememberCoroutineScope()
    val language = LocalUiLanguage.current
    val revision = state.sessionRevision
    val verification = LocalCaptchaRetry.current
    var attempt by remember { mutableStateOf<Any?>(null) }
    var signingIn by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun signIn(login: String, password: String, remember: Boolean) {
        if (signingIn) return
        val owner = Any()
        attempt = owner
        signingIn = true
        error = null
        scope.launch {
            try {
                val session = state.catalog.login(login, password)
                currentCoroutineContext().ensureActive()
                committing = true
                state.login(session.profile, session.token, remember, revision, route.rememberOutgoing == true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: DesktopAccountProblem) {
                error = problem.message
            } catch (challenge: CaptchaRequiredException) {
                val result = challenge.loginVerification(
                    request = verification,
                    isCurrent = { scope.isActive && state.sessionRevision == revision && attempt === owner },
                    repeatLogin = { signIn(login, password, remember) },
                )
                error = result.errorText(language)
            } catch (_: Exception) {
                error = desktopText(language, R.string.desktop_login_failed)
            } finally {
                committing = false
                signingIn = false
            }
        }
    }

    ProfileLoginForm(
        busy = signingIn,
        error = error,
        onLogin = ::signIn,
        onPhoneLogin = route.phoneAction(true, onPage),
        dialog = LoginDialogOptions(
            onDismiss = { if (!committing) onDismiss() },
            rememberLabel = uiText(R.string.saved_accounts_remember_computer),
            emailDialog = { request, email, onBack ->
                DesktopAccountForms(
                    state.catalog.api, request.mode, null, null, onPasswordChanged = { false },
                    onDismiss = onBack, initialEmail = email,
                )
            },
        ),
    )
}

private fun LoginVerification.errorText(language: ContentLanguage): String? = when (this) {
    LoginVerification.AwaitingAnswer -> null
    LoginVerification.WebsiteRequired -> desktopText(language, R.string.desktop_captcha_required)
    LoginVerification.NotRequested -> desktopText(language, R.string.desktop_login_captcha_required)
}
