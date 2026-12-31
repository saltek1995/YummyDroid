package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.yummydroid.app.R
import me.yummydroid.app.player.VideoEngine

/** Wheel events can arrive faster than the engine publishes its next snapshot. */
internal class PlayerVolume {
    var level by mutableStateOf<Int?>(null)
        private set
    private var beforeMute = 100
    var interaction by mutableIntStateOf(0)
        private set

    fun restore(engine: VideoEngine?) {
        if (engine != null && engine.state.value.canSetVolume) level?.let(engine::setVolume)
    }

    fun step(engine: VideoEngine?, steps: Int) {
        if (engine == null) return
        set(engine, (level ?: engine.state.value.volume) + steps.coerceIn(-20, 20) * 5)
    }

    fun toggleMute(engine: VideoEngine?) {
        if (engine == null) return
        set(engine, if ((level ?: engine.state.value.volume) == 0) beforeMute else 0)
    }

    fun set(engine: VideoEngine?, percent: Int, feedback: Boolean = true) {
        if (engine == null || !engine.state.value.canSetVolume) return
        val previous = level ?: engine.state.value.volume
        val next = percent.coerceIn(0, 100)
        if (next == 0 && previous > 0) beforeMute = previous
        level = next
        if (feedback) interaction++
        if (next != previous) engine.setVolume(next)
    }
}

@Composable
internal fun PlayerVolumePopup(
    title: String, volume: PlayerVolume, engine: VideoEngine?, current: Int, dismiss: () -> Unit,
) {
    val level = volume.level ?: current
    val slider = remember { SliderState(level.toFloat(), 0, 0f..100f) }
    SideEffect { slider.value = level.toFloat() }
    ShelfDialog(title, dismiss, maxPanelWidth = 72.dp) {
        Column(
            Modifier.fillMaxWidth().volumeWheel(engine, volume, enabled = true),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("$level%", Modifier.padding(top = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            VerticalSlider(
                state = slider,
                topToBottom = false,
                thumb = {
                    Box(Modifier.size(48.dp, 16.dp), contentAlignment = Alignment.Center) {
                        Spacer(Modifier.size(16.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                    }
                },
                track = {
                    SliderDefaults.Track(
                        sliderState = it, modifier = Modifier.width(6.dp),
                        thumbTrackGapSize = 0.dp, drawStopIndicator = null,
                    )
                },
                onValueChange = { volume.set(engine, it.toInt(), feedback = false) },
                modifier = Modifier.padding(bottom = 6.dp).height(176.dp).semantics { contentDescription = title }
                    .onPreviewKeyEvent {
                        val steps = when (it.key) {
                            Key.DirectionUp -> 1
                            Key.DirectionDown -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        if (it.type == KeyEventType.KeyDown) volume.step(engine, steps)
                        true
                    },
            )
        }
    }
}

@Composable
internal fun BoxScope.PlayerVolumeFeedback(volume: PlayerVolume) {
    val initial = remember { volume.interaction }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(volume.interaction) {
        if (volume.interaction == initial) return@LaunchedEffect
        visible = true
        delay(1_200)
        visible = false
    }
    if (!visible) return
    val percent = volume.level ?: return
    val label = uiText(R.string.player_adjustments_volume_percent, percent)
    Row(
        Modifier.align(Alignment.Center).offset(y = (-58).dp)
            .background(Color.Black.copy(alpha = .8f), CircleShape)
            .padding(horizontal = 18.dp, vertical = 12.dp)
            .clearAndSetSemantics { contentDescription = label; liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(if (percent == 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = null, tint = Color.White)
        Text("$percent%", color = Color.White, style = MaterialTheme.typography.titleLarge)
    }
}
