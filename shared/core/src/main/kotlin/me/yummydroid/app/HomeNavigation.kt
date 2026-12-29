package me.yummydroid.app

public val defaultHomeSections = listOf(
    BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads,
)

fun BrowseSection.effectiveHomeSection(offline: Boolean) = if (offline) BrowseSection.Downloads else this

// Only complete permutations are usable. Obsolete preferences must never hide a destination.
public fun <T : Enum<T>> restoreSectionOrder(names: List<String>?, defaults: List<T>): List<T> {
    if (names?.size != defaults.size) return defaults
    val sections = defaults.associateBy { it.name }
    return normalizeSectionOrder(names.mapNotNull(sections::get), defaults)
}

public fun <T : Enum<T>> normalizeSectionOrder(order: List<T>, defaults: List<T>): List<T> =
    if (order.size == defaults.size && order.containsAll(defaults)) order.toList() else defaults

public enum class HomeBackAction(val clearsSearch: Boolean = false) {
    ClearCatalogSearch(true),
    ClearHistorySearch(true),
    ReturnToCatalog,
    None,
}

// ClientBack applies this decision only after higher layers have handled the input.
public fun homeBackAction(
    section: BrowseSection,
    catalogQuery: String,
    historyQuery: String,
    forcedOfflineMode: Boolean = false,
): HomeBackAction = when (section) {
    BrowseSection.Catalog -> if (catalogQuery.isNotEmpty()) HomeBackAction.ClearCatalogSearch else HomeBackAction.None
    BrowseSection.History -> if (historyQuery.isNotEmpty()) HomeBackAction.ClearHistorySearch else HomeBackAction.ReturnToCatalog
    BrowseSection.Schedule -> HomeBackAction.ReturnToCatalog
    BrowseSection.Downloads -> if (forcedOfflineMode) HomeBackAction.None else HomeBackAction.ReturnToCatalog
}
