package me.yummydroid.app.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.yummydroid.app.DownloadCenter
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.animeShareIntent
import me.yummydroid.app.readyDataOrNull

@Composable
internal fun AndroidTitleActions(
    model: DetailsHeroModel,
    policy: DetailsHeroActionPolicy,
    actions: DetailsHeroActions,
    focus: DetailsHeroActionFocus,
    fullWidth: Boolean,
    onReset: () -> Unit,
) {
    val context = LocalContext.current
    val shareError = uiText(UiStringKey.CouldNotShareAnimeLink)
    val profile = model.auth.profile
    val mark = model.animeMark.readyDataOrNull()
    ClientTitleActions(
        animeId = model.details.id,
        viewerId = profile?.id,
        interactive = model.interactive,
        fullWidth = fullWidth,
        policy = policy,
        signedIn = model.showMarkPanel && profile != null,
        mark = mark,
        status = { dismiss ->
            ClientTitleStatusDialog(mark?.list, {
                if (profile != null) actions.onSelectListMark(it)
                else if (!model.auth.loading) actions.onOpenLogin()
            }, dismiss)
        },
        onFavorite = actions.onToggleFavorite,
        onSubscriptions = actions.onOpenSubscriptions,
        onPlay = { video, resumeMs ->
            if (resumeMs == null) actions.onPlayVideo(video) else actions.onPlayVideoAt(video, resumeMs)
        },
        onEpisodes = actions.onJumpEpisodes,
        download = { selected, dismiss ->
            val queue by DownloadCenter.state.collectAsStateWithLifecycle()
            DownloadPlanDialog(
                animeId = model.details.id,
                animeTitle = model.details.title,
                videos = model.downloadVideos,
                selectedVideo = selected,
                queued = queue.queuedVideoIds(model.details.id, profile?.id, model.downloadVideos),
                selected = model.defaultDownloadQuality,
                onResolveSampledQualities = actions.onResolveSampledDownloadQualities,
                onConfirm = { plan ->
                    dismiss()
                    actions.onDownloadAllVideos(plan)
                },
                onDismiss = dismiss,
            )
        },
        onMaterials = actions.onOpenMaterials,
        onShare = {
            try {
                context.startActivity(animeShareIntent(model.details.id))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, shareError, Toast.LENGTH_SHORT).show()
            }
        },
        onReset = onReset,
        target = { index, _ -> with(focus) { Modifier.actionModifier(index) } },
        modalInput = { dismiss -> TitleModalInput(dismiss, actions.onRegisterModalInputActionHandler) },
    ) {
        if (model.showMarkPanel && model.animeMark is LoadState.Error) {
            InlineErrorMessage(message = model.animeMark.message)
            DialogActionButton(
                uiText(UiStringKey.Retry), actions.onRetry,
                modifier = with(focus) { Modifier.actionModifier(TitleToolId.Favorite.focus + 1) },
            )
        }
    }
}

@Composable
private fun TitleModalInput(dismiss: (() -> Unit)?, register: (((InputAction) -> Boolean)?) -> Unit) {
    val currentDismiss by rememberUpdatedState(dismiss)
    DisposableEffect(dismiss != null, register) {
        if (dismiss != null) {
            register { action ->
                if (action == InputAction.Back) currentDismiss?.invoke()
                action == InputAction.Back
            }
        } else register(null)
        onDispose { register(null) }
    }
}
