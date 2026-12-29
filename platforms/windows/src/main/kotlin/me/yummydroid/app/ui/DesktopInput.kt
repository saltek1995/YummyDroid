package me.yummydroid.app.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private fun windowInput() = ClientInput(
    mouse = true,
    keyboardEvent = { true },
    scrollbar = { list ->
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(list),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            style = desktopScrollbarStyle(),
        )
    },
)

@Composable
internal fun rememberClientInput(): ClientInput = remember { windowInput() }

@Composable
internal fun desktopScrollbarStyle() = LocalScrollbarStyle.current.copy(
    thickness = 6.dp,
    unhoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
    hoverColor = MaterialTheme.colorScheme.primary,
)
