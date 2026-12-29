package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor

private enum class HelpTopic(
    val icon: ImageVector,
    val title: Int,
    val guidance: Int,
) {
    Profile(Icons.Default.Person, R.string.help_profile, R.string.help_profile_steps),
    Cast(Icons.Default.Cast, R.string.help_cast, R.string.help_cast_steps),
    Downloads(Icons.Default.Download, R.string.help_offline, R.string.help_offline_steps),
    Remote(Icons.Default.Tv, R.string.help_tv, R.string.help_tv_steps),
}

private enum class HelpChild { FirstSteps, Diagnostics }

internal class ClientDiagnostics(
    val lines: List<String>,
    val saving: Boolean,
    val save: (String) -> Unit,
    val copy: (String) -> Unit,
    val clear: () -> Unit,
)

@Composable
internal fun ClientHelpDialog(
    build: ClientBuildInfo,
    recording: SettingsToggle,
    diagnostics: @Composable (onSaved: (Boolean) -> Unit) -> ClientDiagnostics,
    onDismiss: () -> Unit,
) {
    val version = build.reportHeading()
    var expanded by remember { mutableStateOf<HelpTopic?>(null) }
    var child by rememberSaveable { mutableStateOf<HelpChild?>(null) }
    ShelfDialog(
        maxPanelWidth = 540.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.help_title),
        confirmButton = null,
        scrollBody = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(version, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(uiText(R.string.about_app_summary), color = MaterialTheme.colorScheme.onSurfaceVariant)
                DialogActionButton(
                    text = uiText(R.string.first_steps_title),
                    onClick = { child = HelpChild.FirstSteps },
                    primary = true,
                    modifier = Modifier.fillMaxWidth().navigationEntryFocus(child != HelpChild.FirstSteps),
                )
                HelpTopic.entries.forEach { topic ->
                    val open = expanded == topic
                    Surface(
                        modifier = Modifier.fillMaxWidth()
                            .semantics { selected = open }
                            .dpadClickable(YummyRadii.mediumShape) { expanded = if (open) null else topic },
                        shape = YummyRadii.mediumShape,
                        color = yummySurfaceColor(YummySurfaceRole.Row),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(topic.icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(uiText(topic.title), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                        }
                    }
                    if (open) {
                        Text(
                            uiText(topic.guidance),
                            Modifier.fillMaxWidth().focusRing(YummyRadii.mediumShape).focusable().padding(10.dp),
                        )
                    }
                }
                DialogActionButton(
                    text = uiText(R.string.help_diagnostics),
                    primary = recording.value,
                    onClick = { child = HelpChild.Diagnostics },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
    when (child) {
        HelpChild.FirstSteps -> FirstStepsDialog { child = null }
        HelpChild.Diagnostics -> ClientDiagnosticsDialog(version, recording, diagnostics) { child = null }
        null -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClientDiagnosticsDialog(
    version: String,
    recording: SettingsToggle,
    diagnostics: @Composable (onSaved: (Boolean) -> Unit) -> ClientDiagnostics,
    onDismiss: () -> Unit,
) {
    var message by remember { mutableStateOf<Int?>(null) }
    val tools = diagnostics { saved -> message = if (saved) R.string.help_saved else R.string.help_save_error }
    val lines = tools.lines
    val saving = tools.saving
    val report = remember(version, lines) { (listOf(version) + lines).joinToString("\n") }
    ShelfDialog(
        maxPanelWidth = 560.dp,
        onDismissRequest = { if (!saving) onDismiss() },
        paneTitle = uiText(R.string.help_diagnostics),
        confirmButton = null,
        scrollBody = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(uiText(R.string.help_privacy))
                Box(Modifier.navigationEntryFocus(true)) {
                    SettingsSwitchRow(uiText(R.string.help_record), recording.value) {
                        if (!saving) {
                            message = null
                            recording.change(it)
                        }
                    }
                }
                if (recording.value) {
                    Text(version, style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DialogActionButton(
                            text = uiText(R.string.help_save),
                            compact = true,
                            enabled = lines.isNotEmpty(),
                            loading = saving,
                            onClick = {
                                message = null
                                tools.save(report)
                            },
                        )
                        DialogActionButton(
                            text = uiText(R.string.help_copy),
                            compact = true,
                            enabled = lines.isNotEmpty() && !saving,
                            onClick = {
                                message = try {
                                    tools.copy(report)
                                    R.string.help_copied
                                } catch (_: RuntimeException) {
                                    R.string.help_copy_error
                                }
                            },
                        )
                        DialogActionButton(
                            text = uiText(R.string.ui_clear),
                            compact = true,
                            enabled = lines.isNotEmpty() && !saving,
                            onClick = {
                                tools.clear()
                                message = null
                            },
                        )
                    }
                    message?.let { Text(uiText(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (lines.isEmpty()) Text(uiText(R.string.help_empty))
                    else Text(
                        lines.asReversed().joinToString("\n"),
                        modifier = Modifier.fillMaxWidth().focusRing(YummyRadii.mediumShape).focusable().padding(8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
    )
}
