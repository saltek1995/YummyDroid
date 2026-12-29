package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import me.yummydroid.app.R
import me.yummydroid.app.data.PreferredQuality

internal enum class SettingsChildDialog {
    Appearance, CardSize, HomeSectionOrder, DetailsSectionOrder,
    InterfaceMode, InterfaceScale, UiLanguage, ContentLanguage,
    Quality, Decoder, Buffer, Speed, Seek, SubtitleAppearance, SubtitleSize, PlaybackTiming,
    ClearCache, ImageCache,
    History, ClearHistory, Domains, Help, About, Update,
}

internal class SettingsNavigationState(choosing: MutableState<Boolean>) {
    var choosingSection by choosing
    var child by mutableStateOf<SettingsChildDialog?>(null)
        private set

    fun open(target: SettingsChildDialog) {
        choosingSection = false
        child = target
    }

    fun dismiss() {
        choosingSection = false
        child = if (child == SettingsChildDialog.Update) SettingsChildDialog.About else null
    }
}

@Composable
internal fun rememberSettingsNavigation(session: Any? = null): SettingsNavigationState {
    val choosing = rememberSaveable(session) { mutableStateOf(false) }
    return remember(session, choosing) { SettingsNavigationState(choosing) }
}

internal class SettingsEntry(val title: String, val field: SettingsEditor)

// A row and its open dialog always resolve the same current binding. Retain the identifier
// alone in navigation state, so a change of value, language or viewer cannot leave stale callbacks.
@Composable
internal fun SettingsMenu.editor(target: SettingsChildDialog, check: (() -> Unit)? = null): SettingsEntry? {
    fun entry(title: String, editor: SettingsEditor?) = editor?.let { SettingsEntry(title, it) }

    return when (target) {
        SettingsChildDialog.Appearance -> entry(
            uiText(R.string.appearance_title),
            client.theme.picker({ it.localizedTitle() }, { AppearanceSwatch(it) }),
        )
        SettingsChildDialog.CardSize -> entry(
            uiText(R.string.ui_card_size),
            client.posterSize.picker({ it.localizedTitle() }),
        )
        SettingsChildDialog.HomeSectionOrder -> entry(client.home.homeTitle(), client.home.homeEditor())
        SettingsChildDialog.DetailsSectionOrder -> entry(client.details.detailsTitle(), client.details.detailsEditor())
        SettingsChildDialog.InterfaceMode -> entry(uiText(R.string.interface_mode_title), appearance.layout)
        SettingsChildDialog.InterfaceScale -> entry(uiText(R.string.ui_interface_scale), client.scale)
        SettingsChildDialog.UiLanguage -> entry(uiText(R.string.language_interface), client.interfaceLanguage.picker({ client.interfaceLanguageLabel(it) }))
        SettingsChildDialog.ContentLanguage -> entry(uiText(R.string.language_content), client.contentLanguage.picker({ it.localizedTitle() }))
        SettingsChildDialog.Quality -> entry(uiText(R.string.ui_default_quality), client.quality.qualityPicker())
        SettingsChildDialog.Decoder -> entry(uiText(R.string.ui_decoder), playback.decoder)
        SettingsChildDialog.Buffer -> entry(uiText(R.string.ui_buffer_size), playback.buffer)
        SettingsChildDialog.Speed -> entry(
            uiText(R.string.settings_playback_speed),
            client.speed.picker({ client.speedLabel(it) }),
        )
        SettingsChildDialog.Seek -> entry(
            uiText(R.string.settings_seek_step), client.seek.picker({ uiText(R.string.player_seek_seconds, it) }),
        )
        SettingsChildDialog.SubtitleAppearance -> entry(uiText(R.string.subtitle_style_title), playback.subtitleStyle)
        SettingsChildDialog.SubtitleSize -> entry(
            uiText(R.string.settings_subtitle_size), playback.subtitleSize?.picker({ "${(it * 100).toInt()} %" }),
        )
        SettingsChildDialog.PlaybackTiming -> entry(uiText(R.string.playback_timing), client.timing)
        SettingsChildDialog.ClearCache -> storage.clearData?.let { data ->
            entry(uiText(R.string.preview_clear_data), SettingsEditor({ data.size }) { title, dismiss ->
                ClearDataDialog(title, data.clear, dismiss)
            })
        }
        SettingsChildDialog.ImageCache -> storage.imageCache?.let { cache ->
            entry(uiText(R.string.settings_image_cache), SettingsEditor({ uiText(R.string.settings_image_cache_summary) }) { title, dismiss ->
                ImageCacheSettings(title, cache, dismiss)
            })
        }
        SettingsChildDialog.History -> history?.site?.let { site ->
            entry(uiText(R.string.settings_site_history), SettingsEditor({ uiText(R.string.settings_sync_summary) }) { title, dismiss ->
                HistorySettings(title, site, dismiss)
            })
        }
        SettingsChildDialog.ClearHistory -> history?.let { actions ->
            entry(uiText(R.string.settings_clear_history), SettingsEditor({ uiText(R.string.settings_local_history_summary) }) { title, dismiss ->
                ClearHistoryDialog(title, actions.onClear, dismiss)
            })
        }
        SettingsChildDialog.Domains -> entry(uiText(R.string.ui_site_domains), application.domains)
        SettingsChildDialog.Help -> application.help?.let { help ->
            entry(uiText(R.string.help_title), SettingsEditor({ uiText(R.string.help_diagnostics) }) { _, dismiss -> help(dismiss) })
        }
        SettingsChildDialog.About -> entry(
            uiText(R.string.about_app_title), SettingsEditor({ application.version ?: uiText(R.string.settings_about_summary) }) { _, dismiss ->
                application.about(dismiss, check)
            },
        )
        SettingsChildDialog.Update -> null // Updates are opened from About only.
    }
}

private fun <T> SettingsValue<T>.choices(options: List<T>) = SettingsChoices(value, options, change)

private fun SettingsValue<PreferredQuality>.qualityPicker() =
    choices(PreferredQuality.entries).picker({ quality ->
        if (quality == PreferredQuality.Auto) uiText(R.string.ui_auto)
        else quality.title
    })

@Composable
internal fun SettingsMenu.SettingsChildDialogHost(
    child: SettingsChildDialog?,
    open: (SettingsChildDialog) -> Unit,
    dismiss: () -> Unit,
) {
    if (child == null) return
    val updates = application.updates
    val check = updates?.check?.let { runCheck ->
        {
            open(SettingsChildDialog.Update)
            runCheck()
        }
    }
    // Keep About mounted under the update check to retain scroll position and D-pad focus.
    val owner = if (child == SettingsChildDialog.Update) SettingsChildDialog.About else child
    val entry = editor(owner, check)
    if (entry == null) {
        LaunchedEffect(child) { dismiss() }
        return
    }
    entry.field.dialog(entry.title, dismiss)
    if (child == SettingsChildDialog.Update) updates?.dialog?.invoke(dismiss, check)
}
