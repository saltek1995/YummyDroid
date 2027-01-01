package me.yummydroid.app.ui

import android.app.Application
import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.Uri
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.view.ContextThemeWrapper
import androidx.media3.cast.CastPlayer
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.framework.SessionManager
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.CastEpisode
import me.yummydroid.app.LocalNetworks
import me.yummydroid.app.R
import me.yummydroid.app.YummyCastPlaybackPayload
import me.yummydroid.app.ipv4
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class CastSelectionLifecycleTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = RuntimeEnvironment.getApplication()
    private val payload = YummyCastPlaybackPayload(
        animeTitle = "Series", video = CastEpisode(41, 12, "Direct", "Studio", "1", emptyList()),
    )

    @Test
    fun disconnectedRouteDelegatesDownloadedAndOnlineClicksToThePlatformOnce() {
        val button = YummyCastRouteButton(ContextThemeWrapper(app, R.style.Theme_YummyDroid_MediaRouteDialog))
        val selections = mutableListOf<Boolean>()
        button.setOnClickListener { selections += button.servesLocalMedia }
        button.onConnectedClick = { false }
        assertTrue(button.performClick())
        button.servesLocalMedia = true
        assertTrue(button.performClick())
        assertEquals(listOf(false, true), selections)
    }

    @Test
    @Config(shadows = [
        CastSessionLifecycleTest.PlayServices::class, CastSessionLifecycleTest.CastSdk::class,
        CastSessionLifecycleTest.Sessions::class, TransferRegistration::class,
    ])
    fun returningToThePhoneReportsTheReceiverBeforeApplyingItsPause() {
        CastSessionLifecycleTest.CastSdk.manager = Shadow.newInstanceOf(SessionManager::class.java)
        val local = TestTransportPlayer()
        val remote = object : ForwardingPlayer(TestTransportPlayer()) {
            override fun getDeviceInfo() = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        }
        val snapshots = mutableListOf<Long>()
        val sender = PlayerCastSession.create(app, local, payload) { source ->
            assertSame(remote, source)
            assertTrue(local.playWhenReady)
            snapshots += source.currentPosition
        }
        try {
            assertTrue(sender.available)
            val transfer = assertNotNull(TransferRegistration.callback)
            transfer.transferState(local, remote)
            assertTrue(snapshots.isEmpty())
            remote.seekTo(18_000L)
            remote.pause()
            transfer.transferState(remote, local)
            assertEquals(listOf(18_000L), snapshots)
            assertFalse(local.playWhenReady)
        } finally {
            sender.release()
            remote.release()
            TransferRegistration.callback = null
            CastSessionLifecycleTest.CastSdk.manager = null
        }
    }

    @Test
    fun liveCastQueuePreservesStreamTypeAndEpisodeMetadataTogether() {
        val item = MediaItem.Builder().setUri("https://media.invalid/live.m3u8")
            .setMimeType("application/x-mpegURL")
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(5_000L).build())
            .build()
        val queue = LocalCastMediaItemConverter(app, payload).toMediaQueueItem(item)
        val media = assertNotNull(queue.media)
        assertEquals(MediaInfo.STREAM_TYPE_LIVE, media.streamType)
        assertEquals(item.localConfiguration?.uri.toString(), media.contentUrl)
        val video = assertNotNull(media.customData).getJSONObject("yummydroid").getJSONObject("video")
        assertEquals(payload.video.id, video.getLong("id"))
    }

    @Test
    @Config(sdk = [35], shadows = [
        LocalNetworks::class, CastSessionLifecycleTest.CastSdk::class, CastSessionLifecycleTest.Sessions::class,
    ])
    fun vanishedDownloadFailsBeforePublishingItsPrivatePathOnTheSelectedLan() {
        val manager = assertNotNull(app.getSystemService(ConnectivityManager::class.java))
        val networks = Shadow.extract<LocalNetworks>(manager)
        val wifi = networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(192, 0, 2, 5)))
        networks.active = wifi
        CastSessionLifecycleTest.CastSdk.manager = Shadow.newInstanceOf(SessionManager::class.java)
        val file = File(folder.root, "private-recording.mp4")
        val item = MediaItem.Builder().setUri(Uri.fromFile(file)).build()
        try {
            val converter = LocalCastMediaItemConverter(app, payload)
            val failure = assertFailsWith<IllegalArgumentException> { converter.toMediaQueueItem(item) }
            assertEquals(listOf(wifi), networks.inspectedLinks)
            assertFalse(file.name in failure.message.orEmpty())
        } finally {
            LocalCastMediaServer.endSession()
            CastSessionLifecycleTest.CastSdk.manager = null
        }
    }

    @Test
    @Config(sdk = [35], shadows = [Documents::class])
    fun interruptedDocumentSeeksCloseTheirDescriptorAndRetryFromTheRequestedByte() {
        val documents = Shadow.extract<Documents>(app.contentResolver)
        val file = folder.newFile().apply { writeText("abcdef") }
        documents.file = file
        val source = LocalCastMediaSource.create(app, documents.uri, "video/mp4")
        assertEquals(6L, source.length)
        val metadataCloses = documents.closes
        documents.cancelled = true
        assertFailsWith<OperationCanceledException> { source.open(2).close() }
        assertEquals(metadataCloses + 1, documents.closes)
        documents.cancelled = false
        file.writeText("a")
        assertFailsWith<IOException> { source.open(2).close() }
        assertEquals(metadataCloses + 2, documents.closes)
        documents.file = null
        assertFailsWith<IOException> { source.open(2).close() }
        documents.file = file.apply { writeText("abcdef") }
        assertEquals("cdef", source.open(2).use { it.readBytes().decodeToString() })
    }

    @Test
    @Config(sdk = [35], shadows = [Documents::class, InMemoryListener::class])
    fun revokedDocumentGrantReturnsAnEmptyReceiverErrorAndAllowsTheNextRangeAfterRegrant() {
        val documents = Shadow.extract<Documents>(app.contentResolver)
        val recording = folder.newFile().apply { writeText("abcdef") }
        documents.file = recording
        val item = MediaItem.Builder().setUri(documents.uri).setMimeType("video/mp4").build()
        try {
            val converter = LocalCastMediaItemConverter(app, payload) { "192.0.2.5" }
            val media = assertNotNull(converter.toMediaQueueItem(item).media)
            val path = assertNotNull(Uri.parse(assertNotNull(media.contentUrl)).path)
            val receiver = Receiver(assertNotNull(InMemoryListener.server))
            assertEquals(206 to "cdef", receiver.request(path))
            assertEquals(405 to "", receiver.request(path, "DELETE"))
            documents.file = null
            assertEquals(500 to "", receiver.request(path))

            documents.file = recording
            documents.revoked = true
            val (status, body) = receiver.request(path)
            assertEquals(403, status)
            assertEquals("", body)
            documents.revoked = false
            assertEquals(206 to "cdef", receiver.request(path))
        } finally {
            LocalCastMediaServer.endSession()
            InMemoryListener.server = null
        }
    }

    // Keep NanoHTTPD's parser and the application's handler, without binding a socket.
    private class Receiver(private val handler: NanoHTTPD) : NanoHTTPD(0) {
        override fun serve(session: IHTTPSession): Response = handler.serve(session)

        fun request(path: String, method: String = "GET"): Pair<Int, String> {
            val input = "$method $path HTTP/1.1\r\nHost: 192.0.2.5\r\nRange: bytes=2-\r\n\r\n".byteInputStream()
            val output = ByteArrayOutputStream()
            HTTPSession(tempFileManagerFactory.create(), input, output).execute()
            val response = output.toString(Charsets.UTF_8.name())
            val code = response.substringAfter(' ').substringBefore(' ').toInt()
            return code to response.substringAfter("\r\n\r\n")
        }
    }

    @Implements(value = NanoHTTPD::class, isInAndroidSdk = false)
    class InMemoryListener {
        @RealObject lateinit var http: NanoHTTPD

        @Implementation
        fun start(timeout: Int, daemon: Boolean) {
            server = http
        }

        @Implementation fun getListeningPort() = 8080

        companion object {
            var server: NanoHTTPD? = null
        }
    }

    @Implements(value = CastPlayer.Builder::class, isInAndroidSdk = false)
    class TransferRegistration {
        @RealObject lateinit var builder: CastPlayer.Builder

        @Implementation
        fun setTransferCallback(value: CastPlayer.TransferCallback): CastPlayer.Builder {
            callback = value
            return builder
        }

        companion object {
            var callback: CastPlayer.TransferCallback? = null
        }
    }

    @Implements(ContentResolver::class)
    class Documents : ShadowContentResolver() {
        val uri = Uri.parse("content://cast.test/recording")
        var file: File? = null
        var cancelled = false
        var revoked = false
        var closes = 0

        @Implementation
        fun openAssetFileDescriptor(uri: Uri, mode: String): AssetFileDescriptor? {
            assertEquals(this.uri, uri)
            assertEquals("r", mode)
            if (revoked) throw SecurityException("Read access revoked for $uri")
            val current = file ?: return null
            val handle = ParcelFileDescriptor.open(current, ParcelFileDescriptor.MODE_READ_ONLY)
            return object : AssetFileDescriptor(handle, 0L, current.length()) {
                override fun createInputStream(): FileInputStream {
                    if (cancelled) throw OperationCanceledException()
                    // Some document providers only support forward reads.
                    return object : ParcelFileDescriptor.AutoCloseInputStream(handle) {
                        override fun skip(n: Long) = 0L
                    }
                }

                override fun close() {
                    closes++
                    super.close()
                }
            }
        }
    }
}
