package me.yummydroid.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.EditableCommunityProfile
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.ProfileImageChange
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.ProfileListsVisibility
import me.yummydroid.app.data.UserProfile
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

class CommunityImageActionsTest : RobolectricComposeFixture() {
    private val photos = PhotoPicker()
    private val uri = Uri.parse("content://pictures.test/profile")
    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver
    private val writes = mutableListOf<Pair<ProfileImageKind, ProfileImageChange>>()
    private var saved by mutableStateOf<UserProfile?>(null)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cancellingBannerSelectionPreservesTheAvatarPreviewUntilExplicitConfirmation() {
        val png = localPicture()
        shadowOf(resolver).registerInputStreamSupplier(uri) { png.inputStream() }
        openEditor()
        tap("Choose avatar")
        compose.runOnIdle { photos.finish(uri) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Undo avatar change").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Avatar").performScrollTo().assertIsDisplayed()
        node("Save").assertHasClickAction()

        tap("Choose banner")
        node("Choose avatar").assertHasNoClickAction()
        node("Choose banner").assertHasNoClickAction()
        node("Save").assertHasNoClickAction()
        compose.runOnIdle { photos.finish(null) }
        node("Choose banner").assertHasClickAction()
        compose.onNodeWithContentDescription("Undo banner change").assertDoesNotExist()
        tap("Save")
        node("Upload avatar at 250 × 250").assertIsDisplayed()
        assertTrue(writes.isEmpty())
        tap("Apply")
        compose.runOnIdle {
            val (kind, change) = writes.single()
            val upload = assertIs<ProfileImageChange.Upload>(change)
            try {
                assertEquals(42L, saved?.id)
                assertEquals(ProfileImageKind.Avatar, kind)
                assertEquals(kind, upload.kind)
                assertEquals(kind.width, upload.preview.width)
                assertEquals(kind.height, upload.preview.height)
                assertEquals(Color.MAGENTA, upload.preview.getPixel(125, 125))
            } finally {
                upload.preview.recycle()
            }
        }
    }

    @Test
    fun unavailablePickerReleasesBothActionsAndAllowsCancellingARetry() {
        photos.unavailable = true
        openEditor()
        tap("Choose banner")
        val unavailable = "No photo picker is available on this device."
        node(unavailable).performScrollTo().assertIsDisplayed()
        node("Choose banner").assertHasClickAction()
        node("Choose avatar").assertHasClickAction()
        compose.runOnIdle { photos.unavailable = false }
        tap("Choose avatar")
        node(unavailable).assertDoesNotExist()
        compose.runOnIdle { photos.finish(null) }
        node("Choose avatar").assertHasClickAction()
        assertUnchanged()
    }

    @Test
    fun revokedSelectionShowsThePictureErrorAndRetryClearsIt() {
        shadowOf(resolver).registerInputStreamSupplier(uri) { throw FileNotFoundException("Access revoked") }
        openEditor()
        tap("Choose banner")
        compose.runOnIdle { photos.finish(uri) }
        val invalid = "Could not open this picture. Choose another photo."
        awaitText(invalid)
        node(invalid).performScrollTo().assertIsDisplayed()
        assertUnchanged()
        tap("Choose banner")
        node(invalid).assertDoesNotExist()
        compose.runOnIdle { photos.finish(null) }
        node("Choose banner").assertHasClickAction()
        assertUnchanged()
    }

    private fun openEditor() {
        setEnglishContent(
            LocalActivityResultRegistryOwner provides photos,
            LocalInterfaceMode provides InterfaceMode.Phone,
        ) {
            if (saved == null) CommunityProfileEditor(
                profileId = 42L,
                load = { EditableCommunityProfile(42L, "", ProfileListsVisibility.Friends, emptyMap()) },
                changeImage = { kind, change -> writes += kind to change },
                save = { _, _ -> error("Picking a photo must not write profile fields") },
                refresh = { UserProfile(42L, "Viewer", "") },
                onSaved = { saved = it },
                onDismiss = { error("Picking a photo must leave the editor open") },
            )
        }
    }

    private fun assertUnchanged() {
        node("Save").assertHasNoClickAction()
        assertTrue(writes.isEmpty())
        assertNull(saved)
    }

    private fun node(text: String) = compose.onNodeWithText(text)
    private fun tap(text: String) = node(text).performScrollTo().assertIsDisplayed().performClick()

    private fun localPicture(): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.MAGENTA)
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            bytes.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private class PhotoPicker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        var unavailable = false
        private var pending: Int? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            assertIs<PickVisualMedia>(contract)
            assertEquals(PickVisualMedia.ImageOnly, assertIs<PickVisualMediaRequest>(input).mediaType)
            if (unavailable) throw ActivityNotFoundException()
            assertNull(pending)
            pending = requestCode
        }

        fun finish(uri: Uri?) {
            val code = checkNotNull(pending)
            pending = null
            val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            assertTrue(dispatchResult(code, result, Intent().setData(uri)))
        }
    }
}
