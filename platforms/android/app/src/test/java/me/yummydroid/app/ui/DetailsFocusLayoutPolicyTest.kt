package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.RatingDetails

class DetailsFocusLayoutPolicyTest {
    @Test
    fun factsKeepTheirOriginalSlotsAndUsePlainGenresOnlyWhenTagsAreMissing() {
        val details = detailsWithFacts()
        val focus = DetailsFactFocus(details)
        assertEquals((32..39).toList(), details.genreTags.indices.map(focus::genre))
        assertEquals((41..46).toList(), details.studios.indices.map(focus::studio))
        assertEquals((47..52).toList(), details.creators.indices.map(focus::creator))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE, focus.heroSize)

        val fallback = DetailsFactFocus(details.copy(genreTags = emptyList()))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 2, fallback.heroSize)
        assertEquals(fallback.heroSize - 1, fallback.genre(details.genres.lastIndex))
    }

    @Test
    fun missingGroupsDoNotMoveExtraCreatorsIntoReservedSlots() {
        val details = detailsWithFacts().copy(
            genreTags = emptyList(),
            genres = emptyList(),
            studios = emptyList(),
            creators = options(7),
        )
        val focus = DetailsFactFocus(details)
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE, focus.creator(6))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 1, focus.heroSize)
    }

    @Test
    fun extraFactsHaveDistinctSlotsBeforeTheFirstSection() {
        val details = detailsWithFacts().copy(genreTags = options(10), studios = options(9), creators = options(7))
        val focus = DetailsFactFocus(details)
        val extras = (8..9).map(focus::genre) + (6..8).map(focus::studio) + focus.creator(6)
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 6, focus.heroSize)
        assertEquals((DETAILS_HERO_FOCUS_GRAPH_SIZE until focus.heroSize).toList(), extras)

        val layout = resolveDetailsFocusLayout(
            details = details,
            auth = AuthUiState(),
            detailsExtras = LoadState.Loading,
            forcedOfflineMode = false,
            relatedExpanded = false,
            comments = DetailsCommentFocus(expanded = false),
        )
        assertEquals(focus.heroSize, layout.offset(DetailsFocusBlock.Screenshots))
        assertEquals(focus.heroSize + 1, layout.size)
    }

    private fun options(count: Int) = List(count) { FilterOption("Option $it", it.toString()) }

    private fun detailsWithFacts() = AnimeDetails(
        id = 100, title = "Fixture", otherTitles = emptyList(), description = "", posterUrl = "",
        backdropUrl = null, year = 2025, rating = null, views = 0, status = "ongoing", type = "", minAge = "",
        genreTags = options(8), genres = List(10) { "Genre $it" }, episodeSummary = "", episodeAired = 1,
        episodeCount = 12, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
        studios = options(6), creators = options(6), original = "", commentsCount = 0, listsCount = 0,
        translations = emptyList(), relatedAnime = emptyList(), screenshots = listOf("poster"), blockedIn = emptyList(),
    )

    @Test
    fun remoteFocusOnlyReservesSlotsForDisplayedScreenshots() {
        val details = detailsWithFacts().copy(screenshots = List(48) { "frame-$it" })
        val layout = resolveDetailsFocusLayout(
            details = details, auth = AuthUiState(), detailsExtras = LoadState.Loading,
            forcedOfflineMode = true, relatedExpanded = false, comments = DetailsCommentFocus(expanded = false),
        )
        assertEquals(24, layout.offset(DetailsFocusBlock.RelatedAnime) - layout.offset(DetailsFocusBlock.Screenshots))
    }

    @Test
    fun movingSectionsChangesBothScreenAndFocusOrderForOnlyTheSelectedViewer() {
        val order = defaultDetailsSectionOrder.reversed()
        val settings = AppSettings().withDetailsSectionOrder(42L, order)
        val layout = buildDetailsFocusLayout(
            DetailsFocusCounts(screenshots = 1, relatedAnime = 3,
                recommendations = 0, comments = 2),
            settings.detailsSectionOrder(42L),
        )
        assertEquals(order, layout.order)
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE, layout.offset(DetailsFocusBlock.Comments))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 5, layout.offset(DetailsFocusBlock.Screenshots))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 6, layout.size)
        assertEquals(defaultDetailsSectionOrder, settings.detailsSectionOrder(7L))
        assertEquals(defaultDetailsSectionOrder, settings.detailsSectionOrder(null))
        assertEquals(AppSettings(), settings.withDetailsSectionOrder(42L, defaultDetailsSectionOrder))
    }

    @Test
    fun oldSettingsSkipHeaderActionsAndUnknownNamesWithoutReorderingSavedSections() {
        val settings = AppSettings(
            detailsSectionOrders = mapOf(
                "guest:wide" to listOf("Comments", "Subscriptions", "Community", "Episodes", "RelatedAnime", "Old", "Comments"),
                "guest:phone" to listOf("Community", "Episodes", "Subscriptions", "RelatedAnime", "Comments"),
            ),
        )
        val first = listOf(DetailsFocusBlock.Comments, DetailsFocusBlock.RelatedAnime)
        assertEquals(first + (defaultDetailsSectionOrder - first.toSet()), settings.detailsSectionOrder(null))
        assertEquals(
            first.reversed() + (defaultDetailsSectionOrder - first.toSet()),
            settings.detailsSectionOrder(null, phone = true),
        )
    }

    @Test
    fun offlineThreadsAndDraftsFollowTheHeroWithoutOverlappingReorderedSections() {
        val hero = DETAILS_HERO_FOCUS_GRAPH_SIZE + 3
        val order = defaultDetailsSectionOrder.reversed()
        for (actions in 1..2) {
            val layout = buildDetailsFocusLayout(
                DetailsFocusCounts(
                    screenshots = 2, relatedAnime = 1, recommendations = 0, comments = 0,
                    offlineActions = actions, hero = hero,
                ),
                order,
            )
            assertEquals(hero, layout.offlineThreadsOffset)
            assertEquals(hero + actions, layout.offset(DetailsFocusBlock.RelatedAnime))
            assertEquals(hero + actions + 1, layout.offset(DetailsFocusBlock.Screenshots))
            assertEquals(hero + actions + 3, layout.size)
        }
    }

    @Test
    fun layoutAllocatesSectionsInVisualOrderWithoutReservingSlotsForHeaderActions() {
        val layout = buildDetailsFocusLayout(
            DetailsFocusCounts(
                screenshots = 2,
                relatedAnime = 3,
                recommendations = 5,
                comments = 6,
            ),
            order = DetailsFocusBlock.entries,
        )

        assertEquals(defaultDetailsSectionOrder, layout.order)
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE, layout.offset(DetailsFocusBlock.Screenshots))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 2, layout.offset(DetailsFocusBlock.RelatedAnime))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 5, layout.offset(DetailsFocusBlock.Recommendations))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 10, layout.offset(DetailsFocusBlock.Comments))
        assertEquals(DETAILS_HERO_FOCUS_GRAPH_SIZE + 16, layout.size)
    }

    @Test
    fun expandableSectionReservesToggleAndExpandedItems() {
        assertEquals(0, detailsExpandedListFocusCount(itemCount = 0, expanded = true))
        assertEquals(1, detailsExpandedListFocusCount(itemCount = 3, expanded = false))
        assertEquals(4, detailsExpandedListFocusCount(itemCount = 3, expanded = true))
    }

    @Test
    fun commentFocusMatchesAuthorizedAndReadOnlyLayouts() {
        assertEquals(0, detailsCommentsFocusItemCount(false, 5, true, true))
        assertEquals(4, detailsCommentsFocusItemCount(true, 0, false, true))
        assertEquals(1, detailsCommentsFocusItemCount(true, 5, false, false))
        assertEquals(12, detailsCommentsFocusItemCount(true, 5, true, true))
        assertEquals(9, detailsCommentsFocusItemCount(true, 5, false, true))
        assertEquals(13, detailsCommentsFocusItemCount(true, 5, true, true, hasPagingError = true))
    }

    @Test
    fun horizontalEdgeNavigationIsConsumedOnlyAtRowEdges() {
        assertEquals(
            true,
            detailsHorizontalEdgeNavigationIsBlocked(
                localIndex = 0,
                itemCount = 3,
                direction = VisualGridDirection.Left,
            ),
        )
        assertEquals(
            true,
            detailsHorizontalEdgeNavigationIsBlocked(
                localIndex = 2,
                itemCount = 3,
                direction = VisualGridDirection.Right,
            ),
        )
        assertEquals(
            false,
            detailsHorizontalEdgeNavigationIsBlocked(
                localIndex = 1,
                itemCount = 3,
                direction = VisualGridDirection.Right,
            ),
        )
        assertEquals(
            false,
            detailsHorizontalEdgeNavigationIsBlocked(
                localIndex = 0,
                itemCount = 0,
                direction = VisualGridDirection.Left,
            ),
        )
        assertEquals(
            emptySet(),
            detailsHorizontalEdgeBlockedDirections(localIndex = 1, itemCount = 3),
        )
        assertEquals(
            setOf(VisualGridDirection.Left, VisualGridDirection.Right),
            detailsHorizontalEdgeBlockedDirections(localIndex = 0, itemCount = 1),
        )
    }

    @Test
    fun virtualBlockEntryFocusMaterializesMissingLazyRowEntry() {
        val state = VisualFocusGridState(size = 50)
        var materialized = false
        state.registerVirtualBlockEntry("target", entryIndex = 40) {
            materialized = true
        }

        assertEquals(true, state.requestVirtualBlockEntry("target", 40))
        assertEquals(true, materialized)
    }
}
