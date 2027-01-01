package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.components.dpadClickable
import androidx.compose.runtime.remember
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun TitleOverview(
    facts: DetailsHeroFactContent,
    filters: DetailsHeroFilters?,
    mobile: Boolean,
    showAudience: Boolean,
    heading: String,
    expandLabel: String,
    collapseLabel: String,
    genreLabel: String,
    modifier: Modifier = Modifier,
    readingModifier: Modifier = Modifier,
) {
    val details = facts.details
    val content = OverviewContent(facts, showAudience)
    if (content.isEmpty) return

    val expansion = rememberSaveable(details.id) { mutableStateOf(false) }
    val synopsis = Synopsis(content.description, MaterialTheme.typography.bodyLarge, if (mobile) 3 else 2)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val inlineGenres = content.canInlineGenres &&
            maxWidth >= 620.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val canExpand = synopsis.text.isNotEmpty() && measurer.measure(
            text = synopsis.text,
            style = synopsis.style,
            maxLines = synopsis.collapsedLines,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = constraints.maxWidth),
        ).hasVisualOverflow
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            content.OverviewHeader(filters, mobile, heading, genreLabel, collapseLabel, inlineGenres)
            if (synopsis.text.isNotEmpty()) {
                TitleSynopsis(
                    synopsis, remember(details.id) { SynopsisFocus() }, expansion, canExpand,
                    expandLabel, collapseLabel, filters, readingModifier,
                )
            }
            if (facts.extendedFacts.isNotEmpty()) {
                Column(
                    (filters?.focusModifier?.invoke(DetailsHeroFocusIndex.ExtendedFacts) ?: readingModifier)
                        .fillMaxWidth().readingFocus(),
                ) {
                    facts.extendedFacts.forEach { fact ->
                        Text(detailsFactLabel(fact.label), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fact.value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

private class OverviewContent(val facts: DetailsHeroFactContent, showAudience: Boolean) {
    private val details = facts.details
    val description = details.description.trim()
    val hasAudience = showAudience && (details.views > 0 || details.listsCount > 0)
    val hasGenres = facts.genres.isNotEmpty()
    val hasCredits = details.studios.isNotEmpty() || details.creators.isNotEmpty()
    val isEmpty = description.isEmpty() && !hasAudience && !hasGenres && !hasCredits && facts.extendedFacts.isEmpty()
    val canInlineGenres = hasGenres && !hasAudience && !hasCredits && facts.genres.size <= 4
}

@Composable
private fun OverviewContent.OverviewHeader(
    filters: DetailsHeroFilters?,
    mobile: Boolean,
    heading: String,
    genreLabel: String,
    collapseLabel: String,
    inlineGenres: Boolean,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (hasAudience) Arrangement.SpaceBetween else Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = heading,
            modifier = Modifier.semantics { this.heading() },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (hasAudience) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
            ) {
                DetailsViewCounts(facts.details, compact = true)
            }
        }
        if (inlineGenres) HeroGenres(facts, filters, mobile, genreLabel, collapseLabel)
    }
    if (hasCredits) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.lg),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            HeroCredits(facts, filters, collapseLabel)
        }
    }
    if (hasGenres && !inlineGenres) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            HeroGenres(facts, filters, mobile, genreLabel, collapseLabel)
        }
    }
}

private class Synopsis(val text: String, val style: TextStyle, val collapsedLines: Int)

// A reading target lets directional navigation page through a synopsis taller than the viewport.
private class SynopsisFocus {
    val reading = FocusRequester()
    val disclosure = FocusRequester()
    val start = BringIntoViewRequester()
    var toggleFocused by mutableStateOf(false)
    var revealStart by mutableStateOf(false)
    var restoreFocus by mutableStateOf(false)

    suspend fun reveal(expansion: MutableState<Boolean>, canExpand: Boolean) {
        if (!revealStart || !canExpand) return
        revealStart = false
        withFrameNanos { }
        if (restoreFocus) (if (expansion.value) reading else disclosure).requestFocus()
        // Reveal the first page so paging back up doesn't jump straight to genres.
        if (expansion.value) start.bringIntoView()
        else start.bringIntoView(Rect(0f, 0f, 1f, 1f))
    }
}

@Composable
private fun TitleSynopsis(
    synopsis: Synopsis,
    focus: SynopsisFocus,
    expansion: MutableState<Boolean>,
    canExpand: Boolean,
    expandLabel: String,
    collapseLabel: String,
    filters: DetailsHeroFilters?,
    modifier: Modifier,
) {
    var expanded by expansion
    val input = LocalClientInput.current
    val mode = androidx.compose.ui.platform.LocalInputModeManager.current
    LaunchedEffect(expanded, canExpand) { focus.reveal(expansion, canExpand) }
    val label = if (expanded) collapseLabel else expandLabel
    val synopsisModifier = filters?.focusModifier?.invoke(DetailsHeroFocusIndex.Synopsis) ?: Modifier
    val toggle = if (!canExpand) Modifier else synopsisModifier
        .focusRequester(focus.disclosure)
        .onFocusChanged { focus.toggleFocused = it.isFocused }
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick(label = label, action = null)
        }
        .pointerHoverIcon(PointerIcon.Hand)
        .dpadClickable(YummyRadii.smallShape) {
            focus.restoreFocus = focus.toggleFocused && input.showsFocus(mode.inputMode)
            focus.revealStart = true
            expanded = !expanded
        }
    // One action covers the preview and its label. Once open, only the
    // disclosure below the selectable text can collapse it.
    Column(
        modifier = if (expanded) Modifier else toggle,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SynopsisText(synopsis, focus, expanded && canExpand, filters, modifier)
        if (canExpand) {
            SynopsisDisclosure(label, expanded, toggle)
        }
    }
}

@Composable
private fun SynopsisDisclosure(label: String, expanded: Boolean, modifier: Modifier) {
    Row(
        modifier = (if (expanded) modifier else Modifier)
            .heightIn(min = YummySizes.actionSize)
            .padding(horizontal = YummySpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Icon(
            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null, modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun SynopsisText(
    synopsis: Synopsis,
    focus: SynopsisFocus,
    selectable: Boolean,
    filters: DetailsHeroFilters?,
    modifier: Modifier,
) {
    val body = Modifier.fillMaxWidth().bringIntoViewRequester(focus.start)
    if (selectable) {
        val navigation = filters?.focusModifier?.invoke(DetailsHeroFocusIndex.SynopsisBody) ?: modifier
        SelectionContainer(body.then(navigation).readingFocus(focus.reading)) {
            Text(
                text = synopsis.text, modifier = Modifier.fillMaxWidth(),
                style = synopsis.style, color = MaterialTheme.colorScheme.onSurface,
            )
        }
    } else {
        Text(
            text = synopsis.text, modifier = body,
            style = synopsis.style, color = MaterialTheme.colorScheme.onSurface,
            maxLines = synopsis.collapsedLines, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Modifier.readingFocus(selectionFocus: FocusRequester? = null): Modifier {
    var hasFocus by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    // SelectionContainer owns its own focus target. Expose that same target to
    // accessibility and directional navigation without adding another stop.
    val target = if (selectionFocus == null) Modifier.focusable() else {
        Modifier.focusRequester(selectionFocus).semantics(mergeDescendants = true) {
            focused = hasFocus
            requestFocus { selectionFocus.requestFocus() }
        }
    }
    val showIndicator = hasFocus && showsKeyboardFocus()
    // Keep the text contrast unchanged, even for a chapter taller than the screen.
    return onFocusChanged { hasFocus = it.isFocused }
        .drawBehind { if (showIndicator) drawRect(accent, size = Size(2.dp.toPx(), size.height)) }
        .then(target)
        .padding(start = 8.dp)
}
