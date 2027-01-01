package me.yummydroid.app.ui

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals

internal class DesktopCollectionFixture {
    val title = "Тихие вечера"
    val publicTitle = "Морские приключения"
    val patches = CopyOnWriteArrayList<JsonObject>()
    val creations = CopyOnWriteArrayList<JsonObject>()

    fun response(request: Request, rows: List<String>): String {
        val path = request.url.encodedPath
        // The feed may omit entries, even for newly saved collections.
        fun entries(payload: JsonObject): String {
            if (path == "/collection") return ""
            return payload.getValue("anime_ids").jsonArray.joinToString { rows[it.jsonPrimitive.int - 1] }
        }
        val saved = patches.lastOrNull()?.let(::entries) ?: rows.first()
        val mine = """{"id":7,"title":"$title","owner":{"id":42,"nickname":"Юки"},
            "description":"Сериалы для неспешных выходных","public":false,"language":"ru","animes":[$saved]}"""
        val sharedEntries = if (path == "/collection/8") rows[1] else ""
        val shared = """{"id":8,"title":"$publicTitle","owner":{"id":17,"nickname":"Мика"},
            "public":true,"description":"Истории о море и путешествиях","animes":[$sharedEntries]}"""
        val created = creations.lastOrNull()?.let { draft ->
            """{"id":9,"title":${draft["title"]},"owner":{"id":42,"nickname":"Юки"},
                "public":${draft["public"]},"language":${draft["language"]},"animes":[${entries(draft)}]}"""
        }
        val owner = request.url.queryParameter("owner_id")
        assertCollectionAccess(request, owner)
        return when ("${request.method} $path") {
            "GET /collection" -> if (owner == null) "[$mine,$shared]" else {
                assertEquals("42", owner)
                listOfNotNull(created, mine).joinToString(prefix = "[", postfix = "]")
            }
            "GET /collection/7" -> mine
            "GET /collection/8" -> shared
            "GET /collection/9" -> checkNotNull(created)
            "POST /collection" -> {
                creations += request.payload()
                """{"id":9}"""
            }
            "PATCH /collection/7" -> {
                patches += request.payload()
                "true"
            }
            else -> throw AssertionError("Unexpected collection request: ${request.method} $path")
        }
    }

    private fun assertCollectionAccess(request: Request, owner: String?) {
        val path = request.url.encodedPath
        val guest = request.method == "GET" && owner == null && (path == "/collection" || path == "/collection/8")
        assertEquals(if (guest) null else "Bearer offline-session", request.header("Authorization"))
    }

    private fun Request.payload(): JsonObject {
        val buffer = Buffer()
        checkNotNull(body).writeTo(buffer)
        return Json.parseToJsonElement(buffer.readUtf8()).jsonObject
    }
}
