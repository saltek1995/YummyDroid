package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import java.time.LocalDate

@Composable
internal fun DesktopScheduleToolbar(
    state: DesktopState, page: SchedulePage, entry: FocusRequester, tab: FocusRequester,
    step: (Int) -> Boolean, current: () -> Boolean, enterCards: () -> Boolean,
) {
    fun active() = current() && state.schedulePage === page
    ClientScheduleControls(
        page = page,
        onSelectScope = { if (active()) state.selectScheduleScope(it) },
        entry = entry,
        onSelectDay = { if (active()) state.selectScheduleDay(LocalDate.ofEpochDay(it)) },
        layout = ScheduleLayout.Inline(
            rowInput = Modifier.scheduleRowNavigation(tab, enterCards),
            menuInput = { close -> Modifier.secondaryClickBack(close).desktopDirections() },
            stepSection = { active() && step(it) },
            scopeConfirmed = { state.scheduleScope == it },
            enabled = active() && !state.loading,
            refresh = { if (active()) state.reload() },
        ),
    )
}

private fun Modifier.scheduleRowNavigation(tab: FocusRequester, enterCards: () -> Boolean) = onKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown || !event.unmodified()) false
    else when (event.key) {
        Key.DirectionUp -> tab.requestFocus()
        Key.DirectionDown -> enterCards()
        else -> false
    }
}
