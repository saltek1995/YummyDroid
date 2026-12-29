package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.test.platform.app.InstrumentationRegistry

internal fun hasDialogTitle(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)

internal fun SemanticsNodeInteractionsProvider.assertCatalogPage(title: String) =
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)).assertIsDisplayed().also {
        onNode(isDialog()).assertDoesNotExist()
    }

@OptIn(ExperimentalTestApi::class)
internal fun SemanticsNodeInteraction.pressPageBack() {
    val root = fetchSemanticsNode().root as ViewRootForTest
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val activity = root.view.findViewTreeOnBackPressedDispatcherOwner() as ComponentActivity
        activity.onBackPressedDispatcher.onBackPressed()
    }
}

// Target the window containing this node, even when a nested dialog or an IME is open.
@OptIn(ExperimentalTestApi::class)
internal fun SemanticsNodeInteraction.pressDialogBack() {
    val root = fetchSemanticsNode().root as ViewRootForTest
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val dialog = root.view.findViewTreeOnBackPressedDispatcherOwner() as ComponentDialog
        dialog.onBackPressedDispatcher.onBackPressed()
    }
}
