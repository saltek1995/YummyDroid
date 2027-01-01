package me.yummydroid.app.data

import java.text.Collator
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun AnimeDto.toAnime(): Anime {
    return Anime(
        id = animeId,
        title = title,
        description = description,
        posterUrl = poster.bestPosterUrl(),
        animeUrl = animeUrl,
        year = year.takeIf { it > 0 },
        rating = rating.ratingValue(),
        userRating = user?.personalRating,
        views = views,
        status = animeStatus?.title.orEmpty(),
        type = type?.name ?: type?.title ?: type?.shortname.orEmpty(),
        genres = genres.mapNotNull { it.title.takeIf(String::isNotBlank) },
        blockedIn = blockedIn.filter { it.isNotBlank() },
        episodeAired = episodes?.aired ?: 0,
        episodeCount = episodes?.count ?: 0,
    )
}
internal fun AnimeDto.toDetails(locale: Locale): AnimeDetails {
    val screenshotFallbacks = mutableMapOf<String, String>()
    val screenshots = (
        randomScreenshots.asSequence().mapNotNull { screenshot ->
            screenshot.sizes?.let { sizes ->
                val full = sizes.full.imageUrlOrNull()
                val small = sizes.small.imageUrlOrNull()
                if (full != null && small != null && full != small) screenshotFallbacks.putIfAbsent(full, small)
                full ?: small
            }
        } +
            videos.asSequence().mapNotNull { video ->
                listOf(video.screenshot, video.image, video.poster, video.preview)
                    .firstNotNullOfOrNull { it.imageUrlOrNull() }
            }
        ).distinct().take(24).toList()
    val genreTags = genres.mapNotNull { it.toFilterOption() }

    return AnimeDetails(
        id = animeId,
        title = title,
        otherTitles = otherTitles,
        description = description,
        posterUrl = poster.bestPosterUrl(),
        backdropUrl = null,
        year = year.takeIf { it > 0 },
        rating = rating.ratingValue(),
        userRating = user?.personalRating,
        views = views,
        status = animeStatus?.title.orEmpty(),
        type = type?.name ?: type?.title ?: type?.shortname.orEmpty(),
        minAge = minAge?.title.orEmpty(),
        genreTags = genreTags,
        genres = genreTags.map { it.title },
        episodeSummary = "",
        episodeAired = episodes?.aired ?: 0,
        episodeCount = episodes?.count ?: 0,
        nextEpisodeText = episodes.nextEpisodeText(),
        nextEpisodeAtSeconds = episodes?.nextDate ?: 0L,
        durationSeconds = duration,
        ratingDetails = rating.ratingDetails(),
        studios = studios.mapNotNull { it.toFilterOption() }.sortedByFilterTitle(locale),
        creators = creators.mapNotNull { it.toFilterOption() }.sortedByFilterTitle(locale),
        original = original,
        commentsCount = commentsCount,
        listsCount = listsCount,
        translations = translates.mapNotNull { it.title.takeIf(String::isNotBlank) },
        relatedAnime = viewingOrder.toRelatedAnime(animeId),
        screenshots = screenshots,
        screenshotFallbacks = screenshotFallbacks,
        blockedIn = blockedIn.filter { it.isNotBlank() },
        myAnimeListId = ((remoteIds as? JsonObject)?.get("myanimelist_id") as? JsonPrimitive)
            ?.contentOrNull?.takeIf { id -> id.all { it in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0L },
    )
}

internal fun AnimeDto.toVideoVariants(): List<VideoVariant> {
    return videos
        .map { it.toVideoVariant(animeId) }
        .sortedForUi()
}

private fun GenreDto.toFilterOption(): FilterOption? {
    val title = title.takeIf { it.isNotBlank() } ?: return null
    val value = alias.takeIf { it.isNotBlank() }
        ?: id.takeIf { it > 0 }?.toString()
        ?: url.substringAfterLast('/').takeIf { it.isNotBlank() }
        ?: return null
    return FilterOption(title = title, value = value)
}

private fun CatalogLinkDto.toFilterOption(): FilterOption? {
    val title = title.takeIf { it.isNotBlank() } ?: return null
    val value = id.takeIf { it > 0 }?.toString()
        ?: url.substringAfterLast('/').takeIf { it.isNotBlank() }
        ?: return null
    return FilterOption(title = title, value = value)
}

private fun List<ViewingOrderDto>.toRelatedAnime(currentAnimeId: Long): List<RelatedAnime> {
    return sortedWith(
        compareBy<ViewingOrderDto> { it.data?.index ?: Int.MAX_VALUE }
            .thenBy { it.year.takeIf { year -> year > 0 } ?: Int.MAX_VALUE }
            .thenBy { it.animeId },
    )
        .filter { it.animeId > 0 && it.title.isNotBlank() }
        .distinctBy { it.animeId }
        .map { item ->
            RelatedAnime(
                id = item.animeId,
                title = item.title,
                posterUrl = item.poster.bestPosterUrl(),
                year = item.year.takeIf { it > 0 },
                rating = item.rating.ratingValue(),
                type = item.type?.name ?: item.type?.title ?: item.type?.shortname.orEmpty(),
                status = item.animeStatus?.title.orEmpty(),
                relation = item.data?.text.orEmpty(),
                isCurrent = item.animeId == currentAnimeId,
            )
        }
}

internal fun JsonElement?.ratingValue(): Double? {
    if (this == null) return null
    val average = runCatching {
        jsonObject["average"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
    }.getOrNull()
    val direct = runCatching {
        jsonPrimitive.contentOrNull?.toDoubleOrNull()
    }.getOrNull()
    return (average ?: direct)?.takeIf { it > 0.0 }
}

private fun JsonElement?.ratingDetails(): RatingDetails {
    if (this == null) return RatingDetails()
    val root = runCatching { jsonObject }.getOrNull() ?: return RatingDetails(average = ratingValue())
    fun doubleValue(name: String): Double? =
        root[name]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.takeIf { it > 0.0 }
    fun longValue(name: String): Long =
        root[name]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.takeIf { it > 0L } ?: 0L

    return RatingDetails(
        average = doubleValue("average"),
        counters = longValue("counters"),
        kinopoisk = doubleValue("kp_rating"),
        shikimori = doubleValue("shikimori_rating"),
        myAnimeList = doubleValue("myanimelist_rating"),
        worldArt = doubleValue("worldart_rating"),
        aniDub = doubleValue("anidub_rating"),
    )
}

private fun EpisodesDto?.nextEpisodeText(): String {
    val nextDate = this?.nextDate?.takeIf { it > 0L } ?: return ""
    val deltaSeconds = nextDate - System.currentTimeMillis() / 1000L
    if (deltaSeconds <= 0L) return ""
    val days = deltaSeconds / 86_400L
    val hours = (deltaSeconds % 86_400L) / 3_600L
    return when {
        days > 0 && hours > 0 -> "${days}d ${hours}h"
        days > 0 -> "${days}d"
        hours > 0 -> "${hours}h"
        else -> "less than 1h"
    }
}

private fun VideoDto.toVideoVariant(animeId: Long): VideoVariant {
    return VideoVariant(
        id = videoId,
        animeId = animeId,
        player = data.player.ifBlank { "Player" },
        dubbing = data.dubbing.ifBlank { "Voice" },
        playerId = data.playerId,
        episode = number,
        url = iframeUrl.normalizeUrl(),
        index = index,
        durationSeconds = duration,
        views = views,
        skipSegments = skips.toVideoSkipSegments(),
        previewUrl = listOf(preview, poster, image, screenshot)
            .firstOrNull { it.isNotBlank() }
            ?.normalizeUrl()
            .orEmpty(),
        subscribed = subscribed,
    )
}

private fun VideoSkipsDto?.toVideoSkipSegments(): List<VideoSkipSegment> {
    return listOfNotNull(
        this?.opening.toVideoSkipSegment(VideoSkipKind.Opening),
        this?.ending.toVideoSkipSegment(VideoSkipKind.Ending),
    ).sortedBy { it.startMs }
}

internal fun JsonElement?.toVideoSkipSegment(kind: VideoSkipKind): VideoSkipSegment? {
    val element = this ?: return null
    val startAndEndSeconds = when (element) {
        is JsonObject -> {
            val start = element["time"].positiveOrZeroLong() ?: return null
            val length = element["length"].positiveLong() ?: return null
            start to start + length
        }
        is JsonArray -> {
            val start = element.getOrNull(0).positiveOrZeroLong() ?: return null
            val end = element.getOrNull(1).positiveLong() ?: return null
            start to end
        }
        else -> return null
    }
    val (startSeconds, endSeconds) = startAndEndSeconds
    if (endSeconds <= startSeconds) return null
    return VideoSkipSegment(
        kind = kind,
        startMs = startSeconds * 1_000L,
        endMs = endSeconds * 1_000L,
    )
}

private fun JsonElement?.positiveOrZeroLong(): Long? {
    return this?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.takeIf { it >= 0L }
}

private fun JsonElement?.positiveLong(): Long? {
    return this?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.takeIf { it > 0L }
}

internal fun ProfileDto.toUserProfile(): UserProfile {
    return UserProfile(
        id = id,
        nickname = nickname,
        avatarUrl = listOf(avatars?.full, avatars?.big, avatars?.small)
            .firstOrNull { !it.isNullOrBlank() }
            .normalizeUrl(),
        about = about,
        banned = banned,
        roles = roles,
        unreadNotifications = notifications?.count ?: 0,
        unreadMessages = messages?.unreadCount ?: 0,
    )
}

internal fun UserAnimeMarkDto.toUserAnimeMark(): UserAnimeMark {
    return UserAnimeMark(
        list = UserAnimeListMark.fromId(list),
        isFavorite = isFavorite,
    )
}

internal fun WatchHistoryDto.toPlaybackProgress(): PlaybackProgress? {
    if (animeId <= 0L || date <= 0L) return null
    return PlaybackProgress(
        animeId = animeId,
        videoId = videoId.coerceAtLeast(0L),
        animeTitle = title.trim(),
        posterUrl = poster.bestPosterUrl(),
        groupKey = "",
        episode = episodeTitle.trim(),
        positionMs = endTime.coerceAtLeast(0L) * 1000L,
        durationMs = duration.coerceAtLeast(0L) * 1000L,
        updatedAtMs = date * 1000L,
    )
}

internal fun ScheduleAnimeDto.toScheduleAnime(): ScheduleAnime? {
    if (animeId <= 0L || title.isBlank()) return null
    val episodeInfo = episodes
    return ScheduleAnime(
        anime = Anime(
            id = animeId,
            title = title,
            description = description,
            posterUrl = poster.bestPosterUrl(),
            animeUrl = animeUrl,
            year = null,
            rating = null,
            views = 0,
            status = "",
            type = "",
            genres = emptyList(),
            blockedIn = emptyList(),
            episodeAired = episodeInfo?.aired ?: 0,
            episodeCount = episodeInfo?.count ?: 0,
        ),
        airedEpisodes = episodeInfo?.aired?.takeIf { it >= 0 },
        totalEpisodes = episodeInfo?.count ?: 0,
        previousEpisodeAtSeconds = episodeInfo?.previousDate ?: 0L,
        nextEpisodeAtSeconds = episodeInfo?.nextDate ?: 0L,
    )
}

internal fun CollectionDto.toAnimeCollectionSummary(): AnimeCollectionSummary {
    val animeItems = animes.orEmpty().map { it.toAnime() }
    return AnimeCollectionSummary(
        id = id,
        title = title,
        description = description.cleanApiText(),
        ownerId = owner?.id ?: 0L,
        ownerName = owner?.nickname?.takeIf(String::isNotBlank)
            ?: owner?.login.orEmpty(),
        posterUrl = poster.bestPosterUrl()
            .ifBlank { posterPreviews.firstOrNull().bestPosterUrl() }
            .ifBlank { animeItems.firstOrNull()?.posterUrl.orEmpty() },
        // List responses can contain an empty animes array even for nonempty collections.
        animeCount = count?.takeIf { it >= animeItems.size }
            ?: animeItems.size.takeIf { entriesComplete && it > 0 },
        views = views,
        likes = likes?.likes?.takeIf { it >= 0L },
        dislikes = likes?.dislikes?.takeIf { it >= 0L },
        createdAtSeconds = createDate.takeIf { it > 0L } ?: createdAt.takeIf { it > 0L } ?: dateCreate,
        animes = animeItems,
        isPublic = isPublic,
    )
}

private val spoilerTag = Regex("""\[(?:спойлер|spoiler)(?:=[^\]]*)?\]""", RegexOption.IGNORE_CASE)

internal fun CommentDto.toAnimeComment(): AnimeComment {
    val commentUser = user
    val avatar = commentUser?.avatars ?: avatars
    val raw = if (deletedAt > 0) "" else listOf(text, comment, body).firstNonBlank()
    return AnimeComment(
        id = id,
        userId = userId.takeIf { it > 0L } ?: commentUser?.id ?: 0L,
        userName = listOf(
            commentUser?.nickname,
            commentUser?.name,
            commentUser?.userName,
            commentUser?.login,
            commentUser?.username,
            name,
            userName,
            nickname,
            login,
            username,
            userNickname,
            userLogin,
            authorName,
            author,
        ).firstNonBlank().cleanApiText(),
        avatarUrl = listOf(avatar?.full, avatar?.big, avatar?.small)
            .firstOrNull { !it.isNullOrBlank() }.normalizeUrl(),
        text = raw.cleanApiText(),
        rawText = raw,
        vote = vote.coerceIn(-1, 1),
        deleted = deletedAt > 0,
        spoiler = spoilerTag.containsMatchIn(raw),
        createdAtSeconds = createdAt.takeIf { it > 0L } ?: time.takeIf { it > 0L } ?: date,
        likes = likes,
        dislikes = dislikes,
        childrenCount = childrenCount,
    )
}

internal fun JsonElement.toAnimeCommentOrNull(): AnimeComment? {
    val root = runCatching { jsonObject }.getOrNull() ?: return null
    val commentObject = root["comment"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root
    runCatching { YUMMY_ANIME_API_JSON.decodeFromJsonElement(CommentDto.serializer(), commentObject) }
        .getOrNull()?.toAnimeComment()?.takeIf { it.id > 0L || it.text.isNotBlank() }?.let { return it }
    val userObject = commentObject["user"]?.let { runCatching { it.jsonObject }.getOrNull() }
    val avatarObject = userObject?.get("avatars")?.let { runCatching { it.jsonObject }.getOrNull() }
        ?: commentObject["avatars"]?.let { runCatching { it.jsonObject }.getOrNull() }
    return AnimeComment(
        id = commentObject.longValue("id"),
        userId = commentObject.longValue("user_id").takeIf { it > 0L } ?: userObject.longValue("id"),
        userName = listOf(
            userObject.stringValue("nickname"),
            userObject.stringValue("name"),
            userObject.stringValue("user_name"),
            userObject.stringValue("login"),
            userObject.stringValue("username"),
            commentObject.stringValue("name"),
            commentObject.stringValue("user_name"),
            commentObject.stringValue("nickname"),
            commentObject.stringValue("login"),
            commentObject.stringValue("username"),
            commentObject.stringValue("user_nickname"),
            commentObject.stringValue("user_login"),
            commentObject.stringValue("author_name"),
            commentObject.stringValue("author"),
        ).firstNonBlank().cleanApiText(),
        avatarUrl = listOf(
            avatarObject.stringValue("full"),
            avatarObject.stringValue("big"),
            avatarObject.stringValue("small"),
        ).firstOrNull { it.isNotBlank() }.normalizeUrl(),
        text = listOf(
            commentObject.stringValue("text"),
            commentObject.stringValue("comment"),
            commentObject.stringValue("body"),
        ).firstOrNull { it.isNotBlank() }.orEmpty().cleanApiText(),
        createdAtSeconds = commentObject.longValue("created_at").takeIf { it > 0L }
            ?: commentObject.longValue("time").takeIf { it > 0L }
            ?: commentObject.longValue("date"),
        likes = commentObject.longValue("likes"),
        dislikes = commentObject.longValue("dislikes"),
        childrenCount = commentObject.intValue("children_count"),
    ).takeIf { it.id > 0L || it.text.isNotBlank() }
}

internal fun RatingBucketDto.toAnimeRatingBucket(): AnimeRatingBucket? {
    return AnimeRatingBucket(
        rating = rating.takeIf { it in 1..10 } ?: return null,
        count = count.coerceAtLeast(0L),
    )
}

internal fun SubscriptionDto.toVideoSubscriptions(): List<VideoSubscription> =
    (subs ?: listOfNotNull(sub)).mapNotNull { toVideoSubscription(it) }

private fun SubscriptionDto.toVideoSubscription(subscription: SubscriptionDataDto): VideoSubscription? {
    if (subscription.player.isBlank() && subscription.dubbing.isBlank() && subscription.playerId <= 0L) {
        return null
    }
    return VideoSubscription(
        animeId = animeId.takeIf { it > 0L } ?: return null,
        title = title,
        posterUrl = poster.bestPosterUrl(),
        player = subscription.player,
        dubbing = subscription.dubbing,
        playerId = subscription.playerId,
        subscriptionId = subscription.subscriptionId,
    )
}

internal fun NotificationDto.toSiteNotification(): SiteNotification? {
    val notificationId = id.takeIf { it > 0L } ?: return null
    return SiteNotification(
        id = notificationId,
        title = titleHtml.cleanApiText().ifBlank { "New episode" },
        text = textHtml.cleanApiText(),
        clickUrl = clickUri.normalizeUrl(),
        type = type,
        subType = subType,
        objectId = objectId,
        dateSeconds = date,
        viewed = viewed,
    )
}

internal fun CatalogDto.toFilterCatalog(locale: Locale): FilterCatalog {
    return FilterCatalog(
        genres = genres.genres
            .filter { it.href.isNotBlank() && it.title.isNotBlank() }
            .map { FilterOption(title = it.title, value = it.href) }
            .sortedByFilterTitle(locale),
        types = types
            .mapNotNull { entry ->
                val alias = entry.type.alias.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = entry.type.name.takeIf { it.isNotBlank() }
                    ?: entry.type.shortname.takeIf { it.isNotBlank() }
                    ?: alias
                FilterOption(title = title, value = alias)
            }
            .sortedByFilterTitle(locale),
        studios = (studios + data.flatMap { it.studios })
            .mapNotNull { it.toFilterOption() }
            .distinctBy { it.value }
            .sortedByFilterTitle(locale),
        creators = (creators + directors + data.flatMap { it.creators })
            .mapNotNull { it.toFilterOption() }
            .distinctBy { it.value }
            .sortedByFilterTitle(locale),
    )
}

internal fun List<FilterOption>.sortedByFilterTitle(locale: Locale): List<FilterOption> {
    val collator = Collator.getInstance(locale).apply {
        strength = Collator.PRIMARY
    }
    return sortedWith { first, second ->
        val titleCompare = collator.compare(first.title, second.title)
        if (titleCompare != 0) titleCompare else first.value.compareTo(second.value)
    }
}

private fun PosterDto?.bestPosterUrl(): String {
    if (this == null) return ""
    return listOf(fullsize, mega, huge, big, medium, small)
        .firstNotNullOfOrNull { it.imageUrlOrNull() }
        .orEmpty()
}

fun String?.normalizeUrl(): String {
    val value = this?.trim().orEmpty()
    return when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("/") -> "${DEFAULT_SITE_BASE_URL.trimEnd('/')}$value"
        else -> value
    }
}

internal fun String.cleanApiText(): String {
    return replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("""<[^>]+>"""), "")
        .replace(Regex("""\[(?:/?)[^\]]+]"""), "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .joinToString("\n")
        .trim()
}

private fun Iterable<String?>.firstNonBlank(): String {
    return firstOrNull { !it.isNullOrBlank() }.orEmpty()
}

private fun JsonObject?.stringValue(name: String): String {
    return this?.get(name)?.jsonPrimitive?.contentOrNull.orEmpty()
}

private fun JsonObject?.longValue(name: String): Long {
    return stringValue(name).toLongOrNull() ?: 0L
}

private fun JsonObject?.intValue(name: String): Int {
    return stringValue(name).toIntOrNull() ?: 0
}

internal fun Long.toWholeSeconds(): Int {
    return (coerceAtLeast(0L) / 1000L)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
}

private fun List<VideoVariant>.sortedForUi(): List<VideoVariant> {
    return sortedWith(
        compareBy<VideoVariant> { it.groupTitle }
            .thenBy { it.episodeOrderValue() ?: Double.MAX_VALUE }
            .thenBy { it.index.takeIf { index -> index > 0 } ?: Int.MAX_VALUE }
            .thenBy { it.id },
    )
}

internal fun BrowseFilters.toApiParams(): List<Pair<String, String>> {
    return buildList {
        add("sort" to sort.apiValue)
        add("sort_forward" to effectiveSortForward.toString())
        fromYear?.takeIf { it in 1900..2100 }?.let { add("from_year" to it.toString()) }
        toYear?.takeIf { it in 1900..2100 }?.let { add("to_year" to it.toString()) }
        minRating?.takeIf { it in 0.0..10.0 }?.let { add("min_rating" to it.toString()) }
        maxRating?.takeIf { it in 0.0..10.0 }?.let { add("max_rating" to it.toString()) }
        episodeFrom?.takeIf { it in 0..10000 }?.let { add("ep_from" to it.toString()) }
        episodeTo?.takeIf { it in 0..10000 }?.let { add("ep_to" to it.toString()) }
        statuses.forEach { add("status" to it) }
        genres.forEach { add("genres" to it) }
        excludedGenres.forEach { add("exclude_genres" to it) }
        seasons.forEach { add("season" to it) }
        types.forEach { add("types" to it) }
        studios.forEach { add("studio_ids" to it) }
        creators.forEach { add("director_ids" to it) }
        translates.forEach { add("translates" to it) }
        ageRatings.forEach { add("min_age" to it) }
    }
}

internal fun BrowseFilters.toAnimeQueryParams(
    query: String?,
    limit: Int,
    offset: Int,
    ids: Set<Long>,
): List<Pair<String, String>> {
    return buildList {
        addAll(toApiParams())
        if (query != null) add("q" to query)
        add("limit" to limit.toString())
        add("offset" to offset.coerceAtLeast(0).toString())
        ids.forEach { add("ids" to it.toString()) }
    }
}
