package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import me.yummydroid.app.data.ReadingAnime
import me.yummydroid.app.data.ReadingArticle
import me.yummydroid.app.data.ReadingBlock
import me.yummydroid.app.data.ReadingSummary
import me.yummydroid.app.formatRating
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ReadingListEntry(
    entry: ReadingSummary,
    review: Boolean,
    title: String,
    date: String,
    status: String,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
) {
    DialogContentRow(modifier, onOpen) {
        val largeText = LocalDensity.current.fontScale > 1.3f
        if (entry.imageUrl.isNotBlank() && !largeText) {
            PosterImage(
                entry.imageUrl, null,
                modifier = if (review) Modifier.size(58.dp, 87.dp) else Modifier.size(76.dp, 76.dp),
                cornerRadius = YummyRadii.small,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
            if (entry.imageUrl.isNotBlank() && largeText) PosterImage(
                entry.imageUrl, null, modifier = Modifier.fillMaxWidth().height(100.dp), cornerRadius = YummyRadii.small,
            )
            val heading = title.ifBlank { entry.author }
            val category = if (review) status else entry.category
            if (category.isNotBlank() || review && entry.rating.validScore()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (review) ReadingScore(entry.rating)
                    if (category.isNotBlank()) ReadingCategory(category, Modifier.weight(1f))
                }
            }
            if (heading.isNotBlank()) Text(
                heading, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = if (largeText) 4 else 3, overflow = TextOverflow.Ellipsis,
            )
            if (entry.preview.isNotBlank() && entry.preview != heading) Text(
                entry.preview, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ReadingListByline(entry.author.takeUnless { it == heading }.orEmpty(), date)
        }
    }
}

@Composable
private fun ReadingListByline(author: String, date: String) {
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable fun Line(text: String, maxLines: Int = 2) {
        Text(text, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
    if (author.isBlank() || date.isBlank()) {
        val text = author.ifBlank { date }
        if (text.isNotBlank()) Line(text)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val inline = "$author  ·  $date"
        if (rememberTextMeasurer().measure(inline, style, softWrap = false).size.width <= constraints.maxWidth) {
            Line(inline, maxLines = 1)
        } else {
            Column {
                Line(author, maxLines = 1)
                Line(date)
            }
        }
    }
}

private fun Double?.validScore() = this != null && isFinite() && this in 0.0..10.0

@Composable
private fun ReadingScore(rating: Double?) {
    if (rating == null || !rating.validScore()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(Icons.Default.Star, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            formatRating(rating).removeSuffix(".0") + "/10", style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, maxLines = 1,
        )
    }
}

@Composable
private fun ReadingCategory(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

// Scope the title link to a single review. A news article can reference several different titles.
internal fun LazyListScope.readingArticleContent(
    entry: ReadingSummary,
    article: ReadingArticle,
    review: Boolean,
    title: String,
    date: String,
    status: String,
    emptyText: String,
    moderationLabel: String,
    onAuthor: ((Long) -> Unit)?,
    onAnime: ((Long) -> Unit)?,
    currentAnimeId: Long? = null,
) {
    val authorId = (article.authorId ?: entry.authorId)?.takeIf { it > 0 }
    val author = article.author.ifBlank { entry.author }.ifBlank { authorId?.let { "ID $it" }.orEmpty() }
    val animeId = if (review) entry.animeId ?: article.linkedAnime.singleOrNull()?.id else null
    val animeTitle = article.linkedAnime.firstOrNull { it.id == animeId }?.title.orEmpty()
    val heading = animeTitle.ifBlank { title }.ifBlank { author }
    val authorLink = if (onAuthor != null && authorId != null) ({ onAuthor(authorId) }) else null
    val animeLink = if (onAnime != null && animeId != null && animeId != currentAnimeId) ({ onAnime(animeId) }) else null
    val authorHeading = heading == author && author.isNotBlank()
    item(key = "byline", contentType = "header") {
        ReadingArticleHeader(
            heading, author.takeUnless { authorHeading }.orEmpty(), date,
            category = if (review) status else entry.category,
            rating = if (review) article.rating ?: entry.rating else null,
            titleLink = if (authorHeading) authorLink else animeLink,
            authorLink = authorLink,
        )
    }
    if (article.moderationNote.isNotBlank()) item(key = "moderation", contentType = "moderation") {
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, YummyRadii.mediumShape)
                .padding(YummySpacing.md),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            ReadingCategory(moderationLabel)
            Text(article.moderationNote, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val blocks = article.blocks.ifEmpty {
        article.text.ifBlank { entry.preview }.lineSequence().filter(String::isNotBlank)
            .map { ReadingBlock.Paragraph(it.trim()) }.toList()
    }
    val cover = entry.imageUrl.takeIf { url ->
        !review && url.isNotBlank() && blocks.none { it is ReadingBlock.Image && it.url == url }
    }
    if (cover != null) item(key = "cover", contentType = "illustration") { ReadingIllustration(cover, null) }
    if (blocks.isEmpty() && cover == null) item { Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    items(blocks, contentType = { it::class }) { block ->
        when (block) {
            is ReadingBlock.Heading -> Text(
                block.text, Modifier.fillMaxWidth().padding(top = YummySpacing.xs).semantics { heading() },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            )
            is ReadingBlock.Paragraph -> Text(
                block.text, Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyLarge, lineHeight = 1.5.em,
            )
            is ReadingBlock.Image -> ReadingIllustration(block.url, block.alt.takeIf { it.isNotBlank() })
        }
    }
    if (onAnime != null) {
        val links = article.linkedAnime.ifEmpty {
            listOfNotNull(entry.animeId?.takeIf { review }?.let { ReadingAnime(it, entry.title) })
        }.filter { it.id > 0 && it.id != currentAnimeId && (it.id != animeId || authorHeading) }.distinctBy { it.id }
        items(links, key = { "anime-${it.id}" }, contentType = { "link" }) { linked ->
            DialogContentRow(Modifier, { onAnime(linked.id) }) {
                Icon(Icons.Default.Movie, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    linked.title.ifBlank { "№${linked.id}" }, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                )
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ReadingIllustration(url: String, alt: String?) {
    Box(Modifier.fillMaxWidth().heightIn(max = 300.dp), contentAlignment = Alignment.Center) {
        ReadingImage(
            url, alt,
            Modifier.aspectRatio(16f / 9f).clip(YummyRadii.mediumShape).background(MaterialTheme.colorScheme.background),
        )
    }
}

@Composable
private fun ReadingArticleHeader(
    title: String, author: String, date: String, category: String, rating: Double?,
    titleLink: (() -> Unit)?, authorLink: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(
        Modifier.fillMaxWidth().padding(top = YummySpacing.xs),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (category.isNotBlank() || rating.validScore()) {
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                ReadingScore(rating)
                if (category.isNotBlank()) ReadingCategory(category, Modifier.weight(1f))
            }
        }
        if (title.isNotBlank()) Row(
            Modifier.fillMaxWidth().readingLink(titleLink),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title, Modifier.weight(1f).semantics { heading() },
                style = type.titleLarge.copy(
                    fontSize = if (LocalDensity.current.fontScale > 1.3f) 18.sp else type.titleLarge.fontSize,
                    lineBreak = LineBreak.Heading,
                    hyphens = if (LocalDensity.current.fontScale > 1.3f) Hyphens.Auto else Hyphens.None,
                ),
                fontWeight = FontWeight.Bold, lineHeight = 1.22.em,
            )
            if (titleLink != null) Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(22.dp), tint = colors.primary,
            )
        }
        if (author.isNotBlank() || date.isNotBlank()) {
            FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (author.isNotBlank()) Row(
                    Modifier.readingLink(authorLink), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
                ) {
                    val tint = if (authorLink != null) colors.primary else colors.onSurfaceVariant
                    Icon(Icons.Default.Person, null, Modifier.size(17.dp), tint = tint)
                    Text(author, style = type.labelLarge, color = tint)
                }
                if (date.isNotBlank()) Text(
                    date, style = type.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
        HorizontalDivider(color = colors.onSurface.copy(alpha = 0.1f))
    }
}

private fun Modifier.readingLink(onOpen: (() -> Unit)?): Modifier = if (onOpen == null) this else
    this.heightIn(min = 40.dp).dpadClickable(YummyRadii.smallShape, onOpen).semantics(mergeDescendants = true) {
        role = Role.Button
    }.padding(horizontal = 4.dp, vertical = 2.dp)
