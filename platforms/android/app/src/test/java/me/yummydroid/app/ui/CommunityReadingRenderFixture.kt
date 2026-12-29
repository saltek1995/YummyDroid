package me.yummydroid.app.ui

/** Synthetic responses for the public reading dialogs. AuditTheme supplies every image locally. */
internal object CommunityReadingRenderFixture {
    const val NEWS = "«Поезд на север» вернётся в кино с новой короткометражкой"
    const val REVIEW = "Поезд на север. Последняя станция у моря"
    const val RAILWAY = "https://static.yani.tv/images/fixture-railway.jpg"
    const val LIGHTHOUSE = "https://static.yani.tv/images/fixture-lighthouse.jpg"
    const val SAILBOAT = "https://static.yani.tv/images/fixture-sailboat.jpg"
    const val LIKES = 128437
    const val DISLIKES = 16205

    fun response(path: String) = when (path) {
        "/posts" -> """[
            {"id":71,"title":"$NEWS","created_at":1798203600,"category":{"title":"Новости аниме"},
             "user":{"id":17,"nickname":"Вероника Снежная"},"preview_image":"$RAILWAY",
             "content_preview":"Перед фильмом покажут девятиминутную историю о ночной смене на приморском вокзале. Сеансы начнутся в январе."},
            {"id":72,"title":"Как рисовали свет маяка для фильма «Другой берег»","created_at":1798106400,
             "category":{"title":"Интервью"},"user":{"id":21,"nickname":"Михаил Островский"},"preview_image":"$LIGHTHOUSE",
             "content_preview":"Художница рассказала, почему для одной сцены команде пришлось провести неделю на острове."},
            {"id":73,"title":"Летняя регата открывает сезон","created_at":1798016400,
             "category":{"title":"Анонсы"},"user":{"id":13,"nickname":"Кира"},"preview_image":"$SAILBOAT",
             "content_preview":"В первом трейлере школьная команда поднимает паруса и выходит из бухты."},
            {"id":74,"title":"В архиве студии нашли эскизы старого города","created_at":1797915600,
             "category":{"title":"Статьи"},"user":{"id":17,"nickname":"Вероника Снежная"},
             "content_preview":"Рисунки с пометками режиссёра войдут в альбом к юбилею студии."}
        ]"""
        "/posts/71" -> """{
            "id":71,"title":"$NEWS","user":{"id":17,"nickname":"Вероника Снежная"},
            "animes":[{"anime_id":84,"title":"$REVIEW"}],"likes":{"likes":$LIKES,"dislikes":$DISLIKES},
            "content":"<p>Первые сеансы пройдут 14 января. Перед фильмом зрители увидят новую историю о ночном дежурном.</p><img src='$RAILWAY' alt='Вечерний поезд на мосту'><h2>Девять минут до рассвета</h2><p>Пока пассажиры спят, дежурный обходит пустые платформы. На дальней скамейке он замечает забытый чемодан.</p><p>Всю короткометражку нарисовали акварелью. Звуки поездов записали на той самой станции, с которой художники начинали работу над фильмом.</p>"
        }"""
        "/reviews" -> """[
            {"review_id":81,"anime_id":84,"anime":{"title":"$REVIEW"},"create_date":1798203600,
             "author":{"id":39,"nickname":"Александр Ветреный"},"rating":{"average":9},
             "text_preview":"Больше всего мне запомнилась пауза перед отправлением. Поезд уже тронулся, а мы всё ещё стоим на перроне."},
            {"review_id":82,"anime_id":85,"anime":{"title":"Другой берег"},"create_date":1798117200,
             "author":{"id":12,"nickname":"Яна"},"rating":{"average":7},
             "text_preview":"Лодка возвращается к маяку трижды. Каждый раз это один и тот же кадр, но к финалу я смотрела на него совсем иначе."},
            {"review_id":83,"anime_id":86,"anime":{"title":"Письма из лета"},"create_date":1798030800,
             "author":{"id":37,"nickname":"Коллекционер облаков"},"rating":{"average":8},
             "text_preview":"В десяти коротких сериях уместились целые каникулы и одна большая семейная тайна."},
            {"review_id":84,"anime_id":87,"anime":{"title":"Летняя регата"},"create_date":1797944400,
             "author":{"id":19,"nickname":"Марта"},"rating":{"average":6},
             "text_preview":"Гонки захватывают дух. Жаль, что за пределами бухты героям почти нечем заняться."}
        ]"""
        "/reviews/81" -> """{
            "review_id":81,"anime_id":84,"anime":{"title":"$REVIEW"},
            "author":{"id":39,"nickname":"Александр Ветреный"},"rating":{"average":9},
            "likes":{"likes":$LIKES,"dislikes":$DISLIKES},
            "text_html":"<p>Поезд уже тронулся, а мы всё ещё стоим на перроне. На скамейке дрожит забытая чашка чая.</p><h2>Когда стихает музыка</h2><p>Режиссёр оставляет нас наедине со стуком колёс. За окном мелькают сосны, и вдруг между ними открывается море.</p><img src='$LIGHTHOUSE' alt='Маяк на закате'><p>К концу фильма я знал каждый поворот этой дороги. И всё же, когда на горизонте снова появился маяк, мне отчаянно захотелось проехать ещё одну остановку.</p>"
        }"""
        else -> error("Unexpected reading request: $path")
    }
}
