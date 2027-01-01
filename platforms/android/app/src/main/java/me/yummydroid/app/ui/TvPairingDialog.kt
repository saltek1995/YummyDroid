package me.yummydroid.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.TvPairingOffer
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.isValidTvPairingTarget
import me.yummydroid.app.data.receiveTvPairing
import me.yummydroid.app.data.sendTvPairing
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun TvPairingDialog(
    repository: YummyAnimeRepository,
    profileId: Long?,
    onSignedIn: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
) = key(repository, profileId) {
    val context = LocalContext.current.applicationContext
    val exchange = if (profileId == null) {
        TvPairingExchange.Receiver { onReady, onCommitted, onCode ->
            repository.receiveTvPairing(context, onReady, onCommitted, onCode)
        }
    } else {
        TvPairingExchange.Sender { qr, confirm ->
            repository.sendTvPairing(context, profileId, qr, confirm)
        }
    }
    TvPairingContent(exchange, onSignedIn, onDismiss)
}

private sealed interface PairingPage {
    object Preparing : PairingPage
    object Scanning : PairingPage
    class Compare(val code: String, val answer: CompletableDeferred<Boolean>) : PairingPage
    object Waiting : PairingPage
    object Complete : PairingPage
    class Failure(@StringRes val reason: Int) : PairingPage
}

internal sealed interface TvPairingExchange {
    fun interface Receiver : TvPairingExchange {
        suspend fun receive(
            onReady: (TvPairingOffer) -> Unit,
            onCommitted: (UserProfile) -> Unit,
            onCode: suspend (String) -> Unit,
        )
    }

    fun interface Sender : TvPairingExchange {
        suspend fun send(qr: String, confirm: suspend (String) -> Boolean)
    }
}

@Composable
internal fun TvPairingContent(
    exchange: TvPairingExchange,
    onSignedIn: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    when (exchange) {
        is TvPairingExchange.Receiver -> TvPairingReceiver(exchange, onSignedIn, onDismiss)
        is TvPairingExchange.Sender -> PhonePairingSender(exchange, onDismiss)
    }
}

@Composable
private fun TvPairingReceiver(
    exchange: TvPairingExchange.Receiver,
    onSignedIn: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentExchange by rememberUpdatedState(exchange)
    val publish by rememberUpdatedState(onSignedIn)
    val closeDialog by rememberUpdatedState(onDismiss)
    val receiver = remember(scope, context) {
        object : PairingReceiver(scope, canRemember = false, nowMillis = SystemClock::elapsedRealtime) {
            override fun requiresPermission() = context.needsLocalNetworkPermission()

            override suspend fun Attempt.receive(advance: Boolean) {
                currentExchange.receive(
                    onReady = ::offer,
                    onCommitted = { profile ->
                        committed { ownsDialog ->
                            if (ownsDialog) closeDialog()
                            publish(profile)
                        }
                    },
                    onCode = { compare(it) },
                )
            }
        }
    }
    val requestNetwork = rememberPairingNetworkRequest { granted ->
        if (granted) receiver.start() else receiver.permissionDenied()
    }
    fun begin() {
        receiver.requestPermission()
        requestNetwork()
    }
    DisposableEffect(receiver) {
        onDispose { receiver.close() }
    }
    LaunchedEffect(receiver) { begin() }
    PairingReceiverDialog(
        receiver = receiver,
        onDismiss = onDismiss,
        retry = ::begin,
        protectWindow = { SecurePairingWindow() },
        errorMessage = { InlineErrorMessage(it) },
    )
}

@Composable
private fun SecurePairingWindow() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect { window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
}

@Composable
private fun rememberPairingNetworkRequest(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onResult(it) }
    return {
        if (context.needsLocalNetworkPermission()) {
            try {
                permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            } catch (_: RuntimeException) {
                onResult(false)
            }
        } else {
            onResult(true)
        }
    }
}

private class PhonePairingSession {
    var page by mutableStateOf<PairingPage>(PairingPage.Preparing)
    private var attempt by mutableStateOf<Job?>(null)
    var deadline by mutableLongStateOf(0L)
        private set

    fun start(qr: String, scope: CoroutineScope, context: Context, exchange: TvPairingExchange.Sender) {
        if (page != PairingPage.Scanning || attempt?.isActive == true) return
        page = PairingPage.Preparing
        val expiresAt = SystemClock.elapsedRealtime() + PAIRING_LIMIT_MS
        deadline = expiresAt
        attempt = scope.launch {
            try {
                exchange.send(qr) { code ->
                    ensureActive()
                    awaitComparison(code, expiresAt)
                }
            } catch (failure: Exception) {
                ensureActive()
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                if (page is PairingPage.Failure) return@launch
                page = context.pairingFailure(failure)
                return@launch
            }
            ensureActive()
            if (page is PairingPage.Failure) return@launch
            page = PairingPage.Complete
        }
    }

    private suspend fun awaitComparison(code: String, expiresAt: Long): Boolean {
        if (SystemClock.elapsedRealtime() >= expiresAt) throw SocketTimeoutException()
        val answer = CompletableDeferred<Boolean>()
        page = PairingPage.Compare(pairingComparisonCode(code), answer)
        return try {
            answer.await()
        } finally {
            answer.cancel()
        }
    }

    fun reset() {
        attempt?.cancel()
        attempt = null
        deadline = 0L
        page = PairingPage.Preparing
    }

    fun cancel() {
        (page as? PairingPage.Compare)?.answer?.complete(false)
        attempt?.cancel()
    }

    fun compare(current: PairingPage.Compare, matches: Boolean) {
        if (page !== current) return
        val valid = SystemClock.elapsedRealtime() < deadline
        page = when {
            !valid -> PairingPage.Failure(R.string.tv_pairing_expired)
            !matches -> PairingPage.Failure(R.string.tv_pairing_declined)
            else -> PairingPage.Waiting
        }
        current.answer.complete(valid && matches)
    }

    fun expire(countdownEnd: Long) {
        if (deadline == countdownEnd && page !is PairingPage.Failure && page != PairingPage.Complete) {
            attempt?.cancel()
            page = PairingPage.Failure(R.string.tv_pairing_expired)
        }
    }
}

private fun Context.pairingFailure(failure: Exception) = PairingPage.Failure(
    when {
        failure is TimeoutCancellationException || failure is SocketTimeoutException -> R.string.tv_pairing_expired
        failure is IllegalArgumentException -> R.string.tv_pairing_invalid
        failure is SecurityException || needsLocalNetworkPermission() -> R.string.tv_pairing_network_permission
        else -> R.string.tv_pairing_failed
    },
)

@Composable
private fun PhonePairingSender(exchange: TvPairingExchange.Sender, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember { PhonePairingSession() }
    val requestNetwork = rememberPairingNetworkRequest { granted ->
        session.page = if (granted) PairingPage.Scanning else PairingPage.Failure(R.string.tv_pairing_network_permission)
    }
    fun begin() {
        session.reset()
        requestNetwork()
    }
    LaunchedEffect(Unit) { begin() }

    fun dismiss() {
        session.cancel()
        onDismiss()
    }

    val current = session.page
    if (current == PairingPage.Scanning) {
        val onBrowserOpened = LocalYummyIdBrowserOpened.current
        val openError = uiText(UiStringKey.CouldNotOpenTheSite)
        PhoneScanner(
            onScan = { qr -> session.start(qr, scope, context, exchange) },
            onAccountCenter = {
                if (openExternalUrl(context, YUMMY_ID_ACCOUNT_URL, openError)) onBrowserOpened()
                dismiss()
            },
            onError = { session.page = PairingPage.Failure(it) },
        )
    }
    val countdownEnd = session.deadline
    val timed = countdownEnd > 0L && current !is PairingPage.Failure && current != PairingPage.Complete
    val countdown = if (timed) pairingCountdown(countdownEnd, SystemClock::elapsedRealtime) {
        session.expire(countdownEnd)
    } else null

    ShelfDialog(
        maxPanelWidth = 460.dp,
        onDismissRequest = ::dismiss,
        scrollBody = true,
        paneTitle = uiText(R.string.tv_pairing_send),
        text = { PhonePairingStatus(current, countdown) },
        confirmButton = if (current == PairingPage.Complete) null else ({
            PhonePairingActions(current, session::compare, ::dismiss, ::begin)
        }),
    )
}

@Composable
private fun PhonePairingStatus(current: PairingPage, countdown: String?) {
    SecurePairingWindow()
    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
        when (current) {
            PairingPage.Preparing, PairingPage.Scanning -> Text(uiText(R.string.tv_pairing_preparing))
            is PairingPage.Compare -> PairingComparison(uiText(R.string.tv_pairing_compare), current.code)
            PairingPage.Waiting -> Text(uiText(R.string.tv_pairing_waiting))
            PairingPage.Complete -> Text(uiText(R.string.tv_pairing_success))
            is PairingPage.Failure -> InlineErrorMessage(uiText(current.reason))
        }
        if (countdown != null) Text(
            countdown,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun PhonePairingActions(
    current: PairingPage,
    compare: (PairingPage.Compare, Boolean) -> Unit,
    dismiss: () -> Unit,
    begin: () -> Unit,
) {
    DialogActionGroup {
        if (current is PairingPage.Compare) {
            DialogActionButton(
                text = uiText(R.string.tv_pairing_mismatch),
                modifier = Modifier.navigationEntryFocus(true, current),
                onClick = { compare(current, false) },
            )
            DialogActionButton(
                text = uiText(R.string.tv_pairing_match),
                primary = true,
                onClick = { compare(current, true) },
            )
        } else {
            DialogActionButton(
                text = uiText(UiStringKey.Cancel),
                modifier = Modifier.navigationEntryFocus(current !is PairingPage.Failure),
                onClick = dismiss,
            )
            if (current is PairingPage.Failure) {
                DialogActionButton(
                    text = uiText(UiStringKey.Retry),
                    modifier = Modifier.navigationEntryFocus(true, current),
                    primary = true,
                    onClick = begin,
                )
            }
        }
    }
}

private fun Context.hasPairingPermission(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@ChecksSdkIntAtLeast(api = 37)
private fun Context.needsLocalNetworkPermission() =
    Build.VERSION.SDK_INT >= 37 && !hasPairingPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)

@Composable
private fun PhoneScanner(
    onScan: (String) -> Unit,
    onAccountCenter: () -> Unit,
    onError: (Int) -> Unit,
) {
    val context = LocalContext.current
    val prompt = uiText(R.string.tv_pairing_scan_prompt)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val qr = result.contents
        val intent = result.originalIntent
        when {
            !context.hasPairingPermission(Manifest.permission.CAMERA) ||
                intent?.getBooleanExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true ->
                onError(R.string.tv_pairing_camera_denied)
            intent?.getBooleanExtra(Intents.Scan.TIMEOUT, false) == true -> onError(R.string.tv_pairing_expired)
            qr == null -> onError(R.string.tv_pairing_scan_cancelled)
            qr == YUMMY_ID_ACCOUNT_URL -> onAccountCenter()
            !isValidTvPairingTarget(qr) -> onError(R.string.tv_pairing_invalid)
            else -> onScan(qr)
        }
    }
    fun launchScanner() {
        try {
            scanner.launch(
                ScanOptions()
                    .setCaptureActivity(PairingScannerActivity::class.java)
                    .setDesiredBarcodeFormats(BarcodeFormat.QR_CODE.name)
                    .setPrompt(prompt)
                    .setTimeout(PAIRING_LIMIT_MS)
                    .setBeepEnabled(false)
                    .setBarcodeImageEnabled(false)
                    .setOrientationLocked(false),
            )
        } catch (_: RuntimeException) {
            onError(R.string.tv_pairing_camera_denied)
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchScanner() else onError(R.string.tv_pairing_camera_denied)
    }
    // Keep an outstanding permission or capture request across activity recreation.
    var launched by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (launched) return@LaunchedEffect
        launched = true
        when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ->
                onError(R.string.tv_pairing_camera_denied)
            context.hasPairingPermission(Manifest.permission.CAMERA) -> launchScanner()
            else -> try {
                cameraPermission.launch(Manifest.permission.CAMERA)
            } catch (_: RuntimeException) {
                onError(R.string.tv_pairing_camera_denied)
            }
        }
    }
}

@Composable
internal fun YummyIdAccountDialog(onDismiss: () -> Unit) {
    var unavailable by remember { mutableStateOf(false) }
    ShelfDialog(
        maxPanelWidth = 540.dp,
        paneTitle = "YummyID",
        confirmButton = null,
        onDismissRequest = onDismiss,
        scrollBody = true,
        text = {
            if (unavailable) {
                Text(YUMMY_ID_ACCOUNT_URL)
            } else {
                PairingOfferLayout(
                    payload = YUMMY_ID_ACCOUNT_URL, description = "YummyID", onUnavailable = { unavailable = true },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                        Text(uiText(R.string.yummy_id_scan))
                        Text(YUMMY_ID_ACCOUNT_URL, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
    )
}
