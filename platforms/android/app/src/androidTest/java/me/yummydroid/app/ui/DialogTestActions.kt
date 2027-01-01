package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.test.platform.app.InstrumentationRegistry

internal fun SemanticsNodeInteraction.pressPageBack() = dispatchBack<ComponentActivity>()

// Target the window containing this node, even when a nested dialog or an IME is open.
internal fun SemanticsNodeInteraction.pressDialogBack() = dispatchBack<ComponentDialog>()

@OptIn(ExperimentalTestApi::class)
private inline fun <reified T : OnBackPressedDispatcherOwner> SemanticsNodeInteraction.dispatchBack() {
    val root = fetchSemanticsNode().root as ViewRootForTest
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val owner = root.view.findViewTreeOnBackPressedDispatcherOwner() as T
        owner.onBackPressedDispatcher.onBackPressed()
    }
}
