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
