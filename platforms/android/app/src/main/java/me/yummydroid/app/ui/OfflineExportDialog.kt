package me.yummydroid.app.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.Serializable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import me.yummydroid.app.ExportFailure
import me.yummydroid.app.ExportProblem
import me.yummydroid.app.R
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.exportOfflineVideo

internal data class OfflineExportChoice(
    val animeId: Long,
    val playbackUrl: String,
    val bytes: Long,
    val name: String,
) : Serializable

internal data class OfflineExportStatus(
    val name: String,
    val percent: Int? = null,
    val problem: ExportProblem? = null,
)

internal class OfflineExportViewModel : ViewModel() {
    val status = MutableStateFlow<OfflineExportStatus?>(null)
    private var running: Job? = null

    fun start(context: Context, choice: OfflineExportChoice, destination: Uri) {
        if (running?.isActive == true) return
        val app = context.applicationContext
        val file = OfflineVideoFile(choice.playbackUrl, bytes = choice.bytes)
        status.value = OfflineExportStatus(choice.name, 0)
        running = viewModelScope.launch {
            status.value = try {
                exportOfflineVideo(app, choice.animeId, file, destination) {
                    status.value = OfflineExportStatus(choice.name, it)
                }
                OfflineExportStatus(choice.name)
            } catch (cancelled: CancellationException) {
                status.value = null
                throw cancelled
            } catch (failure: ExportFailure) {
                OfflineExportStatus(choice.name, problem = failure.problem)
            }
        }
    }

    fun close() {
        if (status.value?.percent != null) running?.cancel() else status.value = null
    }
}

@Composable
internal fun OfflineExportHost(
    model: OfflineExportViewModel = viewModel(),
    content: @Composable ((OfflineExportChoice) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val status by model.status.collectAsStateWithLifecycle()
    var pending by rememberSaveable { mutableStateOf<OfflineExportChoice?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        val choice = pending
        pending = null
        if (uri != null && choice != null) model.start(context, choice, uri)
    }
    content { choice ->
        if (pending == null && status == null) {
            pending = choice
            try {
                launcher.launch(choice.name)
            } catch (_: RuntimeException) {
                pending = null
                model.status.value = OfflineExportStatus(choice.name, problem = ExportProblem.Picker)
            }
        }
    }
    status?.let { state -> OfflineExportDialog(state, model::close) }
}

@Composable
private fun OfflineExportDialog(state: OfflineExportStatus, close: () -> Unit) {
    ShelfDialog(
        maxPanelWidth = 460.dp,
        scrollBody = true,
        onDismissRequest = close,
        paneTitle = uiText(R.string.export_video),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(state.name)
                when {
                    state.percent != null -> {
                        LinearProgressIndicator(
                            progress = { state.percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("${state.percent}%")
                    }
                    state.problem != null -> InlineErrorMessage(uiText(state.problem.messageId()))
                    else -> Text(uiText(R.string.export_finished))
                }
            }
        },
        confirmButton = if (state.percent == null) null else ({
            DialogActionButton(
                uiText(UiStringKey.Cancel),
                close,
                modifier = Modifier.navigationEntryFocus(true),
            )
        }),
    )
}

private fun ExportProblem.messageId(): Int = when (this) {
    ExportProblem.Source -> R.string.export_source_error
    ExportProblem.Unsupported -> R.string.export_format_error
    ExportProblem.Destination -> R.string.export_destination_error
    ExportProblem.Picker -> R.string.export_picker_error
    ExportProblem.Incomplete -> R.string.export_incomplete
}
