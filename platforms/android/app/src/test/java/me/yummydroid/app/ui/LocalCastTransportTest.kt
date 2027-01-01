package me.yummydroid.app.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.FileNotFoundException
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.CastEpisode
import me.yummydroid.app.LocalNetworks
import me.yummydroid.app.YummyCastPlaybackPayload
import me.yummydroid.app.ipv4
import me.yummydroid.app.linkAddress
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [LocalNetworks::class])
@androidx.annotation.OptIn(UnstableApi::class)
class LocalCastTransportTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val networks = Shadow.extract<LocalNetworks>(manager)
    private val document = Uri.parse("content://cast.test/downloads/1")
    private val receiver = InetAddress.getByAddress(byteArrayOf(10, 20, 30, 42)) as Inet4Address

    @Test
    fun longestMatchingLanWinsOverDefaultRouteAndVpnIsNeverInspected() {
        networks.add(TRANSPORT_WIFI, TRANSPORT_VPN, addresses = listOf(ipv4(10, 20, 30, 43, 30)))
        networks.add(TRANSPORT_CELLULAR, addresses = listOf(ipv4(10, 20, 30, 44, 28)))
        val wifi = networks.add(TRANSPORT_WIFI, addresses = listOf(ipv4(10, 20, 10, 2, 16)))
        val ethernet = networks.add(TRANSPORT_ETHERNET, addresses = listOf(ipv4(10, 20, 30, 5, 24)))
        networks.active = wifi

        assertEquals("10.20.30.5", manager.localCastHostAddress(receiver))
        assertEquals(listOf(wifi, ethernet), networks.inspectedLinks)
        assertEquals("10.20.10.2", manager.localCastHostAddress(null))
    }

    @Test
    fun noCastAddressForMissingPropertiesIpv6LoopbackOrUnspecifiedLinks() {
        networks.add(TRANSPORT_ETHERNET)
        val ipv6 = ByteArray(16).apply { this[0] = 0x20; this[1] = 1; this[15] = 2 }
        networks.active = networks.add(TRANSPORT_WIFI, addresses = listOf(
            linkAddress(ipv6, 64), ipv4(127, 0, 0, 1, 8), ipv4(0, 0, 0, 0, 0),
        ))
        assertNull(manager.localCastHostAddress(receiver))

        val payload = YummyCastPlaybackPayload(
            animeTitle = "Series", video = CastEpisode(1, 2, "Local", "Studio", "1", emptyList()),
        )
        val converter = LocalCastMediaItemConverter(context, payload) { manager.localCastHostAddress(receiver) }
        val selection = MediaItem.Builder().setUri(document).build()
        val failure = assertFailsWith<IllegalStateException> { converter.toMediaQueueItem(selection) }
        assertEquals("No local network address available for Chromecast", failure.message)
    }

    @Test
    fun documentSourceClosesItsSizeQueryAndOpensEachRequestedRangeIndependently() {
        val provider = provider()
        val source = LocalCastMediaSource.create(context, document, "application/octet-stream")
        assertTrue(provider.cursor.isClosed)
        assertEquals(0, provider.opens)
        assertEquals(8L, source.length)
        assertEquals("video/webm", source.mimeType)

        source.open(3).use { tail ->
            source.open(0).use { full ->
                assertEquals("abcdefgh", full.readBytes().decodeToString())
                assertEquals("defgh", tail.readBytes().decodeToString())
            }
        }
        assertEquals(2, provider.opens)
        provider.revoked = true
        assertFailsWith<FileNotFoundException> { source.open(2) }
    }

    @Test
    fun deniedSizeQueryFallsBackToDescriptorAndEmptyMediaCannotBeShared() {
        val provider = provider().apply { denyQuery = true }
        val source = LocalCastMediaSource.create(context, document, "video/mp4; codecs=avc1")
        assertEquals(8L, source.length)
        assertEquals("video/mp4", source.mimeType)
        assertEquals(1, provider.opens)
        provider.file.writeBytes(byteArrayOf())
        assertFailsWith<IllegalArgumentException> { LocalCastMediaSource.create(context, document, null) }
    }

    @Test
    fun fileTypeComesFromTheExtensionAndUnavailableRecordingsAreRejected() {
        val file = folder.newFile("episode.M4S")
        val uri = Uri.fromFile(file)
        assertFailsWith<IllegalArgumentException> { LocalCastMediaSource.create(context, uri, null) }
        file.writeText("abcdefgh")
        val source = LocalCastMediaSource.create(context, uri, "video/webm")
        assertEquals(8L, source.length)
        assertEquals("video/mp4", source.mimeType)
        assertEquals("gh", source.open(6).use { it.readBytes().decodeToString() })
        assertTrue(file.delete())
        assertFailsWith<IllegalArgumentException> { LocalCastMediaSource.create(context, uri, null) }
    }

    private fun provider() = Robolectric.buildContentProvider(Recordings::class.java)
        .create(requireNotNull(document.authority)).get().apply {
            file = folder.newFile().apply { writeText("abcdefgh") }
        }

    class Recordings : ContentProvider() {
        lateinit var file: File
        lateinit var cursor: MatrixCursor
        var denyQuery = false
        var revoked = false
        var opens = 0

        override fun onCreate() = true
        override fun getType(uri: Uri) = "video/webm"

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor {
            if (denyQuery) throw SecurityException("No metadata access")
            val columns = requireNotNull(projection)
            assertEquals(OpenableColumns.SIZE, columns.single())
            cursor = MatrixCursor(columns).apply { addRow(listOf(file.length())) }
            return cursor
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            if (revoked) throw FileNotFoundException("Selection expired")
            assertEquals("r", mode)
            opens++
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            return AssetFileDescriptor(descriptor, 0L, file.length())
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri = error("Read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Read only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Read only")
    }
}
