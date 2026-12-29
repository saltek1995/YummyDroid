package me.yummydroid.app.ui

import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals

internal class DesktopReviewFixture {
    @Volatile var enabled = false
    @Volatile var articleReads = 0
    @Volatile var failNextEdit = false
    @Volatile var edits = 0
    @Volatile var written = false
    @Volatile var deleted = false
    @Volatile var declined = false
    @Volatile var allowComments = true
    @Volatile var patch: String? = null
    @Volatile var created: String? = null
    @Volatile var paged = false
    val offsets = java.util.concurrent.CopyOnWriteArrayList<Int>()

    fun response(request: Request): String {
        val path = request.url.encodedPath
        fun requireSession() = assertEquals("Bearer offline-session", request.header("Authorization"))
        fun review(status: String) = """{"review_id":21,"anime_id":3,
            "anime":{"anime_id":3,"title":"Тихий город"},"author":{"id":42,"nickname":"Юки"},
            "type":"$status","rating":{"average":${if (patch == null) 0 else 9}},"commentable":$allowComments,
            "text_preview":"Тихий город раскрывается медленно. Каждый вечер здесь важнее громких событий.",
            "text_html":"<h2>Город после дождя</h2><p>Тихий город раскрывается медленно: <b>каждый вечер</b> здесь важнее громких событий.</p><p>Мне понравилось, как свет в окнах собирает отдельные истории в одну.</p>",
            "check_comment":"${if (declined) "<p>Пожалуйста, уточните финальный абзац перед публикацией.</p>" else ""}"}"""
        fun comments(kind: String) = """{"comments":[
            {"id":71,"user_id":17,"name":"Мика","text":"В $kind мне особенно запомнился разговор на набережной.","likes":4,"dislikes":0,"created_at":1735689600},
            {"id":72,"user_id":29,"name":"Рен","text":"Мне тоже понравился спокойный темп.","likes":2,"dislikes":1,"created_at":1735693200}
        ]}"""

        return when ("${request.method} $path") {
            "GET /anime/3/reviews" -> {
                requireSession()
                """{"reviews":[${if (written && !deleted) review(if (declined) "declined" else "waiting") else ""}],"can_add":${!written || deleted}}"""
            }
            "GET /reviews" -> {
                assertEquals(null, request.header("Authorization"))
                val offset = checkNotNull(request.url.queryParameter("offset")).toInt()
                offsets += offset
                if (paged && offset == 0) {
                    val count = checkNotNull(request.url.queryParameter("limit")).toInt()
                    return (1..count).joinToString(prefix = "[", postfix = "]") {
                        """{"review_id":${100 + it},"anime_id":3,"type":"approved","anime":{"title":"Фильм $it"},"text_preview":"История $it"}"""
                    }
                }
                val sorted = request.url.queryParameter("sort") == "top"
                val heading = if (sorted) "Свет в окнах" else "История маленького города"
                val more = if (paged) "" else """,
                    {"review_id":23,"anime_id":8,"type":"approved","anime":{"title":"Остров туманов и его последний смотритель"},
                        "author":{"id":16,"nickname":"Александр Полуночный"},"rating":{"average":9},"create_date":1764979200,
                        "text_preview":"Вместе со смотрителем маяка мы видим, как меняется остров. Сначала кажется, что здесь ничего не происходит, но к концу фильма каждая деталь обретает смысл."},
                    {"review_id":24,"anime_id":7,"type":"approved","anime":{"title":"Лунная регата"},
                        "author":{"id":14,"nickname":"Даша"},"rating":{"average":7},"create_date":1764892800,
                        "text_preview":"Сильнее всего запомнилась ночная гонка через пролив. Даже в полной тишине чувствуешь порывы ветра."}
                """
                """[{"review_id":7,"anime_id":3,"type":"approved","anime":{"title":"Тихий город"},
                    "author":{"id":12,"nickname":"Лена"},"rating":{"average":8.5},"create_date":1765065600,"text_preview":"$heading"},
                    {"review_id":21,"type":"waiting","anime_id":3,"text_preview":"Чужой черновик"}$more]"""
            }
            "POST /reviews" -> {
                requireSession()
                created = request.bodyText()
                written = true
                """{"review_id":21}"""
            }
            "GET /reviews/21" -> {
                requireSession()
                articleReads++
                check(!deleted)
                review(if (declined) "declined" else "waiting")
            }
            "PATCH /reviews/21" -> {
                requireSession()
                edits++
                if (failNextEdit) {
                    failNextEdit = false
                    throw java.io.IOException("Offline")
                }
                patch = request.bodyText()
                """{"review_id":21}"""
            }
            "DELETE /reviews/21" -> {
                requireSession()
                deleted = true
                "true"
            }
            "GET /users/42/reviews" -> {
                val requested = request.url.queryParameter("type")
                if (requested == "approved") assertEquals(null, request.header("Authorization")) else requireSession()
                val status = if (declined) "declined" else "waiting"
                if (written && !deleted && requested == status) "[${review(status)}]" else "[]"
            }
            "GET /users/id42" -> """{"id":42,"nickname":"Юки","about":"Пишу о тихих историях."}"""
            "GET /comments/post/7" -> {
                requireSession()
                comments("посте")
            }
            "GET /comments/review/7" -> {
                requireSession()
                comments("отзыве")
            }
            else -> throw AssertionError("Unexpected review request: ${request.method} $path")
        }
    }

    private fun Request.bodyText(): String = Buffer().also { checkNotNull(body).writeTo(it) }.readUtf8()
}
