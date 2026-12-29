package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.yummydroid.app.R

@Composable
internal fun DesktopSettings(state: DesktopState, frame: DesktopFrame, onDismiss: () -> Unit) {
    val formatSize = rememberByteSizeFormatter()
    val preferences = state.preferences
    val player = preferences.player
    val session = state.sessionRevision
    val owner = state.profile?.id
    val historyOwner = state.context
    val client = preferences.current.clientSettings(
        change = { next -> if (state.sessionRevision == session) state.saveSettings(next) },
    )
    SettingsRoot(
        menu = SettingsMenu(
            client = client,
            playback = SettingsMenu.Playback(
                subtitleSize = client.subtitleSize(player.client.subtitleAppearance.sizePercent / 100.0, DesktopPlayerOptions.subtitleChoices),
                fullscreen = SettingsToggle(player.fullscreen, preferences::changeFullscreen),
            ),
            storage = SettingsMenu.Storage(
                resumeVisibility = { preferences.resumeVisibility },
                discussions = {
                    val copies = LocalSocialCopies.current?.takeIf { it.profileId == owner }
                        ?: remember(state, session) { state.socialCopies() }
                    copies.threads
                },
                autoExport = {
                    ClientAutoExportSettings(
                        preferences.exportFolder(owner),
                        isCurrent = { state.sessionRevision == session && state.profile?.id == owner },
                    ) { result ->
                        val title = uiText(R.string.auto_export_folder)
                        val launch: (java.io.File?) -> Unit = { initial ->
                            result(chooseDesktopExportDirectory(title, initial))
                        }
                        launch
                    }
                },
                imageCache = SettingsMenu.ImageCache(
                    size = { formatSize(desktopImageCacheBytes()) },
                    clear = ::clearDesktopImageCache,
                ),
            ),
            history = SettingsMenu.History(
                signedIn = state.profile != null,
                mode = state.historyMode,
                onChange = { state.setHistoryMode(it, session) },
                onClear = { state.clearHistory(historyOwner) },
            ),
            statuses = client.statuses(),
            application = SettingsMenu.Application(
                about = { dismiss, check ->
                    DesktopControlsGuide(
                        preferences.current.seekSeconds,
                        ClientAboutUpdates(check, client.automaticUpdates),
                        dismiss,
                    )
                },
                updates = SettingsMenu.Updates(state.updates::checkManually) { dismiss, retry ->
                    DesktopUpdateDialog(state.updates, frame.close, dismiss, onRetry = retry)
                },
            ),
        ),
        navigation = rememberSettingsNavigation(session),
        onDismiss = onDismiss,
    )
}
