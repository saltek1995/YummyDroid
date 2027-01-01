package me.yummydroid.app.ui

import android.media.MediaCodecInfo
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PlayerDecoderMode
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedEmbeddedSubtitleTrack
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withOfflineFile
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
@androidx.annotation.OptIn(UnstableApi::class)
class AndroidTrackStateTest {
    private val episode = VideoVariant(
        1, 1, "Local", dubbing = "Studio", episode = "1", url = "",
        index = 1, durationSeconds = 60, views = 0,
    )

    @Test
    fun offlineMenuKeepsTheSavedQualityUntilAnotherFileStartsPlaying() {
        val small = OfflineVideoFile("file:///small.mp4", qualityTitle = "720p")
        val large = OfflineVideoFile("file:///large.mp4", qualityTitle = "1080p")
        val video = episode.withOfflineFile(large).withOfflineFile(small)
        val options = mergeVideoQualityOptions(
            listOf(SourceQuality(2160)).sourceQualityOptions(), video.localQualityOptions(), offlineMode = true,
        )
        assertEquals(listOf(large, small), options.map { it.localFile })
        fun selectedFile(url: String): OfflineVideoFile? {
            val key = video.selectedLocalQualityKey(url)
            return options.single { it.matchesSelectedQualityKey(key) }.localFile
        }

        assertEquals(small, selectedFile(""))
        assertEquals(large, selectedFile(large.playbackUrl))
        assertNull(video.selectedLocalQualityKey("file:///another-episode.mp4"))
    }

    @Test
    fun repeatedSubtitleDiscoveryKeepsOneMarkerAndRemovesTheEmptySuffixOnLoss() {
        val original = listOf(SourceOption("local", "Local", episode))
        val marked = original.withCurrentSubtitleMarker(episode, true, "Captions")
        assertEquals("Local (Captions)", marked.single().label)
        val refreshed = marked.withCurrentSubtitleMarker(episode, true, " captions ")
        assertEquals(marked, refreshed)
        assertEquals(original, refreshed.withCurrentSubtitleMarker(episode, false, "Captions"))
    }

    @Test
    fun matchingManifestRevealsSelectedCaptionsAndHidesUnmatchedTracks() {
        val captions = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).setId("CC1").build()
        val extra = Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setLabel("Extra").build()
        val tracks = Tracks(listOf(group(extra), group(captions, selected = true)))
        val texts = defaultPlayerControlTexts
        assertEquals("Extra", tracks.subtitleOptions(texts).single().label)

        val reference = assertNotNull(ResolvedEmbeddedSubtitleTrack("CC1", "Signs").toSubtitleDisplayReference(0))
        val selected = tracks.subtitleOptions(texts, listOf(reference)).single()
        assertEquals("Signs", selected.label)
        assertTrue(selected.isResolvedTrack)
        assertEquals(selected.key, tracks.currentSubtitleKey())
        assertTrue(selected.matchesSelectedSubtitleKey(tracks.currentSubtitleKey()))
    }

    @Test
    fun missingSubtitleNamesPreferLanguageThenReadableIdAndNeverExposeTechnicalIds() {
        val embedded = ResolvedEmbeddedSubtitleTrack(id = "Dialogue", label = "132", language = "ja")
        val language = assertNotNull(embedded.toSubtitleDisplayReference(1))
        assertEquals(Locale.JAPANESE.getDisplayLanguage(Locale.getDefault()), language.label)
        val unknown = embedded.copy(language = C.LANGUAGE_UNDETERMINED)
        assertEquals("Dialogue", unknown.toSubtitleDisplayReference(1)?.label)
        assertNull(unknown.copy(id = "8219").toSubtitleDisplayReference(1))
        assertNull(ResolvedSubtitleTrack("file:///8219.vtt").toSubtitleDisplayReference(2))
        val texts = defaultPlayerControlTexts
        assertEquals("${texts.subtitles} 3", "8219".subtitleDisplayLabel(texts, trackIndex = 2))
        assertNull(ResolvedSubtitleTrack("#track-2").toSubtitleDisplayReference(3))
    }

    @Test
    fun localSubtitleImportAcceptsTimedTextAndRejectsPlaylistsAndUnknownFiles() {
        val formats = listOf(
            "dfxp#part" to MimeTypes.APPLICATION_TTML,
            "srt" to MimeTypes.APPLICATION_SUBRIP,
            "ass" to MimeTypes.TEXT_SSA,
        )
        for ((extension, mime) in formats) {
            val local = ResolvedSubtitleTrack("file:///Signs.$extension", language = "en")
            val config = assertNotNull(local.toMedia3SubtitleConfiguration())
            assertEquals(mime, config.mimeType)
            assertEquals("Signs", config.label)
            assertEquals("en", config.language)
            assertEquals(local.toMedia3SubtitleReference()?.media3Id, config.id)
        }
        assertNull(ResolvedSubtitleTrack("file:///playlist.m3u8").toMedia3SubtitleConfiguration())
        assertNull(ResolvedSubtitleTrack("file:///unknown.bin").toMedia3SubtitleConfiguration())
    }

    @Test
    fun tracksWithoutHeightsStayDistinctAndPreferTheHigherBitrate() {
        val unknown = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setAverageBitrate(500_000).build()
        val wide = unknown.buildUpon().setWidth(1280).setAverageBitrate(2_000_000).build()
        val options = Tracks(listOf(group(unknown), group(wide))).videoQualityOptions()
        assertEquals(listOf("1280px", "Video"), options.map { it.label })
        val preferred = assertNotNull(options.reversed().preferredOption(PreferredQuality.P720))
        assertEquals("1280px", preferred.label)
    }

    @Test
    fun softwareModeKeepsAUsableHardwareDecoderWhenSoftwareIsUnavailable() {
        MediaCodecUtil.clearDecoderInfoCache()
        try {
            registerDecoder("OMX.vendor.avc.decoder", MimeTypes.VIDEO_H264)
            registerDecoder("OMX.google.h264.decoder", MimeTypes.VIDEO_H264)
            registerDecoder("OMX.vendor.hevc.decoder", MimeTypes.VIDEO_H265)
            val selector = PlayerDecoderMode.Software.mediaCodecSelector()
            fun decoders(mime: String) = selector.getDecoderInfos(mime, false, false).map { it.name }

            assertEquals(listOf("OMX.google.h264.decoder"), decoders(MimeTypes.VIDEO_H264))
            assertEquals(listOf("OMX.vendor.hevc.decoder"), decoders(MimeTypes.VIDEO_H265))
        } finally {
            ShadowMediaCodecList.reset()
            MediaCodecUtil.clearDecoderInfoCache()
        }
    }

    private fun registerDecoder(name: String, mime: String) {
        val capabilities = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createVideoFormat(mime, 1280, 720))
            .setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface))
            .build()
        val decoder = MediaCodecInfoBuilder.newBuilder().setName(name).setCapabilities(capabilities).build()
        ShadowMediaCodecList.addCodec(decoder)
    }

    private fun group(format: Format, selected: Boolean = false) = Tracks.Group(
        TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected),
    )
}
