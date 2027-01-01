package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.CommittedMutationRefreshException
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.EditableCommunityProfile
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.ProfileImageChange
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.ProfileLink
import me.yummydroid.app.data.ProfileListsVisibility
import me.yummydroid.app.data.UserProfile
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h480dp-mdpi")
class CommunityProfileEditFlowTest {
    @get:Rule val compose = createComposeRule()
    private var profileId by mutableStateOf(42L)
    private var dismissed by mutableStateOf(false)
    private var saved: UserProfile? = null
    private val writes = mutableListOf<EditableCommunityProfile>()
    private val pictures = mutableListOf<ProfileImageKind>()
    private var refreshes = 0
    private var loads = 0

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun retryLoadsSettingsAndSavesTheEditedProfileOnce() {
        compose.setContent { Editor(failFirstLoad = true) }
        node("Could not load profile settings.").assertIsDisplayed()
        node("Back").assertDoesNotExist()
        node("Retry").assertIsDisplayed().assertHasClickAction()
        compose.captureDialog("phone-profile-edit-retry")
        tap("Retry")
        node("Save").assertHasNoClickAction()
        val links = node("Show links on my profile").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(links.bottom < node("Cancel").getUnclippedBoundsInRoot().top)
        node("Friends only").assertIsSelected()
        compose.captureDialog("phone-profile-edit")
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Updated")
        tap("Save")
        compose.runOnIdle {
            assertEquals(2, loads)
            assertEquals("Updated", writes.single().about)
            assertEquals("Updated", saved?.about)
            assertTrue(dismissed)
            assertTrue(pictures.isEmpty())
        }
    }

    @Test
    fun backClosesFailedEditorWithoutRetryingOrWriting() {
        compose.setContent { Editor(failFirstLoad = true) }
        node("Retry").assertIsDisplayed()
        back()
        compose.runOnIdle {
            assertTrue(dismissed)
            assertEquals(1, loads)
            assertTrue(writes.isEmpty())
        }
    }

    @Test
    fun failedSaveKeepsEditsThroughRecreationAndBackUntilDiscardIsConfirmed() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Editor(failSave = true) }
        node("Save").assertHasNoClickAction()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("New description")
        tap("Only me")
        tap("Telegram")
        node("Cancel").assertIsDisplayed()
        node("Save").assertIsDisplayed().performClick()
        node("Could not save changes. Please try again.").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction() and hasText("New description")).assertExists()
        node("Only me").assertIsSelected()
        node("Save").assertHasClickAction()
        back()
        node("Discard your unsaved changes?").assertIsDisplayed()
        back()
        tap("Save")
        node("Could not save changes. Please try again.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, writes.size)
            assertEquals(writes.first(), writes.last())
            assertEquals("New description", writes.last().about)
            assertEquals(false, writes.last().publicLinks[ProfileLink.Telegram])
            assertEquals(ProfileListsVisibility.OnlyMe, writes.last().listsVisibility)
        }
        tap("Cancel")
        tap("Discard")
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test
    fun imageReviewCanBeCancelledAndPartialSaveNeverRepeatsAConfirmedWrite() {
        compose.setContent { Editor(failFirstBanner = true) }
        node("Avatar · 250 × 250").performScrollTo().assertIsDisplayed()
        node("Choose avatar").performScrollTo().assertIsDisplayed().assertHasClickAction()
        imageAction("Delete avatar")
        node("The avatar will be deleted").performScrollTo().assertIsDisplayed()
        imageAction("Undo avatar change")
        node("Save").assertHasNoClickAction()
        imageAction("Delete avatar")
        node("Choose banner").performScrollTo().assertIsDisplayed().assertHasClickAction()
        imageAction("Delete banner")
        tap("Save")
        node("Save profile changes?").assertIsDisplayed()
        back()
        assertTrue(pictures.isEmpty())
        compose.onNodeWithContentDescription("Undo banner change").performScrollTo().assertIsDisplayed().assertHasClickAction()
        tap("Save")
        tap("Apply")
        node("Retry").assertIsDisplayed()
        back()
        node("Discard your unsaved changes?").assertIsDisplayed()
        node("Changes already saved will stay on the site. Discard the rest?").assertIsDisplayed()
        back()
        tap("Retry")
        compose.runOnIdle {
            assertEquals(listOf(ProfileImageKind.Avatar, ProfileImageKind.Banner, ProfileImageKind.Banner), pictures)
            assertEquals(1, refreshes)
            assertEquals(42L, saved?.id)
            assertTrue(writes.isEmpty())
        }
    }

    @Test
    fun switchingAccountsClearsDraftAndRefreshRetryDoesNotResendProfile() {
        compose.setContent { Editor(committed = true) }
        compose.onNode(hasSetTextAction()).performTextReplacement("Private draft")
        imageAction("Delete avatar")
        tap("Cancel")
        node("Discard your unsaved changes?").assertExists()
        compose.runOnIdle { profileId = 73L }
        node("Discard your unsaved changes?").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Profile 73")).assertExists()
        node("Save").assertHasNoClickAction()
        tap("Only me")
        tap("Save")
        node("Changes saved. Could not load the updated profile.").assertIsDisplayed()
        tap("Retry")
        compose.runOnIdle {
            assertEquals(73L, writes.single().profileId)
            assertEquals(1, refreshes)
            assertEquals(73L, saved?.id)
            assertTrue(pictures.isEmpty())
        }
    }

    @Composable
    private fun Editor(
        failFirstLoad: Boolean = false,
        failSave: Boolean = false,
        failFirstBanner: Boolean = false,
        committed: Boolean = false,
    ) {
        CompositionLocalProvider(
            LocalAppNavigationController provides remember { AppNavigationController() },
            LocalUiLanguage provides ContentLanguage.English,
            LocalInterfaceMode provides InterfaceMode.Phone,
        ) {
            ClassicAuditTheme {
                if (!dismissed) CommunityProfileEditor(
                    profileId = profileId,
                    load = { loadProfile(failFirstLoad) },
                    changeImage = { kind, change ->
                        assertEquals(ProfileImageChange.Remove, change)
                        pictures += kind
                        if (failFirstBanner && kind == ProfileImageKind.Banner && pictures.size == 2) throw IOException()
                    },
                    save = { _, draft -> saveProfile(draft, committed, failSave) },
                    refresh = { refreshes++; UserProfile(profileId, "Test", "") },
                    onSaved = { saved = it; dismissed = true },
                    onDismiss = { dismissed = true },
                )
            }
        }
    }

    private fun loadProfile(failFirstLoad: Boolean): EditableCommunityProfile {
        loads++
        if (failFirstLoad && loads == 1) throw IOException()
        return EditableCommunityProfile(
            profileId, "Profile $profileId", ProfileListsVisibility.Friends,
            mapOf(ProfileLink.Telegram to true), avatarUrl = "avatar", bannerUrl = "banner",
        )
    }

    private fun saveProfile(draft: EditableCommunityProfile, committed: Boolean, failSave: Boolean): UserProfile {
        writes += draft
        if (committed) throw CommittedMutationRefreshException(IOException())
        if (failSave) throw IOException()
        return UserProfile(draft.profileId, "Test", "", about = draft.about)
    }

    private fun node(text: String) = compose.onNodeWithText(text)
    private fun tap(text: String) = node(text).performScrollTo().assertIsDisplayed().performClick()
    private fun imageAction(label: String) =
        compose.onNodeWithContentDescription(label).performScrollTo().assertIsDisplayed().performClick()

    private fun back() {
        compose.runOnIdle { pressDialogBack() }
        compose.waitForIdle()
    }
}
