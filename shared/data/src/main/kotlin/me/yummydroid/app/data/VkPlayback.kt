package me.yummydroid.app.data

import java.io.IOException
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val vkVideoCdnHost = Regex("""vkvd[0-9]+\.okcdn\.ru|vklive[0-9]+-[0-9]+\.vkuser\.net""")

/** Only VK's type=1 CDN manifest requests are inspected; segments stay with the player. */
internal fun String.isVkDashManifestUrl(): Boolean {
    val url = toHttpUrlOrNull() ?: return false
    return vkVideoCdnHost.matches(url.host) && url.encodedPath == "/" &&
        url.queryParameter("type") == "1"
}

class ProviderVideoUnavailable : IOException("Источник не смог открыть видео. Повторите попытку или смените источник.")

internal const val VK_EMBED_ORIGIN = "https://vk.ru"

/** Observe only the selected video's own error page. A missing manifest alone is not a refusal. */
internal fun vkUnavailableScript(source: String, bridge: String, nonce: String): String? {
    val video = source.toHttpUrlOrNull()?.queryParameter("id")?.removePrefix("video")
        ?.takeIf { it.matches(Regex("-?[0-9]+_[0-9]+")) } ?: return null
    return """
        (() => {
            if (location.origin !== "$VK_EMBED_ORIGIN" || location.pathname !== "/video_ext.php") return;
            const params = new URLSearchParams(location.search);
            if (params.get("oid") + "_" + params.get("id") !== ${JsonPrimitive(video)}) return;
            const observer = new MutationObserver(check);
            function check() {
                if (document.querySelector("video")) return observer.disconnect();
                for (const heading of document.querySelectorAll("h2")) {
                    const message = heading.innerText.trim();
                    if (message !== "Видео недоступно" &&
                        message !== "Перезагрузите плеер или проверьте интернет" &&
                        !message.startsWith("Что-то поломалось, но этот ролик")) continue;
                    if (!heading.getClientRects().length) continue;
                    observer.disconnect();
                    window[${JsonPrimitive(bridge)}].failed(${JsonPrimitive(nonce)});
                    return;
                }
            }
            observer.observe(document, {childList: true, subtree: true, characterData: true});
            check();
        })();
    """.trimIndent()
}
