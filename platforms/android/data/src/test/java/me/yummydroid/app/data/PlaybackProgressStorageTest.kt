package me.yummydroid.app.data

import android.content.SharedPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackProgressStorageTest {
    @Test
    fun staleSnapshotCannotAcknowledgeAWatchWhenAnotherPositionArrives() {
        val prefs = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(prefs)
        storage.switchProfile(42)
        val old = progress(10, 100)
        storage.save(old)
        val before = storage.readHistoryRevision()
        val pending = storage.pendingChanges(42).single()
        val newer = old.copy(updatedAtMs = 200, positionMs = 20)
        storage.save(newer)
        val changes = mapOf(pending to null)
        assertNull(storage.commitAccountHistory(42, before, emptyList(), changes) { true })
        val reopened = PlaybackProgressStorage(prefs).apply { switchProfile(42) }
        assertEquals(newer, reopened.read(10))
        assertEquals(newer, reopened.pendingChanges(42).single().progress)
    }

    @Test
    fun animeSnapshotReplacementRejectsInterveningSaveAndReset() {
        val storage = PlaybackProgressStorage(InMemoryPlaybackPreferences())
        val old = progress(1, 100).copy(positionMs = 100)
        val other = progress(2, 200)
        val newer = old.copy(positionMs = 900, updatedAtMs = 900)
        storage.replaceAll(listOf(old, other))
        val beforeSave = storage.readHistoryRevision()
        storage.save(newer)
        assertNull(storage.replaceAnimeIfRevision(1, listOf(old), beforeSave))
        assertEquals(listOf(newer), storage.readAnimeHistory(1))
        val beforeReset = storage.readHistoryRevision()
        storage.clearAnime(1)
        assertNull(storage.replaceAnimeIfRevision(1, listOf(old), beforeReset))
        assertEquals(emptyList(), storage.readAnimeHistory(1))
        assertNotNull(storage.replaceAnimeIfRevision(1, listOf(old), storage.readHistoryRevision()))
        assertEquals(listOf(old), storage.readAnimeHistory(1))
        assertEquals(listOf(other), storage.readAnimeHistory(2))
    }

    @Test
    fun snapshotReplacementRejectsInterveningPlayerSaveAndReset() {
        val storage = PlaybackProgressStorage(InMemoryPlaybackPreferences())
        val old = progress(1, 100).copy(positionMs = 100)
        val newer = old.copy(positionMs = 900, updatedAtMs = 900)
        storage.save(old)
        val beforeSave = storage.readHistoryRevision()
        storage.save(newer)
        assertNull(storage.replaceAllIfRevision(listOf(old), beforeSave))
        assertEquals(listOf(newer), storage.readAll())

        val beforeReset = storage.readHistoryRevision()
        storage.clearAnime(1)
        assertNull(storage.replaceAllIfRevision(listOf(old), beforeReset))
        assertEquals(emptyList(), storage.readAll())

        assertNotNull(storage.replaceAllIfRevision(listOf(old), storage.readHistoryRevision()))
        assertEquals(listOf(old), storage.readAll())
    }

    @Test
    fun batchReplacementMatchesSequentialSavesIncludingStableTies() {
        val random = kotlin.random.Random(41)
        val episodes = listOf("1", "1.0", "2", "", "Special", "NaN", "-0.0", "0.0")
        repeat(30) {
            val entries = List(60) {
                progress(animeId = random.nextLong(1, 5), updatedAtMs = random.nextLong(4)).copy(
                    videoId = random.nextLong(1, 5),
                    groupKey = "CVH|Voice ${random.nextInt(3)}",
                    episode = episodes.random(random),
                    positionMs = random.nextLong(-100, 10_000),
                    durationMs = random.nextLong(-100, 20_000),
                )
            }
            val sequential = PlaybackProgressStorage(InMemoryPlaybackPreferences())
            entries.forEach(sequential::save)
            val batched = PlaybackProgressStorage(InMemoryPlaybackPreferences())
            batched.replaceAll(entries)
            (1L..4L).forEach { animeId ->
                assertEquals(sequential.readAnimeHistory(animeId), batched.readAnimeHistory(animeId))
            }
        }

        val first = progress(10, 1).copy(videoId = 20, groupKey = "CVH|A")
        val second = first.copy(videoId = 10, groupKey = "CVH|B")
        val winner = first.copy(videoId = 10, updatedAtMs = 2)
        val storage = PlaybackProgressStorage(InMemoryPlaybackPreferences())
        storage.replaceAll(listOf(first, second, winner))
        assertEquals(listOf(second, winner), storage.readAnimeHistory(10))
    }

    @Test
    fun batchReplacementWritesOnceWithoutReadingIndividualHistories() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        storage.saveSelection(selection())
        storage.save(progress(99, 1))
        val editsBefore = preferences.editCalls
        val readsBefore = preferences.stringReads

        storage.replaceAll(List(500) { index ->
            progress((index % 5 + 1).toLong(), index.toLong()).copy(episode = index.toString())
        })

        assertEquals(1, preferences.editCalls - editsBefore)
        assertEquals(0, preferences.stringReads - readsBefore)
        assertEquals(500, storage.readAll().size)
        assertEquals(emptyList(), storage.readAnimeHistory(99))
        assertEquals(selection(), storage.readSelection(10))
    }

    @Test
    fun unchangedSnapshotPreservesRevisionAndDoesNotNotifyPreferences() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        val history = listOf(progress(10, 1), progress(20, 2))
        storage.replaceAll(history)
        val revision = storage.readHistoryRevision()
        val edits = preferences.editCalls
        val changedKeys = mutableListOf<String?>()
        preferences.registerOnSharedPreferenceChangeListener { _, key -> changedKeys += key }

        storage.replaceAll(history)

        assertEquals(revision, storage.readHistoryRevision())
        assertEquals(edits, preferences.editCalls)
        assertEquals(emptyList(), changedKeys)
    }

    @Test
    fun snapshotDeltaKeepsUnchangedPreferenceKeysUntouched() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        val original = progress(10, 1)
        val other = progress(20, 2)
        storage.saveSelection(selection())
        storage.replaceAll(listOf(original, other))
        val before = preferences.all
        val changedKeys = mutableListOf<String?>()
        preferences.registerOnSharedPreferenceChangeListener { _, key -> changedKeys += key }

        storage.replaceAll(listOf(original.copy(positionMs = 1_500), other))

        assertEquals(
            before.filterKeys { it != "viewer_0_anime_history_10" },
            preferences.all.filterKeys { it != "viewer_0_anime_history_10" },
        )
        assertEquals(listOf<String?>("viewer_0_anime_history_10"), changedKeys)
    }

    @Test
    fun snapshotDeltaRemovesOnlyMissingAnimeHistory() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        val retained = progress(20, 2)
        storage.replaceAll(listOf(progress(10, 1), retained))
        val revision = storage.readHistoryRevision()

        storage.replaceAll(listOf(retained))

        assertEquals(revision + 1, storage.readHistoryRevision())
        assertEquals(emptyList(), storage.readAnimeHistory(10))
        assertEquals(listOf(retained), storage.readAnimeHistory(20))
    }

    @Test
    fun replacingOneAnimeWithAnIdenticalSnapshotIsANoOp() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        val history = listOf(progress(10, 1))
        storage.replaceAnime(10, history)
        val revision = storage.readHistoryRevision()
        val edits = preferences.editCalls

        storage.replaceAnime(10, history)

        assertEquals(revision, storage.readHistoryRevision())
        assertEquals(edits, preferences.editCalls)
    }

    @Test
    fun replacingOneAnimeKeepsOtherAnimeAndSelectionAndCanClearTheTarget() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        val other = progress(20, 1)
        val replacement = progress(10, 2).copy(positionMs = -1, durationMs = -1)
        storage.saveSelection(selection())
        storage.replaceAll(listOf(progress(10, 1), other))
        storage.replaceAnime(10, listOf(replacement, progress(20, 3)))
        val restored = PlaybackProgressStorage(preferences)
        assertEquals(listOf(replacement.copy(positionMs = 0, durationMs = 0)), restored.readAnimeHistory(10))
        assertEquals(listOf(other), restored.readAnimeHistory(20))
        assertEquals(selection(), restored.readSelection(10))
        restored.replaceAnime(10, listOf(other))
        assertEquals(emptyList(), restored.readAnimeHistory(10))
        assertEquals(listOf(other), restored.readAnimeHistory(20))
    }

    @Test
    fun saveIfNewerReadsOnceAndPreservesPositionVersusTimestampPolicy() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        val original = progress(10, 100)
        storage.save(original)
        val editsBefore = preferences.editCalls
        val readsBefore = preferences.stringReads
        assertEquals(original, storage.saveIfNewer(original.copy(positionMs = 500)))
        assertEquals(1, preferences.stringReads - readsBefore)
        assertEquals(editsBefore, preferences.editCalls)

        val advancedButOlder = original.copy(positionMs = 1_500, updatedAtMs = 50)
        assertEquals(advancedButOlder, storage.saveIfNewer(advancedButOlder))
        assertEquals(listOf(original), storage.readAnimeHistory(10))
        assertEquals(editsBefore, preferences.editCalls)
        val advanced = advancedButOlder.copy(updatedAtMs = 200)
        assertEquals(advanced, storage.saveIfNewer(advanced))
        assertEquals(listOf(advanced), storage.readAnimeHistory(10))
    }

    @Test
    fun selectionSurvivesStorageRecreationAndHistoryReplacement() {
        val preferences = InMemoryPlaybackPreferences()
        val selection = selection()
        PlaybackProgressStorage(preferences).apply {
            saveSelection(selection)
            save(progress(animeId = 10, updatedAtMs = 100L))
            replaceAll(listOf(progress(animeId = 20, updatedAtMs = 200L)))
        }

        val restored = PlaybackProgressStorage(preferences)

        assertEquals(selection, restored.readSelection(animeId = 10))
        assertEquals(listOf(20L), restored.readAll().map(PlaybackProgress::animeId))
    }

    @Test
    fun clearingHistoryKeepsLongTermPlaybackSelection() {
        val preferences = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(preferences)
        val selection = selection()
        storage.saveSelection(selection)
        storage.save(progress(animeId = 10, updatedAtMs = 100L))

        storage.clearAnime(animeId = 10)

        assertEquals(selection, storage.readSelection(animeId = 10))
        assertEquals(emptyList(), storage.readAnimeHistory(animeId = 10))

        storage.save(progress(animeId = 10, updatedAtMs = 200L))
        storage.clear()

        assertEquals(selection, storage.readSelection(animeId = 10))
        assertEquals(emptyList(), storage.readAll())
    }

    @Test
    fun savingTheSameSelectionDoesNotRewriteItsTimestamp() {
        val storage = PlaybackProgressStorage(InMemoryPlaybackPreferences())
        val original = selection()
        storage.saveSelection(original)

        storage.saveSelection(original.copy(updatedAtMs = original.updatedAtMs + 1_000L))

        assertEquals(original, storage.readSelection(original.animeId))
    }

    @Test
    fun onlyTheOwningProfileRestoresPendingSavesAcrossCacheReplacement() {
        val prefs = InMemoryPlaybackPreferences()
        val stored = PlaybackProgressStorage(prefs)
        stored.switchProfile(7)
        val local = progress(1, 15_000)
        stored.save(local, profileId = 7)
        assertEquals(emptyList(), stored.readForProfile(2))
        assertEquals(emptyList(), stored.readForProfile(null))
        stored.replaceAll(emptyList())
        val restarted = PlaybackProgressStorage(prefs)
        restarted.switchProfile(7, restoreCachedSession = true)
        assertEquals(listOf(local), restarted.readForProfile(7))
        assertEquals(listOf(local), restarted.readForProfile(7, 1))
        assertEquals(emptyList(), restarted.readForProfile(7, 2))
        assertEquals(emptyList(), restarted.readForProfile(2, 1))
        val original = restarted.pendingForPosition(7, local).single()
        restarted.save(local.copy(positionMs = 1_500, updatedAtMs = 16_000), profileId = 7)
        assertFalse(restarted.updatePending(original, original.copy(sent = true)))
        assertEquals(false, restarted.pendingChanges(7).single().sent)
        restarted.clear()
        assertEquals(emptyList(), restarted.pendingChanges())
    }

    @Test
    fun profileReadNormalizesLegacyRowsAndAppliesOnlyItsOwnEdits() {
        val prefs = InMemoryPlaybackPreferences()
        val old = progress(10, 10)
        val other = old.copy(videoId = 11, groupKey = "Other", positionMs = 3_000)
        val pending = progress(20, 20).copy(durationMs = -1)
        val reset = historyReset(7, 10, listOf(10), emptyList(), nowMs = 15).copy(targetedVideoIds = listOf(10))
        val edit = historyWrite(7, pending, listOf(21))
        prefs.edit()
            .putString("viewer_7_anime_history_10", listOf(old, other, other).encodeAppJson())
            .putString("viewer_8_anime_history_10", listOf(old).encodeAppJson())
            .putString("pending_playback_7_10_${reset.slotKey}", reset.encodeAppJson())
            .putString("pending_playback_7_20_${edit.slotKey}", edit.encodeAppJson())
            .apply()

        val restarted = PlaybackProgressStorage(prefs).apply { switchProfile(7) }
        val clipped = other.copy(positionMs = 2_000)
        assertEquals(listOf(old, clipped), restarted.readAnimeHistory(10))
        assertEquals(listOf(clipped), restarted.readForProfile(7, 10))
        assertEquals(listOf(clipped, pending.copy(durationMs = 0)), restarted.readForProfile(7))
        assertEquals(listOf(old), restarted.readForProfile(8))
        assertTrue(restarted.readForProfile(null).isEmpty())
        assertEquals(listOf(reset, edit), restarted.pendingChanges(7))
    }

    @Test
    fun positionLookupIncludesBothResetKindsAndAcknowledgementRequiresTheSameMirrors() {
        val storage = PlaybackProgressStorage(InMemoryPlaybackPreferences())
        storage.switchProfile(7)
        val viewer = storage.viewer
        storage.setHistoryMode(viewer, SiteHistoryMode.Synchronize)
        val sample = progress(10, 100)
        storage.save(sample, videoIds = listOf(10, 11))
        val initial = storage.pendingForPosition(7, sample).single()
        storage.save(sample, videoIds = listOf(10, 12))
        assertFalse(storage.updatePending(initial, initial.copy(sent = true)))
        val current = storage.pendingForPosition(7, sample).single()
        assertTrue(storage.updatePending(current, current.copy(sent = true)))
        assertFalse(storage.updatePending(current, current.copy(sent = true)))

        assertNotNull(storage.setEpisodesWatchedIfCurrent(viewer, mapOf(sample to listOf(10L, 12L)), watched = false))
        storage.save(sample, videoIds = listOf(10, 12))
        val episode = storage.pendingForPosition(7, sample)
        assertEquals(2, episode.size)
        assertEquals(listOf(10L, 12L), episode.single { it.progress == null }.targetedVideoIds)
        storage.clearAnime(10, videoIds = listOf(10, 12))
        storage.save(sample, videoIds = listOf(10, 12))
        val title = storage.pendingForPosition(7, sample)
        assertEquals(2, title.size)
        assertEquals(storage.pendingReset(7, 10), title.single { it.progress == null })
    }

    @Test
    fun acknowledgedHistoryAndVoiceArePrivateAcrossViewerChangesAndRestarts() {
        val prefs = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(prefs)
        val guest = progress(10, 10)
        val first = progress(10, 20)
        val second = progress(10, 30)
        storage.save(guest)
        storage.saveSelection(selection())
        storage.switchProfile(1)
        assertEquals(emptyList(), storage.readAll())
        assertNull(storage.readSelection(10))
        storage.replaceAll(listOf(first))
        storage.saveSelection(selection().copy(sourceKey = "first"))
        storage.switchProfile(11)
        assertNull(storage.read(10))
        assertNull(storage.readSelection(10))
        storage.replaceAnime(10, listOf(second))
        storage.saveSelection(selection().copy(sourceKey = "second"))
        storage.switchProfile(null)
        assertEquals(guest, storage.read(10))
        assertEquals(selection(), storage.readSelection(10))
        val restarted = PlaybackProgressStorage(prefs)
        assertEquals(listOf(first), restarted.readForProfile(1))
        assertEquals(listOf(second), restarted.readForProfile(11))
        restarted.switchProfile(1, restoreCachedSession = true)
        assertEquals(first, restarted.read(10))
        assertEquals("first", restarted.readSelection(10)?.sourceKey)
        restarted.clear()
        restarted.switchProfile(11)
        assertEquals(second, restarted.read(10))
        assertEquals("second", restarted.readSelection(10)?.sourceKey)
    }

    @Test
    fun staleOwnerAndEarlierSessionCannotWriteOrEraseActiveHistory() {
        val storage = PlaybackProgressStorage(InMemoryPlaybackPreferences())
        storage.switchProfile(7)
        val first = progress(10, 15)
        storage.save(first, 7)
        val before = storage.readHistoryRevision()
        val original = storage.viewer
        storage.switchProfile(8)
        storage.save(progress(10, 20), 7)
        storage.clearAnime(10, 7)
        assertTrue(storage.readAll().isEmpty())
        storage.clear()
        assertEquals(first, storage.pendingChanges(7).single().progress)
        storage.switchProfile(7)
        assertNull(storage.replaceAllIfRevision(emptyList(), before))
        assertNull(storage.replaceAnimeIfRevision(10, emptyList(), before))
        assertFalse(storage.clearAnimeIfCurrent(original, 10, emptyList()))
        assertNull(storage.saveIfCurrent(original, progress(10, 30), emptyList()))
        assertEquals(first, storage.read(10))
        val active = storage.viewer
        storage.switchProfile(7, restoreCachedSession = true)
        assertTrue(storage.viewer === active)
        assertTrue(storage.clearAnimeIfCurrent(active, 10, emptyList()))
        assertTrue(storage.readAll().isEmpty())
        assertNotNull(storage.pendingReset(7, 10))
    }

    @Test
    fun deviceClearRetiresOldWritesWithoutRevokingNewPlaybackOrSendingAReset() {
        val storage = PlaybackProgressStorage(InMemoryPlaybackPreferences())
        val guest = progress(10, 10)
        val local = assertNotNull(storage.saveIfCurrent(storage.viewer, guest, listOf(11)))
        assertEquals(guest, local.progress)
        assertNull(local.change)
        storage.switchProfile(7)
        val before = storage.viewer
        assertTrue(storage.setHistoryMode(before, SiteHistoryMode.Synchronize))
        val initial = assertNotNull(storage.saveIfCurrent(before, progress(10, 20), listOf(11)))
        assertEquals(storage.pendingChanges(7).single(), initial.change)
        assertTrue(storage.clearIfCurrent(before))
        assertNull(storage.saveIfCurrent(before, progress(10, 30), listOf(11)))
        assertFalse(storage.clearAnimeIfCurrent(before, 10, listOf(11)))
        assertTrue(storage.readAll().isEmpty())
        assertTrue(storage.pendingChanges(7).isEmpty())
        assertEquals(listOf(guest), storage.readForProfile(null))
        assertEquals(SiteHistoryMode.Synchronize, storage.historyMode(7))
        val fresh = progress(10, 40)
        assertNotNull(storage.saveIfCurrent(storage.viewer, fresh, listOf(11)))
        assertFalse(storage.clearIfCurrent(before))
        assertEquals(fresh, storage.read(10))
        assertEquals(fresh, storage.pendingChanges(7).single().progress)
    }

    @Test
    fun siteHistoryPermissionIsPerAccountAndOnlyFutureViewsCanAcquireUploadTargets() {
        val prefs = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(prefs)
        assertEquals(SiteHistoryMode.Disabled, storage.historyMode(null))
        assertFalse(storage.setHistoryMode(storage.viewer, SiteHistoryMode.Synchronize))
        storage.switchProfile(7)
        val old = storage.viewer
        assertEquals(SiteHistoryMode.Receive, storage.historyMode(7))
        assertNotNull(storage.saveIfCurrent(old, progress(10, 15), listOf(11)))
        assertTrue(storage.setHistoryMode(old, SiteHistoryMode.Synchronize))
        storage.switchProfile(8)
        assertFalse(storage.setHistoryMode(old, SiteHistoryMode.Disabled))
        assertEquals(SiteHistoryMode.Receive, storage.historyMode(8))
        assertTrue(storage.setHistoryMode(storage.viewer, SiteHistoryMode.Disabled))
        storage.save(progress(40, 100))
        storage.clearAnime(40, videoIds = listOf(40))
        assertTrue(storage.pendingChanges(8).isEmpty())
        val restarted = PlaybackProgressStorage(prefs)
        restarted.switchProfile(7, restoreCachedSession = true)
        assertEquals(SiteHistoryMode.Synchronize, restarted.historyMode(7))
        assertEquals(SiteHistoryMode.Disabled, restarted.historyMode(8))
        assertEquals(emptyList(), restarted.pendingChanges(7).single().videoIds)
        assertNotNull(restarted.saveIfCurrent(restarted.viewer, progress(20, 16), listOf(21)))
        assertEquals(listOf(21L, 20L), restarted.pendingChanges(7).single { it.animeId == 20L }.videoIds)
        assertTrue(restarted.setHistoryMode(restarted.viewer, SiteHistoryMode.Receive))
        assertEquals(SiteHistoryMode.Receive, PlaybackProgressStorage(prefs).historyMode(7))
    }

    @Test
    fun resetFindsAReadOnlyPositionAfterItsCachedRowWasReplaced() {
        val prefs = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(prefs).apply { switchProfile(7) }
        storage.save(progress(10, 15), videoIds = listOf(11))
        storage.replaceAll(emptyList())
        val restarted = PlaybackProgressStorage(prefs).apply { switchProfile(7) }
        assertTrue(restarted.readAll().isEmpty())
        assertTrue(restarted.pendingChanges(7).single().videoIds.isEmpty())
        restarted.clearAnime(10)
        assertEquals(listOf(10L), assertNotNull(restarted.pendingReset(7, 10)).videoIds)
        assertTrue(restarted.readForProfile(7).isEmpty())
    }

    @Test
    fun resetRetainsPendingMirrorsAcrossRestartAndIgnoresAnOlderAcknowledgement() {
        val prefs = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(prefs)
        storage.switchProfile(7)
        assertTrue(storage.setHistoryMode(storage.viewer, SiteHistoryMode.Synchronize))
        storage.save(progress(10, 15), videoIds = listOf(11, 0, 10))
        storage.save(progress(20, 16), videoIds = listOf(21))
        storage.clearAnime(10, videoIds = listOf(12))
        val first = assertNotNull(storage.pendingReset(7, 10))
        assertEquals(listOf(12L, 11L, 10L), first.videoIds)
        val restarted = PlaybackProgressStorage(prefs)
        restarted.switchProfile(7, restoreCachedSession = true)
        restarted.clearAnime(10, videoIds = listOf(13))
        restarted.updatePending(first, first.copy(sent = true))
        val latest = assertNotNull(restarted.pendingReset(7, 10))
        assertFalse(latest.sent)
        assertEquals(listOf(13L, 12L, 11L, 10L), latest.videoIds)
        assertEquals(listOf(21L, 20L), restarted.pendingChanges(7).single { it.animeId == 20L }.videoIds)
    }

    @Test
    fun manualEpisodeEditsRequireAnAccountAndAreAtomicWithItsSyncJournal() {
        val prefs = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(prefs)
        val guest = storage.viewer
        val one = progress(10, 10).copy(positionMs = 2_000)
        val two = one.copy(episode = "2", videoId = 20, updatedAtMs = 20)
        val targets = mapOf(one to listOf(10L, 11L), two to listOf(20L))
        storage.save(two)
        val before = prefs.editCalls
        assertNull(storage.setEpisodesWatchedIfCurrent(guest, targets, true))
        assertNull(storage.setEpisodesWatchedIfCurrent(guest, targets, false))
        assertEquals(before, prefs.editCalls)
        assertEquals(listOf(two), storage.readAll())
        assertTrue(storage.pendingChanges().isEmpty())
        storage.switchProfile(2)
        assertNull(storage.setEpisodesWatchedIfCurrent(guest, targets, true))
        assertTrue(storage.readAll().isEmpty())
        val accountEdits = prefs.editCalls
        assertEquals(listOf(one, two), storage.setEpisodesWatchedIfCurrent(storage.viewer, targets, true))
        assertEquals(accountEdits + 1, prefs.editCalls)
        assertEquals(2, storage.pendingChanges(2).size)
        assertEquals(listOf(two), storage.setEpisodesWatchedIfCurrent(storage.viewer, mapOf(one to listOf(10L)), false))
        val journal = storage.pendingChanges(2)
        assertEquals(two, journal.single { it.progress != null }.progress)
        assertEquals(setOf(10L, 11L), journal.single { it.progress == null }.videoIds.toSet())
        assertNull(storage.pendingReset(2, 10))
        storage.setEpisodesWatchedIfCurrent(storage.viewer, targets, true)
        assertTrue(storage.pendingChanges(2).all { it.progress != null })
        assertEquals(listOf(two), storage.readForProfile(null))
    }

    @Test
    fun restoredOwnerReceivesLegacyCacheOnceWithoutOtherAccountsPendingPlayback() {
        val prefs = InMemoryPlaybackPreferences()
        val owner = progress(10, 50)
        val foreign = progress(10, 60).copy(episode = "2", videoId = 20)
        val pending = PendingPlaybackChange(2, 10, foreign, listOf(20L), 60)
        prefs.edit()
            .putString("anime_history_10", listOf(owner, foreign).encodeAppJson())
            .putString("anime_selection_10", selection().encodeAppJson())
            .putString("pending_playback_2_10_${foreign.progressSyncKey()}", pending.encodeAppJson())
            .apply()
        val storage = PlaybackProgressStorage(prefs)
        assertTrue(storage.readForProfile(null).isEmpty())
        storage.switchProfile(1, restoreCachedSession = true)
        assertEquals(listOf(owner), storage.readAll())
        assertEquals(selection(), storage.readSelection(10))
        assertEquals(listOf(foreign), storage.readForProfile(2))
        assertFalse(prefs.contains("anime_history_10"))
        assertFalse(prefs.contains("anime_selection_10"))
        val restarted = PlaybackProgressStorage(prefs)
        restarted.switchProfile(2, restoreCachedSession = true)
        assertNull(restarted.readSelection(10))
        assertEquals(listOf(owner), restarted.readForProfile(1))
        assertTrue(restarted.readForProfile(null).isEmpty())
    }

    @Test
    fun explicitLoginCannotAdoptLegacyGuestHistoryWithoutConsent() {
        val prefs = InMemoryPlaybackPreferences()
        val guest = progress(10, 10)
        prefs.edit().putString("anime_history_10", listOf(guest).encodeAppJson()).apply()
        val storage = PlaybackProgressStorage(prefs)
        storage.switchProfile(9)
        assertTrue(storage.readAll().isEmpty())
        assertEquals(listOf(guest), storage.readForProfile(null))
        storage.switchProfile(null)
        assertEquals(guest, storage.read(10))
    }

    private fun selection(): PlaybackSelection {
        return PlaybackSelection(
            animeId = 10,
            groupKey = "Kodik|Voice",
            voiceKey = "voice",
            sourceKey = "kodik|kodik.test",
            updatedAtMs = 300L,
        )
    }

    private fun progress(animeId: Long, updatedAtMs: Long): PlaybackProgress {
        return PlaybackProgress(
            animeId = animeId,
            videoId = animeId,
            animeTitle = "Anime $animeId",
            posterUrl = "",
            groupKey = "CVH|Voice",
            episode = "1",
            positionMs = 1_000L,
            durationMs = 2_000L,
            updatedAtMs = updatedAtMs,
        )
    }
}

internal class InMemoryPlaybackPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()
    private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    var editCalls = 0
        private set
    var stringReads = 0
        private set

    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, defValue: String?): String? {
        stringReads++
        return values[key] as? String ?: defValue
    }
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? {
        @Suppress("UNCHECKED_CAST")
        return (values[key] as? Set<String>)?.toSet() ?: defValues
    }
    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = key in values
    override fun edit(): SharedPreferences.Editor {
        editCalls++
        return Editor(values, listeners)
    }
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        listener?.let(listeners::add)
    }
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        listener?.let(listeners::remove)
    }

    private class Editor(
        private val values: MutableMap<String, Any?>,
        private val listeners: Set<SharedPreferences.OnSharedPreferenceChangeListener>,
    ) : SharedPreferences.Editor {
        private val updates = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clearRequested = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = update(key, value)
        override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor {
            return update(key, values?.toSet())
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = update(key, value)
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = update(key, value)
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = update(key, value)
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = update(key, value)
        override fun remove(key: String): SharedPreferences.Editor = apply { removals += key }
        override fun clear(): SharedPreferences.Editor = apply { clearRequested = true }
        override fun commit(): Boolean {
            applyChanges()
            return true
        }
        override fun apply() = applyChanges()

        private fun update(key: String, value: Any?): SharedPreferences.Editor = apply {
            updates[key] = value
            removals -= key
        }

        private fun applyChanges() {
            val before = values.toMap()
            if (clearRequested) values.clear()
            removals.forEach(values::remove)
            updates.forEach { (key, value) ->
                if (value == null) values.remove(key) else values[key] = value
            }
            (before.keys + values.keys)
                .filter { before[it] != values[it] }
                .forEach { key -> listeners.forEach { listener -> listener.onSharedPreferenceChanged(null, key) } }
        }
    }
}
