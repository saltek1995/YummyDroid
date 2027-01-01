package me.yummydroid.app.ui

internal val expectedSiteCatalogTargets: Map<SiteMenuAction, CatalogTarget> = mapOf(
    SiteMenuAction.Home to CatalogTarget.Feed,
    SiteMenuAction.Recommendations to CatalogTarget.Recommendations,
    SiteMenuAction.Ongoing to CatalogTarget.Ongoing,
    SiteMenuAction.Announcements to CatalogTarget.Announcements,
    SiteMenuAction.Top to CatalogTarget.Top,
    SiteMenuAction.Videos to CatalogTarget.Videos,
    SiteMenuAction.News to CatalogTarget.News,
    SiteMenuAction.Reviews to CatalogTarget.Reviews,
    SiteMenuAction.Collections to CatalogTarget.Collections,
)
