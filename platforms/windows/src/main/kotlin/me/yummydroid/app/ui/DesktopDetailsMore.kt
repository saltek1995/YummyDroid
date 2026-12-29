package me.yummydroid.app.ui

import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.YummyAnimeApi

internal fun desktopTitleMaterials(
    info: AnimeDetails,
    api: YummyAnimeApi,
    viewerId: Long?,
    token: String?,
    site: DesktopTitleMarks?,
    visible: Boolean,
    onSite: (String) -> Unit,
    onPage: (ClientAccountPage) -> Unit,
    onComments: () -> Unit,
): TitleMaterialBindings = TitleMaterialBindings(
    ownerId = viewerId,
    score = if (site == null) info.rating else site.average,
    visible = visible,
    pages = TitleMaterialPages.Navigator(onPage),
    trailers = TitleMaterial.Dialog { back, _ -> DesktopAnimeTrailers(api, info.id, onSite, back) },
    discussion = TitleMaterial.Panel(onComments),
    lists = TitleMaterial.Dialog { back, _ -> DesktopAnimeListStatistics(api, info.id, back) },
    rating = if (site == null) null else TitleMaterial.Dialog { back, _ -> DesktopRatingDialog(site, back) },
    addToCollection = if (site == null || viewerId == null || token == null) null else TitleMaterial.Dialog { back, open ->
        DesktopOwnerCollections(
            api, token, viewerId, viewerId,
            onAnime = open,
            onDismiss = back,
            adding = CollectionEntry(info.id, info.title),
        )
    },
    onSite = onSite,
)
