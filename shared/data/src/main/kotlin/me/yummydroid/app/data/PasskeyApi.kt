package me.yummydroid.app.data

import java.io.IOException
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar

/** An assertion is single-use. The challenge, association check and login all disallow redirects and retries. */
class PasskeyApi(api: YummyAnimeApi, language: ContentLanguage) {
    val client = api.transport.responses.client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .build()
    private val transport = YummyAnimeApiTransport(client, language)

    suspend fun challenge(): JsonObject = transport.get<JsonObject>("/profile/passkeys/challenge")

    suspend fun authenticate(body: JsonObject): String {
        val result = transport.post<LoginResponseDto, JsonObject>("/profile/passkeys/auth", body)
        if (!result.success || result.token.isBlank()) throw IOException("Passkey sign-in failed")
        return result.token
    }
}
