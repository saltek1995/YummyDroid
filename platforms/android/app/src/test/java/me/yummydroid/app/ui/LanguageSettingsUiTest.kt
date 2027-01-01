package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.LoadState
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.PlayerDecoderMode
import me.yummydroid.app.data.UiLanguagePreference
import me.yummydroid.app.data.uiLanguage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "en-rUS-w390dp-h844dp-mdpi")
class LanguageSettingsUiTest {
    @get:Rule val compose = createComposeRule()

    private fun showSettings(settings: MutableState<AppSettings>, dialog: MutableState<SettingsChildDialog?>) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides settings.value.uiLanguage,
            ) {
                ShelfTheme {
                    androidSettingsMenu(
                        settings = settings.value,
                        offlineEntries = LoadState.Ready(emptyList()),
                        appContentCacheSizeText = "0",
                        updateState = UpdateCheck.Checking,
                        onSettingsChange = { settings.value = it },
                        onClearAppContentCache = {},
                        onCheckForUpdates = {},
                        siteBaseUrl = null,
                    ).SettingsChildDialogHost(
                        child = dialog.value,
                        open = { dialog.value = it },
                        dismiss = { dialog.value = null },
                    )
                }
            }
        }
    }

    @Test
    fun playbackChoicesTrackTheInterfaceWhileSpeechSearchUsesTheRequestedLanguage() {
        val settings = mutableStateOf(
            AppSettings(contentLanguage = ContentLanguage.English, uiLanguagePreference = UiLanguagePreference.Ukrainian),
        )
        val dialog = mutableStateOf<SettingsChildDialog?>(SettingsChildDialog.Decoder)
        showSettings(settings, dialog)
        compose.onNodeWithText("Апаратний").assertIsDisplayed()
        compose.onNodeWithText("Програмний").performClick()
        compose.runOnIdle {
            assertNull(dialog.value)
            assertEquals(PlayerDecoderMode.Software, settings.value.decoderMode)
            assertEquals("uk-UA", settings.value.uiLanguage.voiceRecognizerTag())
            settings.value = settings.value.copy(uiLanguagePreference = UiLanguagePreference.Russian)
            dialog.value = SettingsChildDialog.Buffer
        }
        compose.onNodeWithText("Компактный").assertIsDisplayed()
        compose.onNodeWithText("Большой").assertIsDisplayed()
        compose.onNodeWithText("Максимальный").performClick()
        compose.runOnIdle {
            assertNull(dialog.value)
            assertEquals(PlayerBufferPreset.Maximum, settings.value.playerBufferPreset)
            assertEquals(PlayerDecoderMode.Software, settings.value.decoderMode)
            assertEquals("ru-RU", settings.value.uiLanguage.voiceRecognizerTag())
            assertEquals("en-US", settings.value.contentLanguage.voiceRecognizerTag())
        }
    }

    @Test
    fun contentCanChangeIndependentlyAndTheInterfaceCanFollowItAgain() {
        val settings = mutableStateOf(
            AppSettings(contentLanguage = ContentLanguage.Ukrainian, uiLanguagePreference = UiLanguagePreference.English),
        )
        val dialog = mutableStateOf<SettingsChildDialog?>(SettingsChildDialog.ContentLanguage)
        showSettings(settings, dialog)
        compose.onNode(hasDialogTitle("Content language")).assertIsDisplayed()
        compose.onNodeWithText("Russian").performClick()
        compose.runOnIdle {
            assertNull(dialog.value)
            assertEquals(ContentLanguage.Russian, settings.value.contentLanguage)
            assertEquals(ContentLanguage.English, settings.value.uiLanguage)
            dialog.value = SettingsChildDialog.UiLanguage
        }
        compose.onNode(hasDialogTitle("App language")).assertIsDisplayed()
        compose.onNodeWithText("Match system (English)").performClick()
        compose.runOnIdle {
            assertNull(dialog.value)
            assertEquals(UiLanguagePreference.FollowSystem, settings.value.uiLanguagePreference)
            assertEquals(ContentLanguage.English, settings.value.uiLanguage)
            assertEquals(ContentLanguage.Russian, settings.value.contentLanguage)
            dialog.value = SettingsChildDialog.UiLanguage
        }
        compose.onNodeWithText("Match content (Russian)").performClick()
        compose.runOnIdle {
            assertNull(dialog.value)
            assertEquals(UiLanguagePreference.FollowContent, settings.value.uiLanguagePreference)
            assertEquals(ContentLanguage.Russian, settings.value.uiLanguage)
        }
    }
}
