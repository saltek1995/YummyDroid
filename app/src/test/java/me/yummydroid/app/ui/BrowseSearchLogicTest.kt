package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import androidx.compose.ui.focus.FocusRequester

class BrowseSearchLogicTest {
    @Test
    fun visibleHistoryKeepsTheSixMostRecentEntriesInOrder() {
        val history = (1..8).map { "query-$it" }

        assertEquals(history.take(6), visibleSearchHistory(history))
    }

    @Test
    fun catalogSubmissionPreservesRawTextRejectsOneCharacterAndAllowsClearing() {
        assertEquals("  anime title  ", submittedSearchQuery("  anime title  "))
        assertEquals("", submittedSearchQuery(""))
        assertNull(submittedSearchQuery("  "))
        assertNull(submittedSearchQuery("K "))
        assertNull(submittedSearchQuery(" K "))
        assertNull(submittedSearchQuery("a"))
        assertNull(submittedSearchQuery(" "))
    }

    @Test
    fun localHistoryKeepsItsSingleCharacterSearchAndTrimming() {
        assertEquals("a", submittedSearchQuery(" a ", catalogSearch = false))
        assertNull(submittedSearchQuery(" ", catalogSearch = false))
    }

    @Test
    fun dismissingOrNavigatingAwayDoesNotApplyTheUnsubmittedDraft() {
        val submitted = mutableListOf<String>()
        var dismissals = 0
        val actions = actions("draft", submitted, onDismiss = { dismissals++ })
        actions.dismissSearch()
        actions.exitDownFromSearch()
        assertEquals(emptyList(), submitted)
        assertEquals(1, dismissals)
    }

    @Test
    fun submitReadsTheLatestEditEvenBeforeTheActionsAreRecreated() {
        val submitted = mutableListOf<String>()
        var draft = ""
        var keyboardHides = 0
        val actions = actions("", submitted, onHideKeyboard = { keyboardHides++ }, currentQuery = { draft })
        draft = "Naruto"
        actions.submitAndHideKeyboard()
        draft = "Bleach"
        actions.submitAndHideKeyboard()
        assertEquals(listOf("Naruto", "Bleach"), submitted)
        assertEquals(2, keyboardHides)
    }

    @Test
    fun clearResetsDraftAndAppliedSearchWithoutSubmittingOrDismissing() {
        val submitted = mutableListOf<String>()
        var draft = "Naruto"
        var clears = 0
        val actions = actions(draft, submitted, currentQuery = { draft }, onClearQuery = {
            draft = ""
            clears++
        }, onDismiss = { error("Clear must leave search open") },
            onHideKeyboard = { error("Clear must leave the input available") })
        actions.clearQuery()
        assertEquals("", draft)
        assertEquals(1, clears)
        assertEquals(emptyList(), submitted)
    }

    @Test
    fun confirmationAppliesRawDraftButRejectsShortQueriesWithoutHidingKeyboard() {
        val submitted = mutableListOf<String>()
        var keyboardHides = 0
        val short = actions("a", submitted, onHideKeyboard = { keyboardHides++ })
        assertFalse(short.submitCurrentQuery())
        short.submitAndHideKeyboard()
        assertEquals(0, keyboardHides)
        actions(" Naruto ", submitted).submitCurrentQuery()
        actions("", submitted).submitCurrentQuery()
        assertEquals(listOf(" Naruto ", ""), submitted)
    }

    @Test
    fun closingLiveHistoryDoesNotReinsertTheDeletedQuery() {
        val submitted = mutableListOf<String>()
        val actions = actions("removed", submitted, catalogSearch = false)
        actions.dismissSearch()
        actions.exitDownFromSearch()
        assertEquals(emptyList(), submitted)
        actions.submitAndHideKeyboard()
        assertEquals(listOf("removed"), submitted)
    }

    @Test
    fun unavailableOrRestrictedVoiceInputLeavesManualSearchAvailable() {
        assertFalse(tryLaunchVoiceSearch { throw android.content.ActivityNotFoundException() })
        assertFalse(tryLaunchVoiceSearch { throw SecurityException() })
        assertFalse(tryLaunchVoiceSearch { throw IllegalStateException() })
        kotlin.test.assertTrue(tryLaunchVoiceSearch {})
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> {
            tryLaunchVoiceSearch { throw kotlinx.coroutines.CancellationException() }
        }
    }

    private fun actions(
        draft: String,
        submitted: MutableList<String>,
        onDismiss: () -> Unit = {},
        onHideKeyboard: () -> Unit = {},
        currentQuery: () -> String = { draft },
        onClearQuery: () -> Unit = {},
        catalogSearch: Boolean = true,
    ) = SearchDialogActions(
        catalogSearch = catalogSearch,
        query = currentQuery,
        isTelevision = false,
        inputFocusRequester = FocusRequester(),
        historyFocusRequesters = emptyList(),
        showKeyboard = {},
        hideKeyboardAction = onHideKeyboard,
        onSubmitQuery = { submitted += it },
        onDismiss = onDismiss,
        onExitDown = {},
        onClearQuery = onClearQuery,
    )
}
