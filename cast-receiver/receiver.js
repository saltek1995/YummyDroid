'use strict';

(function registerYummyCastSkipController(global) {
    const COUNTDOWN_SECONDS = 8;
    const MIN_REMAINING_MS = 1_500;
    const CLUSTER_TOLERANCE_MS = 2_000;
    const SKIP_LABEL = '\u041f\u0440\u043e\u043f\u0443\u0441\u0442\u0438\u0442\u044c';
    const WATCH_LABEL = '\u0421\u043c\u043e\u0442\u0440\u0435\u0442\u044c';

    class YummyCastSkipController {
        constructor(options) {
            this.controls = options.controls;
            this.skipButton = options.skipButton;
            this.watchButton = options.watchButton;
            this.timeline = options.timeline;
            this.seekTo = options.seekTo;
            this.onPromptShown = options.onPromptShown;
            this.onPromptDismissed = options.onPromptDismissed;
            this.bindingKey = '';
            this.markerKey = '';
            this.segments = [];
            this.dismissedKeys = new Set();
            this.activePrompt = null;
            this.currentPositionMs = 0;
            this.skipEnabled = true;

            this.skipButton.addEventListener('click', () => this.skipActivePrompt());
            this.watchButton.addEventListener('click', () => this.watchActivePrompt());
            this.watchButton.textContent = WATCH_LABEL;
            this.countdownTimer = null;
        }

        get visible() {
            return !this.controls.hidden;
        }

        get buttons() {
            return this.visible ? [this.skipButton, this.watchButton] : [];
        }

        update(payload, currentPositionMs, durationMs) {
            this.bindSegments(payload?.video, durationMs);
            this.currentPositionMs = Math.max(0, Number(currentPositionMs) || 0);
            this.skipEnabled = payload?.skipOpeningsAndEndings !== false;
            if (!this.activePrompt && (!this.skipEnabled || !this.segments.length)) return;
            this.poll();
        }

        bindSegments(video, durationMs) {
            const source = video?.skipSegments;
            if (source === this.source && video === this.video && durationMs === this.durationMs) return;
            this.video = video;
            this.source = source;
            this.durationMs = durationMs;
            this.segments = normalizeSegments(source, durationMs);
            const key = playbackBindingKey(video, this.segments);
            if (key !== this.bindingKey) {
                this.bindingKey = key;
                this.dismissedKeys.clear();
                this.clearActivePrompt(false);
            }
            this.renderTimelineSegments(this.segments, durationMs);
        }

        cancelAutoCountdown() {
            if (!this.activePrompt?.autoSkipEnabled) return;
            clearTimeout(this.countdownTimer);
            this.countdownTimer = null;
            this.activePrompt.autoSkipEnabled = false;
            this.skipButton.textContent = SKIP_LABEL;
        }

        dismissForInterfaceHide() {
            if (this.activePrompt) this.clearActivePrompt(true);
        }

        poll() {
            if (!this.skipEnabled || this.segments.length === 0) {
                this.clearActivePrompt(false);
                return;
            }
            if (this.activePrompt) {
                if (!hasUsefulSkip(this.activePrompt, this.currentPositionMs)) {
                    this.clearActivePrompt(false);
                    return;
                }
                this.updateCountdown();
                return;
            }
            const segment = this.segments.find((candidate) =>
                !this.dismissedKeys.has(candidate.key) && hasUsefulSkip(candidate, this.currentPositionMs));
            if (segment) this.showPrompt(segment);
        }

        showPrompt(segment) {
            const cluster = connectedCluster(this.segments, segment);
            const now = Date.now();
            this.activePrompt = {
                activeStartMs: Math.min(...cluster.map((item) => item.startMs)),
                targetEndMs: Math.max(...cluster.map((item) => item.endMs)),
                dismissKeys: cluster.map((item) => item.key),
                deadlineMs: now + COUNTDOWN_SECONDS * 1_000,
                autoSkipEnabled: true,
            };
            this.controls.hidden = false;
            this.updateCountdown(now);
            this.onPromptShown();
        }

        updateCountdown(now = Date.now()) {
            const prompt = this.activePrompt;
            if (!prompt?.autoSkipEnabled) return;
            const remainingMs = prompt.deadlineMs - now;
            if (remainingMs <= 0) {
                this.skipActivePrompt();
                return;
            }
            const seconds = Math.min(COUNTDOWN_SECONDS, Math.ceil(remainingMs / 1_000));
            const label = `${SKIP_LABEL} ${seconds}`;
            if (this.skipButton.textContent !== label) this.skipButton.textContent = label;
            if (this.countdownTimer === null) {
                this.countdownTimer = setTimeout(() => {
                    this.countdownTimer = null;
                    this.poll();
                }, remainingMs - (seconds - 1) * 1_000);
            }
        }

        skipActivePrompt() {
            const prompt = this.activePrompt;
            if (!prompt) return;
            const targetEndMs = prompt.targetEndMs;
            this.clearActivePrompt(true);
            if (this.currentPositionMs < targetEndMs) this.seekTo(targetEndMs);
            this.onPromptDismissed();
        }

        watchActivePrompt() {
            if (!this.activePrompt) return;
            this.clearActivePrompt(true);
            this.onPromptDismissed();
        }

        clearActivePrompt(markDismissed) {
            clearTimeout(this.countdownTimer);
            this.countdownTimer = null;
            if (markDismissed && this.activePrompt) {
                this.activePrompt.dismissKeys.forEach((key) => this.dismissedKeys.add(key));
            }
            this.activePrompt = null;
            if (!this.controls.hidden) this.controls.hidden = true;
            if (this.skipButton.textContent !== SKIP_LABEL) this.skipButton.textContent = SKIP_LABEL;
        }

        renderTimelineSegments(segments, durationMs) {
            const duration = Number(durationMs) || 0;
            const markerKey = `${duration}|${segments.map((segment) => segment.key).join(';')}`;
            if (markerKey === this.markerKey) return;
            this.markerKey = markerKey;
            const gradients = duration > 0
                ? segments.map((segment) => {
                    const start = segment.startMs * 100 / duration;
                    const end = segment.endMs * 100 / duration;
                    return `linear-gradient(to right, transparent ${start}%, ` +
                        `var(--skip-zone) ${start}%, var(--skip-zone) ${end}%, transparent ${end}%)`;
                })
                : [];
            this.timeline.style.setProperty('--timeline-segments', gradients.join(', ') || 'none');
        }
    }

    function normalizeSegment(candidate, limit) {
        const start = Number(candidate?.startMs);
        const end = Number(candidate?.endMs);
        if (!Number.isFinite(start) || !Number.isFinite(end)) return null;
        const startMs = Math.max(0, Math.min(limit, start));
        const endMs = Math.max(0, Math.min(limit, end));
        if (endMs <= startMs) return null;
        const kind = String(candidate.kind || '').toLowerCase();
        return { kind, startMs, endMs, key: `${kind}:${startMs}:${endMs}` };
    }

    function normalizeSegments(value, durationMs) {
        if (!Array.isArray(value)) return [];
        const limit = durationMs > 0 ? Number(durationMs) : Infinity;
        const unique = new Map();
        for (const candidate of value) {
            const segment = normalizeSegment(candidate, limit);
            if (segment) unique.set(segment.key, segment);
        }
        return Array.from(unique.values()).sort((left, right) =>
            left.startMs - right.startMs || left.endMs - right.endMs || left.kind.localeCompare(right.kind));
    }

    function playbackBindingKey(video, segments) {
        const { animeId, id, episode, dubbing, player } = video || {};
        return [
            animeId, id, episode, dubbing, player,
            segments.map((segment) => segment.key).join(';'),
        ].join('|');
    }

    function hasUsefulSkip(segment, positionMs) {
        const startMs = segment.activeStartMs ?? segment.startMs;
        const endMs = segment.targetEndMs ?? segment.endMs;
        return positionMs >= startMs && positionMs < endMs && endMs - positionMs > MIN_REMAINING_MS;
    }

    function connectedCluster(segments, seed) {
        // Segments are ordered by start time. Once the seed's cluster ends,
        // no later mark can bridge the gap.
        const cluster = [];
        let endMs = 0;
        for (const segment of segments) {
            if (segment.kind !== seed.kind) continue;
            if (segment.startMs > endMs + CLUSTER_TOLERANCE_MS) {
                if (segment.startMs > seed.startMs) break;
                cluster.length = 0;
            }
            cluster.push(segment);
            endMs = Math.max(endMs, segment.endMs);
        }
        return cluster;
    }

    global.YummyCastSkipController = YummyCastSkipController;
})(window);


const context = cast.framework.CastReceiverContext.getInstance();
const playerManager = context.getPlayerManager();
const playerData = new cast.framework.ui.PlayerData();
const playerDataBinder = new cast.framework.ui.PlayerDataBinder(playerData);
const receiver = document.getElementById('receiver');
const media = document.getElementById('media');
const title = document.getElementById('media-title');
const subtitle = document.getElementById('media-subtitle');
const stopCastingButton = document.getElementById('stop-casting');
const currentTime = document.getElementById('current-time');
const duration = document.getElementById('duration');
const timeline = document.getElementById('timeline');
const skipControls = document.getElementById('skip-controls');
const skipButton = document.getElementById('skip-segment');
const watchButton = document.getElementById('watch-segment');
const previousButton = document.getElementById('previous');
const nextButton = document.getElementById('next');
const seekBackButton = document.getElementById('seek-back');
const seekForwardButton = document.getElementById('seek-forward');
const captionsButton = document.getElementById('captions');
const playPauseButton = document.getElementById('play-pause');
const selectionMenu = document.getElementById('selection-menu');
const selectionMenuTitle = document.getElementById('selection-menu-title');
const selectionOptions = document.getElementById('selection-options');

const seekPreview = document.getElementById('seek-preview');
const selectionControls = {
    episode: document.getElementById('select-episode'),
    quality: document.getElementById('select-quality'),
    source: document.getElementById('select-source'),
    voice: document.getElementById('select-voice'),
    speed: document.getElementById('speed'),
};

let selectionSubtitle = '';
let selectionState = selectionGroups({});

let timelineSeeking = false;
let seekTarget = null;
let seekPreviewTimer = null;
let playbackOverrides = {};
let controlsRendered = false;
let selectionDirty = true;
let controlsVisibleUntil = 0;
let controlsVisibilityTimer = null;
let activeSenderId;
let selectionStateSenderId;
let openSelectionType;
let selectionPendingTimer = null;
let pendingSelection = null;
let episodeChangePendingTimer = null;
let autoAdvanceRequested = false;
let playbackPhase = 'active';
let lastPlaybackPayload = null;
let receiverStopping = false;
let receiverStopNotified = false;
let controlsDismissed = false;
let skipController;

const CONTROL_VISIBILITY_MS = 5_000;
const CONTROL_NAMESPACE = 'urn:x-cast:me.yummydroid.control';
const RECEIVER_SUPPORTED_COMMANDS =
    cast.framework.messages.Command.ALL_BASIC_MEDIA |
    cast.framework.messages.Command.STREAM_TRANSFER;
const NAVIGATION_KEYS = new Set(['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown']);
const SELECTION_TYPES = Object.keys(selectionControls);
const REMOTE_KEY_BY_CODE = new Map([
    [4, 'Back'],
    [8, 'Back'],
    [13, 'Enter'],
    [23, 'Enter'],
    [27, 'Back'],
    [37, 'ArrowLeft'],
    [38, 'ArrowUp'],
    [39, 'ArrowRight'],
    [40, 'ArrowDown'],
    [66, 'Enter'],
    [461, 'Back'],
    [10009, 'Back'],
]);

function formatTime(seconds) {
    const totalSeconds = Math.max(0, Math.floor(Number(seconds) || 0));
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);
    const remainder = totalSeconds % 60;
    if (hours > 0) {
        return `${hours}:${String(minutes).padStart(2, '0')}:${String(remainder).padStart(2, '0')}`;
    }
    return `${minutes}:${String(remainder).padStart(2, '0')}`;
}

function playbackPayload() {
    // Keep the completed episode available when CAF clears media, but never
    // apply that episode's metadata to a different media object without it.
    if (playerData.media) {
        lastPlaybackPayload = playerData.media.customData?.yummydroid || null;
    }
    return lastPlaybackPayload ? { ...lastPlaybackPayload, ...playbackOverrides } : null;
}

function mediaSubtitle(payload) {
    if (selectionSubtitle) return selectionSubtitle;
    if (playerData.subtitle) return playerData.subtitle;
    if (playerData.metadata?.subtitle) return playerData.metadata.subtitle;
    const parts = [payload?.video?.dubbing, mediaSource(payload), payload?.video?.episode]
        .map((value) => String(value || '').trim())
        .filter(Boolean);
    return parts.join(' • ');
}

function mediaSource(payload) {
    return String(payload?.video?.player || '').replace(/^Player\s+/i, '').trim();
}

function episodeAvailability(payload) {
    return {
        previous: payload?.hasPreviousEpisode === true,
        next: payload?.hasNextEpisode === true,
    };
}

function hasInteractiveSender() {
    return Boolean(activeSenderId);
}

function publishReceiverMediaCommands(broadcastStatus = true) {
    playerManager.setSupportedMediaCommands(RECEIVER_SUPPORTED_COMMANDS, broadcastStatus);
}

function activateRemoteNavigation() {
    publishReceiverMediaCommands();
    requestControls();
    requestAnimationFrame(() => {
        if (controlsAreVisible() && document.activeElement === document.body) focusPrimaryControl();
    });
}

function playbackNeedsSelection(
    state = playerData.state || cast.framework.ui.State.LAUNCHING,
    hasMedia = Boolean(playerData.media),
    total = Number(playerData.duration) || 0,
    interactive = hasInteractiveSender(),
) {
    if (!interactive) return false;
    if (playbackPhase !== 'active' || !hasMedia) return true;
    const notReady = ['LAUNCHING', 'LOADING', 'BUFFERING', 'IDLE']
        .some((name) => state === cast.framework.ui.State[name]);
    return notReady && total <= 0;
}

function subtitleState() {
    const textTracksManager = playerManager.getTextTracksManager();
    const tracks = textTracksManager.getTracks();
    return {
        available: tracks.length > 0,
        active: textTracksManager.getActiveIds().length > 0,
    };
}

function bufferedPosition(total) {
    const ranges = media.buffered;
    return total > 0 && ranges.length ? Math.min(total, ranges.end(ranges.length - 1)) : 0;
}

function hasActiveMedia() {
    return Boolean(playerData.media) && playbackPhase === 'active';
}

function validDuration(seconds) {
    return Number.isFinite(seconds) && seconds > 0;
}

function canSeek(total) {
    if (!hasActiveMedia() || !validDuration(total)) return false;
    const commands = playerManager.getSupportedMediaCommands?.() ?? RECEIVER_SUPPORTED_COMMANDS;
    return (commands & cast.framework.messages.Command.SEEK) !== 0;
}

function updateTimeline(current, total) {
    if (timelineSeeking) return;
    const progress = total > 0 ? Math.round((current / total) * 1000) : 0;
    const clampedProgress = Math.max(0, Math.min(1000, progress));
    const buffered = total > 0
        ? Math.max(clampedProgress, Math.round((bufferedPosition(total) / total) * 1000))
        : 0;
    const clampedBuffered = Math.max(0, Math.min(1000, buffered));
    timeline.value = String(clampedProgress);
    timeline.style.setProperty('--timeline-progress', `${clampedProgress / 10}%`);
    timeline.style.setProperty('--timeline-buffered', `${clampedBuffered / 10}%`);
}

function selectedOption(group) {
    return group.options.find((option) => option.key === group.selectedKey) || group.options[0] || null;
}

function hasSelectionMenu(type) {
    return selectionState[type].options.length >= (type === 'quality' ? 1 : 2);
}

function setControlAvailable(button, available) {
    button.hidden = !available;
    button.disabled = !available;
}

function updateSelectionControls() {
    for (const type of SELECTION_TYPES) {
        const group = selectionState[type];
        const button = selectionControls[type];
        const label = selectedOption(group)?.label || '';
        if (type === 'quality') setText(button, group.controlText || label.split(' • ')[0]);
        setControlAvailable(button, hasSelectionMenu(type));
        button.setAttribute('aria-label', label ? `${group.title}: ${label}` : group.title);
    }
}

function receiverPlaybackPresentation() {
    const state = playerData.state || cast.framework.ui.State.LAUNCHING;
    const hasMedia = Boolean(playerData.media);
    const durationSeconds = Number(playerData.duration);
    const total = validDuration(durationSeconds) ? durationSeconds : 0;
    const interactive = hasInteractiveSender();
    const needsSelection = playbackNeedsSelection(state, hasMedia, total, interactive);
    const isIdle = !interactive && (
        state === cast.framework.ui.State.LAUNCHING ||
        (state === cast.framework.ui.State.IDLE && !hasMedia)
    );
    const isLoading = receiverIsLoading(state, interactive, hasMedia);
    const isPlaying = state === cast.framework.ui.State.PLAYING;
    return { hasMedia, total, interactive, needsSelection, isIdle, isLoading, isPlaying };
}

function receiverIsLoading(state, interactive, hasMedia) {
    if ((pendingSelection && pendingSelection.type !== 'speed') || episodeChangePendingTimer !== null) return true;
    if (playbackPhase !== 'active') return false;
    if (interactive && !hasMedia) return true;
    return state === cast.framework.ui.State.LOADING || state === cast.framework.ui.State.BUFFERING;
}

function shouldShowReceiverControls(isIdle, isPlaying) {
    if (isIdle || controlsDismissed) return false;
    return Boolean(playerData.displayStatus) ||
        !isPlaying ||
        !selectionMenu.hidden ||
        skipController?.visible ||
        Date.now() < controlsVisibleUntil;
}

function setText(element, text) {
    if (element.textContent !== text) element.textContent = text;
}

function updateReceiverClasses({ isIdle, isLoading, isPlaying }, showControls) {
    receiver.classList.toggle('receiver--idle', isIdle);
    receiver.classList.toggle('receiver--loading', isLoading);
    receiver.classList.toggle('receiver--failed', playbackPhase === 'failed');
    receiver.classList.toggle('receiver--playing', isPlaying);
    receiver.classList.toggle('receiver--controls-visible', showControls);
}

function updateMediaDescription(payload) {
    setText(title, playerData.title || payload?.animeTitle || 'YummyDroid');
    const subtitleText = mediaSubtitle(payload);
    setText(subtitle, subtitleText);
    if (subtitle.hidden !== !subtitleText) subtitle.hidden = !subtitleText;
}

function updateInterface() {
    const payload = playbackPayload();
    const current = Number(playerData.currentTime) || 0;
    const presentation = receiverPlaybackPresentation();
    const { isIdle, isPlaying, total } = presentation;
    skipController?.update(hasActiveMedia() ? payload : null, current * 1_000, total * 1_000);
    const showControls = shouldShowReceiverControls(isIdle, isPlaying);
    updateReceiverClasses(presentation, showControls);

    // CAF emits ANY_CHANGE for every position tick, including when the UI is hidden.
    // Always process the skip state above, but leave the hidden DOM untouched.
    if (!showControls && controlsRendered && !selectionDirty) return;
    controlsRendered = true;
    updateMediaDescription(payload);
    if (selectionDirty) {
        updateSelectionControls();
        selectionDirty = false;
    }

    updatePlaybackTime(current, total);
    updatePlaybackControls(payload, presentation);
    if (showControls) restoreAvailableControlFocus(presentation);
}

function updatePlaybackTime(current, total) {
    setText(duration, formatTime(total));
    if (timelineSeeking) return;
    const position = seekTarget ?? current;
    setText(currentTime, formatTime(position));
    updateTimeline(position, total);
}

function seekStepSeconds(payload = playbackPayload()) {
    const step = payload?.seekSeconds;
    return Number.isSafeInteger(step) && step > 0 && step <= 60 ? step : 10;
}

function updatePlaybackControls(payload, { hasMedia, needsSelection, isPlaying, total, interactive }) {
    const episodes = episodeAvailability(payload);
    setControlAvailable(previousButton, interactive && episodes.previous);
    setControlAvailable(nextButton, interactive && episodes.next);

    const subtitles = subtitleState();
    setControlAvailable(captionsButton, subtitles.available);
    captionsButton.setAttribute('aria-pressed', String(subtitles.active));

    const seekable = canSeek(total);
    timeline.disabled = !seekable;
    const step = seekStepSeconds(payload);
    setText(document.getElementById('seek-step'), String(step));
    seekBackButton.setAttribute('aria-label', `Назад на ${step} с`);
    seekForwardButton.setAttribute('aria-label', `Вперёд на ${step} с`);
    seekBackButton.disabled = !seekable;
    seekForwardButton.disabled = !seekable;
    playPauseButton.disabled = !hasMedia || needsSelection;
    const playLabel = isPlaying ? 'Пауза' : 'Воспроизвести';
    playPauseButton.setAttribute('aria-label', playLabel);
}

function controlIsAvailable(control) {
    return !control.hidden && !control.disabled;
}

function focusNeedsRestoring(active, { isLoading, needsSelection, interactive }) {
    if (!controlIsAvailable(active)) return true;
    if (active === document.body) return interactive;
    if (active === skipButton || active === watchButton) return skipControls.hidden;
    // A seek can briefly buffer. Keep the remote on the selected step button.
    return (isLoading || needsSelection) && [previousButton, playPauseButton, nextButton].includes(active);
}

function restoreAvailableControlFocus(presentation) {
    const active = document.activeElement;
    if (selectionMenu.hidden && active && focusNeedsRestoring(active, presentation)) focusPrimaryControl();
}

function requestControls(refresh = true) {
    controlsDismissed = false;
    controlsVisibleUntil = Date.now() + CONTROL_VISIBILITY_MS;
    if (controlsVisibilityTimer !== null) clearTimeout(controlsVisibilityTimer);
    controlsVisibilityTimer = setTimeout(() => {
        controlsVisibilityTimer = null;
        updateInterface();
    }, CONTROL_VISIBILITY_MS);
    if (refresh) updateInterface();
}

function hideControls() {
    controlsDismissed = true;
    controlsVisibleUntil = 0;
    if (controlsVisibilityTimer !== null) clearTimeout(controlsVisibilityTimer);
    controlsVisibilityTimer = null;
    skipController?.dismissForInterfaceHide();
    document.activeElement?.blur?.();
    updateInterface();
}

function controlsAreVisible() {
    return receiver.classList.contains('receiver--controls-visible');
}

function availableCenterButtons() {
    return [previousButton, seekBackButton, playPauseButton, seekForwardButton, nextButton]
        .filter(controlIsAvailable);
}

function availableSkipButtons() {
    return skipController?.buttons || [];
}

function availableBottomControls() {
    const { episode, quality, source, voice, speed } = selectionControls;
    return [episode, quality, source, voice, captionsButton, speed].filter(controlIsAvailable);
}

function preferredSelectionControl() {
    const sourceControl = selectionControls.source;
    if (controlIsAvailable(sourceControl)) return sourceControl;
    return availableBottomControls()[0];
}

function focusPrimaryControl() {
    if (!selectionMenu.hidden) {
        const rows = Array.from(selectionOptions.querySelectorAll('button'));
        if (rows.includes(document.activeElement)) return;
        const selectedKey = selectionState[openSelectionType]?.selectedKey;
        const selectedRow = rows.find((row) => row.dataset.selectionKey === selectedKey);
        (selectedRow || rows[0])?.focus();
        return;
    }
    primaryPlaybackControl()?.focus();
}

function primaryPlaybackControl() {
    const skipControlsAvailable = availableSkipButtons();
    if (skipControlsAvailable.length > 0) return skipControlsAvailable[0];
    if (playbackPhase === 'ended') {
        const episodeControl = [nextButton, previousButton].find(controlIsAvailable);
        if (episodeControl) return episodeControl;
    }
    const selectionControl = preferredSelectionControl();
    if (
        playPauseButton.disabled ||
        playbackNeedsSelection() ||
        receiver.classList.contains('receiver--loading')
    ) {
        return selectionControl;
    }
    return playPauseButton;
}

function moveFocusInRow(controls, active, offset) {
    const index = controls.indexOf(active);
    const targetIndex = Math.max(0, Math.min(controls.length - 1, index + offset));
    controls[targetIndex]?.focus();
}

function navigationPlaybackControl(controls) {
    if (playbackPhase === 'ended') return primaryPlaybackControl();
    if (!playPauseButton.disabled) return playPauseButton;
    return preferredSelectionControl() || controls[0];
}

function receiverNavigationRows() {
    const skipButtons = availableSkipButtons();
    const seekRow = timeline.disabled ? [] : [timeline];
    const controls = [...availableCenterButtons(), ...availableBottomControls()];
    const playbackControl = navigationPlaybackControl(controls);
    const belowSkip = seekRow[0] || playbackControl;
    const abovePlayback = [seekRow[0], skipButtons[0], playbackControl, stopCastingButton]
        .find((target) => target && target !== document.activeElement);
    return [
        { controls: [stopCastingButton], ArrowDown: skipButtons[0] || belowSkip },
        { controls: skipButtons, ArrowUp: stopCastingButton, ArrowDown: belowSkip },
        { controls: seekRow, ArrowUp: skipButtons[0] || stopCastingButton, ArrowDown: playbackControl },
        { controls, ArrowUp: abovePlayback },
    ];
}

function moveFocus(key) {
    const active = document.activeElement;
    const row = receiverNavigationRows().find((candidate) => candidate.controls.includes(active));
    if (!row) {
        focusPrimaryControl();
        return true;
    }
    if (key === 'ArrowLeft' || key === 'ArrowRight') {
        const offset = key === 'ArrowLeft' ? -1 : 1;
        if (active === timeline) seekBy(offset * seekStepSeconds());
        else moveFocusInRow(row.controls, active, offset);
    } else {
        row[key]?.focus();
    }
    return NAVIGATION_KEYS.has(key);
}

function togglePlayback() {
    if (playerData.state === cast.framework.ui.State.PLAYING) {
        playerManager.pause();
    } else {
        playerManager.play();
    }
}

function requestEpisodeChange(direction) {
    const availability = episodeAvailability(playbackPayload());
    if (!activeSenderId || !availability[direction]) return false;
    setEpisodeChangePending();
    context.sendCustomMessage(CONTROL_NAMESPACE, activeSenderId, {
        type: 'episode-navigation',
        direction,
    });
    return true;
}

function requestAutomaticNextEpisode(event) {
    if (event.endedReason !== cast.framework.events.EndedReason.END_OF_STREAM) return;
    playbackPhase = 'ended';
    const payload = playbackPayload();
    if (payload?.autoplayNextEpisode !== true || payload?.hasNextEpisode !== true) {
        requestControls();
        focusPrimaryControl();
        return;
    }
    if (autoAdvanceRequested) {
        requestControls();
        focusPrimaryControl();
        return;
    }
    if (requestEpisodeChange('next')) {
        autoAdvanceRequested = true;
        requestControls();
    }
    focusPrimaryControl();
}

function toggleCaptions() {
    const textTracksManager = playerManager.getTextTracksManager();
    const activeIds = textTracksManager.getActiveIds();
    if (activeIds.length > 0) {
        textTracksManager.setActiveByIds([]);
        return;
    }
    const firstTrack = textTracksManager.getTracks()[0];
    if (firstTrack) textTracksManager.setActiveByIds([firstTrack.trackId]);
}

function clearSeekPreview() {
    clearTimeout(seekPreviewTimer);
    seekTarget = null;
    timelineSeeking = false;
    seekPreview.hidden = true;
}

function showSeekPreview(target, total) {
    clearTimeout(seekPreviewTimer);
    seekPreview.hidden = false;
    seekPreview.style.left = `${100 * target / total}%`;
    seekPreview.textContent = formatTime(target);
    currentTime.textContent = seekPreview.textContent;
    timeline.style.setProperty('--timeline-progress', `${100 * target / total}%`);
}

function seekToTarget(target, total) {
    if (!canSeek(total) || !Number.isFinite(target)) return;
    timelineSeeking = false;
    seekTarget = Math.max(0, Math.min(total, target));
    showSeekPreview(seekTarget, total);
    updateTimeline(seekTarget, total);
    seekPreviewTimer = setTimeout(() => {
        clearSeekPreview();
        updateInterface();
    }, 850);
    playerManager.seek(seekTarget);
}

function seekBy(seconds) {
    const current = seekTarget ?? (Number(playerData.currentTime) || 0);
    seekToTarget(current + seconds, Number(playerData.duration));
}

function selectionText(value) {
    return String(value || '').trim();
}

function normalizeSelectionOptions(options) {
    if (!Array.isArray(options)) return [];
    return options
        .map((option) => ({ key: selectionText(option?.key), label: selectionText(option?.label) }))
        .filter((option) => option.key && option.label);
}

function normalizeSelectionGroup(value, fallbackTitle) {
    return {
        title: selectionText(value?.title) || fallbackTitle,
        options: normalizeSelectionOptions(value?.options),
        selectedKey: value?.selectedKey == null ? null : String(value.selectedKey),
        controlText: selectionText(value?.controlText),
    };
}

function selectionGroups(message) {
    return {
        episode: normalizeSelectionGroup(message.episodes, 'Серии'),
        speed: normalizeSelectionGroup(message.speed, 'Скорость'),
        voice: normalizeSelectionGroup(message.voice, 'Озвучка'),
        source: normalizeSelectionGroup(message.source, 'Источник'),
        quality: normalizeSelectionGroup(message.quality, 'Качество'),
    };
}

function senderPlaybackOverrides(message) {
    const overrides = {};
    if (Number.isSafeInteger(message.seekSeconds)) overrides.seekSeconds = message.seekSeconds;
    for (const key of ['skipOpeningsAndEndings', 'autoplayNextEpisode', 'hasPreviousEpisode', 'hasNextEpisode']) {
        if (typeof message[key] === 'boolean') overrides[key] = message[key];
    }
    return overrides;
}

function applySelectionState(message) {
    selectionDirty = true;
    playbackOverrides = senderPlaybackOverrides(message);
    selectionSubtitle = selectionText(message.subtitle);
    selectionState = selectionGroups(message);
    if (
        pendingSelection &&
        selectionState[pendingSelection.type]?.selectedKey === pendingSelection.key
    ) {
        clearSelectionPending();
    }
    if (openSelectionType) {
        if (!hasSelectionMenu(openSelectionType)) closeSelectionMenu();
        else renderSelectionMenu(openSelectionType);
    }
    updateInterface();
}

function setSelectionPending(type, key) {
    pendingSelection = { type, key };
    if (selectionPendingTimer !== null) clearTimeout(selectionPendingTimer);
    selectionPendingTimer = setTimeout(() => {
        selectionPendingTimer = null;
        pendingSelection = null;
        updateInterface();
    }, 20_000);
    updateInterface();
}

function clearSelectionPending() {
    pendingSelection = null;
    if (selectionPendingTimer !== null) clearTimeout(selectionPendingTimer);
    selectionPendingTimer = null;
}

function setEpisodeChangePending() {
    if (episodeChangePendingTimer !== null) clearTimeout(episodeChangePendingTimer);
    episodeChangePendingTimer = setTimeout(() => {
        episodeChangePendingTimer = null;
        updateInterface();
    }, 20_000);
    updateInterface();
}

function clearEpisodeChangePending() {
    if (episodeChangePendingTimer !== null) clearTimeout(episodeChangePendingTimer);
    episodeChangePendingTimer = null;
}

function renderSelectionMenu(type, focusedKey = document.activeElement?.dataset?.selectionKey) {
    const group = selectionState[type];
    // Keep a bounded number of DOM nodes even for very long episode lists.
    const focused = group.options.findIndex((option) => option.key === focusedKey);
    const center = focused >= 0 ? focused : group.options.findIndex((option) => option.key === group.selectedKey);
    const first = Math.max(0, Math.min(center - 15, group.options.length - 31));
    selectionMenuTitle.textContent = group.title;
    selectionOptions.replaceChildren();
    for (const option of group.options.slice(first, first + 31)) {
        const button = document.createElement('button');
        button.className = 'receiver__selection-option';
        button.type = 'button';
        button.textContent = option.label;
        button.dataset.selectionKey = option.key;
        button.setAttribute('role', 'option');
        button.setAttribute('aria-selected', String(option.key === group.selectedKey));
        button.addEventListener('click', () => requestPlaybackSelection(type, option.key));
        selectionOptions.appendChild(button);
    }
    const anchor = selectionControls[type].getBoundingClientRect();
    const margin = anchor.width * 14 / 48;
    const rightLimit = receiver.clientWidth - selectionMenu.offsetWidth - margin;
    const left = anchor.left + (anchor.width - selectionMenu.offsetWidth) / 2;
    selectionMenu.style.left = `${Math.max(margin, Math.min(left, rightLimit))}px`;
    selectionMenu.style.bottom = `${receiver.clientHeight - anchor.top + anchor.height * 10 / 48}px`;
    selectionOptions.children[Math.max(0, center - first)]?.focus();
}

function openSelectionMenu(type) {
    if (!selectionState[type] || !hasSelectionMenu(type)) return;
    openSelectionType = type;
    selectionMenu.hidden = false;
    renderSelectionMenu(type);
    requestControls();
}

function closeSelectionMenu() {
    const type = openSelectionType;
    openSelectionType = undefined;
    selectionMenu.hidden = true;
    selectionOptions.replaceChildren();
    if (type) selectionControls[type].focus();
    requestControls();
}

function moveSelectionMenuFocus(key) {
    const rows = Array.from(selectionOptions.querySelectorAll('button'));
    if (rows.length === 0) return true;
    const currentIndex = Math.max(0, rows.indexOf(document.activeElement));
    if (NAVIGATION_KEYS.has(key)) {
        const offset = key === 'ArrowUp' || key === 'ArrowLeft' ? -1 : 1;
        const row = rows[currentIndex + offset];
        if (row) {
            row.focus();
        } else {
            const options = selectionState[openSelectionType].options;
            const index = options.findIndex((option) => option.key === rows[currentIndex].dataset.selectionKey);
            const next = options[index + offset];
            if (next) renderSelectionMenu(openSelectionType, next.key);
        }
        document.activeElement.scrollIntoView({ block: 'nearest' });
    }
    return true;
}

function requestPlaybackSelection(type, key) {
    if (!activeSenderId) return;
    const group = selectionState[type];
    if (!group || !group.options.some((option) => option.key === key)) return;
    if (group.selectedKey === key) {
        closeSelectionMenu();
        return;
    }
    context.sendCustomMessage(CONTROL_NAMESPACE, activeSenderId, {
        type: 'playback-selection',
        selectionType: type,
        key,
    });
    closeSelectionMenu();
    setSelectionPending(type, key);
}

function requestSelectionState() {
    if (!activeSenderId || selectionStateSenderId === activeSenderId) return;
    selectionStateSenderId = activeSenderId;
    context.sendCustomMessage(CONTROL_NAMESPACE, activeSenderId, {
        type: 'selection-state-request',
    });
}

function setActiveSender(senderId) {
    if (activeSenderId === senderId) return;
    activeSenderId = senderId;
    selectionDirty = true;
    // Playback policy belongs to the loaded item. REQUEST_LOAD clears it for the next one.
    selectionSubtitle = '';
    selectionStateSenderId = undefined;
    clearSelectionPending();
    clearEpisodeChangePending();
    for (const type of SELECTION_TYPES) {
        selectionState[type] = normalizeSelectionGroup(null, selectionState[type].title);
    }
    openSelectionType = undefined;
    selectionMenu.hidden = true;
    selectionOptions.replaceChildren();
}

function parseControlMessage(data) {
    if (typeof data !== 'string') return data;
    try {
        return JSON.parse(data);
    } catch (_) {
        return null;
    }
}

function notifySenderReceiverStopping() {
    if (receiverStopNotified || context.getSenders().length === 0) return;
    try {
        context.sendCustomMessage(CONTROL_NAMESPACE, undefined, {
            type: 'receiver-stopping',
        });
        receiverStopNotified = true;
    } catch (_) {
        // The Cast session can disappear before the receiver shutdown event arrives.
    }
}

function handleBack() {
    if (openSelectionType) closeSelectionMenu();
    else if (controlsAreVisible()) hideControls();
    else stopReceiverApplication();
}

function stopReceiverApplication() {
    if (receiverStopping) return;
    receiverStopping = true;
    clearSelectionPending();
    clearEpisodeChangePending();
    notifySenderReceiverStopping();
    context.stop();
}

function normalizedRemoteKey(event) {
    const aliases = {
        Accept: 'Enter',
        Back: 'Back',
        Backspace: 'Back',
        BrowserBack: 'Back',
        Down: 'ArrowDown',
        Escape: 'Back',
        GoBack: 'Back',
        Left: 'ArrowLeft',
        OK: 'Enter',
        Right: 'ArrowRight',
        Select: 'Enter',
        Up: 'ArrowUp',
        ' ': 'Enter',
    };
    return aliases[event.key] || REMOTE_KEY_BY_CODE.get(Number(event.keyCode || event.which)) || event.key;
}

function activateFocusedControl() {
    requestControls();
    const active = document.activeElement;
    if (active?.tagName === 'BUTTON' && controlIsAvailable(active)) {
        active.click();
        return true;
    }
    focusPrimaryControl();
    return false;
}

function consumeKeyEvent(event) {
    event.preventDefault();
    event.stopPropagation();
    event.stopImmediatePropagation();
}

skipController = new window.YummyCastSkipController({
    controls: skipControls,
    skipButton,
    watchButton,
    timeline,
    seekTo: (positionMs) => playerManager.seek(positionMs / 1_000),
    onPromptShown: () => {
        requestControls(false);
        skipButton.focus();
    },
    onPromptDismissed: hideControls,
});

playPauseButton.addEventListener('click', () => {
    togglePlayback();
    requestControls();
});
for (const [button, direction] of [[seekBackButton, -1], [seekForwardButton, 1]]) {
    button.addEventListener('click', () => {
        skipController.cancelAutoCountdown();
        seekBy(direction * seekStepSeconds());
        requestControls();
    });
}
stopCastingButton.addEventListener('click', stopReceiverApplication);
previousButton.addEventListener('click', () => {
    requestEpisodeChange('previous');
    requestControls();
});
nextButton.addEventListener('click', () => {
    requestEpisodeChange('next');
    requestControls();
});
captionsButton.addEventListener('click', () => {
    toggleCaptions();
    requestControls();
});
for (const type of SELECTION_TYPES) {
    selectionControls[type].addEventListener('click', () => openSelectionMenu(type));
}

timeline.addEventListener('input', () => {
    skipController.cancelAutoCountdown();
    timelineSeeking = true;
    const total = Number(playerData.duration) || 0;
    if (total > 0) showSeekPreview(total * Number(timeline.value) / 1000, total);
});

timeline.addEventListener('change', () => {
    const total = Number(playerData.duration);
    clearSeekPreview();
    seekToTarget(total * Number(timeline.value) / 1000, total);
});

timeline.addEventListener('pointercancel', () => {
    clearSeekPreview();
    updateInterface();
});

function navigateReceiver(key) {
    requestControls();
    skipController.cancelAutoCountdown();
    if (openSelectionType) moveSelectionMenuFocus(key);
    else moveFocus(key);
}

const REMOTE_ACTIONS = new Map([
    ['Back', handleBack],
    ['Enter', activateFocusedControl],
    ['MediaPlayPause', togglePlayback],
    ['MediaPlay', () => playerManager.play()],
    ['MediaPause', () => playerManager.pause()],
]);

function captureRemoteKey(event) {
    const key = normalizedRemoteKey(event);
    const navigation = NAVIGATION_KEYS.has(key);
    const singlePress = key === 'Enter' || key === 'Back' || event.key === 'MediaPlayPause';
    if (navigation || singlePress) consumeKeyEvent(event);
    return { key, navigation, singlePress };
}

window.addEventListener('keydown', (event) => {
    const { key, navigation, singlePress } = captureRemoteKey(event);
    if (event.repeat && singlePress) return;
    if (navigation) navigateReceiver(key);
    else REMOTE_ACTIONS.get(key)?.();
}, true);

window.addEventListener('keyup', captureRemoteKey, true);

playerDataBinder.addEventListener(
    cast.framework.ui.PlayerDataEventType.ANY_CHANGE,
    updateInterface,
);

playerManager.addEventListener(
    cast.framework.events.EventType.REQUEST_LOAD,
    (event) => {
        setActiveSender(event.senderId);
        autoAdvanceRequested = false;
        playbackPhase = 'active';
        clearSeekPreview();
        controlsRendered = false;
        lastPlaybackPayload = null;
        skipController.update(null, 0, 0);
        selectionSubtitle = '';
        selectionStateSenderId = undefined;
        playbackOverrides = {};
        receiverStopNotified = false;
        clearEpisodeChangePending();
        activateRemoteNavigation();
        requestSelectionState();
    },
);

playerManager.addEventListener(
    cast.framework.events.EventType.ERROR,
    () => {
        playbackPhase = 'failed';
        clearSeekPreview();
        clearSelectionPending();
        clearEpisodeChangePending();
        activateRemoteNavigation();
    },
);

playerManager.addEventListener(
    cast.framework.events.EventType.PLAYING,
    () => {
        playbackPhase = 'active';
        clearSelectionPending();
        clearEpisodeChangePending();
        updateInterface();
    },
);

playerManager.addEventListener(
    cast.framework.events.EventType.MEDIA_FINISHED,
    requestAutomaticNextEpisode,
);

playerManager.addEventListener(
    cast.framework.events.EventType.REQUEST_STOP,
    stopReceiverApplication,
);

context.addCustomMessageListener(CONTROL_NAMESPACE, (event) => {
    const message = parseControlMessage(event.data);
    if (message?.type !== 'selection-state') return;
    if (activeSenderId && event.senderId !== activeSenderId) return;
    setActiveSender(event.senderId || activeSenderId);
    selectionStateSenderId = activeSenderId;
    applySelectionState(message);
});

context.addEventListener(
    cast.framework.system.EventType.SENDER_CONNECTED,
    (event) => {
        if (!activeSenderId) setActiveSender(event.senderId);
        receiverStopNotified = false;
        activateRemoteNavigation();
        requestSelectionState();
    },
);

context.addEventListener(
    cast.framework.system.EventType.SHUTDOWN,
    notifySenderReceiverStopping,
);

window.addEventListener('pagehide', notifySenderReceiverStopping);

context.addEventListener(
    cast.framework.system.EventType.SENDER_DISCONNECTED,
    (event) => {
        if (activeSenderId === event.senderId) {
            const nextSender = context.getSenders().find((sender) => sender.senderId !== event.senderId);
            setActiveSender(nextSender?.senderId);
            requestSelectionState();
            updateInterface();
        }
    },
);

const receiverOptions = new cast.framework.CastReceiverOptions();
const playbackConfig = new cast.framework.PlaybackConfig();
playbackConfig.autoResumeDuration = 5;
receiverOptions.playbackConfig = playbackConfig;
receiverOptions.mediaElement = media;
receiverOptions.customNamespaces = {
    [CONTROL_NAMESPACE]: cast.framework.system.MessageType.JSON,
};
receiverOptions.supportedCommands = RECEIVER_SUPPORTED_COMMANDS;
receiverOptions.versionCode = 10;

context.start(receiverOptions);
publishReceiverMediaCommands(false);
updateInterface();
