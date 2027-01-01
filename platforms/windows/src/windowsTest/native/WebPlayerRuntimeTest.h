#pragma once

// Offline integration scenarios for WebPlayerTest. Each uses its own temporary profile.
#include <algorithm>
#include <cstdio>

namespace {
constexpr auto page = L"https://example.invalid/__fixture.html";
constexpr auto ready = LR"({"type":"host-ready"})";
constexpr auto playback = LR"html(
    <!doctype html><link rel="icon" href="data:,">
    <iframe srcdoc="<body>child</body>"></iframe>
)html";
constexpr auto playbackCommand = LR"js(
    if (self === top) {
        chrome.webview.postMessage('queued:' + window.fixture);
        fetch('/blocked').then(r => chrome.webview.postMessage('blocked:' + r.status))
            .catch(() => chrome.webview.postMessage('fetch-failed'));
    } else {
        chrome.webview.postMessage('frame:' + document.body.textContent);
    }
)js";
constexpr auto discoveryCommand = LR"js(
    Promise.all([
        fetch('/bytes', {headers: {'X-Fixture': 'local'}}).then(r => r.arrayBuffer()),
        fetch('/empty').then(async r => [r.status, (await r.text()).length])
    ]).then(([bytes, empty]) => chrome.webview.postMessage(
        'received:' + new Uint8Array(bytes).join(',') + '/' + empty.join(',')))
      .catch(() => chrome.webview.postMessage('fetch-failed'));
)js";

void require(bool condition, const char* message) {
    if (!condition) throw message;
}

// Keep the window, WebView2 callbacks and controller assertions on the same STA.
// The public command queue still runs through the production window procedure.
struct Fixture {
    std::shared_ptr<Browser> host = std::make_shared<Browser>();
    void* handle = host.get();
    std::vector<std::wstring> events;
    ULONGLONG deadline = GetTickCount64() + 15000;
    const char* failure = nullptr;
    bool done = false;
    enum { initial, hidden, restored } phase = initial;
    static inline Fixture* active = nullptr;

    static void __cdecl receive(const wchar_t* message) {
        active->events.emplace_back(message);
    }

    static int __cdecl deny(const wchar_t* uri) {
        active->events.emplace_back(uri);
        return 1;
    }

    bool seen(const wchar_t* event) const {
        return std::find(events.begin(), events.end(), event) != events.end();
    }

    void answer(const std::wstring& request) {
        wchar_t* method = nullptr;
        const auto id = wcstoll(request.c_str() + 9, &method, 10);
        require(id > 0 && !wcsncmp(method, L"\nGET\n", 5), "invalid discovery request");
        const std::wstring url(method + 5, wcscspn(method + 5, L"\n"));
        if (url == L"https://example.invalid/bytes") {
            require(StrStrIW(method, L"X-Fixture: local") != nullptr, "missing fixture header");
            const BYTE bytes[] = {0, 255, 65, 0};
            ydRespond(handle, id, 200, L"OK", L"Content-Type: application/octet-stream", bytes, sizeof bytes);
        } else {
            ydRespond(handle, id, 410, L"Gone", L"Content-Type: text/plain", nullptr, 0);
            require(url == L"https://example.invalid/empty" || url == L"https://example.invalid/favicon.ico",
                    "unexpected discovery URL");
        }
    }

    void checkController(int width, int height, bool muted) {
        RECT bounds{};
        BOOL visible = FALSE, actualMute = FALSE;
        check(host->controller->get_Bounds(&bounds));
        check(host->controller->get_IsVisible(&visible));
        check(host->view->get_IsMuted(&actualMute));
        require(!!visible == (width > 0) && !!actualMute == muted, "wrong visibility or mute state");
        require(!bounds.left && !bounds.top && bounds.right == width && bounds.bottom == height,
                "wrong controller bounds");
    }

    size_t processed = 0;
    void poll() {
        require(GetTickCount64() < deadline, "WebView2 timed out");
        require(!seen(L"fetch-failed") && !seen(L"@message\nfetch-failed"), "fixture fetch failed");
        while (processed < events.size()) {
            const auto& event = events[processed++];
            if (event.compare(0, 9, L"@request\n") == 0) answer(event);
        }
        if (!seen(ready)) return;
        if (host->discovery) checkDiscovery();
        else advancePlayback();
    }

    void checkDiscovery() {
        if (!seen(L"@message\nreceived:0,255,65,0/410,0") ||
            !seen(L"@error\n410\nhttps://example.invalid/empty")) return;
        require(std::any_of(events.begin(), events.end(), [](const auto& event) {
            return event.find(L"@agent\n") == 0 && event.find(L"\nOfflineFixture/1.0") > 7 &&
                   event.find(L"\nOfflineFixture/1.0") != std::wstring::npos;
        }), "missing discovery version or user agent");
        require(host->pending.empty(), "outstanding discovery request");
        checkController(1280, 720, true);
        done = true;
    }

    void hideAfterPlaybackStarts() {
        if (!seen(L"queued:injected") || !seen(L"frame:child") || !seen(L"blocked:410")) return;
        require(seen(L"https://example.invalid/blocked"), "playback bypassed the filter");
        require(host->frames.size() == 1, "missing frame");
        checkController(480, 270, true);
        ydBounds(handle, 0, 0, 0, 0);
        ydAd(handle, 0);
        ydEval(handle, LR"(if (self === top) {
            document.querySelector('iframe').remove();
            chrome.webview.postMessage('hidden');
        })");
        phase = hidden;
    }

    void advancePlayback() {
        if (phase == initial) {
            hideAfterPlaybackStarts();
        } else if (phase == hidden) {
            if (!seen(L"hidden") || !host->frames.empty()) return;
            checkController(0, 0, false);
            ydBounds(handle, 5, 6, 320, 180);
            ydEval(handle, L"chrome.webview.postMessage('restored')");
            phase = restored;
        } else if (seen(L"restored")) {
            checkController(320, 180, false);
            done = true;
        }
    }

    static void CALLBACK tick(HWND, UINT, UINT_PTR, DWORD) {
        auto& self = *active;
        try { self.poll(); }
        catch (const char* error) { self.failure = error; }
        catch (...) { self.failure = "WebView2 assertion failed"; }
        if (self.failure || self.done) ydClose(self.handle);
    }

    void prepare(bool discovery) {
        active = this;
        host->box = std::make_shared<Mailbox>();
        host->box->listener = receive;
        host->box->filter = deny;
        host->url = page;
        host->discovery = discovery;
        host->frameMessages = true;
        host->customAgent = L"OfflineFixture/1.0";
        host->html = discovery ? LR"(<!doctype html><link rel="icon" href="data:,">)" : playback;
        if (!discovery) host->init = L"window.fixture = 'injected'";
    }

    void run(HWND parent, const wchar_t* directory, bool discovery) {
        prepare(discovery);
        const auto timer = SetTimer(nullptr, 0, 20, tick);
        require(timer != 0, "could not install deadline timer");
        players.emplace(handle, host->box);
        ydBounds(handle, 3, 4, 480, 270);
        if (!discovery) ydAd(handle, 1);
        ydEval(handle, discovery ? discoveryCommand : playbackCommand);
        try { host->run(parent, directory); }
        catch (...) { failure = "WebView2 startup failed"; }
        KillTimer(nullptr, timer);
        ydClose(handle);
        host.reset();
        active = nullptr;
        // Closing the child posts WM_QUIT. Do not pass it to the next scenario.
        MSG msg{};
        while (PeekMessageW(&msg, nullptr, WM_QUIT, WM_QUIT, PM_REMOVE)) {}
        verifyShutdown();
    }

    void verifyShutdown() const {
        if (failure || !done || seen(errorMessage)) {
            for (const auto& event : events) fwprintf(stderr, L"%ls\n", event.c_str());
            throw failure ? failure : "unexpected host shutdown";
        }
    }
};

bool validProfiles(int argc, wchar_t** argv) {
    if (argc != 3 || !_wcsicmp(argv[1], argv[2])) return false;
    const auto fresh = [](const wchar_t* path) {
        return !PathIsRelativeW(path) && !PathFileExistsW(path);
    };
    return fresh(argv[1]) && fresh(argv[2]);
}
} // namespace

int runIsolatedWebViewTests(int argc, wchar_t** argv) {
    if (!validProfiles(argc, argv)) return 2;
    SetEnvironmentVariableW(L"WEBVIEW2_USER_DATA_FOLDER", nullptr);
    if (!SetEnvironmentVariableW(L"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS",
            L"--host-resolver-rules=\"MAP * ~NOTFOUND\" --no-proxy-server --disable-background-networking "
            L"--disable-component-update --disable-sync --no-first-run")) return 2;
    if (FAILED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED))) return 2;
    HWND parent = CreateWindowExW(WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW, L"STATIC", nullptr,
        WS_POPUP | WS_DISABLED, 0, 0, 640, 360, nullptr, nullptr, nullptr, nullptr);
    int result = 0;
    try {
        require(parent != nullptr, "could not create hidden parent");
        Fixture{}.run(parent, argv[1], false);
        Fixture{}.run(nullptr, argv[2], true);
    } catch (const char* error) {
        fwprintf(stderr, L"WebPlayerRuntimeTest: %hs\n", error);
        result = 1;
    }
    if (parent) DestroyWindow(parent);
    CoUninitialize();
    return result;
}
