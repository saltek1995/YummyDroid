package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class CollectionDraftTest {
    @Test
    fun editsCompareTheActualWritePayloadAndAllowRemovingTheFinalTitle() {
        val original = CollectionDraft("Films", language = null, entries = listOf(CollectionEntry(13, "One")))
        val same = original.copy(title = " Films ", entries = listOf(CollectionEntry(13, "Localized title")))
        assertFalse(same.canSaveOver(original))
        assertFalse(same.copy(title = " ").canSaveOver(original))
        val cleared = original.withoutEntry(13)
        assertTrue(cleared.canSaveOver(original))
        assertEquals(Json.parseToJsonElement("""{"anime_ids":[]}"""), cleared.changesFrom(original))
    }
}
