package me.yummydroid.app

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import java.io.File
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.Executor
import javax.net.SocketFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.updateAssetName
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = Application::class,
    shadows = [
        LocalNetworks::class,
        AndroidPrefetchPolicyTest.PinnedNetwork::class,
        AndroidPrefetchPolicyTest.OfflineHttp::class,
    ],
)
class AndroidPrefetchPolicyTest {
    private val app = RuntimeEnvironment.getApplication()
    private val manager = assertNotNull(app.getSystemService(ConnectivityManager::class.java))
    private val networks = Shadow.extract<LocalNetworks>(manager)
    private val wifi = networks.add(TRANSPORT_WIFI)
    private val transport = OfflineTransport()
    private val preferences = InMemorySharedPreferences()
    private val optIn = UpdatePrefetchPreference(preferences, preview = false) {}
    private val context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) = preferences
    }
    private val target = app.updateApkFile(VERSION)
    private val partial = File(target.parentFile, "${target.nameWithoutExtension}.part.apk")

    @Before
    fun enablePrefetchOnWifi() {
        networks.active = wifi
        configure(wifi, transport)
        optIn.enabled = true
    }

    @Test
    fun internetAndValidationAreBothRequiredBeforeCheckingForUpdates() = runBlocking {
        val capabilities = shadowOf(assertNotNull(manager.getNetworkCapabilities(wifi)))
        capabilities.removeCapability(NET_CAPABILITY_VALIDATED)
        assertEquals(Result.success(), worker().doWork())
        capabilities.addCapability(NET_CAPABILITY_VALIDATED)
        capabilities.removeCapability(NET_CAPABILITY_INTERNET)
        assertEquals(Result.success(), worker().doWork())
        assertTrue(transport.requests.isEmpty())
        assertTrue(transport.lookups.isEmpty())
    }

    @Test
    fun olderReleaseEndsTheCheckWithoutDownloadingAnApk() = runBlocking {
        transport.reply = { release("v0.0.1") }
        assertEquals(Result.success(), worker().doWork())
        assertEquals(listOf(METADATA), transport.requests)
        assertEquals(listOf("api.github.com"), transport.lookups)
        assertFalse(app.updateApkFile("v0.0.1").exists())
    }

    @Test
    fun switchingToAnotherEligibleNetworkRequiresAFreshCheckBeforePublishingTheApk() = runBlocking {
        val ethernet = networks.add(TRANSPORT_ETHERNET)
        val wired = OfflineTransport()
        configure(ethernet, wired)
        transport.reply = {
            networks.active = ethernet
            release(VERSION)
        }
        assertEquals(Result.retry(), worker().doWork())
        assertEquals(listOf(METADATA), transport.requests)
        assertTrue(wired.requests.isEmpty())
        assertFalse(target.exists())

        registerSignedArchive()
        wired.reply = { if (it == METADATA) release(VERSION) else "abc" }
        assertEquals(Result.success(), worker(attempt = 1).doWork())
        assertEquals(listOf(METADATA, asset(VERSION)), wired.requests)
        assertEquals(listOf("api.github.com", "github.com"), wired.lookups)
        assertEquals(listOf("api.github.com"), transport.lookups)
        assertEquals("abc", target.readText())
        assertFalse(partial.exists())
        assertNull(PendingUpdateInstallStore.read(app))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun optingOutDuringTransferStopsPublicationAndDoesNotScheduleAnotherAttempt() = runBlocking {
        registerSignedArchive()
        transport.reply = {
            if (it == METADATA) release(VERSION) else {
                optIn.enabled = false
                "abc"
            }
        }
        assertEquals(Result.success(), worker().doWork())
        assertEquals(listOf(METADATA, asset(VERSION)), transport.requests)
        assertFalse(optIn.enabled)
        assertFalse(target.exists())
        assertFalse(partial.exists())
    }

    @Test
    fun matchingDigestWithTheWrongArchiveVersionDoesNotTriggerARetryOrReplaceTheCache() = runBlocking {
        target.parentFile?.mkdirs()
        target.writeText("old")
        registerSignedArchive(version = "998.0.0")
        transport.reply = { if (it == METADATA) release(VERSION) else "abc" }
        assertEquals(Result.success(), worker().doWork())
        assertEquals(listOf(METADATA, asset(VERSION)), transport.requests)
        assertEquals("old", target.readText())
        assertFalse(partial.exists())
        assertNull(PendingUpdateInstallStore.read(app))
    }

    private fun configure(network: Network, route: OfflineTransport) {
        val capabilities = shadowOf(assertNotNull(manager.getNetworkCapabilities(network)))
        capabilities.addCapability(NET_CAPABILITY_INTERNET)
        capabilities.addCapability(NET_CAPABILITY_VALIDATED)
        capabilities.addCapability(NET_CAPABILITY_NOT_METERED)
        shadowOf(network).setSocketFactory(route)
        // Check the resolver with a numeric address before letting the worker handle host names.
        assertSame(route, network.socketFactory)
        assertEquals("127.0.0.1", network.getAllByName("127.0.0.2").single().hostAddress)
        route.lookups.clear()
    }

    private fun worker(attempt: Int = 0): UpdatePrefetchWorker {
        val direct = Executor { it.run() }
        val configuration = Configuration.Builder().setExecutor(direct).setTaskExecutor(direct).build()
        val params = WorkerParameters(
            UUID.randomUUID(), Data.EMPTY, emptyList(), WorkerParameters.RuntimeExtras(), attempt, 0,
            direct, Dispatchers.Unconfined, WorkManagerTaskExecutor(direct), configuration.workerFactory,
            { _, _, _ -> error("Unexpected progress request") }, { _, _, _ -> error("Unexpected foreground request") },
        )
        return UpdatePrefetchWorker(context, params)
    }

    private fun registerSignedArchive(version: String = VERSION.removePrefix("v")) {
        val packages = shadowOf(app.packageManager)
        fun signing() = SigningInfo().also {
            shadowOf(it).setSignatures(arrayOf(Signature("fixture".encodeToByteArray())))
        }
        assertNotNull(packages.getInternalMutablePackageInfo(app.packageName)).signingInfo = signing()
        packages.setPackageArchiveInfo(partial.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = version
            longVersionCode = BuildConfig.VERSION_CODE + 1L
            signingInfo = signing()
        })
    }

    @Implements(Network::class)
    class PinnedNetwork : ShadowNetwork() {
        @Implementation
        fun getAllByName(hostname: String): Array<InetAddress> {
            (getSocketFactory() as OfflineTransport).lookups += hostname
            return arrayOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
        }
    }

    // Intercept only the HTTP exchange. Both clients must carry the selected network's DNS and sockets.
    @Implements(className = "me.yummydroid.app.data.YummyAnimeClientKt", isInAndroidSdk = false)
    class OfflineHttp {
        companion object {
            @JvmStatic @Implementation
            suspend fun <T> withCancellableResponse(
                client: OkHttpClient, request: Request, read: suspend (Response) -> T,
            ): T {
                val route = client.socketFactory as OfflineTransport
                check(client.dns !== Dns.SYSTEM)
                client.dns.lookup(request.url.host)
                val url = request.url.toString()
                route.requests += url
                return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(route.reply(url).toResponseBody()).build().use { read(it) }
            }
        }
    }

    private class OfflineTransport : SocketFactory() {
        val requests = mutableListOf<String>()
        val lookups = mutableListOf<String>()
        var reply: (String) -> String = { error("Unexpected request to $it") }

        override fun createSocket(): Nothing = error("No sockets in prefetch tests")
        override fun createSocket(host: String, port: Int): Nothing = createSocket()
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Nothing = createSocket()
        override fun createSocket(host: InetAddress, port: Int): Nothing = createSocket()
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Nothing =
            createSocket()
    }

    private companion object {
        const val VERSION = "v999.0.0"
        const val METADATA = "https://api.github.com/repos/saltek1995/YummyDroid/releases/latest"
        const val DIGEST = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        fun asset(tag: String) =
            "https://github.com/saltek1995/YummyDroid/releases/download/$tag/${updateAssetName(tag)}"
        fun release(tag: String) = """
            {"tag_name":"$tag","assets":[{"name":"${updateAssetName(tag)}",
             "browser_download_url":"${asset(tag)}","size":3,"digest":"sha256:$DIGEST"}]}
        """.trimIndent()
    }
}
