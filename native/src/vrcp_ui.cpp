// 桌面预览窗口：Win32 + D3D11 + RmlUi，把插件推送的模型渲染成好友位置面板。
// 这是 OpenVR 悬浮窗的临时替代品；二者的页面与数据模型保持一致。
#include "vrcp_internal.h"

#include <windows.h>

#include "RmlUi_Backend.h"
#include <RmlUi/Core.h>
#include <RmlUi/Core/Context.h>
#include <RmlUi/Core/DataModelHandle.h>
#include <RmlUi/Core/ElementDocument.h>

#include <algorithm>
#include <string>
#include <utility>
#include <vector>

namespace vrcp {

void TouchModel() {
    EngineShared& s = Shared();
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        ++s.model.revision;
        if (s.running) hwnd = static_cast<HWND>(s.hwnd);
    }
    if (hwnd != nullptr) PostMessageW(hwnd, WM_APP + 0x51, 0, 0);
}

}  // namespace vrcp

namespace {

constexpr const char* kFontFamily = "vrcpanel-ui";
constexpr const char* kContextName = "main";
constexpr const char* kModelName = "main";

struct PanelRow {
    Rml::String key;
    Rml::String title;
    Rml::String meta;
    Rml::String friends;
    Rml::String primary_action;
    Rml::String primary_label;
    Rml::String secondary_action;
    Rml::String secondary_label;
    Rml::String secondary_arg;
};

struct PanelModel {
    Rml::String account = "未登录";
    Rml::String status = "准备中";
    Rml::String summary;
    Rml::String notice;
    Rml::String footer;
    Rml::String empty_title = "暂无在线好友位置";
    Rml::String empty_desc = "在桌面控制面板登录 VRChat 后，点击右上角「刷新」。";
    bool loading = false;
    bool has_notice = false;
    bool has_rows = false;
    bool empty = true;
    std::vector<PanelRow> instances;
};

struct PanelRuntime {
    PanelModel model;
    Rml::DataModelHandle handle;
    uint64_t applied_revision = 0;
};

std::wstring Utf8ToWide(const std::string& text) {
    if (text.empty()) return {};
    const int count = MultiByteToWideChar(CP_UTF8, 0, text.c_str(), static_cast<int>(text.size()), nullptr, 0);
    if (count <= 0) return {};
    std::wstring result(static_cast<size_t>(count), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.c_str(), static_cast<int>(text.size()), result.data(), count);
    return result;
}

std::string WideToUtf8(const std::wstring& text) {
    if (text.empty()) return {};
    const int count = WideCharToMultiByte(CP_UTF8, 0, text.c_str(), static_cast<int>(text.size()), nullptr, 0, nullptr, nullptr);
    if (count <= 0) return {};
    std::string result(static_cast<size_t>(count), '\0');
    WideCharToMultiByte(CP_UTF8, 0, text.c_str(), static_cast<int>(text.size()), result.data(), count, nullptr, nullptr);
    return result;
}

bool ReadFileUtf8(const std::wstring& path, std::string& out) {
    HANDLE file = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    LARGE_INTEGER size = {};
    if (!GetFileSizeEx(file, &size) || size.QuadPart <= 0 || size.QuadPart > 8 * 1024 * 1024) {
        CloseHandle(file);
        return false;
    }
    out.resize(static_cast<size_t>(size.QuadPart));
    DWORD read = 0;
    const BOOL ok = ReadFile(file, out.data(), static_cast<DWORD>(out.size()), &read, nullptr);
    CloseHandle(file);
    if (!ok) return false;
    out.resize(read);
    return true;
}

std::wstring ModuleDirectory() {
    HMODULE module = nullptr;
    GetModuleHandleExW(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        reinterpret_cast<LPCWSTR>(&ModuleDirectory),
        &module);
    wchar_t buffer[MAX_PATH * 4] = {};
    const DWORD length = GetModuleFileNameW(module, buffer, static_cast<DWORD>(std::size(buffer)));
    if (length == 0) return L".";
    std::wstring path(buffer, length);
    const size_t slash = path.find_last_of(L"\\/");
    return slash == std::wstring::npos ? std::wstring(L".") : path.substr(0, slash);
}

bool FileExists(const std::wstring& path) {
    const DWORD attributes = GetFileAttributesW(path.c_str());
    return attributes != INVALID_FILE_ATTRIBUTES && (attributes & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::string InlineStyles(const std::string& rml, const std::string& rcss) {
    std::string doc = rml;
    const std::string style = "<style>\n" + rcss + "\n</style>";
    const std::string placeholder = "<!--STYLE-->";
    const size_t pos = doc.find(placeholder);
    if (pos != std::string::npos) {
        doc.replace(pos, placeholder.size(), style);
        return doc;
    }
    const size_t head = doc.find("<head>");
    if (head != std::string::npos) doc.insert(head + 6, style);
    return doc;
}

bool LoadPanelFont(const vrcp_config& config, std::string& used, std::string& error) {
    std::vector<std::wstring> candidates;
    const std::string configured = vrcp::CopyField(config.font_path, sizeof(config.font_path));
    if (!configured.empty()) candidates.push_back(Utf8ToWide(configured));
    candidates.emplace_back(L"C:\\Windows\\Fonts\\msyh.ttc");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\msyh.ttf");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\Deng.ttf");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\simhei.ttf");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\simsun.ttc");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\msyhbd.ttc");

    for (const std::wstring& candidate : candidates) {
        if (candidate.empty() || !FileExists(candidate)) continue;
        const std::string path_utf8 = WideToUtf8(candidate);
        if (Rml::LoadFontFace(path_utf8, kFontFamily, Rml::Style::FontStyle::Normal, Rml::Style::FontWeight::Auto, true, 0)) {
            used = path_utf8;
            return true;
        }
    }
    error = "未找到可用的中文字体（可在设置里指定 font_path，例如 C:\\Windows\\Fonts\\msyh.ttc）";
    return false;
}

void OnPanelAction(Rml::DataModelHandle, Rml::Event&, const Rml::VariantList& arguments) {
    std::string action;
    std::string arg;
    if (!arguments.empty() && arguments[0].GetType() == Rml::Variant::STRING) {
        action = arguments[0].Get<Rml::String>();
    }
    if (arguments.size() > 1 && arguments[1].GetType() == Rml::Variant::STRING) {
        arg = arguments[1].Get<Rml::String>();
    }
    vrcp_ui_action_callback callback = nullptr;
    void* user = nullptr;
    {
        vrcp::EngineShared& shared = vrcp::Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        callback = shared.action_callback;
        user = shared.action_user;
    }
    if (callback != nullptr) callback(user, action.c_str(), arg.c_str());
}

void ApplyPendingModel(PanelRuntime& runtime, bool dirty) {
    vrcp::UiModel snapshot;
    uint64_t revision = 0;
    {
        vrcp::EngineShared& shared = vrcp::Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        revision = shared.model.revision;
        if (revision == runtime.applied_revision) return;
        snapshot = shared.model;
    }

    runtime.model.account = snapshot.account;
    runtime.model.status = snapshot.status;
    runtime.model.summary = snapshot.summary;
    runtime.model.notice = snapshot.notice;
    runtime.model.footer = snapshot.footer;
    runtime.model.empty_title = snapshot.empty_title;
    runtime.model.empty_desc = snapshot.empty_desc;
    runtime.model.loading = snapshot.loading;
    runtime.model.has_notice = !snapshot.notice.empty();
    runtime.model.instances.clear();
    runtime.model.instances.reserve(snapshot.rows.size());
    for (const vrcp::UiRow& source : snapshot.rows) {
        PanelRow row;
        row.key = source.key;
        row.title = source.title;
        row.meta = source.meta;
        row.friends = source.friends;
        row.primary_action = source.primary_action;
        row.primary_label = source.primary_label;
        row.secondary_action = source.secondary_action;
        row.secondary_label = source.secondary_label;
        row.secondary_arg = source.secondary_arg;
        runtime.model.instances.push_back(std::move(row));
    }
    runtime.model.has_rows = !runtime.model.instances.empty();
    runtime.model.empty = runtime.model.instances.empty();
    runtime.applied_revision = revision;

    if (!dirty) return;
    runtime.handle.DirtyVariable("account");
    runtime.handle.DirtyVariable("status");
    runtime.handle.DirtyVariable("summary");
    runtime.handle.DirtyVariable("notice");
    runtime.handle.DirtyVariable("footer");
    runtime.handle.DirtyVariable("emptyTitle");
    runtime.handle.DirtyVariable("emptyDesc");
    runtime.handle.DirtyVariable("loading");
    runtime.handle.DirtyVariable("hasNotice");
    runtime.handle.DirtyVariable("hasRows");
    runtime.handle.DirtyVariable("empty");
    runtime.handle.DirtyVariable("instances");
}

HWND FindCurrentThreadWindow() {
    HWND found = nullptr;
    EnumThreadWindows(
        GetCurrentThreadId(),
        [](HWND hwnd, LPARAM lparam) -> BOOL {
            *reinterpret_cast<HWND*>(lparam) = hwnd;
            return FALSE;
        },
        reinterpret_cast<LPARAM>(&found));
    return found;
}

int32_t RunUiWindowInternal(const vrcp_config& config) {
    using namespace vrcp;

    std::string ui_dir = CopyField(config.ui_dir, sizeof(config.ui_dir));
    std::wstring ui_dir_w = ui_dir.empty() ? ModuleDirectory() + L"\\ui" : Utf8ToWide(ui_dir);
    const std::wstring rml_path = ui_dir_w + L"\\panel.rml";
    const std::wstring rcss_path = ui_dir_w + L"\\panel.rcss";

    std::string rml;
    std::string rcss;
    if (!ReadFileUtf8(rml_path, rml)) {
        SetLastError("找不到界面文件：" + WideToUtf8(rml_path));
        return VRCP_E_IO;
    }
    if (!ReadFileUtf8(rcss_path, rcss)) {
        SetLastError("找不到样式文件：" + WideToUtf8(rcss_path));
        return VRCP_E_IO;
    }
    const std::string document_text = InlineStyles(rml, rcss);

    bool backend_ready = false;
    bool rml_ready = false;
    Rml::Context* context = nullptr;
    Rml::ElementDocument* document = nullptr;
    PanelRuntime runtime;

    auto cleanup = [&]() {
        if (context != nullptr) {
            Rml::RemoveContext(kContextName);
            context = nullptr;
        }
        document = nullptr;
        if (rml_ready) {
            Rml::Shutdown();
            rml_ready = false;
        }
        if (backend_ready) {
            Backend::Shutdown();
            backend_ready = false;
        }
    };

    const int width = config.window_width > 0 ? config.window_width : 1120;
    const int height = config.window_height > 0 ? config.window_height : 760;
    if (!Backend::Initialize("VRC Panel", width, height, true)) {
        SetLastError("创建窗口或 D3D11 设备失败");
        cleanup();
        return VRCP_E_INIT;
    }
    backend_ready = true;

    Rml::SetSystemInterface(Backend::GetSystemInterface());
    Rml::SetRenderInterface(Backend::GetRenderInterface());
    if (!Rml::Initialise()) {
        SetLastError("Rml::Initialise 失败");
        cleanup();
        return VRCP_E_INIT;
    }
    rml_ready = true;

    std::string font_used;
    std::string font_error;
    if (!LoadPanelFont(config, font_used, font_error)) {
        SetLastError(font_error);
        cleanup();
        return VRCP_E_INIT;
    }

    context = Rml::CreateContext(kContextName, Rml::Vector2i(width, height));
    if (context == nullptr) {
        SetLastError("Rml::CreateContext 失败");
        cleanup();
        return VRCP_E_INIT;
    }

    Rml::DataModelConstructor constructor = context->CreateDataModel(kModelName);
    if (!constructor) {
        SetLastError("创建数据模型失败");
        cleanup();
        return VRCP_E_INIT;
    }
    if (auto row = constructor.RegisterStruct<PanelRow>()) {
        row.RegisterMember("key", &PanelRow::key);
        row.RegisterMember("title", &PanelRow::title);
        row.RegisterMember("meta", &PanelRow::meta);
        row.RegisterMember("friends", &PanelRow::friends);
        row.RegisterMember("primary_action", &PanelRow::primary_action);
        row.RegisterMember("primary_label", &PanelRow::primary_label);
        row.RegisterMember("secondary_action", &PanelRow::secondary_action);
        row.RegisterMember("secondary_label", &PanelRow::secondary_label);
        row.RegisterMember("secondary_arg", &PanelRow::secondary_arg);
    } else {
        SetLastError("注册列表行结构失败");
        cleanup();
        return VRCP_E_INIT;
    }
    if (!constructor.RegisterArray<std::vector<PanelRow>>()) {
        SetLastError("注册列表明数据模型失败");
        cleanup();
        return VRCP_E_INIT;
    }
    const bool bound =
        constructor.Bind("account", &runtime.model.account) &&
        constructor.Bind("status", &runtime.model.status) &&
        constructor.Bind("summary", &runtime.model.summary) &&
        constructor.Bind("notice", &runtime.model.notice) &&
        constructor.Bind("footer", &runtime.model.footer) &&
        constructor.Bind("emptyTitle", &runtime.model.empty_title) &&
        constructor.Bind("emptyDesc", &runtime.model.empty_desc) &&
        constructor.Bind("loading", &runtime.model.loading) &&
        constructor.Bind("hasNotice", &runtime.model.has_notice) &&
        constructor.Bind("hasRows", &runtime.model.has_rows) &&
        constructor.Bind("empty", &runtime.model.empty) &&
        constructor.Bind("instances", &runtime.model.instances) &&
        constructor.BindEventCallback("action", &OnPanelAction);
    if (!bound) {
        SetLastError("绑定数据模型字段失败");
        cleanup();
        return VRCP_E_INIT;
    }
    runtime.handle = constructor.GetModelHandle();

    // 加载文档前先把当前模型值填进绑定结构，避免首帧闪成默认值
    ApplyPendingModel(runtime, false);

    document = context->LoadDocumentFromMemory(document_text, "vrcpanel://panel.rml");
    if (document == nullptr) {
        SetLastError("加载 RML 失败（语法错误或引用了未声明字段）");
        cleanup();
        return VRCP_E_INIT;
    }
    document->Show();

    HWND hwnd = FindCurrentThreadWindow();
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        shared.hwnd = hwnd;
    }
    SignalInit(VRCP_OK);

    while (true) {
        ApplyPendingModel(runtime, true);
        const bool keep_running = Backend::ProcessEvents(context, nullptr, true);
        if (!keep_running) break;
        // WM_APP 唤醒后模型可能已更新，先同步再渲染
        ApplyPendingModel(runtime, true);
        context->Update();
        Backend::BeginFrame();
        context->Render();
        Backend::PresentFrame();
    }

    cleanup();
    return VRCP_OK;
}

}  // namespace

namespace vrcp {

int32_t RunUiWindow(const vrcp_config& config) {
    const int32_t code = RunUiWindowInternal(config);
    bool init_pending = false;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        init_pending = !shared.init_done;
    }
    if (init_pending) SignalInit(code == VRCP_OK ? VRCP_E_INIT : code);
    SignalExit();
    return code;
}

}  // namespace vrcp
