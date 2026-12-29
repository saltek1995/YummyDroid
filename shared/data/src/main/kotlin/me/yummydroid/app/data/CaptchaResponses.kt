package me.yummydroid.app.data

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.ByteString

class CaptchaRequiredException internal constructor(
    message: String,
    @Transient internal val requestKey: ByteString?,
) : IOException(message) {
    constructor(message: String) : this(message, null)

    fun withSafeMessage(message: String) = CaptchaRequiredException(message, requestKey)
}

// Keep only a digest on the exception. A request can contain credentials and private text.
internal fun Request.captchaKey(): ByteString? {
    val payload = body
    // The API factory also creates binary uploads. Only empty and JSON writes can carry an answer.
    if (payload != null && payload.contentType() != JSON_MEDIA_TYPE && payload.contentLength() != 0L) return null
    return Buffer().apply {
        writeUtf8(method).writeByte(0)
        writeUtf8(url.toString()).writeByte(0)
        writeUtf8(header("Authorization").orEmpty()).writeByte(0)
        payload?.writeTo(this)
    }.sha256()
}

internal class CaptchaResponses {
    private class Pending(val key: ByteString, val answer: String)
    private val pending = AtomicReference<Pending?>()

    fun submit(challenge: CaptchaRequiredException, response: String) {
        val key = challenge.requestKey
        pending.set(if (key == null || response.isBlank()) null else Pending(key, response.trim()))
    }

    fun clear() = pending.set(null)

    // The host may dispatch the retry on another coroutine while background requests continue.
    fun applyTo(request: Request): Request {
        val response = pending.get() ?: return request
        if (response.key != request.captchaKey()) return request
        val retry = request.withAnswer(response.answer) ?: return request
        return if (pending.compareAndSet(response, null)) retry else request
    }

    private fun Request.withAnswer(answer: String): Request? {
        if (method == "GET") {
            val retryUrl = url.newBuilder().addQueryParameter(CAPTCHA_FIELD, answer).build()
            return newBuilder().url(retryUrl).build()
        }
        val buffer = Buffer()
        body?.writeTo(buffer)
        val fields = if (buffer.exhausted()) JsonObject(emptyMap()) else {
            YUMMY_ANIME_API_JSON.parseToJsonElement(buffer.readUtf8()) as? JsonObject ?: return null
        }
        val field = if (method == "POST" && url.encodedPath == "/users") "g-recaptcha-response" else CAPTCHA_FIELD
        if (field in fields) return null
        val json = JsonObject(fields + (field to JsonPrimitive(answer)))
        return newBuilder().method(method, json.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
    }
}

private const val CAPTCHA_FIELD = "recaptcha_response"
