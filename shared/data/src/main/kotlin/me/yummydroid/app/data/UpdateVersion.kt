package me.yummydroid.app.data

fun AppUpdateInfo.isNewerThanVersion(currentVersion: String): Boolean =
    isUpdateAllowed(version, currentVersion, prerelease)

/** Recheck the release before a download or a deferred installation. */
fun isUpdateAllowed(version: String, installedVersion: String, prerelease: Boolean): Boolean {
    if (prerelease) return false
    val candidate = version.updateVersion() ?: return false
    val installed = installedVersion.parseVersion() ?: return false
    return candidate > installed
}

// Only an installed build can be a prerelease. Its matching stable release is newer.
internal fun String.updateVersion(): UpdateVersion? = parseVersion()?.takeIf { it.stable }

internal class UpdateVersion(
    private val parts: List<Int>,
    val stable: Boolean,
) : Comparable<UpdateVersion> {
    override fun compareTo(other: UpdateVersion): Int {
        repeat(maxOf(parts.size, other.parts.size)) { index ->
            val order = parts.getOrElse(index) { 0 }.compareTo(other.parts.getOrElse(index) { 0 })
            if (order != 0) return order
        }
        return stable.compareTo(other.stable)
    }
}

private val versionPattern = Regex(
    """v?(\d+(?:\.\d+){1,3})(?:[-_](beta|rc)(?:[._-]?\d+)?)?(?:\+[a-z0-9.-]+)?""",
    RegexOption.IGNORE_CASE,
)

private fun String.parseVersion(): UpdateVersion? {
    val (core, suffix) = versionPattern.matchEntire(trim())?.destructured ?: return null
    val parts = core.split('.').map { it.toIntOrNull() ?: return null }
    return UpdateVersion(parts, stable = suffix.isEmpty())
}
