package me.yummydroid.app.data

import android.content.SharedPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SharedPreferencesCommitTest {
    @Test
    fun allChangesReachTheSameCommitAndReturnItsResult() {
        val state = InMemoryPlaybackPreferences()
        var commits = 0
        val preferences = CommitPreferences(state) { ++commits == 1 }
        assertTrue(preferences.commitChanges {
            putLong("id", 1L)
            putBoolean("active", true)
        })
        assertEquals(1, commits)
        assertEquals(1L, state.getLong("id", 0L))
        assertTrue(state.getBoolean("active", false))
        assertFalse(preferences.commitChanges { clear() })
        assertEquals(2, commits)
    }

    @Test
    fun anExceptionDoesNotCommitPartialChanges() {
        val state = InMemoryPlaybackPreferences()
        val preferences = CommitPreferences(state) { error("Unexpected commit") }
        assertFailsWith<IllegalArgumentException> {
            preferences.commitChanges {
                putLong("id", 1L)
                throw IllegalArgumentException()
            }
        }
        assertTrue(state.all.isEmpty())
    }
}

internal class CommitPreferences(
    private val state: SharedPreferences,
    private val allowCommit: () -> Boolean,
) : SharedPreferences by state {
    override fun edit(): SharedPreferences.Editor {
        val editor = state.edit()
        return object : SharedPreferences.Editor by editor {
            override fun commit(): Boolean = allowCommit() && editor.commit()
        }
    }
}
