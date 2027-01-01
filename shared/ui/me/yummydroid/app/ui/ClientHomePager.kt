package me.yummydroid.app.ui

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.yummydroid.app.BrowseSection

@Composable
internal fun ClientHomePager(
    binding: BrowsePagerBinding,
    content: @Composable (BrowseSection, Int, Boolean, Long) -> Unit,
) {
    if (!binding.usePager) {
        HomePage(binding, binding.pagerPage, content)
        return
    }
    val pager = binding.runtime.pagerState
    val neighbours = if (LocalClientInput.current.keepAdjacentPages) {
        rememberTvPagerNeighbours(pager, binding.active, binding.pagerSettledAtTarget)
    } else 1
    val bars = LocalShelfOverlayInsets.current
    HorizontalPager(
        state = pager,
        key = { binding.pagerSections[it] },
        beyondViewportPageCount = neighbours,
        userScrollEnabled = binding.active,
        modifier = Modifier.fillMaxSize().expandShelfViewport(bars).homeMouseDrag(binding),
    ) { page ->
        Box(Modifier.fillMaxSize().padding(bars)) { HomePage(binding, page, content) }
    }
}

// Use the same pager scroll mutation as touch. It owns settlement until release,
// even when several mouse events arrive before Compose draws the next frame.
@Composable
private fun Modifier.homeMouseDrag(binding: BrowsePagerBinding): Modifier {
    val runtime = binding.runtime
    val pager = runtime.pagerState
    val scope = rememberCoroutineScope()
    var drag by remember(runtime) { mutableStateOf<HomeMouseDrag?>(null) }
    return tabDrag(
        owner = runtime, enabled = binding.active && LocalClientInput.current.mouse,
        mouseOnly = true, index = { binding.pagerPage },
        drag = { distance ->
            val gesture = drag ?: HomeMouseDrag().also { pending ->
                drag = pending
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    pager.scroll(MutatePriority.UserInput) {
                        runtime.takeOverWithGesture()
                        val origin = binding.pagerPage
                        for (offset in pending.offsets) {
                            val stride = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing
                            scrollBy((pager.getOffsetDistanceInPages(origin) + offset) * stride)
                        }
                    }
                    if (!pending.accepted && runtime.programmaticScrollTarget == null) {
                        pager.animateBrowseSection(binding.pagerPage)
                    }
                }
            }
            gesture.offsets.trySend(distance.coerceIn(-1f, 1f))
        },
        release = { accepted ->
            drag?.let {
                it.accepted = accepted
                it.offsets.close()
            }
            drag = null
        },
        onStep = binding::step,
    )
}

private class HomeMouseDrag {
    val offsets = Channel<Float>(Channel.CONFLATED)
    var accepted = false
}

private class HomePageFocus(val enabled: Boolean, val nonce: Long)

@Composable
private fun BrowsePagerBinding.pageFocus(section: BrowseSection, page: Int): HomePageFocus {
    val transition = BrowseFocusTransition(
        pagerPage, pagerSettledAtTarget, runtime.programmaticScrollTarget, runtime.transitionFocusSourcePage,
    )
    val suppressed = section == runtime.suppressedContentFocusSection
    val enabled = transition.canReceiveFocus(
        page, active && dpadFocusEnabled, suppressed && !LocalClientInput.current.mouse,
    )
    val nonce = if (enabled && section == effectiveSection && !suppressed) focusRequestNonce else 0L
    return HomePageFocus(enabled, nonce)
}

@Composable
private fun HomePage(
    binding: BrowsePagerBinding,
    page: Int,
    content: @Composable (BrowseSection, Int, Boolean, Long) -> Unit,
) {
    val runtime = binding.runtime
    val section = if (binding.usePager) binding.pagerSections[page] else binding.effectiveSection
    val current = section == binding.effectiveSection
    val active = binding.active && current && binding.pagerSettledAtTarget
    val focus = binding.pageFocus(section, page)
    runtime.pageStateHolder.SaveableStateProvider(section) {
        CompositionLocalProvider(
            LocalBrowsePageActive provides active,
            LocalGridTabPage provides remember(runtime, page) { GridTabPage(runtime.gridTabs, page) },
            LocalShelfPrefetchEnabled provides (LocalShelfPrefetchEnabled.current && active),
        ) {
            Box(if (current) Modifier.fillMaxSize() else Modifier.fillMaxSize().clearAndSetSemantics { }) {
                content(section, page, focus.enabled, focus.nonce)
            }
        }
    }
}

// Do the extra layout after first paint, never halfway through a section animation.
// Retain the pages across short interruptions, then release them behind details or playback.
@Composable
internal fun rememberTvPagerNeighbours(pager: PagerState, active: Boolean, settled: Boolean): Int {
    var warm by remember(pager) { mutableStateOf(false) }
    LaunchedEffect(pager, active, settled) {
        if (!active) {
            delay(5_000)
            warm = false
        } else if (settled && !warm) {
            delay(500)
            if (!pager.isScrollInProgress) warm = true
        }
    }
    return if (warm) pager.pageCount - 1 else 1
}

// Hosts that deliver one projection at a time must never paint it in a neighbouring slot.
// Retain at most one successful composition per section, scoped to this route and viewer.
@Composable
internal fun <T : Any> rememberHomePages(
    binding: BrowsePagerBinding,
    projection: T,
): (BrowseSection) -> T? {
    val pages = remember(binding.runtime) { mutableMapOf<BrowseSection, T>() }
    val selected = binding.effectiveSection
    SideEffect { pages[selected] = projection }
    return { if (it == selected) projection else pages[it] }
}
