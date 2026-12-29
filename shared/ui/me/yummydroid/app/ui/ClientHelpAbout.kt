package me.yummydroid.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

private const val PROJECT_URL = "https://github.com/saltek1995/YummyDroid"

internal class ClientBuildInfo(
    val version: String?,
    val system: String,
    val buildNumber: Int? = null,
) {
    @Composable
    fun versionLabel(): String = if (version != null && buildNumber != null) {
        uiText(R.string.about_app_version, version, buildNumber)
    } else {
        listOfNotNull(system, version).joinToString(" · ")
    }

    @Composable
    fun reportHeading(): String =
        listOfNotNull(uiText(R.string.app_name), version).joinToString(" ") + "  ·  " + system
}

internal class ClientAboutUpdates(
    val check: (() -> Unit)?,
    val automatic: SettingsToggle,
    val prefetch: SettingsToggle? = null,
)

@Composable
internal fun ClientAboutDialog(
    build: ClientBuildInfo,
    onDismiss: () -> Unit,
    wordmark: Painter? = null,
    icon: Painter? = null,
    updates: ClientAboutUpdates? = null,
    keyboardSeekSeconds: Int? = null,
) {
    val scroll = if (keyboardSeekSeconds != null) rememberLazyListState() else null
    val overview: @Composable () -> Unit = {
        Column {
            AppIdentity(build.versionLabel(), wordmark, icon)
            Text(
                uiText(R.string.about_app_summary),
                modifier = Modifier.padding(YummySpacing.sm),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (updates != null) UpdatePreferences(updates)
            if (scroll == null) ProjectLinks()
        }
    }
    val dialog: @Composable () -> Unit = {
        ShelfDialog(
            paneTitle = uiText(R.string.about_app_title),
            maxPanelWidth = if (scroll != null) 820.dp else 420.dp,
            onDismissRequest = onDismiss,
            scrollBody = scroll == null,
            confirmButton = null,
            text = {
                if (scroll == null) overview()
                else ClientKeyboardGuide(scroll, checkNotNull(keyboardSeekSeconds), overview) { ProjectLinks() }
            },
        )
    }
    if (scroll == null) dialog() else WithDialogScroll(scroll, dialog)
}

@Composable
private fun UpdatePreferences(updates: ClientAboutUpdates) {
    DialogMenuDivider()
    val check: @Composable () -> Unit = {
        DialogMenuRow(
            icon = Icons.Default.Refresh,
            label = uiText(R.string.settings_check_for_updates),
            subtitle = if (updates.check == null) uiText(R.string.update_check_offline) else null,
            preferred = true,
            enabled = updates.check != null,
            onClick = { updates.check?.invoke() },
        )
    }
    val automatic: @Composable () -> Unit = {
        SettingsSwitchRow(
            title = uiText(R.string.ui_check_updates_on_startup),
            checked = updates.automatic.value,
            onCheckedChange = updates.automatic.change,
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 640.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Box(Modifier.weight(1f)) { check() }
                Box(Modifier.weight(1f)) { automatic() }
            }
        } else Column {
            check()
            automatic()
        }
    }
    updates.prefetch?.let { prefetch ->
        SettingsSwitchRow(
            title = uiText(R.string.update_prefetch),
            checked = prefetch.value,
            onCheckedChange = prefetch.change,
        )
        Text(
            text = uiText(R.string.update_prefetch_hint),
            modifier = Modifier.padding(horizontal = YummySpacing.md),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProjectLinks() {
    val browser = LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    fun open(url: String) {
        failed = try {
            browser.openUri(url)
            false
        } catch (_: Exception) {
            true
        }
    }
    DialogMenuDivider()
    DialogMenuRow(Icons.Default.Code, uiText(R.string.about_app_source)) { open(PROJECT_URL) }
    DialogMenuRow(Icons.Default.BugReport, uiText(R.string.about_app_report)) { open("$PROJECT_URL/issues") }
    if (failed) Text(uiText(R.string.ui_could_not_open_the_site), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun AppIdentity(version: String, wordmark: Painter?, icon: Painter?) {
    val name = uiText(R.string.app_name)
    val versionLabel: @Composable () -> Unit = {
        Text(
            version,
            style = MaterialTheme.typography.bodyMedium,
            color = if (wordmark == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
        )
    }
    if (wordmark != null) {
        Column(Modifier.fillMaxWidth().padding(YummySpacing.sm), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(wordmark, name, Modifier.fillMaxWidth(0.76f).height(64.dp))
            versionLabel()
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
            if (icon != null) Image(icon, null, Modifier.size(56.dp))
            Column {
                Text(name, style = MaterialTheme.typography.titleLarge)
                versionLabel()
            }
        }
    }
}
