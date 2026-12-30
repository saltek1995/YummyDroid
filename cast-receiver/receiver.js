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
            const video = payload?.video;
            const source = video?.skipSegments;
            if (source !== this.source || video !== this.video || durationMs !== this.durationMs) {
                this.video = video;
                this.source = source;
                this.durationMs = durationMs;
                this.segments = normalizeSegments(source, durationMs);
                const key = playbackBindingKey(payload, this.segments);
                if (key !== this.bindingKey) {
                    this.bindingKey = key;
                    this.dismissedKeys.clear();
                    this.clearActivePrompt(false);
                }
                this.renderTimelineSegments(this.segments, durationMs);
            }
            this.currentPositionMs = Math.max(0, Number(currentPositionMs) || 0);
            this.skipEnabled = payload?.skipOpeningsAndEndings !== false;
            if (!this.activePrompt && (!this.skipEnabled || !this.segments.length)) return;
            this.poll();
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

    function normalizeSegments(value, durationMs) {
        const duration = Number(durationMs) || 0;
        const unique = new Map();
        if (!Array.isArray(value)) return [];
        for (const candidate of value) {
            const kind = String(candidate?.kind || '').toLowerCase();
            const rawStartMs = Number(candidate?.startMs);
            const rawEndMs = Number(candidate?.endMs);
            if (!Number.isFinite(rawStartMs) || !Number.isFinite(rawEndMs)) continue;
            const startMs = Math.max(0, Math.min(duration > 0 ? duration : rawStartMs, rawStartMs));
            const endMs = Math.max(0, Math.min(duration > 0 ? duration : rawEndMs, rawEndMs));
            if (endMs <= startMs) continue;
            const key = `${kind}:${startMs}:${endMs}`;
            unique.set(key, { kind, startMs, endMs, key });
        }
        return Array.from(unique.values()).sort((left, right) =>
            left.startMs - right.startMs || left.endMs - right.endMs || left.kind.localeCompare(right.kind));
    }

    function playbackBindingKey(payload, segments) {
        const video = payload?.video || {};
        return [
            video.animeId,
            video.id,
            video.episode,
            video.dubbing,
            video.player,
            segments.map((segment) => segment.key).join(';'),
        ].join('|');
    }

    function hasUsefulSkip(segment, positionMs) {
        const startMs = segment.activeStartMs ?? segment.startMs;
        const endMs = segment.targetEndMs ?? segment.endMs;
        return positionMs >= startMs && positionMs < endMs && endMs - positionMs > MIN_REMAINING_MS;
    }

    function connectedCluster(segments, seed) {
        const sameKind = segments.filter((segment) => segment.kind === seed.kind);
        let startMs = seed.startMs;
        let endMs = seed.endMs;
        let changed = true;
        while (changed) {
            changed = false;
            for (const segment of sameKind) {
                const connected = segment.startMs <= endMs + CLUSTER_TOLERANCE_MS &&
                    segment.endMs + CLUSTER_TOLERANCE_MS >= startMs;
                if (!connected) continue;
                const expandedStart = Math.min(startMs, segment.startMs);
                const expandedEnd = Math.max(endMs, segment.endMs);
                if (expandedStart !== startMs || expandedEnd !== endMs) changed = true;
                startMs = expandedStart;
                endMs = expandedEnd;
            }
        }
        return sameKind.filter((segment) =>
            segment.startMs <= endMs + CLUSTER_TOLERANCE_MS &&
            segment.endMs + CLUSTER_TOLERANCE_MS >= startMs);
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
const selectionState = {
    episode: { title: 'Серии', options: [], selectedKey: null },
    speed: { title: 'Скорость', options: [], selectedKey: null },
    voice: { title: 'Озвучка', options: [], selectedKey: null },
    source: { title: 'Источник', options: [], selectedKey: null },
    quality: { title: 'Качество', options: [], selectedKey: null },
};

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

function canSeek(total) {
    if (!playerData.media || playbackPhase !== 'active' || !Number.isFinite(total) || total <= 0) return false;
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

function updateSelectionControls() {
    for (const type of SELECTION_TYPES) {
        const group = selectionState[type];
        const button = selectionControls[type];
        const label = selectedOption(group)?.label || '';
        if (type === 'quality') setText(button, group.controlText || label.split(' • ')[0]);
        button.hidden = !hasSelectionMenu(type);
        button.disabled = button.hidden;
        button.setAttribute('aria-label', label ? `${group.title}: ${label}` : group.title);
    }
}

function receiverPlaybackPresentation() {
    const state = playerData.state || cast.framework.ui.State.LAUNCHING;
    const hasMedia = Boolean(playerData.media);
    const durationSeconds = Number(playerData.duration);
    const total = Number.isFinite(durationSeconds) && durationSeconds > 0 ? durationSeconds : 0;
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

function updateInterface() {
    const payload = playbackPayload();
    const current = Number(playerData.currentTime) || 0;
    const presentation = receiverPlaybackPresentation();
    const { isIdle, isLoading, isPlaying, total } = presentation;
    skipController?.update(playerData.media && playbackPhase === 'active' ? payload : null, current * 1_000, total * 1_000);
    const showControls = shouldShowReceiverControls(isIdle, isPlaying);

    receiver.classList.toggle('receiver--idle', isIdle);
    receiver.classList.toggle('receiver--loading', isLoading);
    receiver.classList.toggle('receiver--failed', playbackPhase === 'failed');
    receiver.classList.toggle('receiver--playing', isPlaying);
    receiver.classList.toggle('receiver--controls-visible', showControls);

    // CAF emits ANY_CHANGE for every position tick, including when the UI is hidden.
    // Always process the skip state above, but leave the hidden DOM untouched.
    if (!showControls && controlsRendered && !selectionDirty) return;
    controlsRendered = true;
    setText(title, playerData.title || payload?.animeTitle || 'YummyDroid');
    const subtitleText = mediaSubtitle(payload);
    setText(subtitle, subtitleText);
    if (subtitle.hidden !== !subtitleText) subtitle.hidden = !subtitleText;
    if (selectionDirty) {
        updateSelectionControls();
        selectionDirty = false;
    }

    setText(duration, formatTime(total));
    if (!timelineSeeking) {
        setText(currentTime, formatTime(seekTarget ?? current));
        updateTimeline(seekTarget ?? current, total);
    }
    updatePlaybackControls(payload, presentation);
    if (showControls) restoreAvailableControlFocus(presentation);
}

function seekStepSeconds(payload = playbackPayload()) {
    const step = payload?.seekSeconds;
    return Number.isSafeInteger(step) && step > 0 && step <= 60 ? step : 10;
}

function updatePlaybackControls(payload, { hasMedia, needsSelection, isPlaying, total }) {
    const episodes = episodeAvailability(payload);
    previousButton.hidden = !episodes.previous || !activeSenderId;
    previousButton.disabled = previousButton.hidden;
    nextButton.hidden = !episodes.next || !activeSenderId;
    nextButton.disabled = nextButton.hidden;

    const subtitles = subtitleState();
    captionsButton.hidden = !subtitles.available;
    captionsButton.disabled = !subtitles.available;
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

function restoreAvailableControlFocus({ isLoading, needsSelection, interactive }) {
    if (!selectionMenu.hidden) return;
    const active = document.activeElement;
    if (active?.disabled || active?.hidden || (skipControls.hidden && (active === skipButton || active === watchButton))) {
        focusPrimaryControl();
        return;
    }
    // A seek can briefly buffer. Keep the remote on the selected step button.
    if (active === seekBackButton || active === seekForwardButton) return;
    const centerControlUnavailable = (isLoading || needsSelection) && availableCenterButtons().includes(active);
    const focusMissing = active === document.body && interactive;
    if (centerControlUnavailable || focusMissing) {
        focusPrimaryControl();
    }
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
        .filter((button) => !button.hidden && !button.disabled);
}

function availableSkipButtons() {
    return skipController?.buttons || [];
}

function availableBottomControls() {
    const { episode, quality, source, voice, speed } = selectionControls;
    return [episode, quality, source, voice, captionsButton, speed]
        .filter((button) => !button.hidden && !button.disabled);
}

function preferredSelectionControl() {
    const sourceControl = selectionControls.source;
    if (!sourceControl.hidden && !sourceControl.disabled) return sourceControl;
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
        const episodeControl = [nextButton, previousButton].find((button) => !button.hidden && !button.disabled);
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

function receiverNavigationRows() {
    const skipButtons = availableSkipButtons();
    const bottomControls = availableBottomControls();
    const seekControl = timeline.disabled ? null : timeline;
    const controls = [...availableCenterButtons(), ...bottomControls];
    const playbackControl = playbackPhase === 'ended' ? primaryPlaybackControl()
        : playPauseButton.disabled ? preferredSelectionControl() || controls[0] : playPauseButton;
    return [
        { controls: [stopCastingButton], ArrowDown: skipButtons[0] || seekControl || playbackControl },
        { controls: skipButtons, ArrowUp: stopCastingButton, ArrowDown: seekControl || playbackControl },
        { controls: seekControl ? [seekControl] : [], ArrowUp: skipButtons[0] || stopCastingButton, ArrowDown: playbackControl },
        { controls, ArrowUp: seekControl || skipButtons[0] ||
            (document.activeElement !== playbackControl && playbackControl) || stopCastingButton },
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

function normalizeSelectionGroup(value, fallbackTitle) {
    const options = Array.isArray(value?.options)
        ? value.options
            .map((option) => ({
                key: String(option?.key || '').trim(),
                label: String(option?.label || '').trim(),
            }))
            .filter((option) => option.key && option.label)
        : [];
    return {
        title: String(value?.title || fallbackTitle).trim() || fallbackTitle,
        options,
        selectedKey: value?.selectedKey == null ? null : String(value.selectedKey),
        controlText: String(value?.controlText || '').trim(),
    };
}

function applySelectionState(message) {
    selectionDirty = true;
    playbackOverrides = {};
    if (Number.isSafeInteger(message.seekSeconds)) playbackOverrides.seekSeconds = message.seekSeconds;
    for (const key of ['skipOpeningsAndEndings', 'autoplayNextEpisode', 'hasPreviousEpisode', 'hasNextEpisode']) {
        if (typeof message[key] === 'boolean') playbackOverrides[key] = message[key];
    }
    selectionSubtitle = String(message.subtitle || '').trim();
    selectionState.episode = normalizeSelectionGroup(message.episodes, 'Серии');
    selectionState.speed = normalizeSelectionGroup(message.speed, 'Скорость');
    selectionState.voice = normalizeSelectionGroup(message.voice, 'Озвучка');
    selectionState.source = normalizeSelectionGroup(message.source, 'Источник');
    selectionState.quality = normalizeSelectionGroup(message.quality, 'Качество');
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

function dismissInterfaceForBack() {
    if (openSelectionType) {
        closeSelectionMenu();
        return true;
    }
    if (controlsAreVisible()) {
        hideControls();
        return true;
    }
    return false;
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
    if (active?.tagName === 'BUTTON' && !active.disabled && !active.hidden) {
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

window.addEventListener('keydown', (event) => {
    const key = normalizedRemoteKey(event);
    if (event.repeat && (key === 'Back' || key === 'Enter' || event.key === 'MediaPlayPause')) {
        consumeKeyEvent(event);
        return;
    }
    if (NAVIGATION_KEYS.has(key)) {
        consumeKeyEvent(event);
        requestControls();
        skipController.cancelAutoCountdown();
        if (openSelectionType) moveSelectionMenuFocus(key);
        else moveFocus(key);
        return;
    }
    if (key === 'Back') {
        consumeKeyEvent(event);
        if (!dismissInterfaceForBack()) stopReceiverApplication();
        return;
    }
    if (key === 'Enter') {
        consumeKeyEvent(event);
        activateFocusedControl();
        return;
    }
    if (event.key === 'MediaPlayPause') {
        consumeKeyEvent(event);
        togglePlayback();
    } else if (event.key === 'MediaPlay') {
        playerManager.play();
    } else if (event.key === 'MediaPause') {
        playerManager.pause();
    }
}, true);

window.addEventListener('keyup', (event) => {
    const key = normalizedRemoteKey(event);
    if (
        NAVIGATION_KEYS.has(key) ||
        key === 'Enter' ||
        key === 'Back' ||
        event.key === 'MediaPlayPause'
    ) {
        consumeKeyEvent(event);
    }
}, true);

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
