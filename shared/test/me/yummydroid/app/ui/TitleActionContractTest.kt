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
            for (subscriptions in listOf(false, true)) {
                for (status in statuses) {
                    AccountCase(signedIn, subscriptions, status).checkAllControls()
                }
            }
        }
    }

    private class AccountCase(
        val signedIn: Boolean,
        val subscriptions: Boolean,
        status: UserAnimeListMark?,
    ) {
        private val account = if (signedIn) TitleAccountActions(
            mark = status?.let { UserAnimeMark(it, isFavorite = true) },
            onStatus = {}, onFavorite = {},
            onSubscriptions = if (subscriptions) ({}) else null,
        ) else null

        fun checkAllControls() {
            for (downloadable in listOf(false, true)) {
                for (materials in listOf(false, true)) {
                    for (progress in listOf(false, true)) {
                        checkTools(downloadable, materials, progress)
                    }
                }
            }
        }

        private fun expectedTools(downloadable: Boolean, materials: Boolean, progress: Boolean) =
            buildList {
                if (signedIn) addAll(listOf(TitleToolId.Status, TitleToolId.Favorite))
                if (downloadable) add(TitleToolId.Download)
                if (signedIn && subscriptions) add(TitleToolId.Subscribe)
                if (materials) add(TitleToolId.Materials)
                add(TitleToolId.Share)
                if (progress) add(TitleToolId.Reset)
            }

        private fun checkTools(downloadable: Boolean, materials: Boolean, progress: Boolean) {
            val tools = titleTools(account, downloadable, materials, progress)
            assertEquals(expectedTools(downloadable, materials, progress), tools)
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
