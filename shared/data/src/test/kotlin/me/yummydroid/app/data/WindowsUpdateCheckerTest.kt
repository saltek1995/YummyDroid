package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class WindowsUpdateCheckerTest {
    private val digest = "A1".repeat(32)
    private val file = "YummyDroid-Windows-x64.zip"
    private val base = "https://github.com/saltek1995/YummyDroid/releases/download"
    private val windows = UpdatePackage.WindowsX64

    @Test
    fun bothTargetsUseTheSameStableReleaseButDifferentAssets() = runBlocking {
        for (name in listOf(file, "YummyDroid-2.0-Windows-x64.zip")) {
            val checker = checker(release(name = name))
            val zip = checker.latestRelease(windows)
            assertEquals("$base/v2.0/$name", zip.apkUrl)
            assertEquals(1234L, zip.apkSize)
            assertEquals(digest.lowercase(), zip.apkSha256)
            assertTrue(isProjectWindowsUpdateAsset(zip.version, zip.apkUrl))
            assertTrue(zip.isNewerThanVersion("2.0-rc.1"))
            assertFalse(zip.isNewerThanVersion("2.0.0"))
            val apk = checker.latestRelease()
            assertEquals(zip.version, apk.version)
            assertEquals("$base/v2.0/YummyDroid-2.0.apk", apk.apkUrl)
            assertFalse(isProjectWindowsUpdateAsset(apk.version, apk.apkUrl))
        }
    }

    @Test
    fun apkOnlyGivesAnExplicitMissingPackageResultWithoutFallingBack() = runBlocking {
        val requests = mutableListOf<String>()
        val checker = checker(release(includeZip = false), requests)
        assertFailsWith<UpdatePackageUnavailableException> { checker.latestRelease(windows) }
        assertEquals(listOf("/repos/saltek1995/YummyDroid/releases/latest"), requests)
    }

    @Test
    fun missingOrUnusableIntegrityMetadataNeverEnablesDownload() = runBlocking {
        val valid = release()
        for (bad in listOf(
            valid.replace("1234", "null"),
            valid.replace("1234", "0"),
            valid.replace("1234", "-1"),
            valid.replace("\"sha256:$digest\"", "null"),
            valid.replace("sha256:", "sha1:"),
            valid.replace(digest, digest.dropLast(1)),
            valid.replace(digest, "x".repeat(64)),
        )) {
            assertFailsWith<IOException> { checker(bad).latestRelease(windows) }
        }
    }

    @Test
    fun rejectsWrongHostOwnerTagNameArchitectureAndUrlSuffixes() = runBlocking {
        val url = "$base/v2.0/$file"
        for (bad in listOf(
            url.replace("https:", "http:"),
            url.replace("github.com", "github.com.example.com"),
            url.replace("saltek1995", "other"),
            url.replace("v2.0", "v2.1"),
            url.replace(file, "YummyDroid-2.1-Windows-x64.zip"),
            url.replace("x64", "arm64"),
            "$url?file=other",
            "$url#other",
        )) {
            assertFalse(isProjectWindowsUpdateAsset("v2.0", bad))
            assertFailsWith<IOException> { checker(release().replace(url, bad)).latestRelease(windows) }
        }
        assertFalse(isProjectWindowsUpdateAsset("../2.0", "$base/../2.0/$file"))
        assertFailsWith<IOException> { checker(release().replaceFirst(file, "other.zip")).latestRelease(windows) }
        Unit
    }

    @Test
    fun listFallbackUsesHighestCompatibleStableVersion() = runBlocking {
        val releases = listOf(
            release("v7.0").replace("\"assets\"", "\"draft\":true,\"assets\""),
            release("v6.0").replace("\"assets\"", "\"prerelease\":true,\"assets\""),
            release("v5.0-rc.1"), release("v4.0"), release("v3.0"),
        ).joinToString(prefix = "[", postfix = "]")
        val checker = checker(releases, latestStatus = 503)
        assertEquals("v4.0", checker.latestRelease(windows).version)
    }

    private fun release(tag: String = "v2.0", name: String = file, includeZip: Boolean = true): String {
        val apk = updateAssetName(tag)
        val assets = buildList {
            add("""{"name":"$apk","browser_download_url":"$base/$tag/$apk"}""")
            if (includeZip) add("""{"name":"$name","browser_download_url":"$base/$tag/$name","size":1234,"digest":"sha256:$digest"}""")
        }
        return """{"tag_name":"$tag","assets":[${assets.joinToString()}]}"""
    }

    private fun checker(
        body: String, requests: MutableList<String> = mutableListOf(), latestStatus: Int = 200,
    ): GitHubUpdateChecker {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.encodedPath
            val status = if (request.url.encodedPath.endsWith("/latest")) latestStatus else 200
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body(body.toResponseBody()).build()
        }.build()
        return GitHubUpdateChecker(client = client)
    }
}
