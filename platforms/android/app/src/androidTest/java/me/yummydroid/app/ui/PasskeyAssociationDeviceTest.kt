package me.yummydroid.app.ui

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.PasskeyLogin
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
@SdkSuppress(minSdkVersion = 28)
class PasskeyAssociationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Suppress("DEPRECATION")
    fun installedSignerMustMatchBeforeOfferingCredentials() = runBlocking {
        val activity = compose.activity
        val name = activity.packageName
        val installed = activity.packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = checkNotNull(installed.signingInfo).apkContentsSigners.single().toByteArray()
        val signature = MessageDigest.getInstance("SHA-256").digest(cert).joinToString(":") { "%02X".format(it) }
        val requests = CopyOnWriteArrayList<String>()
        fun repository(status: Int, fingerprint: String): YummyAnimeRepository {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests.add(request.url.toString())
                val link = """[{"relation":["delegate_permission/common.get_login_creds"],"target":{
                    "namespace":"android_app","package_name":"$name","sha256_cert_fingerprints":["$fingerprint"]}}]"""
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                    .body(link.toResponseBody("application/json".toMediaType())).build()
            }.build()
            return YummyAnimeRepository(api = YummyAnimeApi(client), isNetworkAvailable = { true })
        }
        val login = PasskeyLogin(activity)
        assertFalse(login.isAvailable(repository(404, signature)))
        assertFalse(login.isAvailable(repository(200, "00")))
        assertTrue(login.isAvailable(repository(200, signature)))
        assertEquals(List(3) { "https://api.yani.tv/.well-known/assetlinks.json" }, requests)
    }
}
