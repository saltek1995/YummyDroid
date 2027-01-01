package me.yummydroid.app.player

import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.matchingVoiceTitle
import kotlin.test.*
import me.yummydroid.app.data.VideoVariant

class PlayerChoicesTest {
    private val current = VideoVariant(
        id = 1, animeId = 27, player = "Alloha", dubbing = "Voice A", episode = "6",
        url = "https://player.invalid/6", index = 6, durationSeconds = 1200, views = 0,
    )
    private val mirror = current.copy(id = 2, player = "Kodik")
    private val otherVoice = mirror.copy(id = 3, dubbing = "Voice B")
    private val sameProvider = current.copy(id = 4, dubbing = "Voice B")
    private val next = current.copy(id = 5, episode = "7", index = 7)
    private val otherTitle = current.copy(id = 6, animeId = 55, player = "Other")

    @Test fun changingSourceDoesNotReplaceTheDubWithEarlierSubtitlesFromTheSameStudio() {
        val dub = current.copy(player = "CVH", dubbing = "Озвучка AniLibria")
        val audio = dub.copy(id = 1503729, player = "Yummy", url = "https://yummyplayer.me/player/27/6?default_audio=84")
        val subs = audio.copy(id = 1503725, dubbing = "Субтитры AniLibria", url = audio.url + "&default_subs=1")
        val available = listOf(subs, audio, dub)
        val choices = PlayerChoices(dub, available)
        assertEquals(listOf(dub, audio), choices.sources)
        assertEquals(listOf("AniLibria", "Субтитры AniLibria"), choices.voices.map { it.matchingVoiceTitle })
        assertEquals(listOf(subs), PlayerChoices(subs, available).sources)
        assertEquals(PlaybackChangeKind.Voice, audio.playerSelection(subs, 123, PreferredQuality.Auto, false).kind)
    }

    @Test fun changingVoicePrefersCurrentProviderAndSourcesStayInCurrentEpisode() {
        val choices = PlayerChoices(current, listOf(
            otherVoice, next, otherTitle, mirror, current, sameProvider,
            mirror.copy(id = 9, player = "YouTube"),
        ))
        assertEquals(listOf(current, sameProvider), choices.voices)
        assertEquals(listOf(current, mirror), choices.sources)
    }

    @Test fun unavailableVoiceOffersEachProviderWithoutChangingTheCurrentSelection() {
        val alternate = otherVoice.copy(id = 8, player = "Another")
        val choices = PlayerChoices(current, listOf(otherVoice, alternate, next))
        assertEquals(2, choices.voices.size)
        assertEquals(listOf(otherVoice, alternate), choices.sourceChoicesForVoice(choices.voices.last()))
        assertEquals(current, choices.current)
        val same = PlayerChoices(current, listOf(otherVoice, alternate, sameProvider))
        assertEquals(sameProvider, same.voices.last())
        assertTrue(same.sourceChoicesForVoice(sameProvider).isEmpty())
    }

    @Test fun alternativesRespectEpisodeTitleAndExternalPlaybackSupport() {
        val external = mirror.copy(id = 9, player = "YouTube", url = "https://www.youtube.com/embed/abcdefghijk")
        val available = listOf(otherTitle, mirror, next, current, external.copy(id = 10, url = mirror.url), external)
        val choices = PlayerChoices(current, available, allowExternal = true)
        assertEquals(setOf(current, mirror, external), choices.sources.toSet())
        assertEquals(listOf(current), choices.voices)
    }

    @Test fun localAndOnlineSourcesOfOneVideoRemainDistinctUnlessOffline() {
        val file = current.copy(localPlaybackUrl = "file:///download.mp4")
        val available = listOf(mirror, file, current, next, otherVoice)
        assertEquals(setOf(file, current, mirror), PlayerChoices(file, available).sources.toSet())
        val offline = PlayerChoices(file, available, offlineOnly = true)
        assertEquals(listOf(file), offline.sources)
        assertEquals(listOf(file), offline.voices)
    }

    @Test fun selectingAnotherStreamPreservesPauseAndPositionOnlyWithinOneEpisode() {
        val quality = PreferredQuality.Auto
        for ((target, kind) in listOf(
            current to PlaybackChangeKind.Quality, mirror to PlaybackChangeKind.Source,
            otherVoice to PlaybackChangeKind.Voice, sameProvider to PlaybackChangeKind.Voice,
        )) {
            assertEquals(PlayerSelection(target, 13_045, quality, false, kind, false),
                current.playerSelection(target, 13_045, quality, false))
            assertTrue(current.playerSelection(target, 13_045, quality, true).playWhenReady)
        }
        for (target in listOf(next, otherTitle)) {
            assertEquals(PlayerSelection(target, 0, quality, true, PlaybackChangeKind.Episode, false),
                current.playerSelection(target, 13_045, quality, false))
        }
        assertEquals(0L, current.playerSelection(mirror, -1, quality, true).positionMs)
        assertEquals(PlayerSelection(current, 0, quality, true, PlaybackChangeKind.Replay, false),
            current.playerSelection(current, 13_045, quality, false, replay = true))
    }

    @Test fun onlyRetainAReadyFrameForTheSameTitleUntilItsReplacementIsReady() {
        val quality = PreferredQuality.Auto
        val last = ReadyPlayback(Any(), current, 31_000, quality)
        val pending = playbackTarget(next, 0, quality, null, last)
        assertTrue(pending.retained)
        assertSame(last.stream, pending.stream)
        assertEquals(current, pending.video)
        assertEquals(31_000L, pending.startPositionMs)
        assertNull(playbackTarget(next, 0, quality, null, last, allowRetention = false).stream)
        assertNull(playbackTarget(otherTitle, 0, quality, null, last).stream)
        val stream = Any()
        val ready = playbackTarget(next, 0, quality, stream, last)
        assertFalse(ready.retained)
        assertEquals(next, ready.video)
        assertEquals(0L, ready.startPositionMs)
        assertSame(stream, ready.stream)
    }

    @Test fun seekRequiresARealTimelineAndClampsBothEnds() {
        val snapshot = VideoSnapshot(VideoPhase.Playing, 120, 450, seekable = true)
        assertEquals(0L, snapshot.seekTarget(-400))
        assertEquals(450L, snapshot.seekTarget(451))
        assertEquals(100L, snapshot.seekTarget(100))
        assertNull(snapshot.copy(durationMs = 0).seekTarget(1))
        assertNull(snapshot.copy(seekable = false).seekTarget(1))
    }

    @Test fun clockPreservesHoursAndHandlesUnknownTimes() {
        assertEquals("00:00", playerClock(-1))
        assertEquals("59:59", playerClock(3_599_999))
        assertEquals("1:00:00", playerClock(3_600_000))
        assertEquals("101:02:03", playerClock(363_723_000))
    }
}
