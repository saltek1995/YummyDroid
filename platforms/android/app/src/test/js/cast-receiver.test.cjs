const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

// Exercise the shipped receiver, including event wiring, without a Cast device.
function receiverHarness() {
    const events = new Map();
    const timers = new Map();
    const sent = [];
    const seeks = [];
    const elements = new Map();
    let timerId = 0;
    let intervals = 0;
    let timelineWrites = 0;
    let now = 1_000;
    const document = { activeElement: null };
    function element(id, tagName = 'BUTTON') {
        const classes = new Set();
        const callbacks = new Map();
        const result = {
            id, tagName, hidden: ['selection-menu', 'skip-controls'].includes(id), disabled: false,
            textContent: '', dataset: {}, children: [], attributes: {},
            buffered: { length: 0 },
            getBoundingClientRect: () => ({ left: 800, top: 488, width: 48, height: 48 }),
            clientWidth: 960, clientHeight: 540, offsetWidth: 160,
            style: { setProperty() { if (id === 'timeline') timelineWrites++; } },
            classList: {
                toggle(key, enabled) { enabled ? classes.add(key) : classes.delete(key); },
                contains(key) { return classes.has(key); },
            },
            setAttribute(key, value) { this.attributes[key] = value; },
            addEventListener(key, callback) { callbacks.set(key, callback); },
            focus() { if (!this.disabled && !this.hidden) document.activeElement = this; },
            blur() { document.activeElement = document.body; },
            click() { if (!this.disabled && !this.hidden) callbacks.get('click')?.(); },
            appendChild(child) { this.children.push(child); },
            replaceChildren() {
                if (this.children.includes(document.activeElement)) document.activeElement = document.body;
                this.children = [];
            },
            querySelectorAll() { return this.children; },
            scrollIntoView() {},
        };
        return result;
    }
    document.body = element('body', 'BODY');
    document.activeElement = document.body;
    document.getElementById = (id) => {
        if (!elements.has(id)) elements.set(id, element(id));
        return elements.get(id);
    };
    document.createElement = (tag) => element('', tag.toUpperCase());
    const register = (kind) => (key, callback) => events.set(`${kind}:${key}`, callback);
    const playerData = { state: 'LAUNCHING', media: null, currentTime: 0, duration: 0 };
    const playerManager = {
        getTextTracksManager: () => ({ getTracks: () => [], getActiveIds: () => [] }),
        setSupportedMediaCommands(commands) { this.supportedCommands = commands; },
        getSupportedMediaCommands() { return this.supportedCommands; },
        addEventListener: register('player'),
        setMessageInterceptor: register('interceptor'),
        seek: (position) => seeks.push(position),
        play() {}, pause() {},
    };
    const context = {
        getPlayerManager: () => playerManager,
        addCustomMessageListener: register('message'),
        addEventListener: register('system'),
        sendCustomMessage: (...args) => sent.push(args),
        getSenders: () => [], start() {}, stop() {},
    };
    const constants = new Proxy({}, { get: (_, name) => name });
    const sandbox = {
        document, console,
        Date: class extends Date { static now() { return now; } },
        setTimeout: (callback) => { const id = ++timerId; timers.set(id, callback); return id; },
        clearTimeout: (id) => timers.delete(id),
        setInterval() { intervals++; }, requestAnimationFrame: (callback) => callback(),
        addEventListener: register('window'),
        cast: { framework: {
            CastReceiverContext: { getInstance: () => context },
            CastReceiverOptions: class {}, PlaybackConfig: class {},
            ui: {
                State: constants, PlayerDataEventType: constants,
                PlayerData: function () { return playerData; },
                PlayerDataBinder: class { addEventListener(...args) { register('data')(...args); } },
            },
            events: { EventType: constants, EndedReason: constants },
            system: { EventType: constants, MessageType: constants },
            messages: { MessageType: constants, Command: { ALL_BASIC_MEDIA: 3, SEEK: 2, STREAM_TRANSFER: 4 } },
        } },
    };
    sandbox.window = sandbox;
    const runtime = vm.createContext(sandbox);
    const directory = resolve(__dirname, '../../../../../../cast-receiver');
    vm.runInContext(readFileSync(resolve(directory, 'receiver.js'), 'utf8'), runtime);
    return {
        playerData, document, sent, seeks, elements,
        work: () => ({ intervals, timelineWrites, timers: timers.size }),
        run: (source) => vm.runInContext(source, runtime),
        emit: (kind, event, payload = {}) => events.get(`${kind}:${event}`)?.(payload),
        advance: (milliseconds) => { now += milliseconds; },
    };
}

const selectionMessage = {
    type: 'selection-state',
    source: { options: [{ key: 'a', label: 'A' }, { key: 'b', label: 'B' }], selectedKey: 'a' },
};

function readyReceiver() {
    const receiver = receiverHarness();
    Object.assign(receiver.playerData, {
        state: 'PLAYING', duration: 100, currentTime: 10,
        media: { customData: { yummydroid: { animeTitle: 'Anime', hasNextEpisode: true } } },
    });
    receiver.emit('player', 'REQUEST_LOAD', { senderId: 'sender' });
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', { senderId: 'sender', data: selectionMessage });
    return receiver;
}

test('receiver starts idle and ready playback enables controls', () => {
    const idle = receiverHarness();
    assert.equal(idle.elements.get('receiver').classList.contains('receiver--idle'), true);
    const ready = readyReceiver();
    assert.equal(ready.elements.get('play-pause').disabled, false);
    assert.equal(ready.elements.get('next').hidden, false);
});

test('new media without app metadata cannot inherit the previous episode cache', () => {
    const receiver = readyReceiver();
    receiver.playerData.media = { contentId: 'another-video' };
    receiver.run('updateInterface()');
    assert.equal(receiver.run('playbackPayload()'), null);
    assert.equal(receiver.elements.get('next').hidden, true);
    assert.equal(receiver.elements.get('media-title').textContent, 'YummyDroid');
});

test('finished media retains its episode metadata when the media object is absent', () => {
    const receiver = readyReceiver();
    receiver.playerData.media = null;
    assert.equal(receiver.run('playbackPayload().animeTitle'), 'Anime');
});

test('Back dismissal does not refocus invisible playback controls', () => {
    const receiver = readyReceiver();
    receiver.run('hideControls()');
    assert.equal(receiver.elements.get('receiver').classList.contains('receiver--controls-visible'), false);
    assert.equal(receiver.document.activeElement, receiver.document.body);
});

test('failed load exits the buffering spinner while source selection stays available', () => {
    const receiver = readyReceiver();
    receiver.playerData.state = 'BUFFERING';
    receiver.emit('player', 'ERROR');
    assert.equal(receiver.elements.get('receiver').classList.contains('receiver--failed'), true);
    assert.equal(receiver.elements.get('receiver').classList.contains('receiver--loading'), false);
    assert.equal(receiver.elements.get('play-pause').disabled, true);
    assert.equal(receiver.elements.get('select-source').disabled, false);
    receiver.emit('player', 'PLAYING');
    assert.equal(receiver.elements.get('receiver').classList.contains('receiver--failed'), false);
});

test('with no seek row, failed playback navigates between the source and stop controls', () => {
    const receiver = readyReceiver();
    receiver.emit('player', 'ERROR');
    assert.equal(receiver.document.activeElement.id, 'select-source');
    receiver.emit('window', 'keydown', remoteKey('Up'));
    assert.equal(receiver.document.activeElement.id, 'stop-casting');
    receiver.emit('window', 'keydown', remoteKey('Down'));
    assert.equal(receiver.document.activeElement.id, 'select-source');
});

test('disconnect clears stale selection controls and pending commands', () => {
    const receiver = readyReceiver();
    receiver.run("requestPlaybackSelection('source', 'b')");
    receiver.emit('system', 'SENDER_DISCONNECTED', { senderId: 'sender' });
    assert.equal(receiver.elements.get('select-source').hidden, true);
    assert.equal(receiver.elements.get('receiver').classList.contains('receiver--loading'), false);
});

test('menu returns focus to the selected source if the focused option disappears', () => {
    const receiver = readyReceiver();
    receiver.run("openSelectionMenu('source')");
    receiver.elements.get('selection-options').children[1].focus();
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender',
        data: { ...selectionMessage, source: {
            options: [{ key: 'a', label: 'A' }, { key: 'c', label: 'C' }], selectedKey: 'c',
        } },
    });
    assert.equal(receiver.document.activeElement.dataset.selectionKey, 'c');
});

test('state refresh preserves the focused selection row', () => {
    const receiver = readyReceiver();
    receiver.run("openSelectionMenu('source')");
    receiver.elements.get('selection-options').children[1].focus();
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', { senderId: 'sender', data: selectionMessage });
    assert.equal(receiver.document.activeElement.dataset.selectionKey, 'b');
});

test('selection refresh filters invalid options and closes a depleted menu', () => {
    const receiver = readyReceiver();
    const update = (options) => receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender',
        data: {
            type: 'selection-state', hasNextEpisode: 'false', seekSeconds: '30',
            source: { title: '  ', options, selectedKey: 2 },
        },
    });
    const valid = [{ key: ' a ', label: ' A ' }, { key: 2, label: ' B ' }];
    update([null, { key: 'a', label: '  ' }, ...valid, { label: 'C' }]);
    const button = receiver.elements.get('select-source');
    assert.equal(button.attributes['aria-label'], 'Источник: B');
    assert.equal(receiver.elements.get('next').hidden, false);
    assert.equal(receiver.elements.get('seek-step').textContent, '10');
    button.click();
    assert.equal(receiver.elements.get('selection-options').children.length, 2);
    assert.equal(receiver.document.activeElement.dataset.selectionKey, '2');
    update([valid[0]]);
    assert.equal(receiver.elements.get('selection-menu').hidden, true);
    assert.equal(button.hidden, true);
    assert.equal(receiver.document.activeElement.id, 'play-pause');
});

test('stale sender updates cannot take ownership from the sender that loaded playback', () => {
    const receiver = readyReceiver();
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', { senderId: 'old-sender', data: selectionMessage });
    receiver.run("requestPlaybackSelection('source', 'b')");
    assert.equal(receiver.sent.at(-1)[1], 'sender');
});

test('episode navigation retains the wire command and seek is clamped', () => {
    const receiver = readyReceiver();
    assert.equal(receiver.run("requestEpisodeChange('next')"), true);
    const command = receiver.sent.at(-1);
    assert.equal(command[1], 'sender');
    assert.equal(command[2].type, 'episode-navigation');
    assert.equal(command[2].direction, 'next');
    receiver.run('seekBy(500)');
    receiver.run('seekBy(-500)');
    assert.deepEqual(receiver.seeks, [100, 0]);
});

test('D-pad follows center, timeline and selection rows with stable boundaries', () => {
    const receiver = readyReceiver();
    const focus = () => receiver.document.activeElement.id;
    receiver.playerData.media.customData.yummydroid.hasPreviousEpisode = true;
    receiver.emit('data', 'ANY_CHANGE');
    receiver.elements.get('play-pause').focus();
    receiver.run("moveFocus('ArrowLeft')");
    assert.equal(focus(), 'seek-back');
    receiver.run("moveFocus('ArrowLeft')");
    assert.equal(focus(), 'previous');
    receiver.run("moveFocus('ArrowRight'); moveFocus('ArrowRight')");
    assert.equal(focus(), 'play-pause');
    receiver.run("moveFocus('ArrowRight')");
    assert.equal(focus(), 'seek-forward');
    receiver.run("moveFocus('ArrowRight')");
    assert.equal(focus(), 'next');
    receiver.run("moveFocus('ArrowRight')");
    assert.equal(focus(), 'select-source');
    receiver.run("moveFocus('ArrowRight')");
    assert.equal(focus(), 'select-source');
    receiver.run("moveFocus('ArrowUp')");
    assert.equal(focus(), 'timeline');
    receiver.run("moveFocus('ArrowRight')");
    assert.deepEqual(receiver.seeks, [20]);
    receiver.run("moveFocus('ArrowDown')");
    assert.equal(focus(), 'play-pause');
});

test('step comes from the sender for buttons, timeline arrows and labels', () => {
    const receiver = readyReceiver();
    receiver.playerData.media.customData.yummydroid.seekSeconds = 30;
    receiver.run('updateInterface()');
    assert.equal(receiver.elements.get('seek-step').textContent, '30');
    receiver.elements.get('seek-forward').click();
    receiver.elements.get('timeline').focus();
    receiver.run("moveFocus('ArrowLeft')");
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender', data: { ...selectionMessage, seekSeconds: 5 },
    });
    receiver.elements.get('seek-back').click();
    assert.deepEqual(receiver.seeks, [40, 10, 5]);
    assert.equal(receiver.elements.get('seek-step').textContent, '5');
    assert.equal(receiver.run('seekStepSeconds({ seekSeconds: -2 })'), 10);
});

test('ten-second buttons accumulate and clamp seeks while retaining focus through buffering', () => {
    const receiver = readyReceiver();
    const press = (key) => receiver.emit('window', 'keydown', remoteKey(key));
    receiver.playerData.currentTime = 86;
    receiver.elements.get('play-pause').focus();
    press('ArrowRight');
    press('Enter');
    assert.equal(receiver.elements.get('seek-preview').textContent, '1:36');
    receiver.playerData.state = 'BUFFERING';
    receiver.emit('data', 'ANY_CHANGE');
    assert.equal(receiver.document.activeElement.id, 'seek-forward');
    press('Enter');
    receiver.playerData.state = 'PAUSED';
    press('ArrowLeft');
    press('ArrowLeft');
    press('Enter');
    receiver.emit('window', 'keydown', remoteKey('Enter', true));
    assert.deepEqual(receiver.seeks, [96, 100, 90]);
    assert.equal(receiver.document.activeElement.id, 'seek-back');
    assert.equal(receiver.elements.get('timeline').value, '900');
});

test('seek controls skip unavailable commands, invalid durations and failed media', () => {
    const receiver = readyReceiver();
    const back = receiver.elements.get('seek-back');
    const forward = receiver.elements.get('seek-forward');
    const checkDisabled = () => {
        for (const control of [back, forward, receiver.elements.get('timeline')]) {
            assert.equal(control.disabled, true);
        }
        back.click();
        forward.click();
        assert.deepEqual(receiver.seeks, []);
    };
    back.focus();
    receiver.run('playerManager.setSupportedMediaCommands(1)');
    back.click(); // The command disappeared before the next UI refresh.
    checkDisabled();
    assert.equal(receiver.document.activeElement.id, 'play-pause');
    receiver.run("moveFocus('ArrowRight')");
    assert.equal(receiver.document.activeElement.id, 'next');
    receiver.run('publishReceiverMediaCommands()');
    for (const duration of [0, -1, NaN, Infinity]) {
        receiver.playerData.duration = duration;
        receiver.emit('data', 'ANY_CHANGE');
        checkDisabled();
    }
    receiver.playerData.duration = 100;
    receiver.emit('data', 'ANY_CHANGE');
    assert.equal(back.disabled, false);
    assert.equal(forward.disabled, false);
    receiver.emit('player', 'ERROR');
    checkDisabled();
});

test('skip row joins navigation and cancellation stops automatic skipping', () => {
    const receiver = readyReceiver();
    receiver.playerData.media.customData.yummydroid.video = {
        id: 1, animeId: 10, episode: '1', skipSegments: [{ kind: 'opening', startMs: 0, endMs: 60_000 }],
    };
    receiver.run('updateInterface()');
    assert.equal(receiver.document.activeElement.id, 'skip-segment');
    receiver.run("moveFocus('ArrowRight')");
    assert.equal(receiver.document.activeElement.id, 'watch-segment');
    receiver.run("moveFocus('ArrowDown')");
    assert.equal(receiver.document.activeElement.id, 'timeline');
    receiver.run("moveFocus('ArrowUp')");
    assert.equal(receiver.document.activeElement.id, 'skip-segment');
    receiver.run("moveFocus('ArrowDown'); moveFocus('ArrowDown')");
    assert.equal(receiver.document.activeElement.id, 'play-pause');
    receiver.run('skipController.cancelAutoCountdown()');
    receiver.advance(9_000);
    receiver.run('skipController.poll()');
    assert.deepEqual(receiver.seeks, []);
    receiver.run('skipController.skipActivePrompt()');
    assert.deepEqual(receiver.seeks, [60]);
});

test('skip bounds are finite, unique, clamped and clustered only with nearby marks of the same kind', () => {
    const receiver = readyReceiver();
    const segment = (startMs, endMs, kind = 'opening') => ({ kind, startMs, endMs });
    receiver.playerData.media.customData.yummydroid.video = {
        skipSegments: [
            segment(39_001, 110_000), segment(19_000, 30_000), segment(-5, 5_000),
            segment(10_000, 17_000), segment(32_000, 37_000), segment(10_000, 17_000, 'OPENING'),
            segment(5, Infinity), segment(12, 4), null, segment(15_000, 85_000, 'ending'),
        ],
    };
    // The first eligible mark wins. Start before the overlapping ending.
    receiver.playerData.currentTime = 11;
    receiver.emit('data', 'ANY_CHANGE');
    assert.equal(receiver.run('skipController.segments.length'), 6);
    assert.equal(receiver.run('skipController.segments[0].startMs'), 0);
    assert.equal(receiver.run('skipController.segments.at(-1).endMs'), 100_000);
    receiver.elements.get('skip-segment').click();
    assert.deepEqual(receiver.seeks, [37]);
    receiver.playerData.currentTime = 41;
    receiver.emit('data', 'ANY_CHANGE');
    receiver.elements.get('skip-segment').click();
    assert.deepEqual(receiver.seeks, [37, 85]);
});

test('expiring a skip prompt moves focus from its watch button back to playback', () => {
    const receiver = readyReceiver();
    receiver.playerData.media.customData.yummydroid.video = {
        skipSegments: [{ kind: 'opening', startMs: 0, endMs: 30_000 }],
    };
    receiver.emit('data', 'ANY_CHANGE');
    receiver.emit('window', 'keydown', remoteKey('ArrowRight'));
    assert.equal(receiver.document.activeElement.id, 'watch-segment');
    receiver.playerData.currentTime = 29;
    receiver.emit('data', 'ANY_CHANGE');
    assert.equal(receiver.document.activeElement.id, 'play-pause');
    assert.deepEqual(receiver.seeks, []);
});

test('new media load releases interrupted timeline dragging', () => {
    const receiver = readyReceiver();
    receiver.run('timelineSeeking = true');
    receiver.playerData.currentTime = 40;
    receiver.emit('player', 'REQUEST_LOAD', { senderId: 'sender' });
    assert.equal(receiver.elements.get('timeline').value, '400');
});

test('invalid messages cannot replace the active sender', () => {
    const receiver = readyReceiver();
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', { senderId: 'old-sender', data: '{invalid' });
    receiver.run("requestPlaybackSelection('source', 'b')");
    assert.equal(receiver.sent.at(-1)[1], 'sender');
});

test('finished playback keeps next episode as the primary navigation target', () => {
    const receiver = readyReceiver();
    receiver.playerData.duration = 0;
    receiver.emit('player', 'MEDIA_FINISHED', { endedReason: 'END_OF_STREAM' });
    assert.equal(receiver.document.activeElement.id, 'next');
    receiver.elements.get('select-source').focus();
    receiver.run("moveFocus('ArrowUp')");
    assert.equal(receiver.document.activeElement.id, 'next');
});

function remoteKey(key, repeat = false) {
    return { key, repeat, preventDefault() {}, stopPropagation() {}, stopImmediatePropagation() {} };
}

test('remote aliases and key codes consume both edges while direct media keys pass through', () => {
    const receiver = readyReceiver();
    const commands = [];
    const player = receiver.run('playerManager');
    player.play = () => commands.push('play');
    player.pause = () => commands.push('pause');
    function press(key, keyCode) {
        const consumed = [];
        for (const edge of ['keydown', 'keyup']) {
            receiver.emit('window', edge, {
                ...remoteKey(key), keyCode, preventDefault: () => consumed.push(edge),
            });
        }
        return consumed;
    }
    assert.deepEqual(press('Unidentified', 39), ['keydown', 'keyup']);
    assert.equal(receiver.document.activeElement.id, 'seek-forward');
    assert.deepEqual(press('OK'), ['keydown', 'keyup']);
    assert.deepEqual(receiver.seeks, [20]);
    assert.deepEqual(press('MediaPlayPause'), ['keydown', 'keyup']);
    assert.deepEqual(press('MediaPlay'), []);
    assert.deepEqual(press('MediaPause'), []);
    assert.deepEqual(press('Unknown'), []);
    assert.deepEqual(commands, ['pause', 'play', 'pause']);
    assert.deepEqual(press('Unidentified', 10009), ['keydown', 'keyup']);
    assert.equal(receiver.run('controlsAreVisible()'), false);
    assert.equal(receiver.run('receiverStopping'), false);
    assert.deepEqual(press('BrowserBack'), ['keydown', 'keyup']);
    assert.equal(receiver.run('receiverStopping'), true);
});

test('holding Back dismisses only one layer until the next physical press', () => {
    const receiver = readyReceiver();
    receiver.run("openSelectionMenu('source')");
    receiver.emit('window', 'keydown', remoteKey('Back'));
    receiver.emit('window', 'keydown', remoteKey('Back', true));
    assert.equal(receiver.elements.get('selection-menu').hidden, true);
    assert.equal(receiver.elements.get('receiver').classList.contains('receiver--controls-visible'), true);
    receiver.emit('window', 'keyup', remoteKey('Back'));
    receiver.emit('window', 'keydown', remoteKey('Back'));
    assert.equal(receiver.elements.get('receiver').classList.contains('receiver--controls-visible'), false);
});

test('holding Enter requests the next episode only once', () => {
    const receiver = readyReceiver();
    receiver.elements.get('next').focus();
    receiver.emit('window', 'keydown', remoteKey('Enter'));
    receiver.emit('window', 'keydown', remoteKey('Enter', true));
    assert.equal(receiver.sent.filter((command) => command[2].type === 'episode-navigation').length, 1);
    assert.equal(receiver.elements.get('selection-menu').hidden, true);
});

test('holding media toggle executes once while direction repeats still navigate', () => {
    const receiver = readyReceiver();
    receiver.run('let pauseCalls = 0; playerManager.pause = () => pauseCalls++');
    receiver.emit('window', 'keydown', remoteKey('MediaPlayPause'));
    receiver.emit('window', 'keydown', remoteKey('MediaPlayPause', true));
    assert.equal(receiver.run('pauseCalls'), 1);
    receiver.elements.get('timeline').focus();
    receiver.emit('window', 'keydown', remoteKey('ArrowRight'));
    receiver.emit('window', 'keydown', remoteKey('ArrowRight', true));
    assert.deepEqual(receiver.seeks, [20, 30]);
    receiver.run('updateInterface()');
    assert.equal(receiver.elements.get('timeline').value, '300');
    assert.equal(receiver.elements.get('seek-preview').textContent, '0:30');
    assert.equal(receiver.elements.get('seek-preview').style.left, '30%');
});

test('standard media commands never activate the focused episode or menu', () => {
    const receiver = readyReceiver();
    receiver.emit('window', 'keydown', remoteKey('ArrowRight'));
    receiver.emit('window', 'keydown', remoteKey('ArrowRight'));
    assert.equal(receiver.document.activeElement.id, 'next');
    const before = receiver.sent.length;
    for (const command of ['PLAY', 'PAUSE', 'SEEK', 'STOP']) {
        const request = { relativeTime: -15 };
        const result = receiver.emit('interceptor', command, request);
        assert.ok(result === undefined || result === request);
    }
    assert.equal(receiver.sent.length, before);
    assert.equal(receiver.document.activeElement.id, 'next');
});

test('the header has a dedicated stop action reachable from the timeline', () => {
    const markup = readFileSync(resolve(__dirname, '../../../../../../cast-receiver/index.html'), 'utf8');
    assert.doesNotMatch(markup, /id="back"/);
    assert.match(markup, /id="stop-casting"[^>]+aria-label="Завершить трансляцию"/);
    const receiver = readyReceiver();
    receiver.elements.get('timeline').focus();
    receiver.run("moveFocus('ArrowUp')");
    assert.equal(receiver.document.activeElement.id, 'stop-casting');
    receiver.document.activeElement.click();
    assert.equal(receiver.run('receiverStopping'), true);
});

test('episode list keeps sender order, limits DOM size and dispatches across the window boundary', () => {
    const receiver = readyReceiver();
    const options = Array.from({ length: 1180 }, (_, i) => ({ key: String(i + 1), label: 'Серия ' + (i + 1) }));
    options.splice(1, 0, { key: '1.5', label: 'Спецвыпуск' });
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender', data: { ...selectionMessage, episodes: { options, selectedKey: '2' }, subtitle: 'Озвучка • Серия 2' },
    });
    assert.equal(receiver.elements.get('media-subtitle').textContent, 'Озвучка • Серия 2');
    receiver.elements.get('select-episode').click();
    assert.equal(receiver.document.activeElement.dataset.selectionKey, '2');
    assert.equal(receiver.elements.get('selection-options').children.length, 31);
    receiver.run("moveSelectionMenuFocus('ArrowUp')");
    assert.equal(receiver.document.activeElement.dataset.selectionKey, '1.5');
    receiver.run("for (let i = 0; i < 32; i++) moveSelectionMenuFocus('ArrowDown')");
    receiver.document.activeElement.click();
    assert.equal(receiver.sent.at(-1)[2].selectionType, 'episode');
    assert.equal(receiver.sent.at(-1)[2].key, '33');
});

test('a single local quality shows the same compact label as the Android player', () => {
    const receiver = readyReceiver();
    const quality = {
        options: [{ key: 'local', label: 'Full HD • Скачано' }], selectedKey: 'local', controlText: '1080p',
    };
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender', data: { ...selectionMessage, quality },
    });
    const button = receiver.elements.get('select-quality');
    assert.equal(button.hidden, false);
    assert.equal(button.textContent, '1080p');
    button.click();
    assert.equal(receiver.document.activeElement.textContent, 'Full HD • Скачано');
});

test('speed selection uses sender options and respects live episode availability', () => {
    const receiver = readyReceiver();
    const speed = { selectedKey: 'Normal', options: [{ key: 'Normal', label: '1x' }, { key: 'X15', label: '1.5x' }] };
    const update = () => receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender', data: { ...selectionMessage, speed, hasNextEpisode: false },
    });
    update();
    assert.equal(receiver.elements.get('next').hidden, true);
    receiver.elements.get('speed').click();
    receiver.elements.get('selection-options').children[1].click();
    assert.equal(receiver.sent.at(-1)[2].selectionType, 'speed');
    assert.equal(receiver.sent.at(-1)[2].key, 'X15');
    speed.selectedKey = 'X15';
    update();
    assert.equal(receiver.elements.get('speed').attributes['aria-label'], 'Скорость: 1.5x');
    assert.equal(receiver.run('pendingSelection'), null);
});

test('a skip remains available on revisit and resets across a delayed media load', () => {
    const receiver = readyReceiver();
    receiver.playerData.media.customData.yummydroid.video = {
        episode: '1', skipSegments: [{ kind: 'opening', startMs: 0, endMs: 60_000 }],
    };
    receiver.run('updateInterface()');
    assert.equal(receiver.run('skipController.visible'), true);
    receiver.playerData.currentTime = 80;
    receiver.run('updateInterface()');
    receiver.playerData.currentTime = 10;
    receiver.run('updateInterface()');
    assert.equal(receiver.run('skipController.visible'), true);
    receiver.run('seekBy(15)');
    receiver.playerData.media = null;
    receiver.emit('player', 'REQUEST_LOAD', { senderId: 'sender' });
    receiver.advance(8_000);
    receiver.run('skipController.poll()');
    assert.equal(receiver.run('playbackPayload()'), null);
    assert.equal(receiver.run('skipController.visible'), false);
    assert.equal(receiver.elements.get('seek-preview').hidden, true);
    assert.deepEqual(receiver.seeks, [25]);
});

test('hidden controls do no periodic polling or timeline work during ordinary playback', () => {
    const receiver = readyReceiver();
    receiver.run('hideControls()');
    const before = receiver.work();
    assert.equal(before.intervals, 0);
    assert.equal(before.timers, 0);
    for (let i = 0; i < 1000; i++) {
        receiver.playerData.currentTime = i / 20;
        receiver.emit('data', 'ANY_CHANGE');
    }
    assert.deepEqual(receiver.work(), before);
    receiver.run('requestControls()');
    assert.equal(receiver.elements.get('timeline').value, '500');
});

test('hidden playback still detects segments and only schedules a countdown while needed', () => {
    const receiver = readyReceiver();
    receiver.playerData.media.customData.yummydroid.video = {
        episode: '1', skipSegments: [{ kind: 'opening', startMs: 20_000, endMs: 60_000 }],
    };
    receiver.run('hideControls()');
    receiver.playerData.currentTime = 25;
    receiver.emit('data', 'ANY_CHANGE');
    assert.equal(receiver.run('skipController.visible'), true);
    assert.equal(receiver.run('skipController.countdownTimer !== null'), true);
    receiver.run('skipController.watchActivePrompt()');
    assert.equal(receiver.work().timers, 0);
    receiver.advance(10_000);
    receiver.emit('data', 'ANY_CHANGE');
    assert.deepEqual(receiver.seeks, []);
});

test('autoplay and skip policy changes override the loaded item without reloading it', () => {
    const receiver = readyReceiver();
    const payload = receiver.playerData.media.customData.yummydroid;
    payload.autoplayNextEpisode = true;
    payload.video = { skipSegments: [{ kind: 'opening', startMs: 0, endMs: 60_000 }] };
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender',
        data: { ...selectionMessage, autoplayNextEpisode: false, skipOpeningsAndEndings: false },
    });
    assert.equal(receiver.run('skipController.visible'), false);
    receiver.emit('player', 'MEDIA_FINISHED', { endedReason: 'END_OF_STREAM' });
    assert.equal(receiver.sent.some(([, , message]) => message.type === 'episode-navigation'), false);
});

test('disconnect keeps the current playback policy until the next load', () => {
    const receiver = readyReceiver();
    Object.assign(receiver.playerData.media.customData.yummydroid, {
        autoplayNextEpisode: true,
        skipOpeningsAndEndings: true,
        video: { skipSegments: [{ kind: 'opening', startMs: 0, endMs: 60_000 }] },
    });
    receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender',
        data: { ...selectionMessage, autoplayNextEpisode: false, skipOpeningsAndEndings: false },
    });
    receiver.emit('system', 'SENDER_DISCONNECTED', { senderId: 'sender' });
    receiver.emit('data', 'ANY_CHANGE');
    assert.equal(receiver.run('skipController.visible'), false);
    assert.equal(receiver.run('playbackPayload().autoplayNextEpisode'), false);
    receiver.advance(10_000);
    receiver.emit('data', 'ANY_CHANGE');
    assert.deepEqual(receiver.seeks, []);

    receiver.emit('player', 'REQUEST_LOAD', { senderId: 'other' });
    receiver.emit('data', 'ANY_CHANGE');
    assert.equal(receiver.run('skipController.visible'), true);
    assert.equal(receiver.run('playbackPayload().autoplayNextEpisode'), true);
});

test('late sender updates neither hijack timeline focus nor reopen dismissed controls', () => {
    const receiver = readyReceiver();
    const update = () => receiver.emit('message', 'urn:x-cast:me.yummydroid.control', {
        senderId: 'sender', data: selectionMessage,
    });
    receiver.elements.get('timeline').focus();
    update();
    assert.equal(receiver.document.activeElement.id, 'timeline');
    receiver.run('hideControls()');
    update();
    assert.equal(receiver.run('controlsAreVisible()'), false);
});
