package me.yummydroid.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal fun pairingComparisonCode(code: String): String {
    require(code.length == 6 && code.all { it in '0'..'9' })
    return code.take(3) + " " + code.takeLast(3)
}

@Composable
internal fun pairingCountdown(
    deadlineMillis: Long,
    nowMillis: () -> Long,
    onExpired: () -> Unit = {},
): String {
    val expire by rememberUpdatedState(onExpired)
    var seconds by remember(deadlineMillis) {
        mutableLongStateOf(((deadlineMillis - nowMillis()).coerceAtLeast(0L) + 999L) / 1000L)
    }
    LaunchedEffect(deadlineMillis) {
        while (true) {
            val left = (deadlineMillis - nowMillis()).coerceAtLeast(0L)
            seconds = (left + 999L) / 1000L
            if (left == 0L) break
            delay((left - 1L) % 1000L + 1L)
        }
        expire()
    }
    return uiText(R.string.tv_pairing_countdown, seconds / 60, seconds % 60)
}

// Keep the four-module quiet zone at native resolution for integer scaling.
internal fun pairingQr(payload: String): BitMatrix =
    QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0)

@Composable
internal fun PairingOfferLayout(
    payload: String,
    onUnavailable: () -> Unit,
    wideSize: Dp = 196.dp,
    compactSize: Dp = 164.dp,
    minRowWidth: Dp = 440.dp,
    rowSpacing: Dp = YummySpacing.lg,
    columnSpacing: Dp = YummySpacing.sm,
    description: String = uiText(R.string.tv_pairing_qr),
    help: @Composable () -> Unit,
) {
    var matrix by remember(payload) { mutableStateOf<BitMatrix?>(null) }
    val unavailable by rememberUpdatedState(onUnavailable)
    LaunchedEffect(payload) {
        try {
            matrix = withContext(Dispatchers.Default) { pairingQr(payload) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unavailable()
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= minRowWidth
        val codeSize = if (wide) wideSize else compactSize
        val qr: @Composable () -> Unit = {
            Box(Modifier.size(codeSize)) {
                matrix?.let { PairingCode(it, Modifier.matchParentSize(), description) }
            }
        }
        if (wide) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(rowSpacing),
            ) {
                qr()
                Box(Modifier.weight(1f)) { help() }
            }
        } else {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(columnSpacing),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                qr()
                help()
            }
        }
    }
}

@Composable
internal fun PairingCode(
    matrix: BitMatrix, modifier: Modifier = Modifier, description: String = uiText(R.string.tv_pairing_qr),
) {
    Canvas(
        modifier.size(228.dp).clip(YummyRadii.actionShape).semantics { contentDescription = description },
    ) {
        // Integer modules and a white quiet zone in both app themes, including fractional display scaling.
        drawRect(Color.White)
        val cell = (size.minDimension / matrix.width).toInt().coerceAtLeast(1).toFloat()
        val left = ((size.width - matrix.width * cell) / 2).toInt()
        val top = ((size.height - matrix.height * cell) / 2).toInt()
        for (row in 0 until matrix.height) {
            var x = 0
            while (x < matrix.width) {
                val start = x
                while (x < matrix.width && matrix[x, row]) x++
                if (x != start) drawRect(Color.Black, Offset(left + cell * start, top + cell * row), Size((x - start) * cell, cell))
                x++
            }
        }
    }
}
