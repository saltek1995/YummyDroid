package me.yummydroid.app.ui

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit

// Most short labels fit at the upper bound. Probe it once before doing the
// full stepped search. Keep Compose's search for fractional or scaled font grids.
internal data class CompactLabelSize(val min: TextUnit, val max: TextUnit) : TextAutoSize {
    private val stepped = TextAutoSize.StepBased(min, max)

    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        if (fontScale == 1f && density % 1f == 0f && !performLayout(constraints, text, max).hasVisualOverflow) {
            return max
        }
        return with(stepped) { getFontSize(constraints, text) }
    }
}
