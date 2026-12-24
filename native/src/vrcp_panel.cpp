// RmlUi 面板公共实现：路径/文件工具、字体查找、动作回调与数据模型同步。
#include "vrcp_panel.h"

#include <windows.h>

#include <RmlUi/Core.h>

#include <algorithm>
#include <utility>

namespace vrcp {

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

bool FileExists(const std::wstring& path) {
    const DWORD attributes = GetFileAttributesW(path.c_str());
    return attributes != INVALID_FILE_ATTRIBUTES && (attributes & FILE_ATTRIBUTE_DIRECTORY) == 0;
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

namespace {

struct WheelSectorDef {
    const char* label;
    const char* action;
    const char* arg;
};

constexpr float kWheelCenterPx = 256.0f;
// 光标最大半径停在扇区按钮内侧，避免挡住按钮文字
constexpr float kWheelCursorMaxRadiusPx = 120.0f;
// 光标元素内容 22px + 两侧 3px 边框 = 外径 28px，居中偏移 14px
constexpr float kWheelCursorHalfPx = 14.0f;

// 扇区 0=右，逆时针每 45° 一个；右=静音，其余按常用换装/好友操作填充
const WheelSectorDef kWheelSectors[kWheelSectorCount] = {
    {"静音", "toggle-mute", ""},
    {"预设 1", "apply-preset-index", "0"},
    {"保存穿着", "save-preset", ""},
    {"预设 2", "apply-preset-index", "1"},
    {"刷新好友", "refresh", ""},
    {"预设 3", "apply-preset-index", "2"},
    {"换装页", "show-outfits", ""},
    {"好友页", "show-friends", ""},
};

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

bool LoadPanelFont(const vrcp_config& config, std::string& error) {
    std::vector<std::wstring> candidates;
    const std::string configured = CopyField(config.font_path, sizeof(config.font_path));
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
        if (Rml::LoadFontFace(path_utf8, kPanelFontFamily, Rml::Style::FontStyle::Normal, Rml::Style::FontWeight::Auto, true, 0)) {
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
    DispatchPanelAction(action, arg);
}

std::wstring ResolveUiDir(const vrcp_config& config) {
    const std::string ui_dir = CopyField(config.ui_dir, sizeof(config.ui_dir));
    return ui_dir.empty() ? ModuleDirectory() + L"\\ui" : Utf8ToWide(ui_dir);
}

}  // namespace

const char* WheelSectorLabel(int sector) {
    return sector >= 0 && sector < kWheelSectorCount ? kWheelSectors[sector].label : "";
}

const char* WheelSectorAction(int sector) {
    return sector >= 0 && sector < kWheelSectorCount ? kWheelSectors[sector].action : nullptr;
}

const char* WheelSectorArg(int sector) {
    return sector >= 0 && sector < kWheelSectorCount ? kWheelSectors[sector].arg : "";
}

void DispatchPanelAction(const std::string& action, const std::string& arg) {
    vrcp_ui_action_callback callback = nullptr;
    void* user = nullptr;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        callback = shared.action_callback;
        user = shared.action_user;
    }
    if (callback != nullptr) callback(user, action.c_str(), arg.c_str());
}

bool LoadPanelDocument(const vrcp_config& config, std::string& document_text, std::string& error) {
    const std::string ui_dir = CopyField(config.ui_dir, sizeof(config.ui_dir));
    const std::wstring ui_dir_w = ui_dir.empty() ? ModuleDirectory() + L"\\ui" : Utf8ToWide(ui_dir);
    const std::wstring rml_path = ui_dir_w + L"\\panel.rml";
    const std::wstring rcss_path = ui_dir_w + L"\\panel.rcss";

    std::string rml;
    std::string rcss;
    if (!ReadFileUtf8(rml_path, rml)) {
        error = "找不到界面文件：" + WideToUtf8(rml_path);
        return false;
    }
    if (!ReadFileUtf8(rcss_path, rcss)) {
        error = "找不到样式文件：" + WideToUtf8(rcss_path);
        return false;
    }
    document_text = InlineStyles(rml, rcss);
    return true;
}

bool LoadWheelDocument(const vrcp_config& config, std::string& document_text, std::string& error) {
    const std::wstring ui_dir_w = ResolveUiDir(config);
    const std::wstring rml_path = ui_dir_w + L"\\wheel.rml";
    const std::wstring rcss_path = ui_dir_w + L"\\wheel.rcss";

    std::string rml;
    std::string rcss;
    if (!ReadFileUtf8(rml_path, rml)) {
        error = "找不到轮盘界面文件：" + WideToUtf8(rml_path);
        return false;
    }
    if (!ReadFileUtf8(rcss_path, rcss)) {
        error = "找不到轮盘样式文件：" + WideToUtf8(rcss_path);
        return false;
    }
    document_text = InlineStyles(rml, rcss);
    return true;
}

bool ApplyPendingModel(PanelRuntime& runtime, bool mark_dirty) {
    UiModel snapshot;
    uint64_t revision = 0;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        revision = shared.model.revision;
        if (revision == runtime.applied_revision) return false;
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
    for (const UiRow& source : snapshot.rows) {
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

    if (!mark_dirty) return true;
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
    return true;
}

bool PanelSession::Boot(const vrcp_config& config, int width, int height,
                        Rml::RenderInterface* render_interface, Rml::SystemInterface* system_interface,
                        const std::string& document_text, std::string& error) {
    if (rml_ready_) {
        error = "面板会话已初始化";
        return false;
    }
    Rml::SetSystemInterface(system_interface);
    Rml::SetRenderInterface(render_interface);
    if (!Rml::Initialise()) {
        error = "Rml::Initialise 失败";
        return false;
    }
    rml_ready_ = true;

    if (!LoadPanelFont(config, error)) {
        Shutdown();
        return false;
    }

    context_ = Rml::CreateContext(kPanelContextName, Rml::Vector2i(width, height));
    if (context_ == nullptr) {
        error = "Rml::CreateContext 失败";
        Shutdown();
        return false;
    }

    Rml::DataModelConstructor constructor = context_->CreateDataModel(kPanelModelName);
    if (!constructor) {
        error = "创建数据模型失败";
        Shutdown();
        return false;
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
        error = "注册列表行结构失败";
        Shutdown();
        return false;
    }
    if (!constructor.RegisterArray<std::vector<PanelRow>>()) {
        error = "注册列表明数据模型失败";
        Shutdown();
        return false;
    }
    const bool bound =
        constructor.Bind("account", &runtime_.model.account) &&
        constructor.Bind("status", &runtime_.model.status) &&
        constructor.Bind("summary", &runtime_.model.summary) &&
        constructor.Bind("notice", &runtime_.model.notice) &&
        constructor.Bind("footer", &runtime_.model.footer) &&
        constructor.Bind("emptyTitle", &runtime_.model.empty_title) &&
        constructor.Bind("emptyDesc", &runtime_.model.empty_desc) &&
        constructor.Bind("loading", &runtime_.model.loading) &&
        constructor.Bind("hasNotice", &runtime_.model.has_notice) &&
        constructor.Bind("hasRows", &runtime_.model.has_rows) &&
        constructor.Bind("empty", &runtime_.model.empty) &&
        constructor.Bind("instances", &runtime_.model.instances) &&
        constructor.BindEventCallback("action", &OnPanelAction);
    if (!bound) {
        error = "绑定数据模型字段失败";
        Shutdown();
        return false;
    }
    runtime_.handle = constructor.GetModelHandle();
    runtime_.applied_revision = 0;

    // 加载文档前先把当前模型值填进绑定结构，避免首帧闪成默认值
    ApplyPendingModel(runtime_, false);

    document_ = context_->LoadDocumentFromMemory(document_text, "vrcpanel://panel.rml");
    if (document_ == nullptr) {
        error = "加载 RML 失败（语法错误或引用了未声明字段）";
        Shutdown();
        return false;
    }
    document_->Show();
    return true;
}

bool PanelSession::Sync() {
    if (context_ == nullptr) return false;
    return ApplyPendingModel(runtime_, true);
}

bool PanelSession::BootWheel(const std::string& document_text, int size, std::string& error) {
    if (!rml_ready_ || context_ == nullptr) {
        error = "面板尚未初始化";
        return false;
    }
    if (wheel_context_ != nullptr) return true;
    wheel_context_ = Rml::CreateContext(kWheelContextName, Rml::Vector2i(size, size));
    if (wheel_context_ == nullptr) {
        error = "创建轮盘上下文失败";
        return false;
    }
    Rml::DataModelConstructor constructor = wheel_context_->CreateDataModel(kWheelModelName);
    if (!constructor) {
        error = "创建轮盘数据模型失败";
        Rml::RemoveContext(kWheelContextName);
        wheel_context_ = nullptr;
        return false;
    }
    for (int i = 0; i < kWheelSectorCount; ++i) {
        wheel_.label[i] = WheelSectorLabel(i);
    }
    const bool bound =
        constructor.Bind("active0", &wheel_.active[0]) &&
        constructor.Bind("active1", &wheel_.active[1]) &&
        constructor.Bind("active2", &wheel_.active[2]) &&
        constructor.Bind("active3", &wheel_.active[3]) &&
        constructor.Bind("active4", &wheel_.active[4]) &&
        constructor.Bind("active5", &wheel_.active[5]) &&
        constructor.Bind("active6", &wheel_.active[6]) &&
        constructor.Bind("active7", &wheel_.active[7]) &&
        constructor.Bind("label0", &wheel_.label[0]) &&
        constructor.Bind("label1", &wheel_.label[1]) &&
        constructor.Bind("label2", &wheel_.label[2]) &&
        constructor.Bind("label3", &wheel_.label[3]) &&
        constructor.Bind("label4", &wheel_.label[4]) &&
        constructor.Bind("label5", &wheel_.label[5]) &&
        constructor.Bind("label6", &wheel_.label[6]) &&
        constructor.Bind("label7", &wheel_.label[7]) &&
        constructor.Bind("centerLabel", &wheel_.center_label);
    if (!bound) {
        error = "绑定轮盘数据模型字段失败";
        Rml::RemoveContext(kWheelContextName);
        wheel_context_ = nullptr;
        return false;
    }
    wheel_handle_ = constructor.GetModelHandle();
    wheel_sector_ = -1;
    wheel_cursor_x_ = -1000;
    wheel_cursor_y_ = -1000;
    wheel_document_ = wheel_context_->LoadDocumentFromMemory(document_text, "vrcpanel://wheel.rml");
    if (wheel_document_ == nullptr) {
        error = "加载轮盘 RML 失败（语法错误或引用了未声明字段）";
        wheel_handle_ = {};
        Rml::RemoveContext(kWheelContextName);
        wheel_context_ = nullptr;
        return false;
    }
    wheel_document_->Show();
    wheel_cursor_ = wheel_document_->GetElementById("cursor");
    SetWheelCursor(0.0f, 0.0f);
    return true;
}

bool PanelSession::SetWheelSector(int sector) {
    if (wheel_context_ == nullptr) return false;
    if (sector < 0 || sector >= kWheelSectorCount) sector = -1;
    if (sector == wheel_sector_) return false;
    wheel_sector_ = sector;
    for (int i = 0; i < kWheelSectorCount; ++i) {
        const bool active = i == sector;
        if (wheel_.active[i] != active) {
            wheel_.active[i] = active;
            wheel_handle_.DirtyVariable(("active" + std::to_string(i)).c_str());
        }
    }
    const std::string center = sector >= 0 ? WheelSectorLabel(sector) : "";
    if (wheel_.center_label != center) {
        wheel_.center_label = center;
        wheel_handle_.DirtyVariable("centerLabel");
    }
    return true;
}

bool PanelSession::SetWheelCursor(float nx, float ny) {
    if (wheel_context_ == nullptr) return false;
    nx = std::clamp(nx, -1.0f, 1.0f);
    ny = std::clamp(ny, -1.0f, 1.0f);
    const int x = static_cast<int>(std::lround(kWheelCenterPx + nx * kWheelCursorMaxRadiusPx - kWheelCursorHalfPx));
    const int y = static_cast<int>(std::lround(kWheelCenterPx - ny * kWheelCursorMaxRadiusPx - kWheelCursorHalfPx));
    if (x == wheel_cursor_x_ && y == wheel_cursor_y_) return false;
    wheel_cursor_x_ = x;
    wheel_cursor_y_ = y;
    if (wheel_cursor_ != nullptr) {
        wheel_cursor_->SetProperty("left", std::to_string(x) + "px");
        wheel_cursor_->SetProperty("top", std::to_string(y) + "px");
    }
    return true;
}

void PanelSession::Shutdown() {
    if (wheel_context_ != nullptr) {
        Rml::RemoveContext(kWheelContextName);
        wheel_context_ = nullptr;
    }
    wheel_document_ = nullptr;
    wheel_cursor_ = nullptr;
    if (context_ != nullptr) {
        Rml::RemoveContext(kPanelContextName);
        context_ = nullptr;
    }
    document_ = nullptr;
    if (rml_ready_) {
        Rml::Shutdown();
        rml_ready_ = false;
    }
}

}  // namespace vrcp
