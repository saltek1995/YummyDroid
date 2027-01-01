package me.yummydroid.app

import android.app.Application
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.DownloadProgressInfo
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.VideoStreamResolver
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.primaryOfflineFile
import me.yummydroid.app.data.toOfflineLocalFile
import me.yummydroid.app.ui.profileNavigationApi
import okhttp3.OkHttpClient
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, shadows = [DownloadAttemptLifecycleTest.HostFileUris::class])
class OfflinePlaybackRegistrationTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var storage: OfflineAnimeStorage
    private val video = downloadPlanTestVideo(71, "Fixture", "Studio", "3", 720)
        .copy(url = "https://media.example.test/episode-720p.mp4")
    private val details = hostAnimeDetails(video.animeId)

    @Before fun isolateDownloads() {
        ShadowEnvironment.setExternalStorageDirectory(folder.root.toPath())
        storage = OfflineAnimeStorage(app)
    }

    @Test
    fun recoveredLowerQualityIsReturnedEvenWhenTheCatalogPrefersTheOlderFile() = runBlocking {
        val higher = seed("1080p", 128)
        storage.markVideoDownloaded(details, listOf(video), video, higher, "video/mp4")
        val recovered = seed("720p", 64)
        val progress = mutableListOf<DownloadProgressInfo>()

        val completed = register { progress += it }

        assertEquals(recovered, completed.localPlaybackUrl.toOfflineLocalFile())
        assertEquals(recovered.length(), completed.localBytes)
        assertEquals("video/mp4", completed.localMimeType)
        assertEquals("720p", completed.primaryOfflineFile()?.qualityTitle)
        assertEquals(listOf("1080p", "720p"), completed.offlineFiles.map { it.qualityTitle })
        val reopened = assertNotNull(OfflineAnimeStorage(app).read(video.animeId)).videos.single()
        assertEquals(higher, reopened.localPlaybackUrl.toOfflineLocalFile())
        assertEquals(completed.offlineFiles, reopened.offlineFiles)
        assertEquals(2, progress.size)
        assertEquals(DownloadProgressInfo(1f, recovered.length(), recovered.length(), 0L, "720p", "Studio"), progress.last())
    }

    @Test
    fun detectedHeightMustMatchBeforeReportingRegistration() = runBlocking {
        seedWithDetectedHeight(480)
        assertRejected720pRegistration()
        val saved = assertNotNull(storage.read(video.animeId)).videos.single()
        assertEquals("480p", saved.offlineFiles.single().qualityTitle)
    }

    @Test
    fun anotherFileInTheSameVoiceSlotCannotSatisfyTheRequestedQuality() = runBlocking {
        val other = downloadPlanTestVideo(72, "Second fixture", "Studio", "3", 720)
        val previous = seed("720p", 128, other)
        storage.markVideoDownloaded(details, listOf(other), other, previous, "video/mp4")
        seedWithDetectedHeight(480)

        assertRejected720pRegistration()

        val saved = assertNotNull(storage.read(video.animeId)).videos.single()
        assertEquals(listOf("720p", "480p"), saved.offlineFiles.map { it.qualityTitle })
        assertEquals(previous, saved.offlineFiles.first().playbackUrl.toOfflineLocalFile())
        assertEquals(storage.targetFile(video, "mp4", "480p"), saved.offlineFiles.last().playbackUrl.toOfflineLocalFile())
    }

    @Test
    fun automaticQualityReportsTheRenamedFileAndItsFullSize() = runBlocking {
        val original = seedWithDetectedHeight(480)
        val bytes = original.length()
        val progress = mutableListOf<DownloadProgressInfo>()

        val completed = register(PreferredQuality.Auto) { progress += it }

        val renamed = storage.targetFile(video, "mp4", "480p")
        assertFalse(original.exists())
        assertTrue(bytes > 0L)
        assertEquals(bytes, renamed.length())
        assertEquals(renamed, completed.localPlaybackUrl.toOfflineLocalFile())
        assertEquals(bytes, completed.localBytes)
        assertEquals(2, progress.size)
        assertEquals(DownloadProgressInfo(1f, bytes, bytes, 0L, "480p", "Studio"), progress.last())
    }

    private suspend fun assertRejected720pRegistration() {
        val progress = mutableListOf<DownloadProgressInfo>()
        val failure = assertFailsWith<IOException> { register { progress += it } }
        assertEquals("Downloaded file was not confirmed by the offline index", failure.message)
        assertEquals("720p", progress.single().qualityTitle)
    }

    private fun seedWithDetectedHeight(height: Int): File = seed("720p", 64).also { file ->
        ShadowMediaMetadataRetriever.addMetadata(
            DataSource.toDataSource(file.absolutePath), MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, height.toString(),
        )
    }

    private fun seed(quality: String, payloadSize: Int, source: VideoVariant = video): File {
        val file = storage.targetFile(source, "mp4", quality)
        assertTrue(file.toPath().startsWith(folder.root.toPath()))
        file.writeBytes(byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray() + ByteArray(payloadSize))
        return file
    }

    private suspend fun register(
        quality: PreferredQuality = PreferredQuality.P720,
        onProgress: (DownloadProgressInfo) -> Unit,
    ): VideoVariant {
        val client = OkHttpClient.Builder().addInterceptor { error("A completed local video needs no lookup") }.build()
        val domains = SiteDomainResolver(client, listOf("https://catalog.example.test"))
        val repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Unexpected catalog request") },
            siteDomainResolver = domains,
            videoStreamResolver = VideoStreamResolver(siteDomainResolver = domains, client = client),
            offlineStorage = storage,
        )
        return repository.downloadVideo(details, listOf(video), video, quality, onProgress = { source, info ->
            assertEquals(video.id, source.id)
            onProgress(info)
        })
    }
}
