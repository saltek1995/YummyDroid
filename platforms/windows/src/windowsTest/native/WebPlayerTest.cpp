// Standalone x64 console test. Build this translation unit instead of WebPlayer.cpp
// with the same C++17 headers and libraries as build-web-player.ps1, without /LD.
// The native implementation stays private to the DLL and this test executable.
#include "../../windowsMain/native/WebPlayer.cpp"
#include <cassert>
#include <new>

#ifdef NDEBUG
#error WebPlayerTest requires assertions enabled
#endif

namespace {
using namespace Microsoft::WRL;

std::vector<std::wstring> messages;

void __cdecl receive(const wchar_t* message) {
    messages.emplace_back(message);
}

int __cdecl allow(const wchar_t*) { return 0; }

std::shared_ptr<Browser> browser() {
    auto host = std::make_shared<Browser>();
    host->box = std::make_shared<Mailbox>();
    host->box->listener = receive;
    host->box->filter = allow;
    host->url = L"https://example.invalid/";
    return host;
}

void expectQuit() {
    MSG msg{};
    assert(PeekMessageW(&msg, nullptr, WM_QUIT, WM_QUIT, PM_REMOVE));
    assert(msg.message == WM_QUIT);
}

void expectFailure(const std::shared_ptr<Browser>& host) {
    assert(host->stopped);
    assert(messages.size() == 1 && messages.front() == errorMessage);
    expectQuit();
    messages.clear();
}

void requestValidation() {
    BrowserRequest request{nullptr, L"cache", L"https://example.invalid/", nullptr, nullptr, 2, nullptr};
    assert(request.valid(receive, nullptr));
    assert(!request.valid(nullptr, nullptr));
    request.frameMessages = 1;
    assert(!request.valid(receive, allow));
    request.parent = GetDesktopWindow();
    assert(!request.valid(receive, nullptr));
    assert(request.valid(receive, allow));
    request.directory = L"";
    assert(!request.valid(receive, allow));
    request.directory = nullptr;
    assert(!request.valid(receive, allow));
    assert(!ydCreateWithFilter(nullptr, L"cache", nullptr, nullptr, nullptr, 2, nullptr, receive, nullptr));
    assert(players.empty());
}

HANDLE startupError = nullptr;

void __cdecl onStartupError(const wchar_t* text) {
    if (!wcscmp(text, errorMessage)) SetEvent(startupError);
}

void failedStartupReleasesHandle() {
    // Both an invalid parent and an empty URL fail validation before WebView2 startup.
    startupError = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    assert(startupError);
    auto handle = ydCreateWithFilter(GetDesktopWindow(), L"cache", L"", nullptr, nullptr,
                                     0, nullptr, onStartupError, allow);
    assert(handle);
    assert(WaitForSingleObject(startupError, 5000) == WAIT_OBJECT_0);
    ydClose(handle);
    assert(!lookup(handle));
    CloseHandle(startupError);
    startupError = nullptr;
}

void workerLaunchFailureUnregistersOnlyItsOwnMailbox() {
    void* other = registerPlayer(receive, allow, [](const auto&) {});
    assert(other);
    std::weak_ptr<Mailbox> failed;
    void* handle = registerPlayer(receive, allow, [&](const auto& box) {
        failed = box;
        assert(players.size() == 2);
        throw std::bad_alloc();
    });
    assert(handle == nullptr && failed.expired());
    assert(players.size() == 1 && lookup(other));
    ydClose(other);
}

struct CertificateRequest : RuntimeClass<RuntimeClassFlags<ClassicCom>,
                                          ICoreWebView2ClientCertificateRequestedEventArgs> {
    BOOL cancel = FALSE, handled = FALSE;
    HRESULT STDMETHODCALLTYPE put_Cancel(BOOL value) override { cancel = value; return S_OK; }
    HRESULT STDMETHODCALLTYPE put_Handled(BOOL value) override { handled = value; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_Cancel(BOOL* result) override { *result = cancel; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_Handled(BOOL* result) override { *result = handled; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_Host(LPWSTR*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_Port(int*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_IsProxy(BOOL*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_AllowedCertificateAuthorities(ICoreWebView2StringCollection**) override {
        return E_NOTIMPL;
    }
    HRESULT STDMETHODCALLTYPE get_MutuallyTrustedCertificates(ICoreWebView2ClientCertificateCollection**) override {
        return E_NOTIMPL;
    }
    HRESULT STDMETHODCALLTYPE get_SelectedCertificate(ICoreWebView2ClientCertificate**) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE put_SelectedCertificate(ICoreWebView2ClientCertificate*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE GetDeferral(ICoreWebView2Deferral**) override { return E_NOTIMPL; }
};

void clientCertificateRequestDoesNotOpenASystemPrompt() {
    auto host = browser();
    auto request = Make<CertificateRequest>();
    auto handler = host->on<ICoreWebView2ClientCertificateRequestedEventHandler>(Browser::denyClientCertificate);
    assert(handler->Invoke(nullptr, request.Get()) == S_OK);
    assert(request->cancel && request->handled && !host->stopped);
}

struct PermissionRequest : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2PermissionRequestedEventArgs> {
    COREWEBVIEW2_PERMISSION_STATE state = COREWEBVIEW2_PERMISSION_STATE_DEFAULT;
    HRESULT STDMETHODCALLTYPE put_State(COREWEBVIEW2_PERMISSION_STATE value) override { state = value; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_State(COREWEBVIEW2_PERMISSION_STATE* result) override { *result = state; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_Uri(LPWSTR*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_PermissionKind(COREWEBVIEW2_PERMISSION_KIND*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_IsUserInitiated(BOOL*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE GetDeferral(ICoreWebView2Deferral**) override { return E_NOTIMPL; }
};

void denyBrowserPermissionWithoutPrompting() {
    auto host = browser();
    auto request = Make<PermissionRequest>();
    auto handler = host->on<ICoreWebView2PermissionRequestedEventHandler>(Browser::denyPermission);
    assert(handler->Invoke(nullptr, request.Get()) == S_OK);
    assert(request->state == COREWEBVIEW2_PERMISSION_STATE_DENY && !host->stopped);
}

void environmentErrorsStopOnce() {
    for (HRESULT status : {E_FAIL, S_OK}) {
        auto host = browser();
        auto handler = host->on<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>(
            Browser::environmentCreated);
        messages.clear();
        assert(handler->Invoke(status, nullptr) == S_OK);
        assert(handler->Invoke(status, nullptr) == S_OK);
        assert(!host->environment && !host->ready);
        expectFailure(host);
    }
}

void startupQueues() {
    auto host = browser();
    auto box = host->box;
    void* handle = box.get();
    players.emplace(handle, box);
    ydEval(handle, nullptr);
    ydEval(handle, L"");
    assert(box->scripts.empty());
    wchar_t script[] = L"first";
    ydEval(handle, script);
    script[0] = L'x';
    for (int i = 0; i < 128; ++i) ydEval(handle, L"next");
    ydAd(handle, 1);
    ydBounds(handle, 3, 5, 640, 360);
    ydBounds(handle, 7, 9, 800, 450);
    Browser::Updates initial{};
    assert(host->takeUpdates(initial));
    assert(initial.resize);
    assert(initial.size.x == 7);
    assert(initial.size.width == 800);
    assert(initial.mute == -1);
    assert(box->mute == 1);
    assert(initial.scripts.empty());
    host->ready = true;
    Browser::Updates ready{};
    assert(host->takeUpdates(ready));
    assert(!ready.resize);
    assert(ready.scripts.size() == 128);
    assert(ready.scripts.front() == L"first");
    ydClose(handle);
}

void responseBuffersAndClose() {
    auto host = browser();
    auto box = host->box;
    void* handle = box.get();
    players.emplace(handle, box);
    BYTE bytes[]{1, 2, 3};
    ydRespond(handle, 1, 200, L"OK", L"", nullptr, 1);
    ydRespond(handle, 1, 200, L"OK", L"", bytes, -1);
    ydRespond(handle, 1, 200, nullptr, L"", bytes, 3);
    ydRespond(handle, 1, 200, L"OK", nullptr, bytes, 3);
    assert(box->responses.empty());
    ydRespond(handle, 2, 200, L"OK", L"", bytes, 3);
    ydRespond(handle, 3, 204, L"No content", L"", nullptr, 0);
    bytes[0] = 9;
    Browser::Updates initial{};
    assert(host->takeUpdates(initial));
    assert(initial.replies.size() == 2);
    assert(initial.replies[0].body[0] == 1);
    assert(initial.replies[1].body.empty());
    ydClose(handle);
    ydClose(handle);
    ydEval(handle, L"late");
    ydRespond(handle, 4, 200, L"OK", L"", bytes, 3);
    assert(box->closed);
    assert(!lookup(handle));
    assert(!box->listener);
    assert(!box->filter);
    assert(box->scripts.empty());
    assert(box->responses.empty());
    messages.clear();
    box->send(L"late");
    assert(messages.empty());
    host->drain();
    assert(host->stopped);
    expectQuit();
}

void queueFailureDoesNotLoseLaterUpdates() {
    auto host = browser();
    auto box = host->box;
    void* handle = box.get();
    players.emplace(handle, box);
    enqueue(handle, [](Mailbox&) { throw std::bad_alloc(); });
    ydEval(handle, L"retry");
    assert(box->scripts.size() == 1 && box->scripts.front() == L"retry");
    ydClose(handle);
    ydBounds(handle, 10, 20, 800, 600);
    assert(!box->resized);
}

void navigationLimits() {
    auto host = browser();
    assert(!host->allowsNavigation(nullptr));
    assert(!host->allowsNavigation(L"http://example.invalid/"));
    assert(host->allowsNavigation(L"https://other.invalid/"));
    host->html = L"<html></html>";
    assert(!host->allowsNavigation(L"https://other.invalid/"));
    assert(host->allowsNavigation(host->url.c_str()));
    host->ready = true;
    assert(!host->allowsNavigation(host->url.c_str()));
    assert(Browser::allowsFrame(L"about:blank"));
    assert(Browser::allowsFrame(L"about:srcdoc"));
    assert(!Browser::allowsFrame(L"file:///local"));
}

struct NavigationStart : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2NavigationStartingEventArgs> {
    LPCWSTR uri = nullptr;
    BOOL cancelled = FALSE;
    HRESULT STDMETHODCALLTYPE get_Uri(LPWSTR* value) override {
        *value = nullptr;
        return uri ? SHStrDupW(uri, value) : S_OK;
    }
    HRESULT STDMETHODCALLTYPE get_IsUserInitiated(BOOL*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_IsRedirected(BOOL*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_RequestHeaders(ICoreWebView2HttpRequestHeaders**) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_Cancel(BOOL* value) override { *value = cancelled; return S_OK; }
    HRESULT STDMETHODCALLTYPE put_Cancel(BOOL value) override { cancelled = value; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_NavigationId(UINT64*) override { return E_NOTIMPL; }
};

void navigationCallbacks() {
    auto host = browser();
    auto top = host->on<ICoreWebView2NavigationStartingEventHandler>(Browser::navigationStarting);
    auto frame = host->on<ICoreWebView2NavigationStartingEventHandler>(Browser::frameNavigationStarting);
    auto cancelled = [](const auto& event, LPCWSTR uri) {
        auto args = Make<NavigationStart>();
        args->uri = uri;
        assert(event->Invoke(nullptr, args.Get()) == S_OK);
        return args->cancelled;
    };
    assert(!cancelled(top, host->url.c_str()));
    assert(cancelled(top, L"about:blank"));
    host->ready = true;
    assert(cancelled(top, host->url.c_str()));
    assert(!cancelled(frame, L"about:blank"));
    assert(!cancelled(frame, L"HTTPS://example.invalid/"));
    assert(cancelled(frame, L"file:///local"));
    assert(cancelled(frame, nullptr));
    assert(!host->stopped);
}

struct NavigationResult : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2NavigationCompletedEventArgs2> {
    BOOL success = TRUE;
    int status = 200;
    HRESULT STDMETHODCALLTYPE get_IsSuccess(BOOL* value) override { *value = success; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_WebErrorStatus(COREWEBVIEW2_WEB_ERROR_STATUS*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_NavigationId(UINT64*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_HttpStatusCode(int* value) override { *value = status; return S_OK; }
};

void navigationReadiness() {
    for (int status : {0, 200, 400, 503}) {
        auto host = browser();
        auto completed = host->on<ICoreWebView2NavigationCompletedEventHandler>(Browser::navigationCompleted);
        auto args = Make<NavigationResult>();
        args->success = status != 0;
        args->status = status;
        messages.clear();
        assert(completed->Invoke(nullptr, args.Get()) == S_OK);
        args->status = 500;
        assert(completed->Invoke(nullptr, args.Get()) == S_OK);
        if (status == 200) {
            assert(host->ready && !host->stopped);
            assert(messages.size() == 1 && messages.front() == LR"({"type":"host-ready"})");
        } else {
            assert(!host->ready);
            expectFailure(host);
        }
    }
}

struct ProcessFailure : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2ProcessFailedEventArgs> {
    COREWEBVIEW2_PROCESS_FAILED_KIND kind = COREWEBVIEW2_PROCESS_FAILED_KIND_GPU_PROCESS_EXITED;
    HRESULT STDMETHODCALLTYPE get_ProcessFailedKind(COREWEBVIEW2_PROCESS_FAILED_KIND* value) override {
        *value = kind;
        return S_OK;
    }
};

void processFailureCallbacks() {
    for (auto kind : {COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED,
                      COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED}) {
        auto host = browser();
        auto failed = host->on<ICoreWebView2ProcessFailedEventHandler>(Browser::processFailed);
        auto args = Make<ProcessFailure>();
        messages.clear();
        assert(failed->Invoke(nullptr, args.Get()) == S_OK);
        assert(!host->stopped && messages.empty());
        args->kind = kind;
        assert(failed->Invoke(nullptr, args.Get()) == S_OK);
        expectFailure(host);
    }
}

struct Message : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2WebMessageReceivedEventArgs> {
    std::wstring text;
    HRESULT STDMETHODCALLTYPE get_Source(LPWSTR*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_WebMessageAsJson(LPWSTR*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE TryGetWebMessageAsString(LPWSTR* value) override {
        return SHStrDupW(text.c_str(), value);
    }
};

void messageLimitsAndLifetime() {
    auto host = browser();
    auto event = host->on<ICoreWebView2WebMessageReceivedEventHandler>(Browser::message);
    auto data = Make<Message>();
    messages.clear();
    for (bool discovery : {false, true}) {
        host->discovery = discovery;
        const auto limit = discovery ? 4194304 : 65536;
        data->text.assign(limit, L'a');
        event->Invoke(nullptr, data.Get());
        assert(messages.size() == 1);
        assert(messages.front() == (discovery ? L"@message\n" + data->text : data->text));
        messages.clear();
        data->text.push_back(L'a');
        event->Invoke(nullptr, data.Get());
        assert(messages.empty());
    }
    data->text = L"late";
    host->stopped = true;
    event->Invoke(nullptr, data.Get());
    std::weak_ptr<Browser> weak = host;
    host.reset();
    assert(weak.expired());
    event->Invoke(nullptr, data.Get());
    assert(messages.empty());
}

struct Deferral : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2Deferral> {
    int calls = 0;
    HRESULT STDMETHODCALLTYPE Complete() override { ++calls; return S_OK; }
};

struct HeaderIterator : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2HttpHeadersCollectionIterator> {
    BOOL more = TRUE;
    HRESULT STDMETHODCALLTYPE GetCurrentHeader(LPWSTR* name, LPWSTR* value) override {
        HRESULT result = SHStrDupW(L"Accept", name);
        return FAILED(result) ? result : SHStrDupW(L"text/plain", value);
    }
    HRESULT STDMETHODCALLTYPE get_HasCurrentHeader(BOOL* value) override { *value = more; return S_OK; }
    HRESULT STDMETHODCALLTYPE MoveNext(BOOL* value) override { *value = more = FALSE; return S_OK; }
};

struct RequestHeaders : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2HttpRequestHeaders> {
    std::wstring name, value;
    HRESULT setResult = S_OK;
    HRESULT STDMETHODCALLTYPE SetHeader(LPCWSTR key, LPCWSTR text) override {
        name = key;
        value = text;
        return setResult;
    }
    HRESULT STDMETHODCALLTYPE GetIterator(ICoreWebView2HttpHeadersCollectionIterator** out) override {
        return Make<HeaderIterator>().CopyTo(out);
    }
    HRESULT STDMETHODCALLTYPE GetHeader(LPCWSTR, LPWSTR*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE GetHeaders(LPCWSTR, ICoreWebView2HttpHeadersCollectionIterator**) override {
        return E_NOTIMPL;
    }
    HRESULT STDMETHODCALLTYPE Contains(LPCWSTR, BOOL*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE RemoveHeader(LPCWSTR) override { return E_NOTIMPL; }
};

struct WebRequest : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2WebResourceRequest> {
    ComPtr<RequestHeaders> headers = Make<RequestHeaders>();
    HRESULT STDMETHODCALLTYPE get_Uri(LPWSTR* uri) override { return SHStrDupW(L"https://example.invalid/item", uri); }
    HRESULT STDMETHODCALLTYPE get_Method(LPWSTR* method) override { return SHStrDupW(L"GET", method); }
    HRESULT STDMETHODCALLTYPE get_Headers(ICoreWebView2HttpRequestHeaders** out) override { return headers.CopyTo(out); }
    HRESULT STDMETHODCALLTYPE put_Uri(LPCWSTR) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE put_Method(LPCWSTR) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_Content(IStream**) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE put_Content(IStream*) override { return E_NOTIMPL; }
};

struct RequestEvent : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2WebResourceRequestedEventArgs> {
    ComPtr<WebRequest> request = Make<WebRequest>();
    ComPtr<Deferral> deferral = Make<Deferral>();
    HRESULT STDMETHODCALLTYPE get_Request(ICoreWebView2WebResourceRequest** out) override { return request.CopyTo(out); }
    HRESULT STDMETHODCALLTYPE GetDeferral(ICoreWebView2Deferral** out) override { return deferral.CopyTo(out); }
    HRESULT STDMETHODCALLTYPE get_Response(ICoreWebView2WebResourceResponse**) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE put_Response(ICoreWebView2WebResourceResponse*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_ResourceContext(COREWEBVIEW2_WEB_RESOURCE_CONTEXT*) override { return E_NOTIMPL; }
};

void deferredRequestDelivery() {
    auto host = browser();
    host->discovery = true;
    auto first = Make<RequestEvent>();
    auto second = Make<RequestEvent>();
    messages.clear();
    host->serveRequest(first.Get(), nullptr);
    host->serveRequest(second.Get(), nullptr);
    assert(messages.size() == 2);
    assert(messages.front() == L"@request\n1\nGET\nhttps://example.invalid/item\nAccept: text/plain\r\n");
    assert(host->pending.size() == 2);
    void* handle = host->box.get();
    players.emplace(handle, host->box);
    ydRespond(handle, 2, 0, L"", L"Cookie: local=two", nullptr, 0);
    ydRespond(handle, 1, 0, L"", L"Cookie: local=one\r\nOther: text", nullptr, 0);
    assert(!first->deferral->calls && !second->deferral->calls);
    host->drain();
    assert(host->pending.empty());
    assert(first->deferral->calls == 1 && second->deferral->calls == 1);
    assert(first->request->headers->name.empty());
    assert(second->request->headers->name == L"Cookie");
    assert(second->request->headers->value == L"local=two");
    ydClose(handle);
}

void headerFailureReleasesOnlyTheFailedRequest() {
    auto host = browser();
    auto first = Make<RequestEvent>();
    auto second = Make<RequestEvent>();
    auto& failed = host->pending[1];
    failed.args = first;
    failed.deferral = first->deferral;
    host->pending[2].deferral = second->deferral;
    first->request->headers->setResult = E_FAIL;
    ResourceReply reply{1, 0, L"", L"Cookie: local=value", {}};
    messages.clear();
    host->dispatch([&] { host->complete(reply); });
    expectFailure(host);
    assert(first->deferral->calls == 1);
    assert(!second->deferral->calls);
    host->complete(reply);
    host.reset();
    assert(first->deferral->calls == 1 && second->deferral->calls == 1);
}

void filterLifetime() {
    const auto host = browser();
    const auto box = host->box;
    const auto uri = L"https://example.invalid/media";
    assert(!box->blocked(uri));
    auto args = Make<RequestEvent>();
    host->servePlaybackRequest(args.Get(), uri);
    assert(!args->deferral->calls && host->pending.empty());
    box->filter = [](const wchar_t*) { return 1; };
    assert(box->blocked(uri));
    box->filter = allow;
    players.emplace(box.get(), box);
    ydClose(box.get());
    assert(box->blocked(uri));
}

void requestLimitStopsBeforeTakingAnotherDeferral() {
    auto host = browser();
    host->discovery = true;
    auto args = Make<RequestEvent>();
    for (int id = 1; id <= 512; ++id) host->pending.try_emplace(id);
    messages.clear();
    host->dispatch([&] { host->serveRequest(args.Get(), nullptr); });
    assert(host->pending.size() == 512 && host->requestId == 0);
    assert(!args->deferral->calls);
    expectFailure(host);
}

struct ResponseView : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2WebResourceResponseView> {
    int status = 200;
    HRESULT STDMETHODCALLTYPE get_StatusCode(int* value) override { *value = status; return S_OK; }
    HRESULT STDMETHODCALLTYPE get_Headers(ICoreWebView2HttpResponseHeaders**) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE get_ReasonPhrase(LPWSTR*) override { return E_NOTIMPL; }
    HRESULT STDMETHODCALLTYPE GetContent(ICoreWebView2WebResourceResponseViewGetContentCompletedHandler*) override {
        return E_NOTIMPL;
    }
};

struct ResponseEvent : RuntimeClass<RuntimeClassFlags<ClassicCom>, ICoreWebView2WebResourceResponseReceivedEventArgs> {
    ComPtr<ResponseView> response;
    HRESULT STDMETHODCALLTYPE get_Request(ICoreWebView2WebResourceRequest** out) override {
        return Make<WebRequest>().CopyTo(out);
    }
    HRESULT STDMETHODCALLTYPE get_Response(ICoreWebView2WebResourceResponseView** out) override {
        return response ? response.CopyTo(out) : E_FAIL;
    }
};

void reportOnlyHttpFailures() {
    auto host = browser();
    auto event = host->on<ICoreWebView2WebResourceResponseReceivedEventHandler>(Browser::responseReceived);
    auto args = Make<ResponseEvent>();
    messages.clear();
    assert(event->Invoke(nullptr, args.Get()) == S_OK);
    args->response = Make<ResponseView>();
    assert(event->Invoke(nullptr, args.Get()) == S_OK);
    assert(messages.empty());
    args->response->status = 503;
    assert(event->Invoke(nullptr, args.Get()) == S_OK);
    assert(messages.size() == 1 && messages.front() == L"@error\n503\nhttps://example.invalid/item");
    assert(!host->stopped);
}

void finishEachRequestOnce() {
    auto host = browser();
    auto completed = Make<Deferral>();
    auto cancelled = Make<Deferral>();
    host->pending[1].deferral = completed;
    host->pending[2].deferral = cancelled;
    ResourceReply reply{1, 0, L"", L"", {}};
    host->complete(reply);
    host->complete(reply);
    assert(completed->calls == 1 && cancelled->calls == 0);
    host.reset();
    assert(completed->calls == 1 && cancelled->calls == 1);
}

void childWindowLifetime() {
    auto host = browser();
    HWND parent = CreateWindowW(L"STATIC", nullptr, WS_POPUP, 0, 0, 640, 360,
        nullptr, nullptr, nullptr, nullptr);
    assert(parent);
    host->createWindow(parent);
    HWND child = host->window;
    assert(child);
    assert(child == host->box->window);
    assert(GetParent(child) == parent);
    host->box->bounds = {3, 7, 320, 180};
    host->box->resized = true;
    SendMessageW(child, update, 0, 0);
    RECT rect{};
    GetClientRect(child, &rect);
    assert(rect.right == 320 && rect.bottom == 180);
    assert(GetWindowLongW(child, GWL_STYLE) & WS_VISIBLE);
    host->resizeWindow({0, 0, 0, 180});
    assert(!(GetWindowLongW(child, GWL_STYLE) & WS_VISIBLE));
    host->resizeWindow({0, 0, 320, -1});
    assert(!(GetWindowLongW(child, GWL_STYLE) & WS_VISIBLE));
    host->resizeWindow({0, 0, 160, 90});
    assert(GetWindowLongW(child, GWL_STYLE) & WS_VISIBLE);
    assert(GetClientRect(child, &rect) && rect.right == 160 && rect.bottom == 90);
    DestroyWindow(parent);
    assert(host->stopped);
    assert(!host->window);
    assert(!host->box->window);
    expectQuit();
}
} // namespace

#include "WebPlayerRuntimeTest.h"

// With two fresh profile paths, also exercise the installed WebView2 runtime.
int wmain(int argc, wchar_t** argv) {
    check(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED));
    requestValidation();
    workerLaunchFailureUnregistersOnlyItsOwnMailbox();
    failedStartupReleasesHandle();
    clientCertificateRequestDoesNotOpenASystemPrompt();
    denyBrowserPermissionWithoutPrompting();
    environmentErrorsStopOnce();
    startupQueues();
    responseBuffersAndClose();
    queueFailureDoesNotLoseLaterUpdates();
    navigationLimits();
    navigationCallbacks();
    navigationReadiness();
    processFailureCallbacks();
    messageLimitsAndLifetime();
    deferredRequestDelivery();
    headerFailureReleasesOnlyTheFailedRequest();
    filterLifetime();
    requestLimitStopsBeforeTakingAnotherDeferral();
    reportOnlyHttpFailures();
    finishEachRequestOnce();
    childWindowLifetime();
    assert(players.empty());
    CoUninitialize();
    return argc == 1 ? 0 : runIsolatedWebViewTests(argc, argv);
}
