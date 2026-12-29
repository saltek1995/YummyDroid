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
            YummyFrameProtocol.intent(false), YummyFrameProtocol.quality(PreferredQuality.P1080, listOf(1080, 720), 800),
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
