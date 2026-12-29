package me.yummydroid.app.ui

import android.app.appfunctions.AppFunctionManager
import android.os.Build
import android.os.OutcomeReceiver
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.APP_FUNCTION_CONTINUE
import me.yummydroid.app.AppFunctionHistory
import me.yummydroid.app.R

@Composable
internal fun AppFunctionHistorySetting() {
    if (Build.VERSION.SDK_INT >= 36) AppFunctionHistorySwitch()
}

@RequiresApi(36)
@Composable
private fun AppFunctionHistorySwitch() {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { context.getSystemService(AppFunctionManager::class.java) } ?: return
    val history = remember(context) { AppFunctionHistory(context) }
    var viewer by remember { mutableStateOf<Long?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    LaunchedEffect(history) {
        val owner = withContext(Dispatchers.IO) { history.viewer() }
        enabled = history.enabledFor(owner)
        viewer = owner
    }
    val owner = viewer ?: return
    val error = uiText(R.string.app_functions_failed)
    SettingsSwitchRow(
        title = uiText(R.string.app_functions_assistants),
        description = uiText(R.string.app_functions_history),
        enabled = !pending,
        checked = enabled,
        onCheckedChange = { allow ->
            if (pending) return@SettingsSwitchRow
            pending = true
            // Withdraw local access immediately, even if Android cannot update its index.
            if (!allow) {
                history.setEnabled(owner, false)
                enabled = false
            }
            fun failed() {
                pending = false
                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            }
            val state = if (allow) AppFunctionManager.APP_FUNCTION_STATE_ENABLED
            else AppFunctionManager.APP_FUNCTION_STATE_DISABLED
            try {
                manager.setAppFunctionEnabled(
                    APP_FUNCTION_CONTINUE, state, context.mainExecutor,
                    object : OutcomeReceiver<Void?, Exception> {
                        override fun onResult(result: Void?) {
                            if (allow && !history.setEnabled(owner, true)) return failed()
                            enabled = allow
                            pending = false
                        }

                        override fun onError(error: Exception) = failed()
                    },
                )
            } catch (_: RuntimeException) {
                failed()
            }
        },
    )
}
