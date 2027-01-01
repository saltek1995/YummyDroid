package me.yummydroid.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.LibraryFormat
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.isolatedAuthContext
import me.yummydroid.app.readLibraryFile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryTransferDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun cancelLeavesTheConflictUntouchedAndExplicitReplacementRoundTripsToMal() {
        val context = isolatedAuthContext("library_transfer")
        val viewer = UserProfile(910000042, "Reader", "")
        val auth = AuthStorage(context)
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val source = File.createTempFile("library-", ".json", directory)
        val output = File.createTempFile("library-", ".xml", directory)
        val registry = LibraryPicker(context, source, output)
        val calls = CopyOnWriteArrayList<String>()
        val changes = mutableListOf<UserAnimeMark>()
        val visible = mutableStateOf(true)
        val results = mutableListOf<Boolean>()
        val repository = YummyAnimeRepository(api = libraryApi(viewer, calls), authStorage = auth)
        try {
            auth.saveSession("fixture", viewer)
            source.writeText("""[{"target_type":"Anime","target_id":567,"status":"completed"}]""")
            showTransfer(repository, viewer, registry, changes, results, visible)
            chooseConflict()
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle {
                assertEquals(listOf(false), results)
                assertTrue(changes.isEmpty())
                assertEquals(listOf("GET /anime"), calls.toList())
                visible.value = true
            }
            chooseConflict()
            compose.onNodeWithText("Apply changes (1)").performClick()
            awaitText("Applied 1 · Skipped because the status changed after preview 0")
            compose.onNodeWithText("Close").assertDoesNotExist()
            compose.onNodeWithText("Applied 1 · Skipped because the status changed after preview 0").pressDialogBack()
            compose.runOnIdle {
                assertEquals(listOf(false, true), results)
                assertEquals(listOf(UserAnimeMark(UserAnimeListMark.Watched, true)), changes)
                assertEquals(1, calls.count { it.startsWith("PUT") })
                visible.value = true
            }
            verifyExport(output)
        } finally {
            auth.clear()
            source.delete()
            output.delete()
        }
    }

    private class LibraryPicker(
        private val context: Context,
        private val source: File,
        private val output: File,
    ) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            val action = contract.createIntent(context, input).action
            val destination = when (action) {
                Intent.ACTION_OPEN_DOCUMENT -> source
                Intent.ACTION_CREATE_DOCUMENT -> output
                else -> error("Unexpected picker")
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destination)
            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private fun libraryApi(viewer: UserProfile, calls: MutableList<String>): YummyAnimeApi =
        profileNavigationApi { request ->
            check(request.header("Authorization") == "Bearer fixture")
            val route = "${request.method} ${request.url.encodedPath}"
            calls += route
            val status = if ("PUT /anime/12/list" in calls) 2 else 1
            val row = """[{"anime_id":12,"title":"Title","remote_ids":{"myanimelist_id":123,"shikimori_id":567},
                "user":{"list":{"list":{"id":$status},"is_fav":true}}}]"""
            when (route) {
                "GET /anime" -> {
                    check(request.url.queryParameter("shikimori_ids") == "567")
                    row
                }
                "GET /anime/12/list" -> """{"list":$status,"is_favorite":true}"""
                "PUT /anime/12/list" -> {
                    val body = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                    check("\"list\":2" in body)
                    "true"
                }
                "GET /users/${viewer.id}/lists" -> row
                else -> error("Unexpected request")
            }
        }

    private fun showTransfer(
        repository: YummyAnimeRepository,
        viewer: UserProfile,
        registry: LibraryPicker,
        changes: MutableList<UserAnimeMark>,
        results: MutableList<Boolean>,
        visible: androidx.compose.runtime.MutableState<Boolean>,
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalActivityResultRegistryOwner provides registry,
            ) {
                YummyDroidTheme {
                    if (visible.value) LibraryTransferDialog(
                        repository, viewer, importBlocked = false,
                        onMarkChanged = { owner, id, mark ->
                            assertEquals(viewer.id, owner)
                            assertEquals(12L, id)
                            changes += mark
                        },
                        onDismiss = {
                            results += it
                            visible.value = false
                        },
                    )
                }
            }
        }
    }

    private fun chooseConflict() {
        compose.onNodeWithText("Open MAL XML, XML.GZ or Shikimori JSON").performScrollTo().performClick()
        awaitText("Apply changes (0)")
        compose.onNodeWithText("Apply changes (0)").assertIsNotEnabled()
        compose.onNodeWithText("Replace my statuses where they conflict").performScrollTo().performClick()
    }

    private fun verifyExport(output: File) {
        compose.onNodeWithText("Export to MyAnimeList XML").performScrollTo().performClick()
        awaitText("Save file")
        compose.onNodeWithText("Save file").performClick()
        awaitText("Entries saved to file 1")
        val exported = output.inputStream().use(::readLibraryFile)
        assertEquals(LibraryFormat.MyAnimeList, exported.format)
        assertEquals(mapOf(123L to UserAnimeListMark.Watched), exported.statuses)
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
