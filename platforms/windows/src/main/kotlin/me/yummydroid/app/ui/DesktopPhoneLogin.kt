package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember

@Composable
internal fun DesktopPhoneLogin(
    createPairing: (Boolean) -> DesktopPhonePairing,
    route: ClientAccountPage.PhoneLogin,
    onDismiss: () -> Unit,
) {
    val pairing = remember(createPairing, route) { createPairing(route.rememberOutgoing) }
    DisposableEffect(pairing) {
        pairing.start(route.remember)
        onDispose { pairing.close() }
    }
    PhoneLoginPanel(pairing, onDismiss)
}

@Composable
internal fun PhoneLoginPanel(pairing: DesktopPhonePairing, onDismiss: () -> Unit) =
    PairingReceiverDialog(pairing, onDismiss)
