package me.yummydroid.app.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog

internal fun hasDialogTitle(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)

internal fun SemanticsNodeInteractionsProvider.assertCatalogPage(title: String): SemanticsNodeInteraction {
    val page = onNode(hasDialogTitle(title)).assertIsDisplayed()
    onNode(isDialog()).assertDoesNotExist()
    return page
}
