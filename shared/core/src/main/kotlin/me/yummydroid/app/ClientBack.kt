package me.yummydroid.app

enum class AppBackAction {
    CloseModal,
    LeavePage,
    HidePlayerControls,
    NavigateBack,
    ScrollRootHomeToTop,
    ReturnRootHomeToCatalog,
    ExitApp,
    Ignore,
}

fun resolveAppBackAction(
    hasModal: Boolean,
    canHidePlayerControls: Boolean,
    canNavigateBack: Boolean,
    canScrollRootHomeToTop: Boolean,
    canReturnRootHomeToCatalog: Boolean = false,
    canExitApp: Boolean = false,
    hasPage: Boolean = false,
): AppBackAction {
    return when {
        hasModal -> AppBackAction.CloseModal
        hasPage -> AppBackAction.LeavePage
        canHidePlayerControls -> AppBackAction.HidePlayerControls
        canNavigateBack -> AppBackAction.NavigateBack
        canScrollRootHomeToTop -> AppBackAction.ScrollRootHomeToTop
        canReturnRootHomeToCatalog -> AppBackAction.ReturnRootHomeToCatalog
        canExitApp -> AppBackAction.ExitApp
        else -> AppBackAction.Ignore
    }
}

// RootHomeBackToTopPolicy
fun canHandleRootHomeBackToTop(
    isRootHome: Boolean,
    homeSection: BrowseSection,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): Boolean {
    if (!isRootHome || homeSection == BrowseSection.Downloads) return false
    return firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0
}

// RootHomeCatalogReturnPolicy
fun canReturnRootHomeToCatalog(
    isRootHome: Boolean,
    homeSection: BrowseSection,
    visualHomeSection: BrowseSection = homeSection,
): Boolean {
    return isRootHome && (homeSection != BrowseSection.Catalog || visualHomeSection != BrowseSection.Catalog)
}

// Resolve the pager and the query from the same input snapshot. A D-pad
// transition can move visual focus before the selected tab is committed.
class ClientHomeBack(
    val section: BrowseSection,
    val action: HomeBackAction,
    val offline: Boolean = false,
    val settled: Boolean = true,
    visual: BrowseSection = section,
    touch: Boolean = false,
) {
    val viewport = if (touch || visual == BrowseSection.Catalog) section else visual
    val returnToCatalog = !offline && canReturnRootHomeToCatalog(true, section, viewport)

    // This is reached only after the visible viewport declined to scroll.
    fun canExitAtRoot(hasParent: Boolean, canScrollToTop: Boolean): Boolean {
        if (hasParent || action.clearsSearch || canScrollToTop || !settled) return false
        return if (offline) section == BrowseSection.Downloads else viewport == BrowseSection.Catalog
    }
}

// Resolve and execute against one snapshot. A consumed Back must never fall
// through to the screen uncovered by that same input, even during an animation.
fun dispatchClientBack(
    hasModal: Boolean,
    hasPage: Boolean,
    hasParent: Boolean,
    home: ClientHomeBack,
    closeModal: () -> Boolean,
    leavePage: () -> Unit,
    navigateBack: () -> Unit,
    scrollHome: (() -> Boolean)? = null,
    scrollTitle: (() -> Boolean)? = null,
    restoreTitleSource: (() -> Boolean)? = null,
    intercept: (() -> Boolean)? = null,
    repeated: Boolean = false,
    hidePlayerControls: (() -> Unit)? = null,
    exit: (() -> Unit)? = null,
): Boolean {
    if (repeated || intercept?.invoke() == true) return true
    when (resolveAppBackAction(
        hasModal = hasModal,
        hasPage = hasPage,
        canHidePlayerControls = hidePlayerControls != null,
        canNavigateBack = hasParent || home.action.clearsSearch,
        canScrollRootHomeToTop = scrollHome != null,
        canReturnRootHomeToCatalog = home.returnToCatalog,
        canExitApp = exit != null && home.canExitAtRoot(hasParent, scrollHome != null),
    )) {
        AppBackAction.CloseModal -> closeModal()
        AppBackAction.LeavePage -> leavePage()
        AppBackAction.HidePlayerControls -> hidePlayerControls?.invoke()
        AppBackAction.NavigateBack -> {
            if (scrollTitle?.invoke() == true || restoreTitleSource?.invoke() == true) return true
            navigateBack()
        }
        AppBackAction.ReturnRootHomeToCatalog -> navigateBack()
        AppBackAction.ScrollRootHomeToTop -> scrollHome?.invoke()
        AppBackAction.ExitApp -> exit?.invoke()
        AppBackAction.Ignore -> Unit
    }
    return true
}
