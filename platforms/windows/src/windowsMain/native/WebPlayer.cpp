#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <commctrl.h>
#include <shlwapi.h>
#include <wrl.h>
#include <WebView2.h>

#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

namespace {
using Microsoft::WRL::Callback;
using Microsoft::WRL::ComPtr;
using Listener = void (__cdecl*)(const wchar_t*);
using RequestFilter = int (__cdecl*)(const wchar_t*);
constexpr auto errorMessage = LR"({"type":"host-error"})";
constexpr UINT update = WM_APP + 1;

void check(HRESULT result) {
    if (FAILED(result)) throw result;
}

bool https(const wchar_t* uri) {
    return uri && _wcsnicmp(uri, L"https://", 8) == 0 && uri[8];
}

bool hasText(const wchar_t* value) {
    return value && *value;
}

std::wstring copyString(const wchar_t* value) {
    return value ? value : L"";
}

using WebString = std::unique_ptr<wchar_t, decltype(&CoTaskMemFree)>;

struct ResourceReply {
    long long id;
    int status;
    std::wstring reason, headers;
    std::vector<BYTE> body;

    const wchar_t* cookieValue() const {
        if (headers.compare(0, 8, L"Cookie: ") || headers.find_first_of(L"\r\n") != std::wstring::npos)
            return nullptr;
        return headers.c_str() + 8;
    }
};

struct ReplyBody {
    const BYTE* bytes;
    int length;

    bool valid() const {
        return length >= 0 && (length == 0 || bytes);
    }

    std::vector<BYTE> copy() const {
        if (!length) return {};
        return std::vector<BYTE>(bytes, bytes + length);
    }
};

// Only this mailbox crosses threads. The caller can release its JNA callback
// immediately after ydClose, even during asynchronous WebView2 startup.
struct Mailbox {
    std::recursive_mutex delivery;
    Listener listener;
    RequestFilter filter;
    std::mutex queue;
    HWND window = nullptr;
    bool closed = false, resized = false;
    struct Bounds {
        int x, y, width, height;
        bool visible() const { return width > 0 && height > 0; }

        void place(HWND window) const {
            SetWindowPos(window, HWND_TOP, x, y, width, height,
                SWP_NOACTIVATE | (visible() ? SWP_SHOWWINDOW : SWP_HIDEWINDOW));
        }
    } bounds{};
    std::vector<std::wstring> scripts;
    std::vector<ResourceReply> responses;
    int mute = -1;

    void send(const wchar_t* json) {
        std::lock_guard guard(delivery);
        if (listener) listener(json);
    }

    bool blocked(const wchar_t* uri) {
        std::lock_guard guard(delivery);
        return !filter || filter(uri) != 0;
    }

    void wake() {
        if (window) PostMessageW(window, update, 0, 0);
    }
};

// Serial handles prevent a stale resize or command from reaching a new player.
std::mutex handles;
std::unordered_map<void*, std::shared_ptr<Mailbox>> players;
uintptr_t serial = 0;

std::shared_ptr<Mailbox> lookup(void* handle) {
    std::lock_guard guard(handles);
    auto it = players.find(handle);
    return it == players.end() ? nullptr : it->second;
}

// Copy caller-owned buffers while enqueuing. Allocation failures must not cross JNA.
template<class Append>
void enqueue(void* handle, Append append) {
    auto box = lookup(handle);
    if (!box) return;
    std::lock_guard guard(box->queue);
    if (box->closed) return;
    try { append(*box); }
    catch (...) { return; }
}

struct Browser : std::enable_shared_from_this<Browser> {
    std::shared_ptr<Mailbox> box;
    std::wstring url, html, init, customAgent;
    bool frameMessages = false, discovery = false;
    struct Pending {
        ComPtr<ICoreWebView2WebResourceRequestedEventArgs> args;
        ComPtr<ICoreWebView2Deferral> deferral;

        void setCookie(const wchar_t* value) {
            ComPtr<ICoreWebView2WebResourceRequest> resource;
            check(args->get_Request(&resource));
            ComPtr<ICoreWebView2HttpRequestHeaders> headers;
            check(resource->get_Headers(&headers));
            check(headers->SetHeader(L"Cookie", value));
        }
    };
    long long requestId = 0;
    std::unordered_map<long long, Pending> pending;
    HWND window = nullptr;
    bool ready = false, stopped = false;
    ComPtr<ICoreWebView2Environment10> environment;
    ComPtr<ICoreWebView2Controller4> controller;
    ComPtr<ICoreWebView2_18> view;
    std::unordered_map<ICoreWebView2Frame*, ComPtr<ICoreWebView2Frame2>> frames;

    void fail() {
        if (stopped) return;
        stopped = true;
        box->send(errorMessage);
        PostQuitMessage(0);
    }

    template<class Action>
    void dispatch(Action action) {
        if (stopped) return;
        try { action(); }
        catch (...) { fail(); }
    }

    // Neither pending completions nor frame event handlers own the browser.
    template<class Handler, class Action>
    auto on(Action action) {
        return Callback<Handler>([weak = weak_from_this(), action](auto sender, auto args) -> HRESULT {
            if (auto self = weak.lock())
                self->dispatch([&] { action(*self, sender, args); });
            return S_OK;
        });
    }

    // AWT can dispose its Canvas before its queued detach reaches ydClose.
    static LRESULT CALLBACK childProc(HWND hwnd, UINT msg, WPARAM w, LPARAM l, UINT_PTR id, DWORD_PTR data) {
        auto& self = *reinterpret_cast<Browser*>(data);
        if (msg == update) {
            self.dispatch([&] { self.drain(); });
            return 0;
        }
        if (msg == WM_NCDESTROY) {
            RemoveWindowSubclass(hwnd, childProc, id);
            self.stopped = true;
            self.window = nullptr;
            std::lock_guard guard(self.box->queue);
            self.box->window = nullptr;
            PostQuitMessage(0);
        }
        return DefSubclassProc(hwnd, msg, w, l);
    }

    ComPtr<ICoreWebView2WebResourceResponse> makeResponse(const ResourceReply& reply) {
        ComPtr<IStream> stream;
        if (!reply.body.empty()) {
            stream.Attach(SHCreateMemStream(reply.body.data(), static_cast<UINT>(reply.body.size())));
            if (!stream) throw E_OUTOFMEMORY;
        }
        ComPtr<ICoreWebView2WebResourceResponse> response;
        check(environment->CreateWebResourceResponse(stream.Get(), reply.status,
            reply.reason.c_str(), reply.headers.c_str(), &response));
        return response;
    }

    void complete(const ResourceReply& reply) {
        auto slot = pending.extract(reply.id);
        if (!slot) return;
        auto& request = slot.mapped();
        try {
            if (reply.status) {
                check(request.args->put_Response(makeResponse(reply).Get()));
            } else if (const auto* cookie = reply.cookieValue()) request.setCookie(cookie);
        } catch (...) {
            // The slot no longer belongs to pending. Release it here and keep the original error.
            request.deferral->Complete();
            throw;
        }
        check(request.deferral->Complete());
    }

    struct Updates {
        std::vector<std::wstring> scripts;
        std::vector<ResourceReply> replies;
        int mute = -1;
        Mailbox::Bounds size;
        bool resize;
    };

    bool takeUpdates(Updates& updates) {
        std::lock_guard guard(box->queue);
        if (box->closed) {
            stopped = true;
            PostQuitMessage(0);
            return false;
        }
        updates.replies.swap(box->responses);
        if (view) updates.mute = std::exchange(box->mute, -1);
        updates.size = box->bounds;
        updates.resize = box->resized;
        box->resized = false;
        if (ready) updates.scripts.swap(box->scripts);
        return true;
    }

    void resizeWindow(const Mailbox::Bounds& size) {
        if (!IsWindow(window) || discovery) return;
        size.place(window);
        if (controller) {
            check(controller->put_Bounds({0, 0, size.width, size.height}));
            check(controller->put_IsVisible(size.visible()));
            controller->NotifyParentWindowPositionChanged();
        }
    }

    void applyUpdates(const Updates& updates) {
        if (updates.mute >= 0) check(view->put_IsMuted(updates.mute != 0));
        for (const auto& reply : updates.replies) complete(reply);
        if (updates.resize) resizeWindow(updates.size);
    }

    void drain() {
        Updates updates{};
        if (!takeUpdates(updates)) return;
        applyUpdates(updates);
        for (const auto& script : updates.scripts) {
            check(view->ExecuteScript(script.c_str(), nullptr));
            for (auto& frame : frames) frame.second->ExecuteScript(script.c_str(), nullptr);
        }
    }

    void forwardMessage(const wchar_t* text) {
        const size_t limit = discovery ? 4194304 : 65536;
        if (wcsnlen(text, limit + 1) > limit) return;
        if (discovery) box->send((std::wstring(L"@message\n") + text).c_str());
        else box->send(text);
    }

    static void message(Browser& self, IUnknown*, ICoreWebView2WebMessageReceivedEventArgs* args) {
        LPWSTR text = nullptr;
        if (FAILED(args->TryGetWebMessageAsString(&text)) || !text) return;
        WebString owned(text, CoTaskMemFree);
        self.forwardMessage(text);
    }

    static void attachFrame(Browser& self, IUnknown*, ICoreWebView2FrameCreatedEventArgs* args) {
        ComPtr<ICoreWebView2Frame> frame;
        check(args->get_Frame(&frame));
        ComPtr<ICoreWebView2Frame2> child;
        check(frame.As(&child));
        EventRegistrationToken token{};
        check(child->add_WebMessageReceived(self.on<ICoreWebView2FrameWebMessageReceivedEventHandler>(
            message).Get(), &token));
        check(child->add_Destroyed(self.on<ICoreWebView2FrameDestroyedEventHandler>(
            [key = frame.Get()](Browser& host, auto*, auto*) { host.frames.erase(key); }).Get(), &token));
        ComPtr<ICoreWebView2Frame7> nested;
        if (SUCCEEDED(frame.As(&nested))) {
            check(nested->add_FrameCreated(self.on<ICoreWebView2FrameChildFrameCreatedEventHandler>(
                attachFrame).Get(), &token));
        }
        self.frames.emplace(frame.Get(), std::move(child));
    }

    bool allowsNavigation(const wchar_t* uri) const {
        return !ready && https(uri) && (html.empty() || url == uri);
    }

    static bool allowsFrame(const wchar_t* uri) {
        return https(uri) || !wcscmp(uri, L"about:blank") || !wcscmp(uri, L"about:srcdoc");
    }

    static void navigationStarting(Browser& self, IUnknown*, ICoreWebView2NavigationStartingEventArgs* args) {
        LPWSTR uri = nullptr;
        check(args->get_Uri(&uri));
        WebString owned(uri, CoTaskMemFree);
        if (!self.allowsNavigation(uri)) check(args->put_Cancel(TRUE));
    }

    static void frameNavigationStarting(Browser&, IUnknown*, ICoreWebView2NavigationStartingEventArgs* args) {
        LPWSTR uri = nullptr;
        check(args->get_Uri(&uri));
        WebString owned(uri, CoTaskMemFree);
        if (!uri || !allowsFrame(uri)) check(args->put_Cancel(TRUE));
    }

    static constexpr auto cancel = [](Browser&, ICoreWebView2*, auto* args) {
        check(args->put_Cancel(TRUE));
    };
    static constexpr auto handled = [](Browser&, ICoreWebView2*, auto* args) {
        check(args->put_Handled(TRUE));
    };

    static void denyClientCertificate(Browser& self, ICoreWebView2* sender,
                                      ICoreWebView2ClientCertificateRequestedEventArgs* args) {
        cancel(self, sender, args);
        handled(self, sender, args);
    }

    static void denyPermission(Browser&, ICoreWebView2*, ICoreWebView2PermissionRequestedEventArgs* args) {
        check(args->put_State(COREWEBVIEW2_PERMISSION_STATE_DENY));
    }

    void restrictBrowser() {
        ComPtr<ICoreWebView2Settings> base;
        ComPtr<ICoreWebView2Settings4> settings;
        check(view->get_Settings(&base));
        check(base.As(&settings));
        check(settings->put_AreHostObjectsAllowed(FALSE));
        check(settings->put_AreDefaultContextMenusEnabled(FALSE));
        check(settings->put_AreDefaultScriptDialogsEnabled(FALSE));
        check(settings->put_AreBrowserAcceleratorKeysEnabled(FALSE));
        check(settings->put_AreDevToolsEnabled(FALSE));
        check(settings->put_IsStatusBarEnabled(FALSE));
        check(settings->put_IsZoomControlEnabled(FALSE));
        check(settings->put_IsBuiltInErrorPageEnabled(FALSE));
        check(settings->put_IsGeneralAutofillEnabled(FALSE));
        check(settings->put_IsPasswordAutosaveEnabled(FALSE));
        check(controller->put_AllowExternalDrop(FALSE));

        EventRegistrationToken token{};
        check(view->add_NewWindowRequested(on<ICoreWebView2NewWindowRequestedEventHandler>(handled).Get(), &token));
        check(view->add_PermissionRequested(
            on<ICoreWebView2PermissionRequestedEventHandler>(denyPermission).Get(), &token));
        check(view->add_DownloadStarting(on<ICoreWebView2DownloadStartingEventHandler>(cancel).Get(), &token));
        check(view->add_BasicAuthenticationRequested(
            on<ICoreWebView2BasicAuthenticationRequestedEventHandler>(cancel).Get(), &token));
        check(view->add_ClientCertificateRequested(on<ICoreWebView2ClientCertificateRequestedEventHandler>(
            denyClientCertificate).Get(), &token));
        check(view->add_LaunchingExternalUriScheme(
            on<ICoreWebView2LaunchingExternalUriSchemeEventHandler>(cancel).Get(), &token));
        check(view->add_NavigationStarting(on<ICoreWebView2NavigationStartingEventHandler>(
            navigationStarting).Get(), &token));
        check(view->add_FrameNavigationStarting(on<ICoreWebView2NavigationStartingEventHandler>(
            frameNavigationStarting).Get(), &token));
    }

    static std::wstring take(LPWSTR value) {
        WebString owned(value, CoTaskMemFree);
        return copyString(value);
    }

    void intercept(ICoreWebView2WebResourceRequestedEventArgs* args,
                   ICoreWebView2WebResourceRequest* resource, const std::wstring& uri) {
        if (pending.size() >= 512) throw E_OUTOFMEMORY;
        ComPtr<ICoreWebView2HttpRequestHeaders> headers;
        check(resource->get_Headers(&headers));
        ComPtr<ICoreWebView2HttpHeadersCollectionIterator> iterator;
        check(headers->GetIterator(&iterator));
        LPWSTR method = nullptr;
        check(resource->get_Method(&method));
        const auto id = ++requestId;
        std::wstring request = L"@request\n" + std::to_wstring(id) + L"\n" + take(method) + L"\n" + uri + L"\n";
        BOOL more = FALSE;
        check(iterator->get_HasCurrentHeader(&more));
        while (more) {
            LPWSTR name = nullptr, value = nullptr;
            check(iterator->GetCurrentHeader(&name, &value));
            request += take(name) + L": " + take(value) + L"\r\n";
            check(iterator->MoveNext(&more));
        }
        auto& entry = pending[id];
        entry.args = args;
        check(args->GetDeferral(&entry.deferral));
        box->send(request.c_str());
    }

    static int responseStatus(ICoreWebView2WebResourceResponseReceivedEventArgs* args) {
        ComPtr<ICoreWebView2WebResourceResponseView> response;
        if (FAILED(args->get_Response(&response)) || !response) return 0;
        int status = 0;
        return SUCCEEDED(response->get_StatusCode(&status)) ? status : 0;
    }

    static void responseReceived(Browser& self, IUnknown*, ICoreWebView2WebResourceResponseReceivedEventArgs* args) {
        const int status = responseStatus(args);
        if (status < 400) return;
        ComPtr<ICoreWebView2WebResourceRequest> request;
        check(args->get_Request(&request));
        LPWSTR uri = nullptr;
        check(request->get_Uri(&uri));
        self.box->send((L"@error\n" + std::to_wstring(status) + L"\n" + take(uri)).c_str());
    }

    void prepareDiscovery() {
        check(controller->put_Bounds({0, 0, 1280, 720}));
        check(controller->put_IsVisible(TRUE));
        check(view->put_IsMuted(TRUE));
        LPWSTR version = nullptr, agent = nullptr;
        ComPtr<ICoreWebView2Settings> base;
        ComPtr<ICoreWebView2Settings2> settings;
        check(view->get_Settings(&base));
        check(base.As(&settings));
        if (!customAgent.empty()) check(settings->put_UserAgent(customAgent.c_str()));
        check(settings->get_UserAgent(&agent));
        check(environment->get_BrowserVersionString(&version));
        box->send((L"@agent\n" + take(version) + L"\n" + take(agent)).c_str());
        EventRegistrationToken token{};
        check(view->add_WebResourceResponseReceived(on<ICoreWebView2WebResourceResponseReceivedEventHandler>(
            responseReceived).Get(), &token));
    }

    ComPtr<ICoreWebView2WebResourceResponse> wrapperResponse() {
        const int length = WideCharToMultiByte(CP_UTF8, 0, html.c_str(), -1, nullptr, 0, nullptr, nullptr);
        if (length <= 1) throw E_INVALIDARG;
        std::vector<BYTE> bytes(length);
        if (!WideCharToMultiByte(CP_UTF8, 0, html.c_str(), -1, reinterpret_cast<char*>(bytes.data()),
                length, nullptr, nullptr)) throw E_INVALIDARG;
        ComPtr<IStream> stream;
        stream.Attach(SHCreateMemStream(bytes.data(), length - 1));
        if (!stream) throw E_OUTOFMEMORY;
        ComPtr<ICoreWebView2WebResourceResponse> response;
        check(environment->CreateWebResourceResponse(stream.Get(), 200, L"OK",
            L"Content-Type: text/html; charset=utf-8\r\nCache-Control: no-store", &response));
        return response;
    }

    void serveRequest(ICoreWebView2WebResourceRequestedEventArgs* args,
                      ICoreWebView2WebResourceResponse* wrapper) {
        ComPtr<ICoreWebView2WebResourceRequest> request;
        check(args->get_Request(&request));
        LPWSTR raw = nullptr;
        check(request->get_Uri(&raw));
        WebString uri(raw, CoTaskMemFree);
        if (!raw) throw E_INVALIDARG;
        if (url == raw) check(args->put_Response(wrapper));
        else if (discovery) intercept(args, request.Get(), raw);
        else servePlaybackRequest(args, raw);
    }

    void servePlaybackRequest(ICoreWebView2WebResourceRequestedEventArgs* args, const wchar_t* uri) {
        if (!box->blocked(uri)) return;
        ComPtr<ICoreWebView2WebResourceResponse> blocked;
        check(environment->CreateWebResourceResponse(nullptr, 410, L"Gone",
            L"Content-Type: text/plain; charset=utf-8\r\nCache-Control: no-store", &blocked));
        check(args->put_Response(blocked.Get()));
    }

    // Discovery needs the asynchronous interceptor. Active playback only checks the URL,
    // leaving allowed requests, including their cookies and range headers, to WebView2.
    void serveWrapper() {
        auto response = wrapperResponse();
        EventRegistrationToken token{};
        // The original filter only covers requests from the main document.
        // Provider frames also load their own scripts, manifests and subtitles.
        ComPtr<ICoreWebView2_22> requests;
        check(view.As(&requests));
        check(requests->AddWebResourceRequestedFilterWithRequestSourceKinds(L"https://*",
            COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL, COREWEBVIEW2_WEB_RESOURCE_REQUEST_SOURCE_KINDS_ALL));
        if (!discovery) {
            check(requests->AddWebResourceRequestedFilterWithRequestSourceKinds(L"http://*",
                COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL, COREWEBVIEW2_WEB_RESOURCE_REQUEST_SOURCE_KINDS_ALL));
        }
        check(view->add_WebResourceRequested(on<ICoreWebView2WebResourceRequestedEventHandler>(
            [response](Browser& self, auto*, auto* args) { self.serveRequest(args, response.Get()); }
        ).Get(), &token));
    }

    static void navigationCompleted(Browser& self, IUnknown*, ICoreWebView2NavigationCompletedEventArgs* args) {
        if (self.ready) return;
        BOOL ok = FALSE;
        check(args->get_IsSuccess(&ok));
        ComPtr<ICoreWebView2NavigationCompletedEventArgs2> details;
        check(args->QueryInterface(IID_PPV_ARGS(&details)));
        int status = 0;
        check(details->get_HttpStatusCode(&status));
        if (!ok || status >= 400) return self.fail();
        self.ready = true;
        self.box->send(LR"({"type":"host-ready"})");
        self.drain();
    }

    static void processFailed(Browser& self, IUnknown*, ICoreWebView2ProcessFailedEventArgs* args) {
        COREWEBVIEW2_PROCESS_FAILED_KIND kind;
        check(args->get_ProcessFailedKind(&kind));
        if (kind == COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED ||
            kind == COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED) self.fail();
    }

    void configure(ICoreWebView2Controller* created) {
        check(created->QueryInterface(IID_PPV_ARGS(&controller)));
        ComPtr<ICoreWebView2> base;
        check(controller->get_CoreWebView2(&base));
        check(base.As(&view));
        check(controller->put_DefaultBackgroundColor({255, 0, 0, 0}));
        restrictBrowser();
        if (discovery) prepareDiscovery();
        {
            std::lock_guard guard(box->queue);
            box->resized = true;
        }
        drain();
        if (stopped) return;
        attachEvents();
        navigate();
    }

    void attachEvents() {
        EventRegistrationToken token{};
        check(view->add_WebMessageReceived(on<ICoreWebView2WebMessageReceivedEventHandler>(message).Get(), &token));
        if (frameMessages)
            check(view->add_FrameCreated(on<ICoreWebView2FrameCreatedEventHandler>(attachFrame).Get(), &token));
        if (!html.empty()) serveWrapper();
        check(view->add_ProcessFailed(on<ICoreWebView2ProcessFailedEventHandler>(
            processFailed).Get(), &token));
        check(view->add_NavigationCompleted(on<ICoreWebView2NavigationCompletedEventHandler>(
            navigationCompleted).Get(), &token));
    }

    void navigate() {
        if (init.empty()) {
            check(view->Navigate(url.c_str()));
        } else {
            check(view->AddScriptToExecuteOnDocumentCreated(init.c_str(),
                on<ICoreWebView2AddScriptToExecuteOnDocumentCreatedCompletedHandler>(
                    [](Browser& self, HRESULT result, LPCWSTR) {
                        check(result);
                        check(self.view->Navigate(self.url.c_str()));
                    }).Get()));
        }
    }

    void validateWindow(HWND parent) const {
        DWORD owner = 0;
        GetWindowThreadProcessId(parent, &owner);
        if ((!discovery && owner != GetCurrentProcessId()) || !https(url.c_str())) throw E_INVALIDARG;
    }

    void createWindow(HWND parent) {
        validateWindow(parent);
        window = CreateWindowExW(WS_EX_NOACTIVATE | WS_EX_NOPARENTNOTIFY, L"STATIC", nullptr,
            (discovery ? WS_POPUP : WS_CHILD) | WS_DISABLED | WS_CLIPSIBLINGS | WS_CLIPCHILDREN | SS_BLACKRECT,
            0, 0, 1, 1, parent, nullptr, nullptr, nullptr);
        if (!window || !SetWindowSubclass(window, childProc, 1, reinterpret_cast<DWORD_PTR>(this))) throw E_FAIL;
        std::lock_guard guard(box->queue);
        box->window = window;
    }

    static void environmentCreated(Browser& self, HRESULT result, ICoreWebView2Environment* env) {
        check(result);
        if (!env) throw E_FAIL;
        check(env->QueryInterface(IID_PPV_ARGS(&self.environment)));
        ComPtr<ICoreWebView2ControllerOptions> options;
        check(self.environment->CreateCoreWebView2ControllerOptions(&options));
        check(options->put_IsInPrivateModeEnabled(TRUE));
        check(self.environment->CreateCoreWebView2ControllerWithOptions(self.window, options.Get(),
            self.on<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler>(
                [](Browser& host, HRESULT status, ICoreWebView2Controller* created) {
                    check(status);
                    if (!created) throw E_FAIL;
                    host.configure(created);
                }).Get()));
    }

    void run(HWND parent, const std::wstring& directory) {
        createWindow(parent);
        drain();
        if (stopped) return;
        check(CreateCoreWebView2EnvironmentWithOptions(nullptr, directory.c_str(), nullptr,
            on<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>(environmentCreated).Get()));
        MSG msg{};
        while (!stopped && GetMessageW(&msg, nullptr, 0, 0) > 0) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    void finishPending() {
        for (auto& pair : pending) if (pair.second.deferral) pair.second.deferral->Complete();
    }

    ~Browser() {
        {
            std::lock_guard guard(box->queue);
            box->window = nullptr;
        }
        finishPending();
        if (controller) controller->Close();
        if (window) DestroyWindow(window);
    }
};

// JNA owns these strings only until ydCreateWithFilter returns.
struct BrowserRequest {
    HWND parent;
    const wchar_t* directory;
    const wchar_t* url;
    const wchar_t* html;
    const wchar_t* init;
    int frameMessages;
    const wchar_t* userAgent;

    bool validHost(RequestFilter filter) const {
        return frameMessages == 2 || (parent && filter);
    }

    bool valid(Listener listener, RequestFilter filter) const {
        return validHost(filter) && hasText(directory) && url && listener;
    }

    void start(const std::shared_ptr<Mailbox>& box) const {
        std::thread([box, parent = parent, frameMessages = frameMessages,
                     agent = copyString(userAgent),
                     dir = std::wstring(directory), source = std::wstring(url),
                     wrapper = copyString(html), script = copyString(init)] {
            if (FAILED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED))) return box->send(errorMessage);
            try {
                auto host = std::make_shared<Browser>();
                host->box = box;
                host->url = source;
                host->html = wrapper;
                host->init = script;
                host->frameMessages = frameMessages != 0;
                host->discovery = frameMessages == 2;
                host->customAgent = agent;
                host->run(parent, dir);
            } catch (...) { box->send(errorMessage); }
            CoUninitialize();
        }).detach();
    }
};
// Register before launch so callbacks can see the mailbox even during startup.
// No handle may escape the JNA boundary if creating the worker fails.
template<class Start>
void* registerPlayer(Listener listener, RequestFilter filter, Start start) {
    void* handle = nullptr;
    try {
        auto box = std::make_shared<Mailbox>();
        box->listener = listener;
        box->filter = filter;
        {
            std::lock_guard guard(handles);
            handle = reinterpret_cast<void*>(++serial);
            players.emplace(handle, box);
        }
        start(box);
        return handle;
    } catch (...) {
        std::lock_guard guard(handles);
        players.erase(handle);
        return nullptr;
    }
}
} // namespace

extern "C" __declspec(dllexport) void* __cdecl ydCreateWithFilter(void* parent, const wchar_t* directory,
        const wchar_t* url, const wchar_t* html, const wchar_t* init, int frameMessages, const wchar_t* userAgent,
        Listener listener, RequestFilter filter) {
    const BrowserRequest request{static_cast<HWND>(parent), directory, url, html, init, frameMessages, userAgent};
    if (!request.valid(listener, filter)) return nullptr;
    // The JNA library reference can disappear while an STA is winding down.
    HMODULE module = nullptr;
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_PIN,
                            reinterpret_cast<LPCWSTR>(&ydCreateWithFilter), &module)) return nullptr;
    return registerPlayer(listener, filter, [&](const auto& box) { request.start(box); });
}

extern "C" __declspec(dllexport) void __cdecl ydBounds(void* handle, int x, int y, int width, int height) {
    if (auto box = lookup(handle)) {
        std::lock_guard guard(box->queue);
        box->bounds = {x, y, width, height};
        box->resized = true;
        box->wake();
    }
}

extern "C" __declspec(dllexport) void __cdecl ydEval(void* handle, const wchar_t* script) {
    if (!hasText(script)) return;
    enqueue(handle, [&](Mailbox& box) {
        if (box.scripts.size() >= 128) return;
        box.scripts.emplace_back(script);
        box.wake();
    });
}

extern "C" __declspec(dllexport) void __cdecl ydClose(void* handle) {
    if (auto box = lookup(handle)) {
        {
            std::lock_guard guard(box->delivery);
            box->listener = nullptr;
            box->filter = nullptr;
        }
        {
            std::lock_guard guard(box->queue);
            box->closed = true;
            box->wake();
        }
        std::lock_guard guard(handles);
        players.erase(handle);
    }
}

extern "C" __declspec(dllexport) void __cdecl ydAd(void* handle, int active) {
    if (auto box = lookup(handle)) {
        std::lock_guard guard(box->queue);
        box->mute = active;
        box->wake();
    }
}

extern "C" __declspec(dllexport) void __cdecl ydRespond(void* handle, long long id, int status,
        const wchar_t* reason, const wchar_t* headers, const BYTE* bytes, int length) {
    const ReplyBody body{bytes, length};
    if (!body.valid() || !reason || !headers) return;
    enqueue(handle, [&](Mailbox& box) {
        box.responses.push_back({id, status, reason, headers, body.copy()});
        box.wake();
    });
}
