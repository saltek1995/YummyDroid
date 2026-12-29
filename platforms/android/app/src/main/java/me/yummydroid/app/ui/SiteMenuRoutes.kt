package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.localizedString
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getSiteCatalogPage

internal class SiteAreaOpener(
    val community: (ProfileArea) -> Unit,
    val browser: (String) -> Unit,
)

internal val LocalOpenSiteArea = compositionLocalOf<SiteAreaOpener?> { null }

@Composable
internal fun rememberSiteAreaOpener(
    modal: YummyDroidAppModalState, baseUrl: String, language: ContentLanguage,
): SiteAreaOpener {
    val context = LocalContext.current
    return remember(context, modal, baseUrl, language) {
        SiteAreaOpener(
            community = { modal.showProfile(it) },
            browser = { path ->
                val error = context.localizedString(UiStringKey.CouldNotOpenTheSite.resId, language)
                openExternalUrl(context, sitePageUrl(baseUrl, path), error, excludeApp = true)
            },
        )
    }
}

internal suspend fun YummyAnimeRepository.siteMenuTitles(
    action: SiteMenuAction, viewer: Long?, offset: Int = 0, limit: Int = SitePageSize,
): List<Anime> {
    return action.loadSitePage(offset, limit) { page ->
        getSiteCatalogPage(viewer, page.filters, page.offset, page.limit)
    }
}
