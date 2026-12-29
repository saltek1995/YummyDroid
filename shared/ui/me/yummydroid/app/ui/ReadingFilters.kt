package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.R
import me.yummydroid.app.data.PostCategory
import me.yummydroid.app.data.ReadingOrder
import me.yummydroid.app.data.ReviewStatus

@Composable
internal fun ReadingBrowserState.ReadingFilters(
    news: Boolean,
    loadCategories: suspend () -> List<PostCategory>,
    onApplied: () -> Unit,
) {
    val dismiss = { action = null }
    when {
        action == ReadingAction.Sort -> SettingsPickerDialog(
            title = uiText(R.string.ui_sorting),
            options = ReadingOrder.entries,
            selected = order,
            optionTitle = { it.readingDescription() },
            onSelected = { order = it; onApplied() },
            onDismiss = dismiss,
        )
        news -> PostCategoryPicker(loadCategories, category?.uri, { category = it; onApplied() }, dismiss)
        else -> SettingsPickerDialog(
            title = uiText(R.string.reading_review_status),
            options = ReviewStatus.entries,
            selected = status,
            optionTitle = { it.readingLabel() },
            onSelected = { status = it; onApplied() },
            onDismiss = dismiss,
        )
    }
}

@Composable
private fun PostCategoryPicker(
    load: suspend () -> List<PostCategory>,
    category: String?,
    onCategory: (PostCategory?) -> Unit,
    onDismiss: () -> Unit,
) {
    var categories by remember { mutableStateOf<List<PostCategory>?>(null) }
    val options = categories
    val title = uiText(R.string.reading_category)
    if (options == null) {
        ShelfDialog(
            maxPanelWidth = 400.dp,
            onDismissRequest = onDismiss,
            paneTitle = title,
            text = { ReadingLoad { categories = load() } },
            confirmButton = null,
        )
    } else {
        val all = PostCategory(0, uiText(R.string.ui_all), "")
        SettingsPickerDialog(
            title = title,
            options = listOf(all) + options,
            selected = options.firstOrNull { it.uri == category } ?: all,
            optionTitle = { it.title },
            onSelected = { onCategory(it.takeUnless { category -> category == all }) },
            onDismiss = onDismiss,
        )
    }
}

@Composable
internal fun ReadingLoad(focusRetry: Boolean = true, request: suspend () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        try {
            request()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    if (failed) ReadingRetry(focusRetry) {
        failed = false
        attempt++
    } else ReadingProgress()
}

@Composable
internal fun ReadingProgress() {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        LoadingIndicator()
    }
}

@Composable
internal fun ReadingRetry(focus: Boolean, retry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReadingError(uiText(R.string.reading_load_error))
        DialogActionButton(uiText(R.string.ui_retry), retry, Modifier.navigationEntryFocus(focus))
    }
}
