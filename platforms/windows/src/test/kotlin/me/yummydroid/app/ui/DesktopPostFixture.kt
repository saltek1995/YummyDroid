package me.yummydroid.app.ui

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

internal class DesktopPostFixture {
    @Volatile var festivalCover: String? = null
    @Volatile var feedReads = 0
    @Volatile var written = false
    @Volatile var guest = false
    @Volatile var lastOwner: String? = null
    @Volatile var lastAnime: String? = null
    @Volatile var lastCategory: String? = null
    @Volatile var lastOrder: String? = null
    @Volatile var deleted = false
    @Volatile var failNextEdit = false
    @Volatile var failNextCategories = false
    @Volatile var created: String? = null
    @Volatile var patch: String? = null
    @Volatile var edits = 0
    @Volatile var articleReads = 0

    fun response(request: Request): String {
        val path = request.url.encodedPath
        fun requireSession() = assertEquals("Bearer offline-session", request.header("Authorization"))
        return when ("${request.method} $path") {
            "GET /posts/categories" -> categories(request)
            "GET /posts" -> feed(request)
            "GET /posts/7" -> {
                requireSession()
                """{"id":7,"content":"<p>В субботу состоится премьера нового фильма студии. После показа режиссёр ответит на вопросы зрителей.</p>",
                    "likes":{"likes":12,"dislikes":5,"vote":-1}}"""
            }
            "PUT /posts/7/vote" -> {
                requireSession()
                """{"likes":13,"dislikes":4}"""
            }
            "GET /posts/8" -> programmeArticle(request)
            "POST /posts" -> {
                requireSession()
                created = request.bodyText()
                patch = null
                written = true
                deleted = false
                """{"post_id":61}"""
            }
            "GET /posts/61" -> {
                if (guest) assertNull(request.header("Authorization")) else requireSession()
                articleReads++
                check(written && !deleted)
                post()
            }
            "PATCH /posts/61" -> {
                requireSession()
                edits++
                if (failNextEdit) {
                    failNextEdit = false
                    throw IOException("Offline")
                }
                patch = request.bodyText()
                "true"
            }
            "DELETE /posts/61" -> {
                requireSession()
                deleted = true
                "true"
            }
            else -> throw AssertionError("Unexpected post request: ${request.method} $path")
        }
    }

    private fun post() = """{"id":61,"title":${json("title")},"category":{"id":${categoryId()},"title":"${categoryTitle()}","uri":"${categoryUri()}"},
        "user":{"id":42,"nickname":"Юки"},"created_at":1735689600,
        "content_preview":"${preview()}","content":${json("text")},"commentable":true,
        "animes":[${animeIds().joinToString { "{\"anime_id\":$it,\"title\":\"Тихий город\"}" }}]}"""

    private fun categories(request: Request): String {
        assertNull(request.header("Authorization"))
        if (failNextCategories) {
            failNextCategories = false
            throw IOException("Offline")
        }
        return """[{"id":1,"title":"Новости аниме","uri":"anime_news"},
            {"id":3,"title":"Статьи","uri":"articles"},
            {"id":4,"title":"Интервью","uri":"interview"}]"""
    }

    private fun feed(request: Request): String {
        assertNull(request.header("Authorization"))
        feedReads++
        val category = request.url.queryParameter("category")
        val animeId = request.url.queryParameter("anime_id")
        val userId = request.url.queryParameter("user_id")
        lastOwner = userId
        lastAnime = animeId
        lastCategory = category
        lastOrder = request.url.queryParameter("sort")
        festivalCover?.let { return festivalFeed(it, category) }
        return if (matchesPost(category, animeId, userId)) "[${post()}]" else "[]"
    }

    private fun matchesPost(category: String?, animeId: String?, userId: String?): Boolean =
        written && !deleted &&
            (category == null || category == categoryUri()) &&
            (animeId == null || animeId.toLong() in animeIds()) &&
            (userId == null || userId == "42")

    private fun programmeArticle(request: Request): String {
        assertNull(request.header("Authorization"))
        val programme = (1..8).joinToString("") { day ->
            "<h3>День $day. Вечер у моря</h3>" +
                "<p>Короткометражные фильмы покажут под открытым небом. К началу сеанса из порта отправится последний трамвай.</p>" +
                "<p>После титров режиссёр и художники расскажут, как перенесли на экран старые кварталы прибрежного города.</p>"
        }
        return """{"id":8,"user":{"id":18,"nickname":"Александра"},"content":"<h2>Показы на набережной</h2><p>Вход на вечерние сеансы свободный.</p>$programme<p>До встречи на фестивале!</p>"}"""
    }

    val programmeTitle = "Как устроен фестиваль анимации у моря и какие фильмы покажут в его основной программе"

    private fun festivalFeed(cover: String, category: String?): String {
        val programme = """{"id":8,"title":"$programmeTitle","category":{"title":"Статьи"},
            "created_at":1764979200,"user":{"id":18,"nickname":"Александра"},
            "content_preview":"Собрали расписание показов, встреч с художниками и экскурсий по местам, которые вдохновили авторов прибрежных историй."}"""
        if (category != null) return if (category == "articles") "[$programme]" else "[]"
        return """[
            {"id":7,"title":"Открытие фестиваля","user":{"id":7,"nickname":"Мика"},
                "category":{"title":"Новости аниме"},"created_at":1765065600,"preview_image":"$cover",
                "content_preview":"Премьеру нового фильма представит режиссёр. После показа зрители смогут задать вопросы."},
            $programme,
            {"id":9,"title":"Разговор с художником «Лунной регаты»","user":{"id":54,"nickname":"Кирилл"},
                "category":{"title":"Интервью"},"created_at":1764892800,
                "content_preview":"Зачем команде понадобились акварель, старая карта залива и несколько сотен фотографий маяка?"}
        ]"""
    }

    private fun json(name: String): String = value(name)?.toString() ?: when (name) {
        "title" -> "\"Ночной выпуск: Тихий город готовится к премьере\""
        "text" -> "\"<h2>Свет на набережной</h2><p>Создатели «Тихого города» показали новый тизер и подтвердили дату премьеры.</p><p><b>Юки</b> собрала детали о музыке, героях и встрече со зрителями.</p>\""
        else -> error("Unknown post field: $name")
    }

    private fun value(name: String): JsonElement? = patchPayload()[name] ?: createdPayload()[name]

    private fun categoryId(): Int = value("category")?.jsonPrimitive?.int ?: 1

    private fun categoryUri(): String = when (categoryId()) {
        1 -> "anime_news"
        3 -> "articles"
        4 -> "interview"
        else -> error("Unexpected post category")
    }

    private fun categoryTitle(): String = when (categoryId()) {
        1 -> "Новости аниме"
        3 -> "Статьи"
        4 -> "Интервью"
        else -> error("Unexpected post category")
    }

    private fun animeIds(): List<Long> = value("anime_ids")?.jsonArray?.map { it.jsonPrimitive.long } ?: listOf(3)

    private fun preview(): String = json("text").removeSurrounding("\"")
        .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    private fun createdPayload(): JsonObject = created?.let(::payload) ?: JsonObject(emptyMap())

    private fun patchPayload(): JsonObject = patch?.let(::payload) ?: JsonObject(emptyMap())

    private fun payload(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun Request.bodyText(): String = Buffer().also { checkNotNull(body).writeTo(it) }.readUtf8()
}
