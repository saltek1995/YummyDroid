package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class ClientTitleMaterialsTest {
    private fun dialog() = TitleMaterial.Dialog { _, _ -> }

    private fun bindings(pages: TitleMaterialPages, discussion: TitleMaterial.Overlay = dialog()) =
        TitleMaterialBindings(
            ownerId = null, score = null, pages = pages, discussion = discussion,
            trailers = dialog(), lists = dialog(), onSite = { error("Unexpected site link") },
        )

    @Test
    fun pagesAlwaysOpenForTheSelectedTitleAndNeverForAnAuthorOrThePublicFeed() {
        val opened = mutableListOf<ClientAccountPage>()
        val materials = bindings(TitleMaterialPages.Navigator { opened += it })
        val targets = mapOf(
            TitleCommunityArea.Collections to CatalogTarget.TitleCollections,
            TitleCommunityArea.Reviews to CatalogTarget.TitleReviews,
            TitleCommunityArea.News to CatalogTarget.TitleNews,
            TitleCommunityArea.Bloggers to CatalogTarget.TitleVideos,
        )
        val pages = TitleCommunityArea.entries.filter { materials.destination(it) is TitleMaterial.Page }
        assertEquals(targets.keys, pages.toSet())
        for ((area, target) in targets) {
            val page = materials.destination(area)
            for (id in listOf(0L, -1L, 7L, 19L)) page.open(id) { error("Unexpected overlay") }
            assertEquals(
                listOf(CatalogEntry(null, target, 7), CatalogEntry(null, target, 19)),
                opened.map { it.catalogEntry() },
            )
            assertNotSame(opened.first(), opened.last())
            opened.clear()
        }
    }

    @Test
    fun trailersDiscussionAndListsStayOverTheTitleWithEitherDiscussionHost() {
        val pages = TitleMaterialPages.Navigator { error("Unexpected page") }
        var panels = 0
        val panel = TitleMaterial.Panel { panels++ }
        for (discussion in listOf(dialog(), panel)) {
            val materials = bindings(pages, discussion)
            var dialogs = 0
            for ((area, overlay) in listOf(
                TitleCommunityArea.Trailers to materials.trailers,
                TitleCommunityArea.Discussion to discussion,
                TitleCommunityArea.Lists to materials.lists,
            )) {
                val destination = materials.destination(area)
                assertSame(overlay, assertIs<TitleMaterial.Overlay>(destination))
                destination.open(7) { dialogs++ }
            }
            assertEquals(if (discussion === panel) 2 else 3, dialogs)
        }
        assertEquals(1, panels)
    }

    @Test
    fun embeddedTitleWithoutNavigationUsesTheMatchingDialogForEachPage() {
        val fallback = TitleMaterialPages.Dialogs(dialog(), dialog(), dialog(), dialog())
        val materials = bindings(fallback)
        assertSame(fallback.collections, materials.destination(TitleCommunityArea.Collections))
        assertSame(fallback.reviews, materials.destination(TitleCommunityArea.Reviews))
        assertSame(fallback.news, materials.destination(TitleCommunityArea.News))
        assertSame(fallback.bloggers, materials.destination(TitleCommunityArea.Bloggers))
        var dialogs = 0
        for (area in TitleCommunityArea.entries) materials.destination(area).open(7) { dialogs++ }
        assertEquals(TitleCommunityArea.entries.size, dialogs)
    }
}
