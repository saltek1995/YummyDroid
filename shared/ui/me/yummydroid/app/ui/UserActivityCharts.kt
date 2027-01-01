package me.yummydroid.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.UserWatchActivity
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.data.WatchActivityDay
import me.yummydroid.app.data.watchActivity
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

private data class ActivityChartLabels(
    val activity: String,
    val streak: String,
    val watchTime: String,
    val episodes: String,
    val other: String,
    val units: WatchTimeUnits,
)

internal fun CommunityUser.hasCalendarHistory(): Boolean {
    if (watchDays.isEmpty()) return false
    val tomorrow = LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond()
    return watchDays.any { it.timestamp in 1 until tomorrow }
}

@Composable
internal fun UserActivityCharts(
    user: CommunityUser,
    modifier: Modifier = Modifier,
) {
    val labels = ActivityChartLabels(
        activity = uiText(R.string.activity_last_70_days),
        streak = uiText(R.string.activity_online_streak),
        watchTime = uiText(R.string.activity_time_by_format),
        episodes = uiText(R.string.activity_episodes),
        other = uiText(R.string.activity_other_formats),
        units = watchTimeUnits(),
    )
    val today = LocalDate.now()
    val activity = remember(user, today) { user.watchActivity(today) }
    val formats = remember(user, labels.other) {
        val named = user.watchByFormat
        // A watch entry with no format name still contributes to the server's total.
        val unassigned = (user.watchSeconds ?: 0L) - named.sumOf { it.value }
        if (named.isNotEmpty() && unassigned > 0) named + UserWatchStat(labels.other, unassigned) else named
    }
    if (activity == null && formats.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        if (activity != null) key(user.id) { ActivityCalendar(activity, user.daysOnline, labels) }
        if (formats.isNotEmpty()) WatchTimeByFormat(formats, labels)
    }
}

@Composable
private fun ChartPanel(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth()
            .background(colors.onSurface.copy(alpha = 0.045f), YummyRadii.mediumShape)
            .focusRing(YummyRadii.mediumShape).focusable().padding(YummySpacing.md),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        Text(title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold, color = colors.onSurface)
        content()
    }
}

private val activityDate = DateTimeFormatter.ofPattern("dd.MM.yyyy")

@Composable
private fun ActivityCalendar(activity: UserWatchActivity, daysOnline: Int?, labels: ActivityChartLabels) {
    val days = activity.days
    var selected by remember(days) { mutableIntStateOf(days.lastIndex) }
    val day = days[selected]
    val caption = buildString {
        append(day.date.format(activityDate))
        append(" · ${labels.episodes}: ${day.episodes}")
        if (day.seconds > 0L) append(" · ${labels.units.duration(day.seconds).replace(' ', '\u00A0')}")
    }
    fun select(index: Int): Boolean {
        if (index !in days.indices || index == selected) return false
        selected = index
        return true
    }
    val browse = Modifier.calendarNavigation(days.size, { selected }, caption, ::select)
    ChartPanel(labels.activity, browse) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (daysOnline == null) {
                ActivityCells(days, selected, Modifier.fillMaxWidth()) { selected = it }
                return@BoxWithConstraints
            }
            val streakWidth = 108.dp * LocalDensity.current.fontScale
            val wide = maxWidth >= 216.dp + streakWidth
            val count = @Composable {
                Text(daysOnline.toString(), style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
            val label = @Composable {
                Text(labels.streak, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = if (wide) TextAlign.Center else TextAlign.Start)
            }
            if (wide) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActivityCells(days, selected, Modifier.weight(1f)) { selected = it }
                    Column(Modifier.width(streakWidth), horizontalAlignment = Alignment.CenterHorizontally) {
                        count()
                        label()
                    }
                }
            } else {
                Column {
                    ActivityCells(days, selected, Modifier.fillMaxWidth()) { selected = it }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        count()
                        label()
                    }
                }
            }
        }
        Text(caption, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// Let up/down move between profile sections. The calendar is one remote and accessibility stop.
private fun Modifier.calendarNavigation(dayCount: Int, selected: () -> Int, caption: String, select: (Int) -> Boolean): Modifier =
    onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown || it.isCtrlPressed || it.isAltPressed || it.isMetaPressed ||
            it.isShiftPressed) return@onPreviewKeyEvent false
        when (it.key) {
            Key.DirectionLeft -> select(selected() - 1)
            Key.DirectionRight -> select(selected() + 1)
            else -> false
        }
    }.semantics(mergeDescendants = true) {
        stateDescription = caption
        progressBarRangeInfo = ProgressBarRangeInfo(selected().toFloat(), 0f..(dayCount - 1).toFloat(), dayCount - 2)
        setProgress { select(it.roundToInt()) }
    }

private const val CalendarColumns = 14

@Composable
private fun ActivityCells(days: List<WatchActivityDay>, selected: Int, modifier: Modifier, onSelect: (Int) -> Unit) {
    val rows = days.size / CalendarColumns
    val colors = MaterialTheme.colorScheme
    val empty = lerp(colors.surface, colors.onSurface, 0.13f)
    Canvas(
        modifier.aspectRatio(CalendarColumns.toFloat() / rows)
            .pointerInput(days) {
                detectTapGestures { point ->
                    val column = (point.x / size.width * CalendarColumns).toInt().coerceIn(0, CalendarColumns - 1)
                    val row = (point.y / size.height * rows).toInt().coerceIn(0, rows - 1)
                    onSelect(row * CalendarColumns + column)
                }
            },
    ) {
        val width = size.width / CalendarColumns
        val height = size.height / rows
        val gap = minOf(3.dp.toPx(), minOf(width, height) * 0.18f)
        val radius = CornerRadius(minOf(width, height) * 0.18f)
        days.forEachIndexed { index, day ->
            val intensity = when {
                !day.active -> 0f
                day.seconds > 0 -> activityLevel(day.seconds, 30 * 60, 60 * 60, 120 * 60)
                else -> activityLevel(day.episodes, 2, 4, 8)
            }
            val origin = Offset(index % CalendarColumns * width, index / CalendarColumns * height)
            val cell = Size(width - gap, height - gap)
            drawRoundRect(lerp(empty, colors.primary, intensity), origin + Offset(gap / 2, gap / 2), cell, radius)
            if (index == selected) {
                drawRoundRect(colors.onSurface, origin + Offset(gap / 2, gap / 2), cell, radius,
                    style = Stroke(minOf(2.dp.toPx(), gap)))
            }
        }
    }
}

private fun activityLevel(value: Long, medium: Int, high: Int, peak: Int) = when {
    value < medium -> 0.34f
    value < high -> 0.55f
    value < peak -> 0.78f
    else -> 1f
}

@Composable
private fun WatchTimeByFormat(formats: List<UserWatchStat>, labels: ActivityChartLabels) {
    val primary = MaterialTheme.colorScheme.primary
    val light = isLightAppearance()
    val accentHue = if (primary.green > primary.red) 172f else 35f
    val colors = List(formats.size) { i ->
        if (i == 0) primary else Color.hsl((accentHue + i * 137.508f) % 360f, 0.64f, if (light) 0.38f else 0.68f)
    }
    val total = formats.sumOf { it.value }
    ChartPanel(labels.watchTime, Modifier.semantics(mergeDescendants = true) {}) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            val diameter = 122.dp * scale.coerceIn(1f, 1.25f)
            val ring = @Composable {
                Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.matchParentSize()) {
                        val stroke = size.minDimension * 0.112f
                        val inset = Offset(stroke / 2, stroke / 2)
                        val bounds = Size(size.width - stroke, size.height - stroke)
                        var start = -90f
                        formats.forEachIndexed { index, stat ->
                            val sweep = 360f * stat.value / total
                            val gap = if (formats.size == 1) 0f else minOf(2f, sweep * 0.15f)
                            drawArc(colors[index], start + gap / 2, sweep - gap, false, inset, bounds, style = Stroke(stroke))
                            start += sweep
                        }
                    }
                    Text(
                        labels.units.duration(total, keepUnits = true), Modifier.fillMaxWidth(0.68f), textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold,
                        autoSize = TextAutoSize.StepBased(10.sp, 21.sp), maxLines = 2,
                    )
                }
            }
            val compact = maxWidth < 212.dp * scale
            val legend = @Composable {
                Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                    formats.forEachIndexed { index, stat ->
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp)) {
                            Spacer(Modifier.size(10.dp).background(colors[index], CircleShape))
                            Text(stat.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface)
                            Text(labels.units.duration(stat.value),
                                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (maxWidth >= diameter + 216.dp * scale) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ring()
                    legend()
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ring()
                    legend()
                }
            }
        }
    }
}
