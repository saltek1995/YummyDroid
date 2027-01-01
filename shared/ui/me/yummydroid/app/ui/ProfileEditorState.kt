package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import me.yummydroid.app.data.CommittedMutationRefreshException
import me.yummydroid.app.data.EditableCommunityProfile
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.ProfileLink
import me.yummydroid.app.data.ProfileListsVisibility
import me.yummydroid.app.data.UserProfile

internal enum class ProfileEditorStage {
    Loading, Editing, Saving, Refreshing, LoadFailed, Partial, RefreshFailed,
}

internal data class ProfileImagePicker(
    val invalidMessage: String,
    val busy: Boolean = false,
    val choose: (ProfileImageKind) -> Unit,
)

internal class ProfileEditorState(
    private val profileId: Long,
    private val load: suspend () -> EditableCommunityProfile,
    private val writeImage: suspend (ProfileImageKind, SelectedProfileImage?) -> Unit,
    // Some repositories already refresh the profile when saving. Otherwise schedule the read separately.
    private val writeFields: suspend (EditableCommunityProfile, EditableCommunityProfile) -> UserProfile?,
    private val refresh: suspend () -> UserProfile,
) {
    var stage by mutableStateOf(ProfileEditorStage.Loading)
        private set
    private var original by mutableStateOf<EditableCommunityProfile?>(null)
    private var about by mutableStateOf<String?>(null)
    private var visibility by mutableStateOf<ProfileListsVisibility?>(null)
    private var links by mutableStateOf(emptyMap<ProfileLink, Boolean>())

    val draft get() = original?.let { settings ->
        settings.copy(
            about = about ?: settings.about,
            listsVisibility = visibility ?: settings.listsVisibility,
            publicLinks = settings.publicLinks.mapValues { (link, visible) -> links[link] ?: visible },
        )
    }

    // Restore only edits over a fresh server response. Image bytes stay out of saved instance state.
    fun savedFields(): Map<String, Any?> = buildMap {
        put("id", profileId)
        put("about", about)
        put("visibility", visibility?.name)
        for ((link, visible) in links) put(link.name, visible)
    }

    fun restoreFields(saved: Map<String, Any?>) {
        if (saved["id"] != profileId) return
        about = saved["about"] as? String
        visibility = ProfileListsVisibility.entries.find { it.name == saved["visibility"] }
        links = buildMap {
            for (link in ProfileLink.entries) (saved[link.name] as? Boolean)?.let { put(link, it) }
        }
    }

    // An absent kind is unchanged. Null means the user requested removal.
    var images by mutableStateOf(emptyMap<ProfileImageKind, SelectedProfileImage?>())
        private set
    var preparing by mutableStateOf<ProfileImageKind?>(null)
        private set
    var imageError by mutableStateOf<ProfileImageKind?>(null)
        private set
    var pickerUnavailable by mutableStateOf(false)
        private set
    var saveFailed by mutableStateOf(false)
        private set
    private var imageCommitted = false

    val dirty get() = if (original == null) {
        about != null || visibility != null || links.isNotEmpty()
    } else draft != original || images.isNotEmpty()
    val writing get() = stage == ProfileEditorStage.Saving || stage == ProfileEditorStage.Refreshing
    val canSave get() = stage == ProfileEditorStage.Editing && dirty && preparing == null

    fun edit(profile: EditableCommunityProfile) {
        check(stage == ProfileEditorStage.Editing && profile.profileId == profileId)
        val settings = checkNotNull(original)
        about = profile.about.takeUnless { it == settings.about }
        visibility = profile.listsVisibility.takeUnless { it == settings.listsVisibility }
        links = profile.publicLinks.filter { (link, visible) -> visible != settings.publicLinks[link] }
        saveFailed = false
    }

    fun clearImageError() {
        imageError = null
        pickerUnavailable = false
    }

    fun pickerFailed(kind: ProfileImageKind) {
        imageError = kind
        pickerUnavailable = true
    }

    fun prepareImage(scope: CoroutineScope, kind: ProfileImageKind, prepare: suspend () -> SelectedProfileImage?) {
        if (stage != ProfileEditorStage.Editing || preparing != null) return
        preparing = kind
        clearImageError()
        // Install cleanup before the first dispatch. The picker may outlive its screen.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                yield()
                val image = prepare() ?: return@launch
                ensureActive()
                changeImage(kind, image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                imageError = kind
            } finally {
                preparing = null
            }
        }
    }

    fun changeImage(kind: ProfileImageKind, picture: SelectedProfileImage?) {
        check(stage == ProfileEditorStage.Editing)
        images = images + (kind to picture)
        clearImageError()
        saveFailed = false
    }

    fun undoImage(kind: ProfileImageKind) {
        check(stage == ProfileEditorStage.Editing)
        images = images - kind
        clearImageError()
        saveFailed = false
    }

    fun save() {
        if (canSave) stage = ProfileEditorStage.Saving
    }

    fun retry() {
        stage = when (stage) {
            ProfileEditorStage.LoadFailed -> ProfileEditorStage.Loading
            ProfileEditorStage.Partial -> ProfileEditorStage.Saving
            ProfileEditorStage.RefreshFailed -> ProfileEditorStage.Refreshing
            else -> return
        }
    }

    private fun resetFields() {
        about = null
        visibility = null
        links = emptyMap()
    }

    fun discardPartial() {
        check(stage == ProfileEditorStage.Partial)
        images = emptyMap()
        resetFields()
        stage = ProfileEditorStage.Refreshing
    }

    /** A retry may send only the writes still pending. A failed refresh always retries the read alone. */
    suspend fun runStage(): UserProfile? {
        try {
            when (stage) {
                ProfileEditorStage.Loading -> {
                    original = load().also { check(it.profileId == profileId) }
                    stage = ProfileEditorStage.Editing
                }
                ProfileEditorStage.Saving -> return savePendingChanges()
                ProfileEditorStage.Refreshing -> return refresh().also { check(it.id == profileId) }
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            stage = failedStage(failure)
        }
        return null
    }

    private suspend fun savePendingChanges(): UserProfile? {
        for ((kind, picture) in images) {
            writeImage(kind, picture)
            imageCommitted = true
            images = images - kind
        }
        val edited = checkNotNull(draft)
        if (edited != original) {
            val updated = writeFields(checkNotNull(original), edited)
            original = edited
            resetFields()
            if (updated != null) {
                if (updated.id == profileId) return updated
                stage = ProfileEditorStage.RefreshFailed
                return null
            }
        }
        stage = ProfileEditorStage.Refreshing
        return null
    }

    private fun failedStage(failure: Exception): ProfileEditorStage = when {
        stage == ProfileEditorStage.Loading -> ProfileEditorStage.LoadFailed
        stage == ProfileEditorStage.Refreshing -> ProfileEditorStage.RefreshFailed
        failure is CommittedMutationRefreshException -> {
            original = draft
            resetFields()
            ProfileEditorStage.RefreshFailed
        }
        imageCommitted -> ProfileEditorStage.Partial
        else -> {
            saveFailed = true
            ProfileEditorStage.Editing
        }
    }
}
