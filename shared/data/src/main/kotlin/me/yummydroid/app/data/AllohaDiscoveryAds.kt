package me.yummydroid.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Scoped to the hidden Alloha discovery view, never installed on other providers or media clients. */
internal fun isAllohaAdvertisingRequest(url: String, providerPage: String): Boolean {
    val request = url.toHttpUrlOrNull() ?: return false
    val provider = providerPage.toHttpUrlOrNull() ?: return false
    if (request.host == "pc.alloviewroll.com") return true
    return when (request.encodedPath) {
        "/cekh8i" -> request.host == "imasdk.googleapis.com"
        "/js/rmp-vast.min.js" -> request.sameMediaOrigin(provider)
        else -> false
    }
}
