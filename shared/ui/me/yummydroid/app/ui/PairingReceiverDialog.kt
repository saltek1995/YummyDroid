package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun PairingReceiverDialog(
    receiver: PairingReceiver,
    onDismiss: () -> Unit,
    retry: () -> Unit = { receiver.start() },
    protectWindow: @Composable () -> Unit = {},
    errorMessage: @Composable (String) -> Unit = { Text(it) },
) {
    val page = receiver.page
    val choices = receiver.canRemember
    val deadline = receiver.deadlineMillis
    val timed = deadline != 0L && page !is PairingReceiverPage.Failure && page != PairingReceiverPage.Complete
    val countdown = if (timed) pairingCountdown(deadline, receiver.nowMillis) { receiver.expire(deadline) } else null

    fun dismiss() {
        receiver.close()
        onDismiss()
    }

    ShelfDialog(
        paneTitle = uiText(R.string.tv_pairing_receive),
        onDismissRequest = ::dismiss,
        maxPanelWidth = when {
            page !is PairingReceiverPage.Offer -> 400.dp
            choices -> 592.dp
            else -> 620.dp
        },
        scrollBody = !choices,
        text = {
            protectWindow()
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val codeWidth = if (choices) minOf(228.dp, maxWidth * 0.42f) else 196.dp
                val body = if (choices) {
                    Modifier.fillMaxWidth().verticalScroll(key(page) { rememberScrollState() })
                } else Modifier
                Column(
                    body,
                    verticalArrangement = Arrangement.spacedBy(YummySpacing.md),
                ) {
                    when (page) {
                        PairingReceiverPage.Preparing -> {
                            val label = uiText(R.string.tv_pairing_preparing)
                            if (choices) PairingProgress(label) else Text(label)
                        }
                        is PairingReceiverPage.Offer -> PairingOfferLayout(
                            payload = page.value.qr,
                            onUnavailable = { receiver.qrUnavailable(page) },
                            wideSize = codeWidth,
                            compactSize = if (choices) 228.dp else 164.dp,
                            minRowWidth = if (choices) 455.dp else 440.dp,
                            rowSpacing = if (choices) 22.dp else YummySpacing.lg,
                            columnSpacing = if (choices) YummySpacing.md else YummySpacing.sm,
                        ) {
                            if (choices) OfferInstructions(receiver, countdown) else Text(uiText(R.string.tv_pairing_tv_help))
                        }
                        is PairingReceiverPage.Compare -> {
                            if (choices) {
                                Column(
                                    Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(YummySpacing.md),
                                ) {
                                    Text(uiText(R.string.client_pairing_compare), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                                    Text(
                                        page.code,
                                        style = MaterialTheme.typography.displaySmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(uiText(R.string.client_pairing_confirm_phone), textAlign = TextAlign.Center)
                                    RemainingTime(countdown)
                                }
                            } else {
                                PairingComparison(uiText(R.string.tv_pairing_await_phone), page.code)
                            }
                        }
                        PairingReceiverPage.Verifying -> {
                            PairingProgress(uiText(R.string.client_pairing_verifying))
                            RemainingTime(countdown)
                        }
                        is PairingReceiverPage.Failure -> {
                            errorMessage(page.detail ?: uiText(page.message))
                            if (choices) ReceiverActions(receiver, page, ::dismiss, retry)
                        }
                        PairingReceiverPage.Complete -> Text(uiText(R.string.tv_pairing_success))
                    }
                    if (!choices) RemainingTime(countdown, muted = true)
                }
            }
        },
        confirmButton = if (choices || page is PairingReceiverPage.Compare || page == PairingReceiverPage.Complete) {
            null
        } else ({
            ReceiverActions(receiver, page, ::dismiss, retry)
        }),
    )
}

@Composable
private fun ReceiverActions(
    receiver: PairingReceiver,
    page: PairingReceiverPage,
    dismiss: () -> Unit,
    retry: () -> Unit,
) {
    DialogActionRow {
        if (!receiver.canRemember) {
            DialogActionButton(
                uiText(R.string.ui_cancel), dismiss, Modifier.navigationEntryFocus(page !is PairingReceiverPage.Failure),
            )
        }
        if (page is PairingReceiverPage.Failure) {
            if (receiver.multipleNetworks) {
                DialogActionButton(uiText(R.string.client_pairing_another_network), receiver::nextNetwork)
            }
            DialogActionButton(
                uiText(if (receiver.canRemember) R.string.client_pairing_new_code else R.string.ui_retry),
                retry, Modifier.navigationEntryFocus(true, page), primary = true,
            )
        }
    }
}

@Composable
private fun PairingProgress(message: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(YummySpacing.md), verticalAlignment = Alignment.CenterVertically) {
        LoadingIndicator(Modifier.size(24.dp))
        Text(message)
    }
}

@Composable
private fun OfferInstructions(receiver: PairingReceiver, countdown: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        Text(uiText(R.string.client_pairing_network_help), style = MaterialTheme.typography.titleMedium)
        Text(uiText(R.string.client_pairing_scan_help), style = MaterialTheme.typography.bodyMedium)
        ProfileSwitch(uiText(R.string.client_pairing_remember), receiver.rememberAccount, true, onChange = receiver::setRemember)
        RemainingTime(countdown)
        if (receiver.multipleNetworks) {
            DialogActionButton(uiText(R.string.client_pairing_another_network), receiver::nextNetwork, compact = true)
        }
    }
}

@Composable
private fun RemainingTime(countdown: String?, muted: Boolean = false) {
    if (countdown != null) Text(
        countdown,
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
internal fun PairingComparison(prompt: String, code: String) {
    Text(prompt)
    Text(
        text = code,
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.headlineLarge,
    )
}
