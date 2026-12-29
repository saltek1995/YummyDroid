package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

// Examples only change the hint. They have no account, player or download callbacks.
private class Example(val icon: ImageVector, val label: Int, val hint: Int)

private enum class Lesson(val title: Int, vararg val examples: Example) {
    Search(
        R.string.first_steps_search,
        Example(Icons.Default.Search, R.string.ui_search, R.string.first_steps_query),
        Example(Icons.Default.FilterList, R.string.ui_filters, R.string.first_steps_filters),
    ),
    Library(
        R.string.first_steps_library,
        Example(Icons.Default.FavoriteBorder, R.string.ui_favorites, R.string.first_steps_favorites),
        Example(Icons.Default.MoreVert, R.string.first_steps_menu, R.string.first_steps_episode_actions),
    ),
    Community(
        R.string.first_steps_community,
        Example(Icons.Default.CollectionsBookmark, R.string.community_collections, R.string.first_steps_collections),
        Example(Icons.Default.PersonSearch, R.string.people_search, R.string.first_steps_people),
    ),
    Player(
        R.string.first_steps_player,
        Example(Icons.Default.TouchApp, R.string.first_steps_touch, R.string.first_steps_gestures),
        Example(Icons.Default.Tv, R.string.first_steps_tv, R.string.first_steps_remote),
    ),
    Offline(
        R.string.first_steps_offline,
        Example(Icons.Default.Download, R.string.ui_download, R.string.first_steps_download),
        Example(Icons.Default.FileDownload, R.string.ui_downloads, R.string.first_steps_downloads),
    ),
}

@Composable
internal fun FirstStepsDialog(onDismiss: () -> Unit) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    val lesson = Lesson.entries[index]
    val last = index == Lesson.entries.lastIndex
    val progress = uiText(R.string.first_steps_progress, index + 1, Lesson.entries.size, uiText(lesson.title))
    ShelfDialog(
        maxPanelWidth = 540.dp,
        onDismissRequest = onDismiss,
        paneTitle = progress,
        text = {
            key(lesson) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(progress)
                    LessonContent(lesson)
                }
            }
        },
        dismissButton = {
            if (index > 0) {
                DialogActionButton(uiText(R.string.ui_back), { index = lesson.ordinal - 1 }, compact = true)
            }
        },
        confirmButton = {
            DialogActionButton(
                text = uiText(if (last) R.string.ui_done else R.string.ui_next),
                onClick = { if (last) onDismiss() else index = lesson.ordinal + 1 },
                compact = true,
                primary = true,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LessonContent(lesson: Lesson) {
    val inputMode = LocalInputModeManager.current
    var active by rememberSaveable {
        mutableIntStateOf(if (lesson == Lesson.Player && inputMode.inputMode == InputMode.Keyboard) 1 else 0)
    }
    val motion = rememberTabMotion(index = active, count = lesson.examples.size)
    var readingHint by remember { mutableStateOf(false) }
    fun step(delta: Int, from: Int = active, keepHint: Boolean = false): Boolean {
        val next = from + delta
        if (next !in lesson.examples.indices) return false
        readingHint = keepHint
        active = next
        return true
    }
    Column(
        modifier = Modifier.fillMaxWidth().tabSwipe(motion = motion) { step(it) }
            .navigationVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(uiText(R.string.first_steps_try), color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            lesson.examples.forEachIndexed { index, example ->
                ShelfActionSurface(
                    modifier = Modifier.heightIn(min = 48.dp)
                        .navigationEntryFocus(index == active && !readingHint)
                        .tabEdge { step(it, from = index) }
                        .semantics {
                            role = Role.Tab
                            selected = index == active
                        },
                    primary = index == active,
                    enabled = true,
                    loading = false,
                    onClick = {
                        readingHint = false
                        active = index
                    },
                ) { _, _ ->
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(example.icon, null, Modifier.size(20.dp))
                        Text(uiText(example.label), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        Text(
            text = uiText(lesson.examples[active].hint),
            minLines = 4,
            modifier = Modifier.fillMaxWidth().tabPage(motion)
                .tabEdge { step(it, keepHint = true) }
                .semantics { liveRegion = LiveRegionMode.Polite }
                .focusRing(YummyRadii.mediumShape).focusable().padding(6.dp),
        )
    }
}
