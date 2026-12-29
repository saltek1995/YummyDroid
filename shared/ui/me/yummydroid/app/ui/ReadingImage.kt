package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ReadingImage(url: String, description: String?, modifier: Modifier) {
    val label = description?.takeIf { it.isNotBlank() } ?: uiText(R.string.desktop_image_illustration)
    var expanded by remember(url) { mutableStateOf(false) }
    BoxWithConstraints(modifier) {
        ArtworkImage(url, label, ArtworkPage.Illustration, constraints.maxWidth) { expanded = true }
    }
    if (expanded) ArtworkViewer(listOf(url), 0, { expanded = false }, description = label)
}

internal enum class ArtworkPage { Illustration, Current, Adjacent }
internal enum class ArtworkLoad { Loading, Ready, Failed }

@Composable
internal fun ArtworkImage(
    url: String,
    label: String,
    page: ArtworkPage,
    widthPx: Int? = null,
    expand: (() -> Unit)? = null,
) {
    var attempt by remember(url) { mutableIntStateOf(0) }
    val currentAttempt = attempt
    // Replace the decoder on retry even if its model compares equal. The URL and cache key stay intact.
    key(url, currentAttempt) {
        PosterImage(
            url, label, Modifier.fillMaxSize(), posterWidthPx = widthPx,
            artwork = ArtworkFrame(page, currentAttempt, expand) { attempt = currentAttempt + 1 },
        )
    }
}

internal class ArtworkFrame(
    val page: ArtworkPage,
    val attempt: Int,
    private val expand: (() -> Unit)?,
    private val retry: () -> Unit,
) {
    fun action(load: ArtworkLoad): (() -> Unit)? = when {
        page == ArtworkPage.Adjacent -> null
        load == ArtworkLoad.Failed -> retry
        load == ArtworkLoad.Ready && page == ArtworkPage.Illustration -> expand
        else -> null
    }

    @Composable
    fun Content(load: ArtworkLoad, modifier: Modifier, image: @Composable (Modifier) -> Unit) {
        val action = action(load)
        Box(modifier, contentAlignment = Alignment.Center) {
            val bounds = Modifier.fillMaxSize()
            val imageBounds = if (load == ArtworkLoad.Ready && action != null) {
                bounds.dpadClickable(YummyRadii.mediumShape, action)
            } else bounds
            image(imageBounds)
            if (load == ArtworkLoad.Loading) LoadingPane(bounds)
            if (load == ArtworkLoad.Failed && action != null) {
                Column(
                    Modifier.padding(horizontal = YummySpacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                ) {
                    Box(Modifier.weight(1f, fill = false).navigationVerticalScroll(rememberScrollState())) {
                        ReadingError(uiText(R.string.ui_image_load_failed))
                    }
                    DialogActionButton(
                        uiText(R.string.ui_retry), action,
                        Modifier.navigationEntryFocus(page == ArtworkPage.Current), primary = true,
                    )
                }
            }
        }
    }
}
