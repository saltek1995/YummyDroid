package me.yummydroid.app.data

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

internal class StubSessionToken(var value: String?) : () -> String? {
    override fun invoke(): String? = value
}

internal class AnimeApiStub {
    val requests = mutableListOf<Request>()

    fun api(reply: (Request) -> String): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            respond(request, reply(request))
        }.build()
        return YummyAnimeApi(client)
    }

    private fun respond(incoming: Request, payload: String) = Response.Builder().apply {
        request(incoming)
        protocol(Protocol.HTTP_1_1)
        code(200)
        message("OK")
        body("""{"response":$payload}""".toResponseBody())
    }.build()
}

internal fun Request.bodyText(): String = Buffer().also { body?.writeTo(it) }.readUtf8()
