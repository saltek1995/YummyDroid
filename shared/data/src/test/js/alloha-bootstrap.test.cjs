const assert = require('node:assert/strict');
const { webcrypto } = require('node:crypto');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { test } = require('node:test');
const { pathToFileURL } = require('node:url');
const vm = require('node:vm');

const script = resolve(__dirname, '../../main/resources/alloha-bootstrap.js');
const source = readFileSync(script, 'utf8');

// Exercise the real bridge with synthetic metadata. All requests stay in the sandbox.
async function openPage({
    status = 200, body = '{"title":"local"}', restricted = false, verified = true, socket = null, configure,
} = {}) {
    const messages = [];
    const requests = [];
    const timers = new Set();
    let trace;
    const page = 'https://local.invalid/';
    let finish;
    const finished = new Promise(resolve => { finish = resolve; });
    const bridge = {};
    for (const event of ['trace', 'metadata', 'ready', 'failed']) {
        bridge[event] = raw => {
            const value = JSON.parse(raw);
            assert.equal(value.nonce, 'sample');
            messages.push(event);
            if (event === 'trace') trace = value;
            if (event === 'ready' || event === 'failed') finish(value);
        };
    }
    const navigator = { language: 'ru', userAgent: 'Test/1.0', platform: 'test' };
    if (restricted) {
        for (const field of ['deviceMemory', 'hardwareConcurrency']) {
            Object.defineProperty(navigator, field, { get() { throw new Error('restricted'); } });
        }
    }
    const sandbox = {
        window: {
            __yummyBootstrap: {
                probeWebSocketUrl: socket ? 'wss://local.invalid/' : null,
                captureNonce: 'sample', fileList: { active: { id: 'local' } },
                guardVerificationUrl: '/check', viewportSeed: 12345,
            },
            YummyBootstrapBridge: bridge, devicePixelRatio: 2,
            crypto: { subtle: { digest: webcrypto.subtle.digest.bind(webcrypto.subtle) } },
        },
        navigator, screen: { width: 800, height: 600 }, performance,
        location: { href: page }, URL, URLSearchParams, TextEncoder,
        // Let resolved promises win, then expire stalled browser probes without wall-clock waits.
        setTimeout(fn) {
            const timer = setImmediate(() => { timers.delete(timer); fn(); });
            timers.add(timer);
            return timer;
        },
        clearTimeout(timer) { clearImmediate(timer); timers.delete(timer); },
        document: {
            createElement() {
                if (restricted) throw new Error('restricted');
                return { canPlayType: () => 'probably', getContext: () => null };
            },
        },
        WebSocket: class {
            constructor() {
                if (!socket) throw new Error('No socket configured');
                queueMicrotask(() => socket.onopen());
                return socket;
            }
        },
        async fetch(url) {
            requests.push(url);
            if (url === '/check') return { ok: true, json: async () => ({ verified }) };
            assert.equal(url, '/bnsi/movies/local');
            return { status, ok: status === 200, text: async () => body, headers: new Map(), url };
        },
    };
    configure?.(sandbox);
    vm.runInNewContext(source, sandbox, { filename: pathToFileURL(script).href });
    const result = await finished;
    assert.equal(timers.size, 0);
    return { result, messages, requests, trace };
}

test('test mode exposes the local helpers without starting a browser session', () => {
    const window = { __yummyBootstrap: { testOnly: true } };
    vm.runInNewContext(source, { window }, { filename: pathToFileURL(script).href });
    assert.ok(window.__yummyBootstrapAlgorithms);
});

test('optional blocked browser APIs still allow a single ready event', async () => {
    const { result, messages, requests } = await openPage({ restricted: true });
    assert.deepEqual(requests, ['/check', '/bnsi/movies/local']);
    assert.deepEqual(messages, ['trace', 'metadata', 'ready']);
    assert.equal(result.metadata.title, 'local');
    assert.equal(result.statInfo.webSocket, null);
    assert.equal(result.environment.screenW, 800);
});

test('graphics discovery falls back to WebGL when a WebGL2 context is unavailable', async () => {
    const contexts = [];
    const parameters = [];
    const { messages } = await openPage({
        configure({ window, document }) {
            window.WebGLRenderingContext = class {};
            document.createElement = () => ({
                getContext(name) {
                    contexts.push(name);
                    if (name !== 'webgl') return null;
                    return {
                        getExtension: () => ({ UNMASKED_VENDOR_WEBGL: 1, UNMASKED_RENDERER_WEBGL: 2 }),
                        getParameter(key) { parameters.push(key); return 'local'; },
                    };
                },
                canPlayType: () => '',
            });
        },
    });
    assert.deepEqual(contexts, ['2d', 'webgl2', 'webgl']);
    assert.deepEqual(parameters, [1, 2]);
    assert.deepEqual(messages, ['trace', 'metadata', 'ready']);
});

test('AV1 requires smooth decoding and failed or stalled media probes do not block playback', async () => {
    const stalled = new Promise(() => {});
    const denied = async () => { throw new Error('restricted'); };
    const rendered = async () => ({ length: 44100 });
    for (const [decodingInfo, render, expected] of [
        [async () => ({ supported: true, smooth: true }), rendered, 'true'],
        [async () => ({ supported: true, smooth: false }), rendered, 'false'],
        [denied, denied, 'false'],
        [() => stalled, () => stalled, 'false'],
    ]) {
        let attemptedAudio = false;
        const { messages, trace } = await openPage({
            configure({ window, navigator }) {
                navigator.mediaCapabilities = { decodingInfo };
                window.OfflineAudioContext = class {
                    createOscillator() { return { connect() {}, start() {} }; }
                    startRendering() { attemptedAudio = true; return render(); }
                };
            },
        });
        assert.equal(attemptedAudio, true);
        assert.equal(new URLSearchParams(trace.body).get('av1'), expected);
        assert.deepEqual(messages, ['trace', 'metadata', 'ready']);
    }
});

function installWorkerStub(sandbox, actions, serviceWorker) {
    sandbox.Blob = Blob;
    sandbox.URL = class extends URL {
        static createObjectURL(blob) { actions.push(blob.type); return 'blob:local'; }
        static revokeObjectURL(url) { actions.push(['revoke', url]); }
    };
    sandbox.navigator.serviceWorker = serviceWorker;
}

test('the temporary service worker is unregistered and its script URL is revoked', async () => {
    const actions = [];
    const { result } = await openPage({
        configure(sandbox) {
            installWorkerStub(sandbox, actions, {
                getRegistration: async () => undefined,
                async register(url, options) {
                    actions.push(['register', url, options.scope]);
                    return { installing: {}, async unregister() { actions.push('unregister'); } };
                },
            });
        },
    });
    assert.equal(result.statInfo.sw, true);
    assert.deepEqual(actions, [
        'application/javascript', ['register', 'blob:local', './'], 'unregister', ['revoke', 'blob:local'],
    ]);
});

test('service worker restrictions release the script URL and preserve metadata', async () => {
    for (const register of [
        () => { throw new Error('registration blocked'); },
        async () => { throw new Error('registration rejected'); },
    ]) {
        const actions = [];
        const { result } = await openPage({
            configure(sandbox) {
                installWorkerStub(sandbox, actions, {
                    getRegistration() { throw new Error('lookup blocked'); }, register,
                });
            },
        });
        assert.deepEqual(actions, ['application/javascript', ['revoke', 'blob:local']]);
        assert.equal(result.statInfo.sw, false);
        assert.equal(result.metadata.title, 'local');
    }
});

test('the optional socket releases its handlers even when closing fails', async () => {
    const socket = { close() { throw new Error('already closed'); } };
    const { result } = await openPage({ socket });
    assert.equal(result.statInfo.webSocket, true);
    assert.equal(socket.onopen, null);
    assert.equal(socket.onerror, null);
});

test('a verification refusal ends the request before metadata', async () => {
    const { requests, messages } = await openPage({ verified: false });
    assert.deepEqual(requests, ['/check']);
    assert.deepEqual(messages, ['failed']);
});

test('advertising and invalid verification URLs fail before any request', async () => {
    for (const url of ['https://imasdk.googleapis.com/cekh8i?source=test', 'https://[']) {
        const { requests, messages } = await openPage({
            configure({ window }) { window.__yummyBootstrap.guardVerificationUrl = url; },
        });
        assert.deepEqual(requests, []);
        assert.deepEqual(messages, ['failed']);
    }
});

test('a failed response preserves status and bounds the captured diagnostic', async () => {
    const { messages, result } = await openPage({ status: 503, body: 'x'.repeat(70000) });
    assert.deepEqual(messages, ['trace', 'failed']);
    assert.equal(result.status, 503);
    assert.equal(result.response.body.length, 65536);
});

test('invalid metadata reports a parse error without publishing a ready event', async () => {
    const { result, messages } = await openPage({ body: 'invalid' });
    assert.deepEqual(messages, ['trace', 'metadata', 'failed']);
    assert.equal(result.stage, 'parse');
});
