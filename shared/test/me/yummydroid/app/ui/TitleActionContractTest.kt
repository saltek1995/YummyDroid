package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark

// This file is compiled and executed against both hosts, including their real title action model.
class TitleActionContractTest {
    @Test
    fun titleToolsKeepEveryAvailabilityCombinationOrderedAndSiteBound() {
        val statuses = listOf<UserAnimeListMark?>(null) + UserAnimeListMark.entries
        for (signedIn in listOf(false, true)) {
            for (downloadable in listOf(false, true)) {
                for (subscriptions in listOf(false, true)) {
                    for (materials in listOf(false, true)) {
                        for (progress in listOf(false, true)) {
                            for (status in statuses) {
                                val account = if (signedIn) TitleAccountActions(
                                    mark = status?.let { UserAnimeMark(it, isFavorite = true) },
                                    onStatus = {}, onFavorite = {},
                                    onSubscriptions = if (subscriptions) ({}) else null,
                                ) else null
                                val tools = titleTools(
                                    signedIn = account != null,
                                    downloadable = downloadable,
                                    subscriptions = account?.onSubscriptions != null,
                                    materials = materials,
                                    progress = progress,
                                )
                                val expected = buildList {
                                    if (signedIn) addAll(listOf(TitleToolId.Status, TitleToolId.Favorite))
                                    if (downloadable) add(TitleToolId.Download)
                                    if (signedIn && subscriptions) add(TitleToolId.Subscribe)
                                    if (materials) add(TitleToolId.Materials)
                                    add(TitleToolId.Share)
                                    if (progress) add(TitleToolId.Reset)
                                }

                                assertEquals(expected, tools)
                                assertEquals(tools.size, tools.distinct().size)
                                assertEquals(tools.size, tools.map { it.focus }.distinct().size)
                                assertEquals(signedIn, TitleToolId.Status in tools)
                                assertEquals(signedIn, TitleToolId.Favorite in tools, "Favorites is site-only")
                                assertEquals(signedIn && subscriptions, TitleToolId.Subscribe in tools)
                                assertEquals(downloadable, TitleToolId.Download in tools)
                                assertEquals(materials, TitleToolId.Materials in tools)
                                assertEquals(progress, TitleToolId.Reset in tools)
                                assertTrue(TitleToolId.Share in tools)
                                if (!signedIn) assertFalse(TitleToolId.Favorite in tools)
                            }
                        }
                    }
                }
            }
        }
    }
}
