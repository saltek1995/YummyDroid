package me.yummydroid.app.data

internal const val UPDATE_OWNER = "saltek1995"
internal const val UPDATE_REPOSITORY = "YummyDroid"
internal val githubSha256 = Regex("sha256:[0-9a-fA-F]{64}")

fun updateAssetName(tag: String): String {
    val version = tag.trim().removePrefix("v").removePrefix("V")
        .replace(Regex("[^a-zA-Z0-9._+-]"), "_")
        .ifBlank { "update" }
    return "YummyDroid-$version.apk"
}

internal fun updateAssetUrl(tag: String, owner: String, repo: String, name: String = updateAssetName(tag)): String =
    "https://github.com/$owner/$repo/releases/download/$tag/$name"

fun isProjectUpdateAsset(tag: String, url: String): Boolean =
    tag == tag.trim() && tag.updateVersion() != null &&
        url == updateAssetUrl(tag, UPDATE_OWNER, UPDATE_REPOSITORY)

internal fun isWindowsUpdateName(tag: String, name: String): Boolean =
    name == "YummyDroid-Windows-x64.zip" ||
        name == "YummyDroid-${tag.removePrefix("v").removePrefix("V")}-Windows-x64.zip"

fun isProjectWindowsUpdateAsset(tag: String, url: String): Boolean {
    val name = url.substringAfterLast('/')
    return tag == tag.trim() && tag.updateVersion() != null && isWindowsUpdateName(tag, name) &&
        url == updateAssetUrl(tag, UPDATE_OWNER, UPDATE_REPOSITORY, name)
}
