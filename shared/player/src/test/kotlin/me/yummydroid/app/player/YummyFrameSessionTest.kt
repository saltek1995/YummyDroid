package me.yummydroid.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant

class YummyFrameSessionTest {
    private val url = "https://yummyplayer.me/player/1/1"
    private var now = 1_000L
    private val commands = mutableListOf<String>()
    private val adChanges = mutableListOf<Boolean>()
    private fun session(play: Boolean = true) = YummyFrameSession(
        startMs = 15_000, durationSeconds = null, play = play,
        quality = PreferredQuality.Auto, speed = 1.25f, siteBase = "https://example.invalid/",
        screenHeightPx = { 800 }, nowMs = { now },
        send = { commands.add(it) }, onAdChanged = { adChanges.add(it) },
    )

    @Test
    fun onlyAStudioChangeOnTheCurrentEpisodeKeepsTheBrowser() {
        val video = VideoVariant(1, 2, "Yummy", 12, "A", "1", "$url?default_audio=84", 0, 360, 1)
        val next = video.copy(id = 3, dubbing = "B", url = "$url?default_audio=48")
        val change = video.playerSelection(next, 15_000, PreferredQuality.P720, false)
        assertEquals("48", yummyVoiceSwitch(video, video.url, change))
        for (invalid in listOf(
            "$url?default_audio=0", "$url?default_audio=48&default_audio=84", "$url?default_audio=84",
            "$url?default_audio=48&default_subs=1", "$url?default_audio=48&parent_origin=other",
            "${url}0?default_audio=48", "https://example.org/player/1/1?default_audio=48",
        )) {
            assertEquals(null, yummyVoiceSwitch(video, video.url, change.copy(video = next.copy(url = invalid))))
        }
        assertEquals(null, yummyVoiceSwitch(video, next.url, change))
        assertEquals(null, yummyVoiceSwitch(video, video.url, change.copy(kind = PlaybackChangeKind.Replay)))
    }

    @Test
    fun pausedAudioSwitchWaitsForTheRequestedStudioWithoutSeekingOrPlaying() {
        val frame = session(play = false)
        assertFalse(frame.selectAudio("48"))
        frame.receive("""{"type":"state","ready":true,"paused":true,"time":15,"audio":"A"}""")
        commands.clear()
        assertTrue(frame.selectAudio("48"))
        assertFalse(frame.selectAudio("84"))
        frame.receive("""{"type":"dub","studio":84}""")
        frame.receive("""{"type":"state","ready":true,"time":90,"audio":"A"}""")
        assertTrue(frame.audioPending)
        frame.receive("""{"type":"dub","studio":48}""")
        frame.receive("""{"type":"audio-timeout","studio":48}""")
        assertFalse(frame.audioPending)
        assertEquals(15_000L, frame.state.value.positionMs)
        frame.receive("""{"type":"state","ready":true,"paused":true,"time":15,"audio":"B"}""")
        assertEquals("B", frame.frameMetadata.value.audioLabel)
        assertEquals(VideoPhase.Paused, frame.state.value.phase)
        assertEquals(listOf(YummyFrameProtocol.audio("48")), commands)
        assertTrue(frame.selectAudio("84"))
        frame.receive("""{"type":"audio-timeout","studio":"84"}""")
        assertEquals(VideoPhase.Failed, frame.state.value.phase)
    }

    @Test
    fun pausedStartAndRecoveryUseTheSameFrameAndIntent() {
        val session = session(play = false)
        val frame = session.frameUrl(url)
        assertEquals(DEFAULT_SITE_BASE_URL, session.siteBaseUrl)
        assertEquals(session.siteOrigin, frame.queryParameter("parent_origin"))
        assertEquals("15.0", frame.queryParameter("start_from"))
        assertTrue("autoplay" in frame.queryParameter("disable").orEmpty().split(','))
        assertFalse(session.state.value.canSetVolume)
        session.receive("""{"type":"ready"}""")
        assertEquals(listOf(YummyFrameProtocol.intent(false)), commands)
        session.receive("""{"type":"state","ready":false,"time":1}""")
        assertEquals(15_000L, session.state.value.positionMs)
        session.requestPlayback(true)
        assertEquals(VideoPhase.Buffering, session.state.value.phase)
        session.receive("""{"type":"state","ready":true,"time":15.5,"buffered":40,"duration":600}""")
        assertEquals(VideoPhase.Playing, session.state.value.phase)
        assertEquals(15_500L, session.state.value.positionMs)
        assertEquals(40_000L, session.bufferedPositionMs)
        assertEquals(40_000L, session.state.value.bufferedPositionMs)
        assertEquals(600_000L, session.state.value.durationMs)
        assertEquals(YummyFrameProtocol.rate(1.25f), commands.last())
        session.detachFrame()
        assertFalse(session.ready)
        assertEquals("15.5", session.frameUrl(url).queryParameter("start_from"))
        assertEquals("autoplay", session.frameUrl(url).queryParameter("enable"))
    }

    @Test
    fun bufferingAndUnexpectedPausesDoNotChangeTheRequestedPlaybackIntent() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":20,"buffering":true}""")
        assertEquals(VideoPhase.Buffering, session.state.value.phase)
        session.receive("""{"type":"ad","phase":"unknown"}""")
        assertTrue(adChanges.isEmpty())
        session.receive("""{"type":"state","ready":true,"time":20,"paused":true}""")
        assertEquals(VideoPhase.Buffering, session.state.value.phase)
        session.receive("""{"type":"state","ready":true,"time":21}""")
        assertEquals(VideoPhase.Playing, session.state.value.phase)
        assertEquals(21_000L, session.state.value.positionMs)
    }

    @Test
    fun adsFreezeHistoryAndDeferSeekRateAndQualityUntilTheEpisodeIsReady() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"duration":600,"time":90,"heights":[1080,720]}""")
        session.receive("""{"type":"ad","phase":"started"}""")
        session.receive("""{"type":"ad","phase":"started"}""")
        assertTrue(session.waitingForAd(now))
        assertFalse(session.waitingForAd(now + 120_000L))
        session.receive("""{"type":"state","ready":true,"duration":15,"time":9,"heights":[360]}""")
        session.receive("""{"type":"ended"}""")
        session.receive("""{"type":"error"}""")
        assertEquals(VideoPhase.Buffering, session.state.value.phase)
        assertEquals(90_000L, session.state.value.positionMs)
        assertEquals(600_000L, session.state.value.durationMs)
        session.requestPlayback(false)
        commands.clear()
        session.seekTo(124_000)
        session.setSpeed(1.5f)
        session.selectQuality(PreferredQuality.P1080)
        assertTrue(commands.isEmpty())
        session.receive("""{"type":"ad","phase":"ended"}""")
        session.receive("""{"type":"ended"}""")
        assertEquals(listOf(true, false), adChanges)
        assertEquals(listOf(YummyFrameProtocol.intent(false)), commands)
        session.receive("""{"type":"state","ready":true,"time":90}""")
        assertEquals(VideoPhase.Paused, session.state.value.phase)
        assertEquals(124_000L, session.state.value.positionMs)
        assertEquals(listOf(
            YummyFrameProtocol.seek(124_000), YummyFrameProtocol.rate(1.5f),
            YummyFrameProtocol.intent(false), YummyFrameProtocol.quality(1080),
        ), commands.drop(1))
    }

    @Test
    fun backwardSeekDiscardsTheOldBufferUntilTheNewPositionArrives() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":15,"buffered":49,"duration":50}""")
        assertEquals(49_000L, session.state.value.bufferedPositionMs)
        session.seekTo(5_000)
        assertEquals(null, session.state.value.bufferedPositionMs)
        session.receive("""{"type":"state","ready":true,"time":36,"buffered":50}""")
        assertEquals(null, session.state.value.bufferedPositionMs)
        session.receive("""{"type":"state","ready":true,"time":5.1,"buffered":13}""")
        assertEquals(13_000L, session.state.value.bufferedPositionMs)
    }

    @Test
    fun staleTimesAndCompletionCannotUndoAPendingSeek() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":19,"duration":50}""")
        session.seekTo(35_000)
        session.receive("""{"type":"state","ready":true,"time":20}""")
        session.receive("""{"type":"ended"}""")
        assertEquals(35_000L, session.state.value.positionMs)
        assertEquals(VideoPhase.Playing, session.state.value.phase)
        now += 3_000
        session.receive("""{"type":"state","ready":true,"time":39}""")
        assertEquals(39_000L, session.state.value.positionMs)
        session.seekTo(15_000)
        session.receive("""{"type":"state","ready":true,"time":15.2}""")
        assertEquals(15_200L, session.state.value.positionMs)
        session.receive("""{"type":"ended"}""")
        session.receive("""{"type":"state","ready":true,"time":1}""")
        assertEquals(VideoPhase.Ended, session.state.value.phase)
        assertEquals(50_000L, session.state.value.positionMs)
    }

    @Test
    fun selectedQualityFollowsSupportedHeightsAndExplicitSelectionOverridesScreenLimit() {
        val session = session()
        val message = """{"type":"state","ready":true,"audio":"Voice","height":720,"heights":[360,720,1080,720,-1,42,null]}"""
        session.receive(message)
        val metadata = session.frameMetadata.value
        assertEquals(listOf(1080, 720, 360), metadata.qualities.map { it.height })
        assertEquals("Voice", metadata.audioLabel)
        assertEquals(720, metadata.currentHeight)
        assertTrue("height:720" in commands.last())
        commands.clear()
        session.receive(message)
        assertTrue(commands.isEmpty())
        session.selectQuality(PreferredQuality.P1080)
        assertTrue("height:1080" in commands.single())
        session.receive("""{"type":"state","ready":true,"heights":[]}""")
        assertTrue(session.frameMetadata.value.qualities.isEmpty())
    }

    @Test
    fun seekRestoresTheRequestedHeightOnceAtTheNewPosition() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":15,"height":720,"heights":[1080,720,360]}""")
        commands.clear()
        session.seekTo(90_000)
        session.receive("""{"type":"state","ready":false,"time":90}""")
        session.receive("""{"type":"state","ready":true,"time":15,"height":360,"heights":[360]}""")
        assertEquals(listOf(YummyFrameProtocol.seek(90_000)), commands)
        assertEquals(720, session.frameMetadata.value.currentHeight)
        val lower = """{"type":"state","ready":true,"time":90.1,"height":360}"""
        repeat(3) { session.receive(lower) }
        assertEquals(listOf(
            YummyFrameProtocol.seek(90_000),
            YummyFrameProtocol.quality(720),
        ), commands)
        assertEquals(360, session.frameMetadata.value.currentHeight)
        assertEquals(VideoPhase.Playing, session.state.value.phase)
        commands.clear()
        session.seekTo(10_000)
        session.receive("""{"type":"state","ready":true,"time":10,"height":720}""")
        assertEquals(listOf(YummyFrameProtocol.seek(10_000)), commands)
    }

    @Test
    fun seekIgnoresTheProvisionalListWhileTheNewFrameIsBuffering() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":15,"height":720,"heights":[720,360]}""")
        commands.clear()
        session.seekTo(500_000)
        session.receive("""{"type":"state","ready":true,"time":500,"height":360,"heights":[360],"buffering":true}""")
        assertEquals(VideoPhase.Buffering, session.state.value.phase)
        assertEquals(listOf(YummyFrameProtocol.seek(500_000)), commands)
        session.receive("""{"type":"state","ready":true,"time":500.1,"height":360}""")
        assertEquals(YummyFrameProtocol.quality(720), commands.last())
        assertEquals(listOf(720, 360), session.frameMetadata.value.qualities.map { it.height })
    }

    @Test
    fun delayedDropAfterTheFirstSeekResponseIsCorrectedOnlyOnce() {
        val session = session()
        val frame = """{"type":"state","ready":true,"time":15,"height":720,"heights":[720,360]}"""
        session.receive(frame)
        session.seekTo(95_000)
        commands.clear()
        session.receive("""{"type":"state","ready":true,"time":95,"height":720}""")
        now += 500
        session.receive("""{"type":"state","ready":true,"time":95.5,"height":360,"heights":[360]}""")
        assertTrue(commands.isEmpty())
        now += 500
        val low = """{"type":"state","ready":true,"time":96,"height":360,"heights":[720,360]}"""
        repeat(3) { session.receive(low) }
        assertEquals(listOf(YummyFrameProtocol.quality(720)), commands)
        session.seekTo(15_000)
        commands.clear()
        session.receive(frame)
        now += 2_500
        session.receive("""{"type":"state","ready":true,"time":17.5,"height":360}""")
        assertTrue(commands.isEmpty())
    }

    @Test
    fun aPostSeekCorrectionCanRetryOnceIfTheFirstRequestWasIgnored() {
        val session = session()
        val low = """{"type":"state","ready":true,"time":95,"height":480,"heights":[720,480]}"""
        session.receive("""{"type":"state","ready":true,"time":10,"height":720,"heights":[720,480]}""")
        session.seekTo(95_000)
        commands.clear()
        session.receive(low)
        now += 1_000
        session.receive(low)
        val target = YummyFrameProtocol.quality(720)
        assertEquals(listOf(target), commands)
        now += 400
        repeat(3) { session.receive(low) }
        assertEquals(listOf(target, target), commands)
        now += 2_000
        session.receive(low)
        assertEquals(2, commands.size)
    }

    @Test
    fun aConfirmedOrSupersededCorrectionNeverResendsAnOldSelection() {
        val session = session()
        val low = """{"type":"state","ready":true,"time":95,"height":480,"heights":[720,480]}"""
        val high = """{"type":"state","ready":true,"time":95,"height":720,"heights":[720,480]}"""
        session.receive(high)
        for (manual in listOf(false, true)) {
            session.seekTo(95_000)
            commands.clear()
            session.receive(low)
            if (manual) session.selectQuality(PreferredQuality.P480) else session.receive(high)
            commands.clear()
            now += 1_500
            session.receive(if (manual) high else low)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun qualityCorrectionKeepsProtectingTheListUntilTheSeekSettles() {
        val session = session()
        val full = """{"type":"state","ready":true,"time":15,"height":720,"heights":[720,360]}"""
        session.receive(full)
        session.seekTo(15_000)
        commands.clear()
        session.receive("""{"type":"state","ready":true,"time":15,"height":360}""")
        assertEquals(listOf(YummyFrameProtocol.quality(720)), commands)
        for (offered in listOf("[360]", "[]", "[720,360]")) {
            now += 350
            session.receive("""{"type":"state","ready":true,"time":15.5,"height":360,"heights":$offered}""")
            assertEquals(listOf(720, 360), session.frameMetadata.value.qualities.map { it.height })
        }
        session.receive(full)
        assertEquals(listOf(YummyFrameProtocol.quality(720)), commands)
    }

    @Test
    fun missingUnrelatedRenditionDoesNotDelayRecoveryOrOverrideAManualChange() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":10,"height":720,"heights":[1080,720,360]}""")
        session.seekTo(95_000)
        commands.clear()
        session.receive("""{"type":"state","ready":true,"time":95,"height":360,"heights":[720,360]}""")
        assertEquals(listOf(YummyFrameProtocol.quality(720)), commands)
        session.selectQuality(PreferredQuality.P1080)
        session.receive("""{"type":"state","ready":true,"time":95.5,"height":720,"heights":[720,360]}""")
        session.receive("""{"type":"state","ready":true,"time":96,"height":1080,"heights":[1080,720,360]}""")
        assertEquals(listOf(YummyFrameProtocol.quality(720), YummyFrameProtocol.quality(1080)), commands)
        assertEquals(1080, session.frameMetadata.value.currentHeight)
    }

    @Test
    fun queuedReplyFromANearbySeekCannotConfirmTheLatestPosition() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":15,"height":720,"heights":[720,360]}""")
        session.seekTo(18_000)
        session.seekTo(19_000)
        commands.clear()
        session.receive("""{"type":"state","seekId":1,"ready":true,"time":18.125,"height":360}""")
        assertEquals(19_000L, session.state.value.positionMs)
        assertTrue(commands.isEmpty())
        session.receive("""{"type":"state","seekId":2,"ready":true,"time":19.1,"height":720}""")
        assertEquals(19_100L, session.state.value.positionMs)
        session.detachFrame()
        session.receive("""{"type":"state","seekId":0,"ready":true,"time":19.2}""")
        assertEquals(19_200L, session.state.value.positionMs)
    }

    @Test
    fun changedRenditionsAreAcceptedAfterTheSeekHasSettled() {
        val session = session()
        session.receive("""{"type":"state","ready":true,"time":15,"height":720,"heights":[720,360]}""")
        session.seekTo(90_000)
        commands.clear()
        val partial = """{"type":"state","ready":true,"time":90,"height":360,"heights":[360]}"""
        session.receive(partial)
        assertTrue(commands.isEmpty())
        assertEquals(listOf(720, 360), session.frameMetadata.value.qualities.map { it.height })
        now += 2_001
        session.receive(partial)
        assertEquals(listOf(360), session.frameMetadata.value.qualities.map { it.height })
        assertEquals(listOf(YummyFrameProtocol.quality(360)), commands)
    }

    @Test
    fun onlyTheLatestSeekAndQualityApplyWhilePaused() {
        val session = session(play = false)
        session.receive("""{"type":"state","ready":true,"time":15,"height":720,"heights":[1080,720,360]}""")
        session.seekTo(95_000)
        session.seekTo(5_000)
        session.selectQuality(PreferredQuality.P1080)
        commands.clear()
        session.receive("""{"type":"state","ready":true,"time":95,"height":360}""")
        assertTrue(commands.isEmpty())
        session.receive("""{"type":"state","ready":true,"time":5,"height":360}""")
        assertEquals(YummyFrameProtocol.quality(1080), commands.single())
        assertEquals(VideoPhase.Paused, session.state.value.phase)
        assertEquals(5_000L, session.state.value.positionMs)
        session.seekTo(100_000)
        session.fail()
        session.receive("""{"type":"state","ready":true,"time":100,"height":360}""")
        assertEquals(YummyFrameProtocol.seek(100_000), commands.last())
    }

    @Test
    fun frameTimingsOverrideOnlyTheirOwnKindsAndRespectTheEpisodeDuration() {
        val session = session()
        val opening = VideoSkipSegment(VideoSkipKind.Opening, 5_000, 20_000)
        val video = VideoVariant(
            1, 1, "Yummy", 12, "Voice", "1", url, 1, 600, 0,
            skipSegments = listOf(opening, VideoSkipSegment(VideoSkipKind.Ending, 500_000, 580_000)),
        )
        session.receive("""{"type":"state","ready":true,"duration":600,"segments":[
            {"kind":"ending","start":530.25,"end":610},
            {"kind":"opening","start":-1,"end":50},
            {"kind":"opening","start":90,"end":50},null]}""")
        assertEquals(
            listOf(opening, VideoSkipSegment(VideoSkipKind.Ending, 530_250, 600_000)),
            session.frameMetadata.value.controllerVideo(video).skipSegments,
        )
        session.receive("""{"type":"state","ready":true,"segments":[]}""")
        assertSame(video, session.frameMetadata.value.controllerVideo(video))
    }

    @Test
    fun episodeErrorIsReportedBeforeTheTerminalStateAndSurvivesASecondHostFailure() {
        val session = session(play = false)
        session.receive("""{"type":"error","message":"https://private.test/link"}""")
        session.fail()
        assertEquals(VideoPhase.Failed, session.state.value.phase)
        assertEquals(PlaybackFailureKind.SourceUnavailable, session.failure.kind)
        assertEquals(false, session.failure.playWhenReady)
        assertEquals(null, session.failure.message)
    }

    @Test
    fun hostFailureIsTerminalEvenDuringAnAd() {
        val session = session()
        session.receive("not json")
        session.receive("""{"type":"ad","phase":"started"}""")
        session.receive("""{"type":"host-error"}""")
        session.receive("""{"type":"state","ready":true,"time":98}""")
        session.requestPlayback(true)
        assertEquals(VideoPhase.Failed, session.state.value.phase)
        assertEquals(PlaybackFailureKind.PlayerError, session.failure.kind)
        assertEquals(15_000L, session.state.value.positionMs)
        assertTrue(commands.isEmpty())
    }
}
