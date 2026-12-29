package me.yummydroid.app.data

import java.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class ProfileListsVisibility(internal val apiValue: String) {
    Everyone("public"),
    SignedIn("authed"),
    Friends("friends"),
    OnlyMe("none"),
}

enum class ProfileLink(internal val apiKey: String) {
    Shikimori("shiki"),
    Telegram("tg"),
    VK("vk"),
    Discord("discord"),
}

data class EditableCommunityProfile(
    val profileId: Long,
    val about: String,
    val listsVisibility: ProfileListsVisibility?,
    val publicLinks: Map<ProfileLink, Boolean>,
    val avatarUrl: String = "",
    val bannerUrl: String = "",
)

@Serializable
private data class EditableProfileDto(
    val id: Long,
    val about: String = "",
    @SerialName("lists_privacy") val listsPrivacy: String? = null,
    val privacy: JsonObject? = null,
    val avatars: AvatarDto? = null,
    val banner: ProfileBannerDto? = null,
)

@Serializable
private data class ProfileBannerDto(val full: String = "", val cropped: String = "")

suspend fun YummyAnimeApi.getEditableCommunityProfile(profileId: Long, token: String): EditableCommunityProfile {
    require(token.isNotBlank() && profileId > 0)
    val dto = transport.get<EditableProfileDto>("/profile", authToken = token)
    check(dto.id == profileId)
    return EditableCommunityProfile(
        profileId = profileId,
        about = dto.about,
        listsVisibility = ProfileListsVisibility.entries.find { it.apiValue == dto.listsPrivacy },
        publicLinks = buildMap {
            for (link in ProfileLink.entries) {
                val flag = dto.privacy?.get("${link.apiKey}_public") as? JsonPrimitive
                flag?.booleanOrNull?.let { put(link, it) }
            }
        },
        avatarUrl = dto.avatars?.run { full.ifBlank { big }.ifBlank { small } }.normalizeUrl(),
        bannerUrl = dto.banner?.run { full.ifBlank { cropped } }.normalizeUrl(),
    )
}

internal fun EditableCommunityProfile.changesFrom(original: EditableCommunityProfile): JsonObject {
    require(profileId == original.profileId)
    return buildJsonObject {
        if (about != original.about) put("about", about)
        if (listsVisibility != null && listsVisibility != original.listsVisibility) {
            put("lists_privacy", listsVisibility.apiValue)
        }
        // GET exposes public flags, while PATCH expects the inverse under "hide".
        val hidden = buildJsonObject {
            for ((link, wasPublic) in original.publicLinks) {
                val isPublic = publicLinks[link] ?: continue
                if (isPublic != wasPublic) put(link.apiKey, !isPublic)
            }
        }
        if (hidden.isNotEmpty()) put("hide", hidden)
    }
}

suspend fun YummyAnimeApi.patchCommunityProfile(
    original: EditableCommunityProfile,
    draft: EditableCommunityProfile,
    token: String,
) {
    val changes = draft.changesFrom(original)
    require(token.isNotBlank() && original.profileId > 0 && changes.isNotEmpty())
    if (!transport.patch<Boolean, JsonObject>("/profile", changes, authToken = token)) {
        throw IOException("Profile update rejected")
    }
}

suspend fun YummyAnimeApi.refreshEditedCommunityProfile(profileId: Long, token: String): UserProfile {
    require(token.isNotBlank() && profileId > 0)
    return getProfile(token).also { check(it.id == profileId && it.nickname.isNotBlank()) }
}
