package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.LocalWatchHistoryMergePrompt
import me.yummydroid.app.data.UserProfile

class ClientDialogsTest {
    private val viewer = UserProfile(42, "Viewer", "")
    private val offer = LocalWatchHistoryMergePrompt(42, 1, emptyList())

    @Test
    fun onlyTheVisiblePromptReceivesBack() {
        val calls = mutableListOf<String>()
        fun close(dialogs: ClientDialogs) = dialogs.dismiss(
            { pending, accept ->
                assertTrue(pending === offer)
                assertFalse(accept)
                calls.add("history")
            },
            { calls.add(it.name) },
        )
        assertTrue(close(ClientDialogs(viewer, offer, playing = false, profile = true, update = true)))
        assertEquals(listOf("Update"), calls)
        assertTrue(close(ClientDialogs(viewer, offer, playing = false, profile = true)))
        assertEquals(listOf("Update", "history"), calls)
        assertTrue(close(ClientDialogs(viewer, null, playing = false, profile = true)))
        assertEquals(listOf("Update", "history", "Profile"), calls)
    }

    @Test
    fun guestAndOtherViewersNeverInheritAnOfferAndPlayerDefersPrompts() {
        for (dialogs in listOf(
            ClientDialogs(null, offer, playing = false),
            ClientDialogs(viewer, offer.copy(profileId = 24), playing = false),
            ClientDialogs(viewer, offer, playing = true, update = true),
        )) {
            assertEquals(null, dialogs.top)
            assertFalse(dialogs.dismiss({ _, _ -> error("Unrelated offer") }, { error("No dialog") }))
        }
    }
}
