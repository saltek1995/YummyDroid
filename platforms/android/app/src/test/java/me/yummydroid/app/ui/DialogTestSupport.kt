package me.yummydroid.app.ui

import androidx.activity.ComponentDialog
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import org.robolectric.shadows.ShadowDialog

internal fun hasDialogTitle(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)

internal fun SemanticsNodeInteractionsProvider.assertCatalogPage(title: String) =
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)).assertIsDisplayed().also {
        onNode(isDialog()).assertDoesNotExist()
    }

internal fun frontDialog() = ShadowDialog.getShownDialogs().filterIsInstance<ComponentDialog>().last { it.isShowing }

internal fun pressDialogBack() = frontDialog().also { it.onBackPressedDispatcher.onBackPressed() }
