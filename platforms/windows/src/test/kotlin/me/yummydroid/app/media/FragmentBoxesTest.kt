package me.yummydroid.app.media

import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import me.yummydroid.app.media.FragmentedMp4Fixture.box
import me.yummydroid.app.media.FragmentedMp4Fixture.ints
import me.yummydroid.app.media.FragmentedMp4Fixture.movie
import org.junit.Test

class FragmentBoxesTest {
    @Test
    fun readsExtendedBoxesAsBoundedSlicesWithoutConsumingTheFollowingBox() {
        val extended = ints(1) + "free".toByteArray() + ints(0, 20, 123)
        val parent = ByteBuffer.wrap(extended + box("skip", ints(456)))
        val boxes = parent.fragmentBoxes()
        assertEquals(listOf("free", "skip"), boxes.map { it.type })
        assertEquals(4, boxes.first().data.capacity())
        assertEquals(123, boxes.first().data.int)
        assertEquals(456, boxes.last().data.int)
        assertEquals(0, parent.remaining())
        assertFailsWith<IllegalArgumentException> { ByteBuffer.wrap(extended.copyOf(19)).fragmentBoxes() }
    }

    @Test
    fun rejectsEncryptedSampleGroupsAndTooManySiblingBoxes() {
        for (type in listOf("sgpd", "sbgp")) {
            val group = box(type, ints(0) + "seig".toByteArray())
            assertFailsWith<IllegalArgumentException> { ByteBuffer.wrap(group).fragmentBoxes() }
        }
        val data = ByteBuffer.allocate(4097 * 8)
        repeat(4097) { data.putInt(8).putInt(0x66726565) } // free
        assertFailsWith<IllegalArgumentException> { data.flip().fragmentBoxes() }
        assertEquals(4096, data.rewind().limit(4096 * 8).fragmentBoxes().size)
    }

    @Test
    fun standaloneAudioRequiresAnExplicitKindAndAppliesBothEdits() {
        val audio = movie(audio = true, video = false)
        val track = fragmentTracks(movieData(audio), TrackKind.AUDIO).getValue(2)
        assertEquals(TrackKind.AUDIO, track.format.kind)
        assertEquals(48000, track.format.timescale)
        assertEquals(2080L, track.shift)
        assertFailsWith<IllegalArgumentException> { fragmentTracks(movieData(audio), null) }
        assertFailsWith<IllegalArgumentException> { fragmentTracks(movieData(audio), TrackKind.VIDEO) }
        assertFailsWith<IllegalArgumentException> { fragmentTracks(movieData(movie(audio = true)), TrackKind.AUDIO) }
    }

    @Test
    fun rejectsVideoEntriesWithInBandParameterSets() {
        val video = movie(type = "avc3")
        assertFailsWith<IllegalStateException> { fragmentTracks(movieData(video), TrackKind.VIDEO) }
    }

    @Test
    fun rejectsAnAudioDescriptorLengthThatContinuesPastFourBytes() {
        val audio = movie(audio = true, video = false)
        val descriptor = String(audio, Charsets.ISO_8859_1).indexOf("esds") + 8 // Skip type and full box flags.
        assertEquals(3, audio[descriptor].toInt())
        audio.fill(0x80.toByte(), descriptor + 1, descriptor + 5)
        assertFailsWith<IllegalStateException> { fragmentTracks(movieData(audio), TrackKind.AUDIO) }
    }

    @Test
    fun validatesVideoDimensionsAndTrackDefaultsBeforeReadingAnySamples() {
        val video = fragmentTracks(movieData(movie()), TrackKind.VIDEO).getValue(1)
        assertEquals(0L, video.shift)
        assertEquals(40, video.duration)
        assertEquals(6, video.size)
        assertEquals(0x01010000, video.flags)
        for (invalid in listOf(movie(width = 0), movie(height = 16385))) {
            assertFailsWith<IllegalArgumentException> { fragmentTracks(movieData(invalid), TrackKind.VIDEO) }
        }
    }

    private fun movieData(bytes: ByteArray) = ByteBuffer.wrap(bytes).fragmentBoxes().required("moov")
}
