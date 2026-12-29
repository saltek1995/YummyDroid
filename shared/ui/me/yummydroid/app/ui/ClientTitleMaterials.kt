package me.yummydroid.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import me.yummydroid.app.R
import me.yummydroid.app.animePageLink

internal sealed interface TitleMaterial {
    class Page(val show: (Long) -> Unit) : TitleMaterial
    sealed interface Overlay : TitleMaterial
    class Panel(val show: () -> Unit) : Overlay
    class Dialog(val content: @Composable (back: () -> Unit, openAnime: (Long) -> Unit) -> Unit) : Overlay

    fun open(animeId: Long, openDialog: () -> Unit) {
        when (this) {
            is Page -> if (animeId > 0) show(animeId)
            is Panel -> show()
            is Dialog -> openDialog()
        }
    }
}

/** A title can also be embedded without a catalog navigator. */
internal sealed interface TitleMaterialPages {
    class Navigator(val open: (ClientAccountPage) -> Unit) : TitleMaterialPages
    class Dialogs(
        val collections: TitleMaterial.Dialog,
        val reviews: TitleMaterial.Dialog,
        val news: TitleMaterial.Dialog,
        val bloggers: TitleMaterial.Dialog,
    ) : TitleMaterialPages
}

internal class TitleMaterialBindings(
    val ownerId: Long?,
    val score: Double?,
    val visible: Boolean = true,
    val pages: TitleMaterialPages,
    val trailers: TitleMaterial.Dialog,
    val discussion: TitleMaterial.Overlay,
    val lists: TitleMaterial.Dialog,
    val rating: TitleMaterial.Dialog? = null,
    val addToCollection: TitleMaterial.Dialog? = null,
    val onSite: (String) -> Unit,
) {
    fun destination(area: TitleCommunityArea): TitleMaterial = when (area) {
        TitleCommunityArea.Trailers -> trailers
        TitleCommunityArea.Collections -> page({ ClientAccountPage.PublicCollections(it) }) { collections }
        TitleCommunityArea.Reviews -> page({ ClientAccountPage.Reviews(animeId = it) }) { reviews }
        TitleCommunityArea.News -> page({ ClientAccountPage.Posts(animeId = it) }) { news }
        TitleCommunityArea.Discussion -> discussion
        TitleCommunityArea.Lists -> lists
        TitleCommunityArea.Bloggers -> page({ ClientAccountPage.TitleVideos(it) }) { bloggers }
    }

    private fun page(
        create: (Long) -> ClientAccountPage,
        fallback: TitleMaterialPages.Dialogs.() -> TitleMaterial.Dialog,
    ): TitleMaterial = when (pages) {
        is TitleMaterialPages.Navigator -> TitleMaterial.Page { pages.open(create(it)) }
        is TitleMaterialPages.Dialogs -> pages.fallback()
    }
}

private enum class TitleMaterialExtra { Rating, Collection }

/** Pages are pushed by the navigator. A dialog replaces the directory in this composition
 * while its scroll position and preferred row remain attached to the parent title. */
@Composable
internal fun TitleMaterialBindings.clientTitleMaterials(
    animeId: Long,
    viewerId: Long?,
    interactive: Boolean,
    onOpenAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
): () -> Unit {
    val signedIn = viewerId != null && viewerId > 0 && viewerId == ownerId
    var selected by rememberSaveable(animeId, viewerId, signedIn) { mutableStateOf<TitleCommunityArea?>(null) }
    var extra by rememberSaveable(animeId, viewerId, signedIn) { mutableStateOf<TitleMaterialExtra?>(null) }
    var sectionOpen by rememberSaveable(animeId, viewerId, signedIn) { mutableStateOf(false) }
    val show = {
        selected = TitleCommunityArea.entries.first()
        extra = null
        sectionOpen = false
    }
    val area = selected ?: return show
    val scroll = rememberScrollState()
    if (!interactive || !visible) return show

    // The score in the header is the rating entry point whenever it exists.
    val showRating = signedIn && score == null && rating != null
    val canAdd = signedIn && addToCollection != null
    val preferExtra = when (extra) {
        TitleMaterialExtra.Rating -> showRating
        TitleMaterialExtra.Collection -> canAdd
        null -> false
    }
    val dialog = when (extra) {
        TitleMaterialExtra.Rating -> rating?.takeIf { signedIn }
        TitleMaterialExtra.Collection -> addToCollection?.takeIf { canAdd }
        null -> destination(area) as? TitleMaterial.Dialog
    }
    if (sectionOpen && dialog != null) {
        dialog.content({ sectionOpen = false }) { id ->
            sectionOpen = false
            selected = null
            if (id > 0 && id != animeId) onOpenAnime(id) else onDismiss()
        }
    } else {
        val dismiss = {
            selected = null
            onDismiss()
        }
        TitleMaterialsDialog(
            preferred = area.takeUnless { preferExtra },
            scroll = scroll,
            onDismiss = dismiss,
            onSelect = { item ->
                selected = item
                extra = null
                destination(item).open(animeId) { sectionOpen = true }
            },
        ) {
            DialogMenuDivider()
            if (showRating) {
                DialogMenuRow(Icons.Default.Star, uiText(R.string.ui_rate_anime), preferred = extra == TitleMaterialExtra.Rating) {
                    extra = TitleMaterialExtra.Rating
                    sectionOpen = true
                }
            }
            if (canAdd) {
                DialogMenuRow(
                    Icons.Default.CollectionsBookmark, uiText(R.string.title_add_to_collection),
                    preferred = extra == TitleMaterialExtra.Collection,
                ) {
                    extra = TitleMaterialExtra.Collection
                    sectionOpen = true
                }
            }
            if (animeId > 0) DialogMenuRow(Icons.AutoMirrored.Filled.OpenInNew, uiText(R.string.title_open_on_site)) {
                dismiss()
                onSite(animePageLink(animeId))
            }
        }
    }
    return show
}
