package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

internal enum class SettingsSection {
    Interface,
    Player,
    EpisodeCompletion,
    Storage,
    Discussions,
    History,
    Statuses,
    Notifications,
    Network,
    Application,
    ;

    val title
        get() = when (this) {
            Interface -> R.string.ui_settings_interface_and_catalog
            Player -> R.string.ui_settings_player
            EpisodeCompletion -> R.string.settings_episode_completion
            Storage -> R.string.ui_settings_downloads_and_storage
            Discussions -> R.string.saved_threads_title
            History -> R.string.ui_browse_history
            Statuses -> R.string.ui_settings_viewing_statuses
            Notifications -> R.string.ui_notifications
            Network -> R.string.ui_settings_network_and_app
            Application -> R.string.settings_application
        }
}

@Composable
internal fun SettingsNavigation(
    sections: List<SettingsSection>,
    navigation: SettingsNavigationState,
    content: @Composable (SettingsSection, (SettingsChildDialog) -> Unit) -> Unit,
) {
    var selection by rememberSaveable { mutableStateOf(SettingsSection.Interface) }
    val current = selection.takeIf { it in sections } ?: sections.first()
    val targets = remember(sections) { sections.associateWith { FocusRequester() } }
    val inputMode = LocalInputModeManager.current
    val focusTarget = remember { mutableStateOf<SettingsSection?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val wide = maxWidth >= 600.dp * fontScale
        val pages = if (wide) listOf(current) else sections
        // The first group starts at zero. Each subsequent group has a heading, then its controls.
        val scroll = key(wide) { rememberLazyListState(initialFirstVisibleItemIndex = pages.indexOf(current) * 2) }
        val heading by remember(scroll, pages) {
            derivedStateOf { pages.getOrNull((scroll.firstVisibleItemIndex + 1) / 2) ?: pages.first() }
        }
        val select: (SettingsSection) -> Unit = { section ->
            selection = section
            scroll.requestScrollToItem(if (wide) 0 else sections.indexOf(section) * 2)
            if (inputMode.inputMode == InputMode.Keyboard) focusTarget.value = section
        }
        if (navigation.choosingSection) {
            SettingsPickerDialog(
                title = uiText(R.string.ux_sections),
                options = sections,
                selected = current,
                optionTitle = { uiText(it.title) },
                onSelected = select,
                onDismiss = { navigation.choosingSection = false },
            )
        }
        TrackSettingsScroll(scroll, sections, wide, { heading }) { selection = it }
        SettingsFocusEffect(focusTarget, navigation, targets)
        val menuWidth = (maxWidth * 0.32f).coerceIn(200.dp, 244.dp * fontScale)
        Column(
            Modifier.align(Alignment.TopCenter)
                .widthIn(max = 1200.dp * fontScale)
                .navigationEntryFocus(true),
        ) {
            SettingsSectionHeader(wide, menuWidth, heading, navigation)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(YummySpacing.lg)) {
                if (wide) {
                    Box(Modifier.width(menuWidth)) {
                        SettingsSectionMenu(sections, current, select)
                    }
                }
                SettingsSectionList(scroll, pages, { heading }, targets, Modifier.weight(1f)) { section ->
                    content(section) { dialog ->
                        selection = section
                        navigation.open(dialog)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackSettingsScroll(
    scroll: LazyListState,
    sections: List<SettingsSection>,
    wide: Boolean,
    heading: () -> SettingsSection,
    onScrolled: (SettingsSection) -> Unit,
) {
    // Several short sections can fit at the bottom. Keep an explicit choice
    // until the user actually scrolls, including when the window unfolds.
    LaunchedEffect(scroll, sections) {
        if (!wide) snapshotFlow {
            if (scroll.isScrollInProgress) heading() else null
        }.collect { section -> if (section != null) onScrolled(section) }
    }
}

@Composable
private fun SettingsFocusEffect(
    focusTarget: MutableState<SettingsSection?>,
    navigation: SettingsNavigationState,
    targets: Map<SettingsSection, FocusRequester>,
) {
    LaunchedEffect(focusTarget.value, navigation.choosingSection) {
        val section = focusTarget.value ?: return@LaunchedEffect
        if (navigation.choosingSection) return@LaunchedEffect
        // The picker can own focus for a frame after dismissal.
        for (attempt in 1..8) {
            withFrameNanos { }
            if (targets[section]?.requestFocusSafely() == true) break
        }
        focusTarget.value = null
    }
}

@Composable
private fun SettingsSectionHeader(wide: Boolean, menuWidth: Dp, current: SettingsSection, navigation: SettingsNavigationState) {
    val label = uiText(R.string.ux_sections)
    Row(
        Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (wide) {
            Text(
                label,
                Modifier.width(menuWidth).padding(horizontal = YummySpacing.sm).semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(Modifier.weight(1f)) { SettingsSectionTitle(uiText(current.title)) }
        if (!wide) {
            Row(
                Modifier.heightIn(min = YummySizes.actionSize)
                    .dpadClickable(YummyRadii.actionShape) { navigation.choosingSection = true }
                    .padding(horizontal = YummySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
            ) {
                Icon(Icons.AutoMirrored.Filled.FormatListBulleted, label, Modifier.size(18.dp))
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun SettingsSectionList(
    scroll: LazyListState,
    pages: List<SettingsSection>,
    heading: () -> SettingsSection,
    targets: Map<SettingsSection, FocusRequester>,
    modifier: Modifier,
    content: @Composable (SettingsSection) -> Unit,
) {
    ClientList(scroll = scroll, modifier = modifier, indicateOverflow = true) {
        pages.forEachIndexed { index, section ->
            if (index > 0) item(key = "heading-${section.name}") {
                // Keep the measured space as this heading scrolls into the fixed title.
                // Otherwise clamping to the list end can resurrect the previous group.
                val title = if (heading() == section) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier
                Box(title.padding(top = YummySpacing.sm)) {
                    SettingsSectionTitle(uiText(section.title))
                }
            }
            item(key = section) {
                Box(Modifier.fillMaxWidth().focusRequester(targets.getValue(section))) {
                    content(section)
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionMenu(
    sections: List<SettingsSection>,
    current: SettingsSection,
    select: (SettingsSection) -> Unit,
) {
    // Keep every destination registered so one D-pad press can focus a row just outside the viewport.
    ClientList(rememberLazyListState(), indicateOverflow = true) {
        item { SettingsSectionRows(sections, current, select) }
    }
}

@Composable
private fun SettingsSectionRows(
    sections: List<SettingsSection>,
    current: SettingsSection,
    select: (SettingsSection) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    Column {
        sections.forEach { section ->
            val active = section == current
            val icon = when (section) {
                SettingsSection.Interface -> Icons.Default.GridView
                SettingsSection.Player -> Icons.Default.VideoLibrary
                SettingsSection.EpisodeCompletion -> Icons.Default.Check
                SettingsSection.Storage -> Icons.Default.Download
                SettingsSection.Discussions -> Icons.Default.Forum
                SettingsSection.History -> Icons.Default.History
                SettingsSection.Statuses -> Icons.Default.Bookmark
                SettingsSection.Notifications -> Icons.Default.Notifications
                SettingsSection.Network -> Icons.Default.Dns
                SettingsSection.Application -> Icons.Default.Settings
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize)
                    .semantics { selected = active }
                    .then(if (active) Modifier.background(colors.primary.copy(alpha = 0.11f), shape) else Modifier)
                    .dpadClickable(shape) { select(section) }
                    .padding(horizontal = YummySpacing.sm, vertical = YummySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                Icon(icon, null, Modifier.size(18.dp), tint = if (active) colors.primary else colors.onSurfaceVariant)
                Text(
                    uiText(section.title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (active) colors.primary else colors.onSurface,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
internal fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xs).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun SettingsGroup(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        if (title != null) SettingsSectionTitle(title)
        Column(
            modifier = Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.035f), YummyRadii.mediumShape),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs),
            content = content,
        )
    }
}
