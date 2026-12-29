package me.yummydroid.app.ui

import android.graphics.Color
import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import me.yummydroid.app.R
import me.yummydroid.app.data.SubtitleAppearance
import me.yummydroid.app.data.SubtitleBackground
import me.yummydroid.app.data.SubtitleEdge
import me.yummydroid.app.data.SubtitleForeground

private val defaultAppearance = SubtitleAppearance()

@OptIn(UnstableApi::class)
internal fun SubtitleView.applySubtitleAppearance(appearance: SubtitleAppearance) {
    if (getTag(R.id.yummy_subtitle_appearance) == appearance) return
    // Keep authored styling until a viewer explicitly overrides the text treatment.
    setApplyEmbeddedStyles(
        appearance.foreground == defaultAppearance.foreground &&
            appearance.background == defaultAppearance.background &&
            appearance.edge == defaultAppearance.edge,
    )
    setApplyEmbeddedFontSizes(appearance.sizePercent == defaultAppearance.sizePercent)
    setStyle(appearance.captionStyle())
    setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * (appearance.sizePercent / 100f))
    setBottomPaddingFraction(appearance.bottomPaddingPercent / 100f)
    setTag(R.id.yummy_subtitle_appearance, appearance)
}

@OptIn(UnstableApi::class)
internal fun SubtitleAppearance.captionStyle() = CaptionStyleCompat(
    when (foreground) {
        SubtitleForeground.White -> Color.WHITE
        SubtitleForeground.Yellow -> Color.YELLOW
        SubtitleForeground.Cyan -> Color.CYAN
    },
    when (background) {
        SubtitleBackground.Transparent -> Color.TRANSPARENT
        SubtitleBackground.Translucent -> 0x99000000.toInt()
        SubtitleBackground.Black -> Color.BLACK
    },
    Color.TRANSPARENT,
    when (edge) {
        SubtitleEdge.Outline -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        SubtitleEdge.Shadow -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        SubtitleEdge.None -> CaptionStyleCompat.EDGE_TYPE_NONE
    },
    Color.BLACK,
    Typeface.DEFAULT_BOLD,
)
