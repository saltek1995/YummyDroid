package me.yummydroid.app.ui

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

internal class DesktopRenderCatalog {
    val artwork = DesktopAuditArtwork()
    val collections = DesktopCollectionFixture()
    var historyGets = 0
        private set
    var randomRequests = 0
        private set
    private var feedRequests = 0
    var sameDayBroadcasts = false
    var beforeLists: () -> Unit = {}
    var populatedInbox = false
    var longReview = false
    val reviews = DesktopReviewFixture()
    val posts = DesktopPostFixture()

    private data class Entry(
        val title: String, val year: Int, val type: String, val score: Double?, val views: Long, val status: String = "Вышел",
    )

    private val entries = listOf(
        Entry("Ветер над заливом", 2025, "Сериал", 8.7, 152_300),
        Entry("Далёкий маяк", 2024, "Сериал", 7.9, 86_100),
        Entry("Тихий город", 2026, "ТВ", 8.1, 27_800, "Выходит"),
        Entry("Облака над морем", 2023, "Мини-сериал", 9.2, 1_426_000),
        Entry("Последняя станция", 2024, "Фильм", 8.4, 321_500),
        Entry("Письма из лета", 2022, "Сериал", 7.6, 43_200),
        Entry("Лунная регата", 2026, "ТВ", 8.3, 17_200, "Выходит"),
        Entry("Остров туманов и его последний смотритель", 2025, "Спецвыпуск", 7.8, 63_000),
        Entry("Неоновые огни", 2021, "Сериал", 8.9, 751_900),
        Entry("Выше звёзд", 2027, "ТВ", null, 2_304, "Анонс"),
        Entry("Поезд на север", 2023, "Фильм", 8.5, 328_400),
        Entry("Сад воспоминаний", 2024, "Сериал", 8.6, 219_000),
        Entry("Остров на рассвете", 2025, "Фильм", 7.5, 17_200),
        Entry("Шаги по снегу", 2022, "ТВ", 7.3, 69_900),
        Entry("На обратной стороне неба зажигаются огни", 2026, "Сериал", 8.4, 387_400, "Выходит"),
        Entry("Время прилива", 2021, "Мини-сериал", 8.2, 216_300),
        Entry("Завтра будет дождь", 2025, "Фильм", 8.8, 2_308_000),
        Entry("Бумажный корабль", 2018, "Сериал", 7.9, 45_300),
        Entry("За горизонтом", 2027, "ТВ", null, 978, "Анонс"),
        Entry("На краю земли", 2026, "ТВ", 7.8, 64_500, "Выходит"),
        Entry("Стеклянное море", 2020, "Сериал", 8.2, 117_600),
        Entry("Ключ от лета", 2021, "Спецвыпуск", 7.5, 45_900),
        Entry("Старый трамвай", 2025, "Фильм", 7.7, 82_100),
        Entry("Цветы у дороги", 2026, "ТВ", 9.1, 946_200),
    )
    val titles = entries.map { it.title }
    val denseTitleId = entries.size + 1L
    val longTitleId = denseTitleId + 1

    fun offlineCatalog(
        downloadable: Boolean = false,
        library: Boolean = false,
        mirroredVoices: Boolean = false,
        catalogLanguage: (String?) -> Unit = {},
        beforeCatalog: () -> Unit = {},
    ): DesktopCatalog {
        val responses = Responses(downloadable, library, mirroredVoices, catalogLanguage, beforeCatalog)
        return DesktopCatalog(offlineCommunityApi(responses::reply))
    }

    private inner class Responses(
        private val downloadable: Boolean,
        private val library: Boolean,
        private val mirroredVoices: Boolean,
        private val catalogLanguage: (String?) -> Unit,
        private val beforeCatalog: () -> Unit,
    ) {
        private val rows = entries.mapIndexed { index, item ->
            val count = if (item.type in listOf("Фильм", "Спецвыпуск")) 1 else 12
            val aired = when (item.status) {
                "Анонс" -> 0
                "Выходит" -> 5
                else -> count
            }
            """{"anime_id":${index + 1},"title":"${item.title}","year":${item.year},
                "poster":{"fullsize":"${artwork.url(index + 1)}"},
                "type":{"name":"${item.type}"},"anime_status":{"title":"${item.status}"},
                "rating":${item.score},"views":${item.views},"episodes":{"aired":$aired,"count":$count}}"""
        }
        private val stills = (1..6).map { """{"sizes":{"full":"${artwork.url(it, wide = true)}"}}""" }

        fun reply(request: Request): String = catalogResponse(request)
            ?: communityResponse(request)
            ?: profileResponse(request)
            ?: throw AssertionError("Unexpected request: ${request.url.encodedPath}")

        private fun catalogResponse(request: Request): String? = when (request.url.encodedPath) {
            "/anime" -> search(request)
            "/video/watch-history" -> {
                assertEquals("GET", request.method)
                historyGets++
                "[]"
            }
            "/anime/1/recommendations", "/anime/2/recommendations", "/anime/3/recommendations",
            "/anime/5/recommendations", "/anime/$denseTitleId/recommendations",
            "/anime/$longTitleId/recommendations" -> rows.joinToString(prefix = "[", postfix = "]")
            "/feed" -> {
                val second = if (++feedRequests == 1) rows[2] else rows[3]
                """{"recommends":[${rows[1]},$second]}"""
            }
            "/anime/schedule" -> schedule()
            "/anime/1/list", "/anime/2/list", "/anime/3/list", "/anime/$denseTitleId/list", "/anime/$longTitleId/list" -> """{"list":1}"""
            "/anime/$denseTitleId" -> denseTitleDetails(stills, videos(12))
            "/anime/$longTitleId" -> """{"anime_id":$longTitleId,"title":"За горизонтом",
                "episodes":{"aired":1181,"count":1181},"videos":[${videos(1181).joinToString()}]}"""
            "/anime/1", "/anime/2", "/anime/3", "/anime/5" -> {
                val index = request.url.pathSegments.last().toInt() - 1
                val screenshots = (listOf(stills[index]) + stills).distinct()
                """${rows[index].replace("Выходит", "Онгоинг").dropLast(1)},
                    "description":"После долгой разлуки друзья возвращаются в приморский город.",
                    "genres":[{"id":1,"title":"Приключения"},{"id":2,"title":"Фэнтези"}],
                    "random_screenshots":[${screenshots.joinToString()}],
                    "videos":[${videos(when (index) { 2 -> 5; 4 -> 1; else -> 12 }).joinToString()}]}"""
            }
            else -> null
        }

        private fun search(request: Request): String {
            catalogLanguage(request.header("Lang"))
            beforeCatalog()
            val query = request.url.queryParameter("q").orEmpty()
            return if (request.url.queryParameter("sort") == "random") {
                assertEquals("1", request.url.queryParameter("limit"))
                if (++randomRequests == 1) "[]" else "[${rows.first()}]"
            } else if (library && request.url.queryParameter("ids") != null) {
                request.url.queryParameterValues("ids").joinToString(prefix = "[", postfix = "]") {
                    rows[it!!.toInt() - 1]
                }
            } else rows.filterIndexed { index, _ -> titles[index].contains(query, ignoreCase = true) }
                .joinToString(prefix = "[", postfix = "]")
        }

        private fun videos(aired: Int) = listOf("Ветер", "Волна").flatMapIndexed { index, voice ->
            val players = if (mirroredVoices) listOf("Плеер Kodik", "Плеер Aksor") else listOf("Студия")
            players.flatMapIndexed { playerIndex, player ->
                (1..aired).map { episode ->
                    val id = playerIndex * 10000 + (index + 1) * maxOf(100, aired) + episode
                    """{"video_id":$id,"number":"$episode","duration":1440,"views":${(5200 - episode * 112).coerceAtLeast(0)},
                        "iframe_url":"https://media.invalid/$id${if (downloadable) ".m3u8" else ""}","data":{"player":"$player","dubbing":"$voice"}}"""
                }
            }
        }

        private fun profileResponse(request: Request): String? = when (request.url.encodedPath) {
            "/profile/notifications" -> if (populatedInbox) """[
                {"id":8,"date":1798500000,"type":"anime_episode","title_html":"Тихий город","text_html":"Вышла новая серия"},
                {"id":7,"date":1798400000,"viewed":true,"title_html":"Сад воспоминаний","text_html":"Доступна третья серия"}
            ]""" else "[]"
            "/users/42/friends/friends" -> """[{"id":7,"nickname":"Мика"},{"id":8,"nickname":"Рен"}]"""
            "/users/42/friends/requests" -> """[{"id":9,"nickname":"Алиса"}]"""
            "/profile" -> if (request.header("Authorization") == "Bearer offline-session-71") {
                """{"id":71,"nickname":"Рен","notifications":{"count":0}}"""
            } else """{"id":42,"nickname":"Юки","notifications":{"count":${if (populatedInbox) 1 else 0}}}"""
            "/dialogs" -> """{"dialogs":[{"user_id":7,"nickname":"Мика","banned":false,"text":"Как тебе финал?"}]}"""
            "/dialogs/7/messages" -> """[{"id":11,"from_id":7,"text":"Как тебе финал?","read":true}]"""
            "/users/id7" -> """{"id":7,"nickname":"Мика","about":"Люблю старую анимацию и истории о космосе."}"""
            "/users/42/friends/7" -> """{"status":"friends"}"""
            "/users/42/lists" -> {
                beforeLists()
                if (library) """[
                {"anime_id":1,"user":{"list":{"list":{"id":0}}}},
                {"anime_id":2,"user":{"list":{"list":{"id":1},"is_fav":true}}},
                {"anime_id":3,"user":{"list":{"list":{"id":2}}}},
                {"anime_id":4,"user":{"list":{"list":{"id":3}}}},
                {"anime_id":5,"user":{"list":{"list":{"id":5}}}}
            ]""" else """[{"anime_id":2,"user":{"list":{"is_fav":true}}}]"""
            }
            "/users/42/lists/6" -> """[{"anime_id":2,"title":"Только подписка","subs":[
                {"subscription_id":11,"player":"Kodik","dubbing":"Studio"}]}]"""
            else -> null
        }

        private fun communityResponse(request: Request): String? = when (request.url.encodedPath) {
            "/comments/anime/1", "/comments/anime/2", "/comments/anime/5",
            "/comments/anime/$denseTitleId", "/comments/anime/$longTitleId" -> """{"comments":[]}"""
            "/comments/anime/3" -> """{"comments":[{"id":91,"user_id":7,"name":"Мика","children_count":1,
                "text":"Особенно понравился эпизод у пристани.","created_at":1735689600}]}"""
            "/comments/91/children" -> """{"comments":[{"id":92,"user_id":8,"name":"Рен",
                "text":"[spoiler]Последний паром вернётся в город.[/spoiler]","created_at":1735693200}]}"""
            "/posts", "/posts/7", "/posts/7/vote", "/posts/8", "/posts/61", "/posts/categories" -> posts.response(request)
            "/bloggers/videos/9/vote" -> throw java.io.IOException("Test connection unavailable")
            "/users/id42", "/users/42/reviews", "/reviews", "/reviews/21",
            "/comments/post/7", "/comments/review/7" -> reviews.response(request)
            "/anime/3/reviews" -> if (reviews.enabled) reviews.response(request) else """{"reviews":[{"review_id":7,"anime_id":3,"type":"approved",
                "author":{"id":12,"nickname":"Лена"},"rating":{"average":8.5},"text_preview":"История маленького города"}]}"""
            "/reviews/7" -> review(request)
            "/reviews/7/vote" -> {
                assertEquals("DELETE", request.method)
                assertEquals("Bearer offline-session", request.header("Authorization"))
                """{"likes":3,"dislikes":2,"success":true}"""
            }
            "/bloggers" -> """{"bloggers":[
                {"id":7,"nickname":"Мария","about":"Обзоры аниме","subscriptions":31,"videos_count":3,"is_subscribed":true},
                {"id":8,"nickname":"Орбита","avatars":{"small":"${artwork.url(4)}"},"subscriptions":2,"videos_count":10}
            ]}"""
            "/bloggers/videos", "/anime/3/bloggervideos" -> if (request.url.queryParameter("blogger_id") == "8") {
                """[{"id":10,"title":"Первый взгляд","creator":{"nickname":"Орбита"},
                    "previews":{"full":"${artwork.url(3, wide = true)}"},"views":42}]"""
            } else """[{"id":9,"title":"Первый взгляд","creator":{"nickname":"Мария"},"iframe_url":"//www.youtube.com/embed/abcdefghijk","likes":{"likes":11,"dislikes":2,"vote":1},"views":42}]"""
            "/collection", "/collection/7", "/collection/8", "/collection/9" -> collections.response(request, rows)
            else -> null
        }
    }

    private fun schedule(): String {
        val today = java.time.LocalDate.now()
        val firstDay = if (sameDayBroadcasts) today else today.plusDays(1)
        val previous = today.atTime(9, 15).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
        return (1..7).joinToString(prefix = "[", postfix = "]") { id ->
            val time = firstDay.plusDays(if (id > 3) 1 else 0)
                .atTime(12 + id, 30).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
            """{"anime_id":$id,"title":"${titles[id - 1]}","poster":{"fullsize":"${artwork.url(id)}"},
                "episodes":{"aired":$id,"count":12,"prev_date":$previous,"next_date":$time}}"""
        }
    }

    private fun review(request: Request): String = if (longReview) {
        assertNull(request.header("Authorization"))
        val middle = (1..18).joinToString("") {
            "<p>Кадр $it. Каждый раз, когда герои идут к пристани, улица выглядит иначе. По свету в окнах можно догадаться, сколько времени прошло между сценами.</p>"
        }
        """{"review_id":7,"anime_id":3,"type":"approved","text_html":"<h2>Впечатления от фильма</h2>$middle<h3>Последний кадр</h3>",
            "likes":{"likes":4,"dislikes":2}}"""
    } else """{"review_id":7,"anime_id":3,"type":"approved","author":{"id":12,"nickname":"Лена"},
        "text_html":"<p>В первой серии набережная пуста. К финалу уже знаешь по имени каждого, кто выходит сюда встречать паром.</p>",
        "likes":{"likes":4,"dislikes":2,"vote":1}}"""

    private fun denseTitleDetails(stills: List<String>, videos: List<String>): String {
        val genres = listOf(
            "Научная фантастика", "Морские приключения", "Историческая драма", "Магический реализм",
            "Психологический триллер", "Повседневность", "Путешествия во времени", "Детектив",
            "Семейная комедия", "Сверхъестественное",
        ).mapIndexed { index, title -> """{"id":${index + 1},"title":"$title"}""" }
        val description = (listOf(
            "В старом атласе Мика находит карту с незнакомым островом. Все пути к нему обрываются у мыса.",
            "На рассвете друзья берут лодку и идут вдоль берега. Сквозь густой туман до них доносится звон колокола.",
            "На острове их ждёт пустой маяк. Последняя запись в дневнике смотрителя сделана завтрашним числом.",
        ) + (1..15).map { day ->
            "День $day. В блокноте осталась схема маяка. Мика находит на полях пометку о глубине пролива. " +
                "За окном уже светает, и друзья решают обойти остров по отмели до прилива."
        }).joinToString("\\n\\n")
        val title = "Как мы отправились на поиски затерянного острова, едва не потеряли лодку в тумане " +
            "и нашли дневник последнего смотрителя заброшенного маяка на краю Северного моря"
        return """{"anime_id":$denseTitleId,"year":2025,"type":{"name":"Сериал"},"anime_status":{"title":"Вышел"},
            "title":"$title",
            "other_titles":["Письма с острова, которого нет на карте, или Невероятное путешествие двух друзей за край знакомого мира",
                "Дневник смотрителя","За северным проливом","Забытый маяк"],
            "poster":{"fullsize":"${artwork.url(1)}"},"rating":8.7,"views":152300,
            "description":"$description",
            "genres":[${genres.joinToString()}],
            "studios":[{"id":1,"title":"Мастерская рисованной анимации «Огни Северного архипелага»"}],
            "creators":[{"id":2,"title":"Александра Константиновна Рождественская-Ветлугина"}],
            "episodes":{"aired":12,"count":12},"random_screenshots":[${stills.joinToString()}],
            "videos":[${videos.joinToString()}]}"""
    }
}
