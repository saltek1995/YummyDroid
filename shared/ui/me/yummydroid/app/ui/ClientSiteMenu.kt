package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ClientSiteMenu(
    preferred: SiteMenuAction,
    scroll: ScrollState,
    navigation: SiteMenuNavigation,
    rememberSelection: (SiteMenuAction) -> Unit,
    loadRandom: suspend (Int, Int) -> List<Anime>,
    openAnime: (Long) -> Unit,
    dismiss: () -> Unit,
    isCurrent: () -> Boolean,
    catalog: SiteMenuCatalog? = null,
    browserFailed: Boolean = false,
) {
    val current by rememberUpdatedState(isCurrent)
    val refresh by rememberUpdatedState(catalog?.takeIf { it.showRefresh })
    var closed by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { closed = true } }
    var random by rememberSaveable { mutableStateOf(false) }
    fun canAct() = !closed && current()
    fun canUseMenu() = canAct() && !random
    fun canUseRandom() = canAct() && random
    fun closeMenu(): Boolean {
        if (!canUseMenu()) return false
        closed = true
        dismiss()
        return true
    }
    fun refreshCatalog() {
        val request = refresh ?: return
        if (!request.loading && closeMenu()) request.refresh()
    }
    if (random) {
        RandomTitleDialog(
            load = { offset, limit -> if (canUseRandom()) loadRandom(offset, limit) else emptyList() },
            open = { id ->
                if (canUseRandom()) {
                    random = false
                    openAnime(id)
                }
            },
            dismiss = { if (canAct()) random = false },
        )
    } else {
        HomeShelfMenu(
            preferred = preferred,
            scroll = scroll,
            onSelect = { action ->
                if (canUseMenu()) {
                    rememberSelection(action)
                    navigation.select(action) { random = true }
                }
            },
            dismiss = { closeMenu() },
            browserFailed = browserFailed,
            refreshCatalog = if (refresh != null) ::refreshCatalog else null,
            catalogLoading = refresh?.loading == true,
        )
    }
}

@Composable
internal fun RandomTitleDialog(
    load: suspend (Int, Int) -> List<Anime>,
    open: (Long) -> Unit,
    dismiss: () -> Unit,
) {
    val action = SiteMenuAction.Random
    val title = uiText(action.labelResource())
    val currentOpen by rememberUpdatedState(open)
    var failed by remember { mutableStateOf(false) }
    var closed by remember { mutableStateOf(false) }
    if (!failed) {
        LaunchedEffect(Unit) {
            val id = try {
                val batch = load(0, action.pageLimit(0))
                SiteTitlesPage().withBatch(action, 0, batch).titles.firstOrNull()?.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            coroutineContext.ensureActive()
            if (closed) return@LaunchedEffect
            if (id == null) failed = true else currentOpen(id)
        }
    }
    ShelfDialog(
        maxPanelWidth = 520.dp,
        paneTitle = title,
        onDismissRequest = {
            closed = true
            dismiss()
        },
        confirmButton = null,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                ShelfListContext(title, null, Modifier.fillMaxWidth())
                Box(Modifier.fillMaxWidth().heightIn(min = 150.dp), contentAlignment = Alignment.Center) {
                    if (!failed) LoadingIndicator() else Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(YummySpacing.md),
                    ) {
                        Text(
                            uiText(R.string.site_menu_random_failed),
                            Modifier.weight(1f, fill = false).dialogVerticalScroll(rememberScrollState()),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                        DialogActionButton(
                            uiText(R.string.ui_retry), { failed = false },
                            Modifier.navigationEntryFocus(true), primary = true,
                        )
                    }
                }
            }
        },
    )
}
