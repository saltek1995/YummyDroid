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
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class GitHubUpdateCheckerTest {
    private val requests = mutableListOf<Request>()

    @Test
    fun checksLatestStableAndRejectsPrereleasesAndDraftsWithoutRetrying() = runBlocking {
        val result = checker(release("v1.6.1")).latestRelease()
        assertEquals("/repos/test/app/releases/latest", requests.single().url.encodedPath)
        assertEquals("v1.6.1", result.version)
        assertFalse(result.prerelease)
        assertFailsWith<IOException> { checker(release("v1.7.0", prerelease = true)).latestRelease() }
        assertFailsWith<IOException> { checker(release("v1.7.0-beta.3")).latestRelease() }
        assertFailsWith<IOException> { checker(release("v1.7.0-rc.2")).latestRelease() }
        assertFailsWith<IOException> { checker(release("v1.7.0", draft = true)).latestRelease() }
        assertEquals(5, requests.size)
        assertTrue(requests.all { it.url.encodedPath.endsWith("/releases/latest") })
    }

    @Test
    fun matchingStableBuildUpgradesInstalledBetasAndReleaseCandidates() = runBlocking {
        val update = checker(release("v1.8.0")).latestRelease()
        assertTrue(update.isNewerThanVersion("1.8.0-beta.12"))
        assertTrue(update.isNewerThanVersion("1.8.0-rc.2"))
        assertFalse(update.isNewerThanVersion("1.8.0"))
        assertFalse(update.isNewerThanVersion("1.9.0-beta.1"))
    }

    @Test
    fun onlyNewerStableBuildsAreAllowed() {
        fun allowed(version: String, current: String, marked: Boolean = false) =
            isUpdateAllowed(version, current, prerelease = marked)
        assertTrue(allowed("v1.6.0", "1.5.9"))
        assertFalse(allowed("v1.6.0", "1.5.9", marked = true))
        assertFalse(allowed("v1.6.0-beta.2", "1.5.9"))
        assertFalse(allowed("v1.6.0-beta10", "1.6.0-beta.2"))
        assertFalse(allowed("v1.6.0_RC1", "1.5.9"))
        assertFalse(allowed("v1.6.0-experimental", "1.5.9"))
        assertFalse(allowed("v1.6.0+build.9", "1.6"))
        assertFalse(allowed("unknown.9999", "1.6.0"))
        assertFalse(allowed("v9999999999999.1", "1.6.0"))
        assertFalse(allowed("v1.6.0", "unknown"))
    }

    @Test
    fun unavailableLatestUsesHighestInstallableStableReleaseFromSameProject() = runBlocking {
        val list = listOf(
            release("v8.0", draft = true), release("v7.0", prerelease = true), release("v6.0-beta.1"),
            release("v5.0", apk = false), release("v3.0"), release("v4.0"), release("v6.0-rc.1"),
        ).joinToString(prefix = "[", postfix = "]")
        val update = checker(list, firstStatus = 503).latestRelease()
        assertEquals("v4.0", update.version)
        assertFalse(update.prerelease)
        assertEquals(listOf(
            "https://api.github.com/repos/test/app/releases/latest",
            "https://api.github.com/repos/test/app/releases?per_page=100",
        ), requests.map { it.url.toString() })
    }

    @Test
    fun invalidLatestResponseFallsBackOnlyOnceAndRejectsPrereleaseOnlyList() = runBlocking {
        val list = """[${release("v3.0", prerelease = true)},${release("v2.0-beta.1")}]"""
        assertFailsWith<IOException> { checker(list, firstBody = "not json").latestRelease() }
        assertEquals(listOf("/repos/test/app/releases/latest", "/repos/test/app/releases"),
            requests.map { it.url.encodedPath })
        requests.clear()
        assertFailsWith<IOException> { checker("invalid", firstStatus = 502).latestRelease() }
        assertEquals(2, requests.size)
    }

    @Test
    fun acceptsOnlyTheExpectedProjectAssetWithValidIntegrityMetadata() = runBlocking {
        val raw = release("v2.0")
        val digest = "a".repeat(64)
        val metadata = raw.replace("\"assets\":[{", "\"assets\":[{\"size\":72,\"digest\":\"sha256:$digest\",")
        val result = checker(metadata).latestRelease()
        assertEquals(72L, result.apkSize)
        assertEquals(digest, result.apkSha256)
        listOf(
            raw.replace("github.com/test/app", "github.com/other/app"),
            raw.replace("github.com/", "github.com.example.org/"),
            raw.replace("download/v2.0/", "download/v3.0/"),
            raw.replace("YummyDroid-2.0.apk", "other.apk"),
            metadata.replace(digest, "bad"),
        ).forEach { invalid ->
            assertFailsWith<IOException> { checker(invalid).latestRelease() }
        }
        assertTrue(isProjectUpdateAsset("v2.0", "https://github.com/saltek1995/YummyDroid/releases/download/v2.0/YummyDroid-2.0.apk"))
        assertFalse(isProjectUpdateAsset("v2.0-beta", "https://github.com/saltek1995/YummyDroid/releases/download/v2.0-beta/YummyDroid-2.0-beta.apk"))
        assertFalse(isProjectUpdateAsset("v2.0", result.apkUrl))
        assertFalse(isProjectUpdateAsset("../2.0", "https://github.com/saltek1995/YummyDroid/releases/download/../2.0/YummyDroid-.._2.0.apk"))
    }

    private fun release(tag: String, prerelease: Boolean = false, draft: Boolean = false, apk: Boolean = true): String {
        val ext = if (apk) "apk" else "zip"
        val file = "YummyDroid-${tag.removePrefix("v")}.$ext"
        return """{"tag_name":"$tag","prerelease":$prerelease,"draft":$draft,
            "assets":[{"name":"$file","browser_download_url":"https://github.com/test/app/releases/download/$tag/$file"}]}"""
    }

    private fun checker(body: String, firstStatus: Int = 200, firstBody: String = body): GitHubUpdateChecker {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val first = requests.size == 1
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (first) firstStatus else 200).message("OK")
                .body((if (first) firstBody else body).toResponseBody()).build()
        }.build()
        return GitHubUpdateChecker("test", "app", client)
    }
}
