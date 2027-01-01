package me.yummydroid.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.provider.BaseColumns
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.ContinueWidgetHistory
import me.yummydroid.app.LoadState
import me.yummydroid.app.TV_CHANNEL_ID
import me.yummydroid.app.TvChannelLocalTest.LocalTvProvider
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.UpdateDownloadService
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.SiteDomainResolver
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@Config(qualifiers = "w960dp-h720dp-television-mdpi")
class AndroidSettingsActionsTest : RobolectricComposeFixture() {
    private val app get() = RuntimeEnvironment.getApplication()
    private val chooser = ChannelChooser()
    private val addChannel = "Add channel to the home screen"

    @Test
    fun onlyOneRequestRunsUntilTheLauncherReturnsAndCancellingAllowsRetry() {
        showChannel(visible = false)
        val before = ContinueWidgetHistory.updates.value
        compose.onNodeWithText(addChannel).performClick()
        compose.waitUntil(5_000) { chooser.requests.size == 1 }
        awaitDisplayedText("Loading")
        compose.onNodeWithText(addChannel).performClick()
        val request = chooser.requests.single()
        assertEquals(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE, request.action)
        assertEquals(7L, request.getLongExtra(TvContract.EXTRA_CHANNEL_ID, -1))
        assertEquals(before, ContinueWidgetHistory.updates.value)
        compose.runOnIdle { chooser.returnResult(Activity.RESULT_CANCELED) }
        awaitDisplayedText("Continue watching")
        assertEquals(before + 1, ContinueWidgetHistory.updates.value)

        compose.onNodeWithText(addChannel).performClick()
        compose.waitUntil(5_000) { chooser.requests.size == 2 }
        compose.runOnIdle { chooser.returnResult(Activity.RESULT_OK) }
        awaitDisplayedText("Continue watching")
        assertEquals(before + 2, ContinueWidgetHistory.updates.value)
    }

    @Test
    fun anAlreadyVisibleChannelRefreshesWithoutLaunchingTheChooser() {
        showChannel(visible = true)
        val before = ContinueWidgetHistory.updates.value
        compose.onNodeWithText(addChannel).performClick()
        awaitToast("The channel is already on the home screen or is unavailable on this device.", 1)
        assertTrue(chooser.requests.isEmpty())
        assertEquals(before + 1, ContinueWidgetHistory.updates.value)
    }

    @Test
    fun missingAndRestrictedLaunchersBothReleaseTheSetupAction() {
        showChannel(visible = false)
        val before = ContinueWidgetHistory.updates.value
        val failures = listOf(ActivityNotFoundException(), SecurityException("Channel access denied"))
        failures.forEachIndexed { index, failure ->
            chooser.failure = failure
            compose.onNodeWithText(addChannel).performClick()
            awaitToast("Could not open channel settings on this device.", index + 1)
        }
        assertEquals(2, chooser.requests.size)
        assertEquals(before, ContinueWidgetHistory.updates.value)
    }

    @Test
    fun aDisabledChannelHasNoSetupActionUntilTheSettingIsEnabled() {
        val settings = mutableStateOf(AppSettings(tvChannelEnabled = false))
        lateinit var toggle: SettingsToggle
        setEnglishContent {
            val statuses = checkNotNull(menu(settings.value, change = { settings.value = it }).statuses)
            toggle = checkNotNull(statuses.channel)
            statuses.channelSetup?.invoke()
        }
        compose.onNodeWithText(addChannel).assertDoesNotExist()
        compose.runOnIdle { toggle.change(true) }
        awaitDisplayedText(addChannel)
        compose.runOnIdle { toggle.change(false) }
        compose.onNodeWithText(addChannel).assertDoesNotExist()
    }

    @Test
    fun domainEditorRejectsInvalidAndDuplicateAddressesAndKeepsOnlyTheNewOrigin() {
        val first = "https://first.example.invalid/"
        val current = mutableStateOf(AppSettings(interfaceMode = InterfaceMode.Television, siteDomains = listOf(first)))
        val verified = MutableStateFlow<Pair<String, Long>?>(first to 1_700_000_000_000L)
        setEnglishContent(LocalVerifiedSite provides verified) {
            SettingsDomainsDialog(current.value, { current.value = it }, {}, first.trimEnd('/'))
        }
        awaitText("Current address · first.example.invalid")
        val verifiedLabel = compose.onNodeWithText("Last successful check · first.example.invalid", substring = true)
        verifiedLabel.assertExists()
        compose.onNodeWithText("Added manually").assertExists()
        compose.runOnIdle { verified.value = "https://outside.invalid/" to 1_700_000_000_000L }
        verifiedLabel.assertDoesNotExist()
        addDomain("not a domain")
        awaitText("Invalid domain")
        addDomain("FIRST.example.invalid/path")
        awaitText("Domain is already in the list")
        assertEquals(listOf(first), current.value.siteDomains)
        addDomain("second.example.invalid/path?q=1#fragment")
        compose.onNodeWithText("Domain is already in the list").assertDoesNotExist()
        val updated = listOf(first, "https://second.example.invalid/")
        assertEquals(updated, current.value.siteDomains)
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(updated, current.value.siteDomains)
        compose.onNodeWithText("Reset").performClick()
        val confirmation = hasDialogTitle("Restore the default domain list?")
        compose.onNode(hasText("Reset") and hasAnyAncestor(confirmation)).performClick()
        compose.runOnIdle { assertEquals(SiteDomainResolver.DEFAULT_SITE_DOMAINS, current.value.siteDomains) }
    }

    @Test
    fun manualUpdateDismissesTheDialogAndPassesOnlyTheChosenPackageToTheService() {
        val info = AppUpdateInfo("9.0", "Test update", "", "", "https://updates.invalid/test.apk", "", apkSize = 912L)
        val shown = mutableStateOf(true)
        setEnglishContent {
            val updates = checkNotNull(menu(update = UpdateCheck.Available(info, automatic = false)).application.updates)
            if (shown.value) updates.dialog({ shown.value = false }, null)
        }
        assertNull(shadowOf(app).peekNextStartedService())
        try {
            compose.onNodeWithText("Download and update").performClick()
            compose.onNodeWithText("Test update").assertDoesNotExist()
            // Robolectric records this intent and never instantiates the downloader.
            val request = checkNotNull(shadowOf(app).nextStartedService)
            assertEquals(UpdateDownloadService::class.java.name, request.component?.className)
            assertEquals(info.apkUrl, request.getStringExtra("url"))
            assertEquals(info.version, request.getStringExtra("version"))
            assertEquals(912L, request.getLongExtra("apk_size", -1L))
            assertNull(shadowOf(app).nextStartedService)
        } finally {
            runBlocking { UpdateDownloadService.withCacheMaintenance(app) {} }
        }
    }

    private fun addDomain(address: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(address)
        compose.onNodeWithText("Add").performClick()
    }

    private fun showChannel(visible: Boolean) {
        val settings = AppSettings(tvChannelEnabled = true)
        AppSettingsStorage(app).save(settings)
        val provider = Robolectric.buildContentProvider(LocalTvProvider::class.java).create(TvContract.AUTHORITY).get()
        provider.channels += ContentValues().apply {
            put(BaseColumns._ID, 7L)
            put(TvContract.BaseTvColumns.COLUMN_PACKAGE_NAME, app.packageName)
            put(Channels.COLUMN_TYPE, Channels.TYPE_PREVIEW)
            put(Channels.COLUMN_BROWSABLE, if (visible) 1 else 0)
            put(Channels.COLUMN_DISPLAY_NAME, "Continue watching")
            put(Channels.COLUMN_INTERNAL_PROVIDER_ID, TV_CHANNEL_ID)
        }
        shadowOf(app.contentResolver).registerOutputStream(TvContract.buildChannelLogoUri(7L), ByteArrayOutputStream())
        setEnglishContent(LocalActivityResultRegistryOwner provides chooser) {
            val setup = checkNotNull(menu(settings).statuses?.channelSetup)
            setup()
        }
        compose.onNodeWithText(addChannel).assertIsDisplayed()
    }

    private fun awaitToast(message: String, count: Int) {
        compose.waitUntil(5_000) { ShadowToast.shownToastCount() >= count }
        assertEquals(message, ShadowToast.getTextOfLatestToast())
        awaitDisplayedText("Continue watching")
    }

    @Composable
    private fun menu(
        settings: AppSettings = AppSettings(),
        update: UpdateCheck = UpdateCheck.Idle,
        change: (AppSettings) -> Unit = { error("Unexpected settings change") },
    ) = androidSettingsMenu(
        settings = settings,
        offlineEntries = LoadState.Ready(emptyList()),
        appContentCacheSizeText = "0",
        updateState = update,
        onSettingsChange = change,
        onClearAppContentCache = {},
        onCheckForUpdates = null,
        siteBaseUrl = null,
    )

    private class ChannelChooser : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        val requests = mutableListOf<Intent>()
        var failure: RuntimeException? = null
        private var code = 0

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            requests += contract.createIntent(RuntimeEnvironment.getApplication(), input)
            failure?.let { throw it }
            code = requestCode
        }

        fun returnResult(result: Int) {
            assertTrue(dispatchResult(code, result, null))
        }
    }
}
