package me.yummydroid.app.ui

import me.yummydroid.app.data.DEFAULT_SEEK_SECONDS
import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.children
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.mediarouter.app.MediaRouteButton
import java.util.Locale
import kotlin.math.min
import me.yummydroid.app.MainActivityRuntime
import me.yummydroid.app.R
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isPlaybackOnlySource
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.matchesPlaybackMetadataSource
import me.yummydroid.app.player.PlayerChoices

private fun Context.needsLocalCastPermission() =
    Build.VERSION.SDK_INT >= 37 &&
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

class YummyCastRouteButton : MediaRouteButton {
    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) :
        super(context, attrs, defStyleAttr)

    internal var servesLocalMedia = false
    internal var onConnectedClick: (() -> Boolean)? = null

    override fun performClick(): Boolean {
        if (onConnectedClick?.invoke() == true) {
            playSoundEffect(SoundEffectConstants.CLICK)
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
        // Downloaded episodes are served to the receiver by LocalCastMediaServer.
        if (servesLocalMedia && context.needsLocalCastPermission()) {
            val host = context.findActivity() as? MainActivityRuntime ?: return false
            host.requestLocalCastPermission {
                if (!isAttachedToWindow || !isShown || !isEnabled) return@requestLocalCastPermission
                if (!host.supportFragmentManager.isStateSaved) super.performClick()
            }
            return true
        }
        return super.performClick()
    }
}

internal data class PlayerCastControllerBinding(
    val title: String,
    val subtitle: String,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val selectionState: CastSelectionState,
    val onSelectVoice: (String) -> Unit,
    val onSelectSource: (String) -> Unit,
    val onSelectQuality: (String) -> Unit,
    val onSelectSpeed: (String) -> Unit = {},
    val onSelectEpisode: (String) -> Unit = {},
    val selectionPending: Boolean = false,
)

internal fun List<VideoVariant>.castVariants(): List<VideoVariant> =
    filterNot { it.isPlaybackOnlySource }

internal class CastEpisodeIndex(binding: PlayerControllerBinding) {
    private val groups = binding.groups
    private val video = binding.selectedVideo
    private val texts = binding.texts
    private val local = binding.isLocalPlayback
    private val castGroups = groups.mapValues { it.value.castVariants() }.filterValues { it.isNotEmpty() }
    val videos = castGroups.values.flatten()
    val voices = playerVoiceSelectionOptions(castGroups, video, texts)
    val subtitle: String
    val byKey: Map<String, VideoVariant>
    val menu: CastSelectionGroup?

    init {
        subtitle = video.playbackSubtitle(texts, videos, local)
        byKey = playerEpisodeQueue(video, videos, offlineOnly = local).episodes.associateBy { it.matchingEpisodeKey }
        menu = if (byKey.size < 2) null else CastSelectionGroup(
            title = texts.episodes,
            options = byKey.map { (key, item) -> CastSelectionOption(key, item.episodeTitle(texts.episode, texts.episodeFallback)) },
            selectedKey = video.matchingEpisodeKey,
        )
    }

    fun matches(binding: PlayerControllerBinding): Boolean =
        video == binding.selectedVideo && local == binding.isLocalPlayback &&
            texts == binding.texts && groups == binding.groups
}

private class CastPlaybackMenu(private val binding: PlayerControllerBinding) {
    val index = binding.castSession.episodeIndexFor(binding)
    // External links are local UI actions and cannot be sent to a Cast receiver.
    val voiceOptionsByKey = index.voices.filterNot { it.replacement?.isExternalVideo == true }
        .associateBy(PlayerVoiceSelectionOption::key)
    val sourceOptionsByKey = binding.sourceOptions.filterNot { it.video.isExternalVideo || it.video.isPlaybackOnlySource }
        .associateBy(SourceOption::key)
    val qualityMenu = with(binding) {
        // A retained frame can advertise the preceding episode's network tracks.
        val pending = selectionPending || !currentVideo.matchesPlaybackMetadataSource(selectedVideo)
        val online = if (pending || offlineMode) emptyList() else qualityOptions.filter {
            it.height > 0 && !it.key.startsWith("local:") &&
                (it.localFile == null || selectedVideo.offlineFiles.contains(it.localFile))
        }
        selectedVideo.playerQualityMenu(
            index.videos, online.map { SourceQuality(it.height, it.bitrate) }, offlineMode, requestedQuality,
            stream.selectedVideoHeight ?: online.firstOrNull { it.matchesSelectedQualityKey(selectedQualityKey) }?.height,
            resolving = pending,
        )
    }
    val qualityOptionsByKey = qualityMenu.options.takeIf { it.size > 1 }.orEmpty()

    fun selectionState(context: Context) = with(binding) {
        CastSelectionState(
            episodes = index.menu,
            seekSeconds = settings.seekSeconds,
            subtitle = index.subtitle,
            skipOpeningsAndEndings = settings.skipOpeningsAndEndings,
            autoplayNextEpisode = settings.autoplayNextEpisode,
            hasPreviousEpisode = previousVideo != null,
            hasNextEpisode = nextVideo != null,
            speed = CastSelectionGroup(
                title = context.getString(R.string.player_speed),
                options = if (playbackPlayer.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
                    PlayerSpeed.entries.map { CastSelectionOption(it.name, it.title) }
                } else emptyList(),
                selectedKey = settings.playerSpeed.name,
            ),
            voice = CastSelectionGroup(
                title = texts.voice,
                options = voiceOptionsByKey.values.map { option -> CastSelectionOption(option.key, option.label) },
                selectedKey = selectedKey,
            ),
            source = CastSelectionGroup(
                title = texts.source,
                options = sourceOptionsByKey.values.map { option -> CastSelectionOption(option.key, option.label) },
                selectedKey = selectedSourceKey,
            ),
            quality = CastSelectionGroup(
                title = texts.quality,
                options = qualityOptionsByKey.map { (key, choice) ->
                    val label = choice.quality.title
                    val downloaded = choice.video.isOfflineAvailable && choice.quality.height != null
                    CastSelectionOption(key, if (downloaded) "$label • ${texts.downloaded}" else label)
                },
                selectedKey = qualityMenu.selected?.takeIf(qualityOptionsByKey::containsKey),
                controlText = qualityMenu.title ?: texts.quality,
            ),
        )
    }
}

internal fun PlayerControllerBinding.toCastControllerBinding(
    context: Context,
    chooseVoiceSource: (List<VideoVariant>) -> Unit,
): PlayerCastControllerBinding {
    val menu = CastPlaybackMenu(this)
    return PlayerCastControllerBinding(
        title = animeTitle,
        subtitle = menu.index.subtitle,
        hasPrevious = previousVideo != null,
        hasNext = nextVideo != null,
        selectionPending = selectionPending,
        onPrevious = {
            previousVideo?.let { video ->
                performCastPlaybackSelection(context, video)
            }
        },
        onNext = {
            nextVideo?.let { video ->
                performCastPlaybackSelection(context, video)
            }
        },
        selectionState = menu.selectionState(context),
        onSelectEpisode = { key ->
            menu.index.byKey[key]?.let { video ->
                performCastPlaybackSelection(context, video)
            }
        },
        onSelectSpeed = { key ->
            PlayerSpeed.fromName(key)?.let { speed -> onSettingsChange(settings.copy(playerSpeed = speed)) }
        },
        onSelectVoice = { key ->
            menu.voiceOptionsByKey[key]?.replacement?.let { voice ->
                val choices = PlayerChoices(selectedVideo, menu.index.videos).sourceChoicesForVoice(voice)
                if (choices.isEmpty()) selectCastVoice(context, voice)
                else chooseVoiceSource(choices)
            }
        },
        onSelectSource = { key ->
            menu.sourceOptionsByKey[key]?.let { option ->
                performCastPlaybackSelection(context, option.video)
            }
        },
        onSelectQuality = { key ->
            menu.qualityOptionsByKey[key]?.let { choice ->
                performCastPlaybackSelection(context, choice.video, choice.quality)
            }
        },
    )
}

internal fun PlayerControllerBinding.selectCastVoice(context: Context, voice: VideoVariant) {
    performCastPlaybackSelection(context, voice)
}

private fun PlayerControllerBinding.performCastPlaybackSelection(
    context: Context,
    video: VideoVariant,
    quality: PreferredQuality? = null,
) {
    if (video.isPlaybackOnlySource || video.isExternalVideo) return

    // A session started with an online stream can switch to Local from either remote.
    if (video.isOfflineAvailable && context.needsLocalCastPermission()) {
        val host = context.findActivity() as? MainActivityRuntime ?: return
        val onGranted = castSession.forCurrentReceiver {
            if (castSession.isRemotePlayback.value && !host.isDestroyed && !host.isFinishing) onCastSelection(video, quality)
        } ?: return
        host.requestLocalCastPermission(onGranted)
    } else {
        onCastSelection(video, quality)
    }
}

internal class PlayerCastController(
    private val context: Context,
    private val player: Player,
    private val deviceName: String,
    private var binding: PlayerCastControllerBinding,
    private val onStopCasting: () -> Unit,
    private val onDismissed: (PlayerCastController) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: Dialog? = null
    private var selectionMenu: PopupWindow? = null
    private var seeking = false
    private var cleanedUp = false

    private lateinit var positionText: TextView
    private lateinit var durationText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var seekBackButton: ImageButton
    private lateinit var seekForwardButton: ImageButton
    private lateinit var playPauseButton: ImageButton

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refreshProgress()
        }
    }

    private val progressUpdate = Runnable { refreshProgress() }

    private fun refreshProgress() {
        handler.removeCallbacks(progressUpdate)
        if (cleanedUp) return
        updatePlaybackState()
        if (player.isPlaying && !seeking) handler.postDelayed(progressUpdate, PROGRESS_UPDATE_INTERVAL_MS)
    }

    fun show() {
        if (dialog != null) return
        val content = LayoutInflater.from(context).inflate(
            R.layout.player_cast_controller_dialog,
            FrameLayout(context),
            false,
        )
        bindContent(content)
        bindEpisode(content)
        dialog = Dialog(context, R.style.Theme_YummyDroid_MediaRouteDialog).apply {
            setContentView(content)
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setCanceledOnTouchOutside(true)
            setOnDismissListener { cleanup() }
            show()
            window?.setLayout(fitControllerWidth(content), ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.CENTER)
        }
        player.addListener(playerListener)
        refreshProgress()
    }

    fun dismiss() {
        dialog?.dismiss() ?: cleanup()
    }

    fun updateBinding(next: PlayerCastControllerBinding) {
        val previous = binding
        binding = next
        if (previous.selectionPending != next.selectionPending) refreshProgress()
        if (previous.title != next.title || previous.subtitle != next.subtitle ||
            previous.hasNext != next.hasNext || previous.hasPrevious != next.hasPrevious ||
            previous.selectionState != next.selectionState
        ) dialog?.window?.decorView?.let(::bindEpisode)
    }

    private fun bindEpisode(content: View) {
        val step = binding.selectionState.seekSeconds
        content.findViewById<ImageButton>(R.id.cast_controller_seek_back).apply {
            contentDescription = context.getString(R.string.player_seek_seconds, -step)
            setImageResource(if (step == DEFAULT_SEEK_SECONDS) R.drawable.ic_player_seek_back else android.R.drawable.ic_media_rew)
        }
        content.findViewById<ImageButton>(R.id.cast_controller_seek_forward).apply {
            contentDescription = context.getString(R.string.player_seek_seconds, step)
            setImageResource(if (step == DEFAULT_SEEK_SECONDS) R.drawable.ic_player_seek_forward else android.R.drawable.ic_media_ff)
        }
        bindSelector(content, R.id.cast_controller_episodes, CastSelectionType.Episode)
        bindSelector(content, R.id.cast_controller_quality, CastSelectionType.Quality)
        bindSelector(content, R.id.cast_controller_voice, CastSelectionType.Voice)
        bindSelector(content, R.id.cast_controller_source, CastSelectionType.Source)
        bindSelector(content, R.id.cast_controller_speed, CastSelectionType.Speed)
        content.findViewById<TextView>(R.id.cast_controller_title).text = binding.title
        content.findViewById<TextView>(R.id.cast_controller_subtitle).apply {
            text = binding.subtitle
            visibility = if (binding.subtitle.isBlank()) View.GONE else View.VISIBLE
        }
        content.findViewById<ImageButton>(R.id.cast_controller_previous).apply {
            visibility = if (binding.hasPrevious) View.VISIBLE else View.INVISIBLE
            isEnabled = binding.hasPrevious
        }
        content.findViewById<ImageButton>(R.id.cast_controller_next).apply {
            visibility = if (binding.hasNext) View.VISIBLE else View.INVISIBLE
            isEnabled = binding.hasNext
        }
    }

    private fun bindSelector(content: View, id: Int, type: CastSelectionType) {
        val anchor = content.findViewById<View>(id)
        val group = binding.selectionState.group(type)
        val selected = group.options.firstOrNull { it.key == group.selectedKey }
        val visible = group.options.size > 1 || (type == CastSelectionType.Quality && group.options.isNotEmpty())
        if (!visible && anchor.hasFocus()) playPauseButton.requestFocus()
        anchor.visibility = if (visible) View.VISIBLE else View.GONE
        anchor.contentDescription = listOfNotNull(group.title, selected?.label).joinToString(": ")
        if (anchor is TextView) anchor.text = group.controlText ?: selected?.label ?: group.title
        anchor.setOnClickListener {
            selectionMenu?.dismiss()
            val popup = CastSelectionMenu(dialog?.context ?: context, anchor)
            group.options.forEachIndexed { index, option ->
                popup.menu.add(0, index, index, option.label).isChecked = option.key == group.selectedKey
            }
            popup.menu.setGroupCheckable(0, true, true)
            popup.setOnMenuItemClickListener { item ->
                selectionMenu?.dismiss()
                val key = group.options[item.itemId].key
                dispatchCastSelectionCommand(CastSelectionCommand(type, key), binding)
            }
            selectionMenu = popup.showInDialog { window ->
                if (selectionMenu === window) {
                    selectionMenu = null
                    if (!cleanedUp && anchor.isShown) anchor.requestFocus()
                }
            }
        }
    }

    private fun bindContent(content: View) {
        content.findViewById<TextView>(R.id.cast_controller_device).text =
            deviceName.ifBlank { context.getString(R.string.player_cast) }
        positionText = content.findViewById(R.id.cast_controller_position)
        durationText = content.findViewById(R.id.cast_controller_duration)
        seekBar = content.findViewById<SeekBar>(R.id.cast_controller_seek).apply {
            max = SEEK_BAR_MAX
            setOnKeyListener { _, keyCode, event ->
                val direction = when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> return@setOnKeyListener false
                }
                if (event.action == KeyEvent.ACTION_DOWN && isEnabled) {
                    seekStep(forward = direction > 0)
                }
                true
            }
            setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        if (fromUser) positionText.text = formatDuration(progressPosition(progress))
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar) {
                        seeking = true
                        refreshProgress()
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar) {
                        if (seekBar.isEnabled && canSeek(player.duration.validDuration())) {
                            player.seekTo(progressPosition(seekBar.progress))
                        }
                        seeking = false
                        refreshProgress()
                    }
                },
            )
        }
        seekBackButton = content.findViewById(R.id.cast_controller_seek_back)
        seekForwardButton = content.findViewById(R.id.cast_controller_seek_forward)
        seekBackButton.setOnClickListener { seekStep(forward = false) }
        seekForwardButton.setOnClickListener { seekStep(forward = true) }
        playPauseButton = content.findViewById<ImageButton>(R.id.cast_controller_play_pause).apply {
            setOnClickListener {
                if (player.playWhenReady) player.pause() else player.play()
            }
        }
        content.findViewById<ImageButton>(R.id.cast_controller_previous).setOnClickListener {
            binding.onPrevious()
            dismiss()
        }
        content.findViewById<ImageButton>(R.id.cast_controller_next).setOnClickListener {
            binding.onNext()
            dismiss()
        }
        content.findViewById<View>(R.id.cast_controller_stop).setOnClickListener {
            onStopCasting()
            dismiss()
        }
    }

    private fun canSeek(duration: Long): Boolean =
        !binding.selectionPending && duration > 0L && player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE &&
            player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)

    private fun seekStep(forward: Boolean) {
        if (cleanedUp || seeking || !canSeek(player.duration.validDuration())) return
        val delta = binding.selectionState.seekSeconds * if (forward) 1000L else -1000L
        val target = (player.currentPosition + delta).coerceIn(0L, player.duration.validDuration())
        if (target == player.currentPosition) return
        player.seekTo(target)
        refreshProgress()
    }

    private fun updatePlaybackState() {
        if (!this::seekBar.isInitialized) return
        val duration = player.duration.validDuration()
        val position = player.currentPosition.coerceAtLeast(0L).coerceAtMost(duration.coerceAtLeast(0L))
        val seekable = canSeek(duration)
        seekBackButton.isEnabled = seekable && !seeking
        seekForwardButton.isEnabled = seekable && !seeking
        if (!seeking) {
            seekBar.isEnabled = seekable
            seekBar.progress = if (duration > 0L) {
                ((position.toDouble() / duration.toDouble()) * SEEK_BAR_MAX).toInt()
            } else {
                0
            }
            positionText.text = formatDuration(position)
        }
        durationText.text = formatDuration(duration)
        playPauseButton.setImageResource(
            if (player.playWhenReady) R.drawable.ic_pip_pause else R.drawable.ic_pip_play,
        )
    }

    private fun progressPosition(progress: Int): Long {
        val duration = player.duration.validDuration()
        if (duration <= 0L) return 0L
        return (duration.toDouble() * progress.toDouble() / SEEK_BAR_MAX.toDouble()).toLong()
    }

    private fun cleanup() {
        if (cleanedUp) return
        cleanedUp = true
        selectionMenu?.dismiss()
        selectionMenu = null
        handler.removeCallbacks(progressUpdate)
        player.removeListener(playerListener)
        dialog = null
        onDismissed(this)
    }

    private fun fitControllerWidth(content: View): Int {
        val displayWidth = context.resources.displayMetrics.widthPixels
        // The list of selectors can change while the dialog is open. Keep all touch targets intact.
        val selectors = content.findViewById<ViewGroup>(R.id.cast_controller_selectors)
        val controlsWidth = selectors.children.sumOf { it.layoutParams.width }
        val inset = ((displayWidth - controlsWidth) / 4).coerceAtLeast(0)
        val panel = selectors.parent as View
        val padding = min(panel.paddingLeft, inset)
        panel.setPadding(padding, panel.paddingTop, padding, panel.paddingBottom)
        return min(displayWidth - 2 * min(context.dp(14), inset), context.dp(440)).coerceAtLeast(1)
    }
}

private fun Long.validDuration(): Long {
    return takeUnless { it == C.TIME_UNSET || it < 0L } ?: 0L
}

private fun formatDuration(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

private fun Context.dp(value: Int): Int {
    return (value * resources.displayMetrics.density).toInt()
}

private const val SEEK_BAR_MAX = 1_000
private const val PROGRESS_UPDATE_INTERVAL_MS = 500L
