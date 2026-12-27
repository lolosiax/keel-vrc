// RmlUi 面板公共实现：路径/文件工具、字体查找、动作回调与数据模型同步。
#include "vrcp_panel.h"

#include <windows.h>

#include <RmlUi/Core.h>

#include <algorithm>
#include <cmath>
#include <iterator>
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

WheelSlotDef DefaultWheelSlot(int index) {
    switch (index) {
        case 0: return {"vrc-panel.mute", "麦克风已开启", "点击关闭", "bi-mic", "toggle-mute", "", 0, false};
        case 1: return {"vrc-panel.main-menu", "主菜单", "打开 VR 主菜单", "bi-grid", "open-main-menu", "", 0, false};
        case 2: return {"vrc-panel.social", "社交", "好友与在线位置", "bi-people", "open-route", "vrc-panel/main?tab=friends", 0, false};
        case 3: return {"vrc-translate.open", "实时翻译", "翻译：已开启", "bi-translate", "toggle-translate", "", 0, true};
        case 4: return {"vrc-vrcft.open", "面捕设置", "面捕：开", "bi-emoji-smile", "toggle-vrcft", "", 0, false};
        case 5: return {"vrc-panel.outfit", "服装设置", "模型换装预设", "bi-bag", "open-route", "vrc-panel/main?tab=outfits", 0, false};
        default: return {};
    }
}

// 渲染线程访问的当前轮盘槽位与子菜单（由 Shared() 同步）。
WheelSlotDef g_wheel_slots[kWheelSectorCount] = {};

struct WheelChildDef {
    int parent_slot = 0;
    int outer_slot = 0;
    WheelSlotDef slot;
};

WheelChildDef g_wheel_children[VRCP_WHEEL_CHILD_MAX] = {};
int g_wheel_child_count = 0;

std::string NormalizeIconName(const std::string& icon) {
    std::string name = icon;
    if (name.rfind("bi-", 0) == 0) name = name.substr(3);
    static const std::pair<const char*, const char*> kAliases[] = {
        {"mute", "mic-mute"},
        {"main-menu", "grid"},
        {"social", "people"},
        {"face", "emoji-smile"},
        {"outfit", "bag"},
    };
    for (const auto& alias : kAliases) {
        if (name == alias.first) return alias.second;
    }
    return name;
}

// 图标名解析为 RmlUi img src：绝对路径原样使用，其余落到 ui/icons/<name>.tga。
Rml::String ResolveIconSource(const std::string& icon) {
    if (icon.empty()) return {};
    const bool path_like = icon.find(':') != std::string::npos || icon[0] == '/' || icon[0] == '\\' ||
        icon.find('/') != std::string::npos || icon.find('\\') != std::string::npos;
    if (path_like) return icon;
    return "icons/" + NormalizeIconName(icon) + ".tga";
}

void FillWheelSlot(WheelSlotDef& target, const WheelSlotModel& source) {
    if (source.id.empty() || source.label.empty()) {
        target = {};
        return;
    }
    target.id = source.id;
    target.label = source.label;
    target.description = source.description;
    target.icon = source.icon;
    target.action = source.action.empty() ? source.id : source.action;
    target.arg = source.arg;
    target.kind = source.kind;
    target.has_submenu = source.has_submenu != 0;
}

void FillWheelChildDef(WheelChildDef& target, const WheelChildModel& source) {
    if (source.parent_slot < 0 || source.parent_slot >= kWheelSectorCount ||
        source.id.empty() || source.label.empty()) {
        target = {};
        return;
    }
    target.parent_slot = source.parent_slot;
    target.outer_slot = WheelOuterSlotForChild(source.parent_slot, source.offset);
    if (target.outer_slot < 0) {
        target = {};
        return;
    }
    target.slot.id = source.id;
    target.slot.label = source.label;
    target.slot.description = source.description;
    target.slot.icon = source.icon;
    target.slot.action = source.action.empty() ? source.id : source.action;
    target.slot.arg = source.arg;
    target.slot.kind = source.kind;
    target.slot.has_submenu = false;
}

void LoadDefaultChildren() {
    g_wheel_child_count = 0;
    auto add = [&](int parent, int offset, const char* id, const char* label, const char* desc,
                   const char* icon, const char* action, int kind) {
        if (g_wheel_child_count >= VRCP_WHEEL_CHILD_MAX) return;
        WheelChildDef& child = g_wheel_children[g_wheel_child_count++];
        child = {};
        child.parent_slot = parent;
        child.outer_slot = WheelOuterSlotForChild(parent, offset);
        child.slot.id = id;
        child.slot.label = label;
        child.slot.description = desc;
        child.slot.icon = icon;
        child.slot.action = action;
        child.slot.kind = kind;
    };
    add(3, 1, "vrc-translate.remote-language", "远端语言", "中文", "bi-translate", "translate-cycle-remote", 1);
    add(3, -1, "vrc-translate.output-language", "输出语言", "日语", "bi-translate", "translate-cycle-output", 1);
}

void LoadSlotsFromShared() {
    WheelSlotModel snapshot[VRCP_WHEEL_SLOT_COUNT];
    WheelChildModel child_snapshot[VRCP_WHEEL_CHILD_MAX];
    int32_t child_count = 0;
    bool has_pushed = false;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        has_pushed = shared.wheel_slots_revision > 0;
        for (int i = 0; i < VRCP_WHEEL_SLOT_COUNT; ++i) snapshot[i] = shared.wheel_slots[i];
        child_count = shared.wheel_child_count;
        for (int32_t i = 0; i < VRCP_WHEEL_CHILD_MAX; ++i) child_snapshot[i] = shared.wheel_children[i];
    }
    for (int i = 0; i < kWheelSectorCount; ++i) {
        if (has_pushed) {
            FillWheelSlot(g_wheel_slots[i], snapshot[i]);
        } else {
            g_wheel_slots[i] = DefaultWheelSlot(i);
        }
    }
    if (has_pushed) {
        g_wheel_child_count = 0;
        const int32_t limit = child_count > VRCP_WHEEL_CHILD_MAX ? VRCP_WHEEL_CHILD_MAX : child_count;
        for (int32_t i = 0; i < limit; ++i) {
            if (g_wheel_child_count >= VRCP_WHEEL_CHILD_MAX) break;
            WheelChildDef& child = g_wheel_children[g_wheel_child_count];
            FillWheelChildDef(child, child_snapshot[i]);
            if (!child.slot.Present()) continue;
            ++g_wheel_child_count;
        }
    } else {
        LoadDefaultChildren();
    }
}

// 自定义 FileInterface：RmlUi 的图片 / TGA 资源路径由 UTF-8 转宽字符用 Win32 打开，兼容中文目录。
class Win32FileInterface final : public Rml::FileInterface {
public:
    Rml::FileHandle Open(const Rml::String& path) override {
        const std::wstring wide = Utf8ToWide(path);
        HANDLE handle = CreateFileW(wide.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
                                    FILE_ATTRIBUTE_NORMAL, nullptr);
        if (handle == INVALID_HANDLE_VALUE) return 0;
        return static_cast<Rml::FileHandle>(reinterpret_cast<uintptr_t>(handle));
    }

    void Close(Rml::FileHandle file) override {
        if (file != 0) CloseHandle(reinterpret_cast<HANDLE>(file));
    }

    size_t Read(void* buffer, size_t size, Rml::FileHandle file) override {
        if (file == 0 || buffer == nullptr) return 0;
        DWORD read = 0;
        if (!ReadFile(reinterpret_cast<HANDLE>(file), buffer, static_cast<DWORD>(size), &read, nullptr)) return 0;
        return static_cast<size_t>(read);
    }

    bool Seek(Rml::FileHandle file, long offset, int origin) override {
        if (file == 0) return false;
        DWORD move_method = FILE_BEGIN;
        if (origin == SEEK_CUR) move_method = FILE_CURRENT;
        else if (origin == SEEK_END) move_method = FILE_END;
        LARGE_INTEGER distance = {};
        distance.QuadPart = offset;
        return SetFilePointerEx(reinterpret_cast<HANDLE>(file), distance, nullptr, move_method) != 0;
    }

    size_t Tell(Rml::FileHandle file) override {
        if (file == 0) return 0;
        LARGE_INTEGER zero = {};
        LARGE_INTEGER position = {};
        if (!SetFilePointerEx(reinterpret_cast<HANDLE>(file), zero, &position, FILE_CURRENT)) return 0;
        return static_cast<size_t>(position.QuadPart);
    }
};

Win32FileInterface g_file_interface;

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
    // VR 面板默认使用粗体中文，避免细体在 VR 分辨率下放大发虚。
    candidates.emplace_back(L"C:\\Windows\\Fonts\\msyhbd.ttc");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\Dengb.ttf");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\msyh.ttc");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\msyh.ttf");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\Deng.ttf");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\simhei.ttf");
    candidates.emplace_back(L"C:\\Windows\\Fonts\\simsun.ttc");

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

const WheelSlotDef& WheelSlotAt(int index) {
    static const WheelSlotDef kEmpty;
    if (index < 0 || index >= kWheelSectorCount) return kEmpty;
    return g_wheel_slots[index];
}

int WheelSlotCount() {
    return kWheelSectorCount;
}

int WheelOuterSlotForChild(int parent_slot, int offset) {
    if (parent_slot < 0 || parent_slot >= kWheelSectorCount) return -1;
    const int base = (parent_slot * 2) % kWheelOuterSlotCount;
    int index = (base + offset) % kWheelOuterSlotCount;
    if (index < 0) index += kWheelOuterSlotCount;
    return index;
}

const WheelSlotDef* WheelOuterSlotAt(int parent_slot, int outer_slot) {
    if (parent_slot < 0 || parent_slot >= kWheelSectorCount) return nullptr;
    if (outer_slot < 0 || outer_slot >= kWheelOuterSlotCount) return nullptr;
    for (int i = 0; i < g_wheel_child_count; ++i) {
        const WheelChildDef& child = g_wheel_children[i];
        if (child.parent_slot == parent_slot && child.outer_slot == outer_slot) return &child.slot;
    }
    const WheelSlotDef& root = WheelSlotAt(parent_slot);
    if (root.Present() && root.has_submenu && outer_slot == WheelOuterSlotForChild(parent_slot, 0)) return &root;
    return nullptr;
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
    Rml::SetFileInterface(&g_file_interface);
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

    LoadSlotsFromShared();
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        wheel_slots_revision_ = shared.wheel_slots_revision;
        wheel_children_revision_ = shared.wheel_children_revision;
    }
    wheel_.center_label = "选择功能";
    wheel_.center_desc = "松开确认";
    for (int i = 0; i < kWheelSectorCount; ++i) {
        const WheelSlotDef& def = g_wheel_slots[i];
        const bool visible = def.Present();
        wheel_.root_active[i] = false;
        wheel_.root_visible[i] = visible;
        wheel_.root_inactive[i] = false;
        wheel_.root_label[i] = visible ? def.label : "";
        wheel_.root_desc[i] = visible ? def.description : "";
        wheel_.root_icon[i] = visible ? ResolveIconSource(def.icon) : "";
    }
    wheel_.outer_shown = false;
    wheel_.main_shown = true;
    for (int i = 0; i < kWheelOuterSlotCount; ++i) {
        wheel_.outer_visible[i] = false;
        wheel_.outer_active[i] = false;
        wheel_.outer_label[i] = "";
        wheel_.outer_desc[i] = "";
        wheel_.outer_icon[i] = "";
    }

    bool bound = true;
    for (int i = 0; i < kWheelSectorCount && bound; ++i) {
        const std::string suffix = std::to_string(i);
        bound = constructor.Bind(("rootActive" + suffix).c_str(), &wheel_.root_active[i]) &&
                constructor.Bind(("rootVisible" + suffix).c_str(), &wheel_.root_visible[i]) &&
                constructor.Bind(("rootInactive" + suffix).c_str(), &wheel_.root_inactive[i]) &&
                constructor.Bind(("rootLabel" + suffix).c_str(), &wheel_.root_label[i]) &&
                constructor.Bind(("rootDesc" + suffix).c_str(), &wheel_.root_desc[i]) &&
                constructor.Bind(("rootIcon" + suffix).c_str(), &wheel_.root_icon[i]);
    }
    for (int i = 0; i < kWheelOuterSlotCount && bound; ++i) {
        const std::string suffix = std::to_string(i);
        bound = constructor.Bind(("outerVisible" + suffix).c_str(), &wheel_.outer_visible[i]) &&
                constructor.Bind(("outerActive" + suffix).c_str(), &wheel_.outer_active[i]) &&
                constructor.Bind(("outerLabel" + suffix).c_str(), &wheel_.outer_label[i]) &&
                constructor.Bind(("outerDesc" + suffix).c_str(), &wheel_.outer_desc[i]) &&
                constructor.Bind(("outerIcon" + suffix).c_str(), &wheel_.outer_icon[i]);
    }
    bound = bound &&
            constructor.Bind("outerShown", &wheel_.outer_shown) &&
            constructor.Bind("mainShown", &wheel_.main_shown) &&
            constructor.Bind("centerLabel", &wheel_.center_label) &&
            constructor.Bind("centerDesc", &wheel_.center_desc);
    if (!bound) {
        error = "绑定轮盘数据模型字段失败";
        Rml::RemoveContext(kWheelContextName);
        wheel_context_ = nullptr;
        return false;
    }
    wheel_handle_ = constructor.GetModelHandle();
    wheel_root_slot_ = -1;
    wheel_outer_slot_ = -1;
    wheel_submenu_latched_ = false;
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
    wheel_root_ = wheel_document_->GetElementById("root-wheel");
    SetWheelCursorPx(kWheelCenterPx - 12.0f, kWheelCenterPx - 12.0f);
    return true;
}

bool PanelSession::SyncWheelSlots() {
    WheelSlotModel snapshot[VRCP_WHEEL_SLOT_COUNT];
    WheelChildModel child_snapshot[VRCP_WHEEL_CHILD_MAX];
    int32_t child_count = 0;
    uint64_t slot_revision = 0;
    uint64_t child_revision = 0;
    bool slots_changed = false;
    bool children_changed = false;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        slot_revision = shared.wheel_slots_revision;
        child_revision = shared.wheel_children_revision;
        slots_changed = slot_revision != wheel_slots_revision_;
        children_changed = child_revision != wheel_children_revision_;
        if (!slots_changed && !children_changed) return false;
        for (int i = 0; i < VRCP_WHEEL_SLOT_COUNT; ++i) snapshot[i] = shared.wheel_slots[i];
        child_count = shared.wheel_child_count;
        for (int32_t i = 0; i < VRCP_WHEEL_CHILD_MAX; ++i) child_snapshot[i] = shared.wheel_children[i];
    }
    wheel_slots_revision_ = slot_revision;
    wheel_children_revision_ = child_revision;
    if (slots_changed) {
        for (int i = 0; i < kWheelSectorCount; ++i) FillWheelSlot(g_wheel_slots[i], snapshot[i]);
    }
    if (children_changed) {
        g_wheel_child_count = 0;
        const int32_t limit = child_count > VRCP_WHEEL_CHILD_MAX ? VRCP_WHEEL_CHILD_MAX : child_count;
        for (int32_t i = 0; i < limit; ++i) {
            if (g_wheel_child_count >= VRCP_WHEEL_CHILD_MAX) break;
            WheelChildDef& child = g_wheel_children[g_wheel_child_count];
            FillWheelChildDef(child, child_snapshot[i]);
            if (!child.slot.Present()) continue;
            ++g_wheel_child_count;
        }
    }
    if (wheel_context_ == nullptr) return true;

    for (int slot = 0; slot < kWheelSectorCount; ++slot) {
        const WheelSlotDef& def = g_wheel_slots[slot];
        const bool visible = def.Present();
        const Rml::String label = visible ? def.label : "";
        const Rml::String desc = visible ? def.description : "";
        const Rml::String icon = visible ? ResolveIconSource(def.icon) : "";
        if (wheel_.root_visible[slot] != visible) {
            wheel_.root_visible[slot] = visible;
            wheel_handle_.DirtyVariable(("rootVisible" + std::to_string(slot)).c_str());
        }
        if (wheel_.root_label[slot] != label) {
            wheel_.root_label[slot] = label;
            wheel_handle_.DirtyVariable(("rootLabel" + std::to_string(slot)).c_str());
        }
        if (wheel_.root_desc[slot] != desc) {
            wheel_.root_desc[slot] = desc;
            wheel_handle_.DirtyVariable(("rootDesc" + std::to_string(slot)).c_str());
        }
        if (wheel_.root_icon[slot] != icon) {
            wheel_.root_icon[slot] = icon;
            wheel_handle_.DirtyVariable(("rootIcon" + std::to_string(slot)).c_str());
        }
    }
    if (wheel_root_slot_ >= 0 && !WheelSlotAt(wheel_root_slot_).Present()) {
        wheel_root_slot_ = -1;
        wheel_outer_slot_ = -1;
        wheel_submenu_latched_ = false;
        for (int slot = 0; slot < kWheelSectorCount; ++slot) {
            if (wheel_.root_active[slot]) {
                wheel_.root_active[slot] = false;
                wheel_handle_.DirtyVariable(("rootActive" + std::to_string(slot)).c_str());
            }
        }
    }
    RefreshWheelOuter();
    ApplyWheelRootInactive();
    UpdateWheelCenter();
    return true;
}

void PanelSession::RefreshWheelOuter() {
    if (wheel_context_ == nullptr) return;
    const int parent = wheel_root_slot_;
    bool any_visible = false;
    for (int slot = 0; slot < kWheelOuterSlotCount; ++slot) {
        const WheelSlotDef* def = parent >= 0 ? WheelOuterSlotAt(parent, slot) : nullptr;
        const bool visible = def != nullptr && def->Present();
        if (visible) any_visible = true;
        const Rml::String label = visible ? def->label : "";
        const Rml::String desc = visible ? def->description : "";
        const Rml::String icon = visible ? ResolveIconSource(def->icon) : "";
        const std::string suffix = std::to_string(slot);
        if (wheel_.outer_visible[slot] != visible) {
            wheel_.outer_visible[slot] = visible;
            wheel_handle_.DirtyVariable(("outerVisible" + suffix).c_str());
        }
        if (wheel_.outer_label[slot] != label) {
            wheel_.outer_label[slot] = label;
            wheel_handle_.DirtyVariable(("outerLabel" + suffix).c_str());
        }
        if (wheel_.outer_desc[slot] != desc) {
            wheel_.outer_desc[slot] = desc;
            wheel_handle_.DirtyVariable(("outerDesc" + suffix).c_str());
        }
        if (wheel_.outer_icon[slot] != icon) {
            wheel_.outer_icon[slot] = icon;
            wheel_handle_.DirtyVariable(("outerIcon" + suffix).c_str());
        }
        const bool active = visible && slot == wheel_outer_slot_;
        if (wheel_.outer_active[slot] != active) {
            wheel_.outer_active[slot] = active;
            wheel_handle_.DirtyVariable(("outerActive" + suffix).c_str());
        }
    }
    if (wheel_.outer_shown != any_visible) {
        wheel_.outer_shown = any_visible;
        wheel_handle_.DirtyVariable("outerShown");
    }
    const bool main_visible = !any_visible;
    if (wheel_.main_shown != main_visible) {
        wheel_.main_shown = main_visible;
        wheel_handle_.DirtyVariable("mainShown");
    }
}

void PanelSession::ApplyWheelRootInactive() {
    if (wheel_context_ == nullptr) return;
    for (int i = 0; i < kWheelSectorCount; ++i) {
        const bool inactive = wheel_submenu_latched_ && wheel_root_slot_ >= 0 && i != wheel_root_slot_ && wheel_.root_visible[i];
        if (wheel_.root_inactive[i] != inactive) {
            wheel_.root_inactive[i] = inactive;
            wheel_handle_.DirtyVariable(("rootInactive" + std::to_string(i)).c_str());
        }
    }
}

void PanelSession::UpdateWheelCenter() {
    if (wheel_context_ == nullptr) return;
    Rml::String label = "选择功能";
    Rml::String desc = "松开确认";
    if (wheel_outer_slot_ >= 0 && wheel_root_slot_ >= 0) {
        const WheelSlotDef* outer = WheelOuterSlotAt(wheel_root_slot_, wheel_outer_slot_);
        if (outer != nullptr && outer->Present()) {
            label = outer->label;
            desc = outer->description;
        }
    } else if (wheel_root_slot_ >= 0) {
        const WheelSlotDef& selected = WheelSlotAt(wheel_root_slot_);
        if (selected.Present()) {
            label = selected.label;
            desc = selected.description;
        }
    }
    if (wheel_.center_label != label) {
        wheel_.center_label = label;
        wheel_handle_.DirtyVariable("centerLabel");
    }
    if (wheel_.center_desc != desc) {
        wheel_.center_desc = desc;
        wheel_handle_.DirtyVariable("centerDesc");
    }
}

bool PanelSession::SetWheelRootSector(int slot) {
    if (wheel_context_ == nullptr) return false;
    if (slot < 0 || slot >= kWheelSectorCount || !WheelSlotAt(slot).Present()) slot = -1;
    if (slot == wheel_root_slot_) return false;
    wheel_root_slot_ = slot;
    wheel_outer_slot_ = -1;
    for (int i = 0; i < kWheelSectorCount; ++i) {
        const bool active = i == slot;
        if (wheel_.root_active[i] != active) {
            wheel_.root_active[i] = active;
            wheel_handle_.DirtyVariable(("rootActive" + std::to_string(i)).c_str());
        }
    }
    RefreshWheelOuter();
    ApplyWheelRootInactive();
    UpdateWheelCenter();
    return true;
}

bool PanelSession::SetWheelOuterSector(int outer_slot) {
    if (wheel_context_ == nullptr) return false;
    if (outer_slot < 0 || outer_slot >= kWheelOuterSlotCount || wheel_root_slot_ < 0 ||
        WheelOuterSlotAt(wheel_root_slot_, outer_slot) == nullptr) {
        outer_slot = -1;
    }
    if (outer_slot == wheel_outer_slot_) return false;
    wheel_outer_slot_ = outer_slot;
    for (int i = 0; i < kWheelOuterSlotCount; ++i) {
        const bool active = i == outer_slot && wheel_.outer_visible[i];
        if (wheel_.outer_active[i] != active) {
            wheel_.outer_active[i] = active;
            wheel_handle_.DirtyVariable(("outerActive" + std::to_string(i)).c_str());
        }
    }
    UpdateWheelCenter();
    return true;
}

bool PanelSession::SetWheelSubmenuLatched(bool latched) {
    if (wheel_context_ == nullptr) return false;
    if (latched && (wheel_root_slot_ < 0 || !WheelSlotAt(wheel_root_slot_).has_submenu)) latched = false;
    if (wheel_submenu_latched_ == latched) return false;
    wheel_submenu_latched_ = latched;
    ApplyWheelRootInactive();
    return true;
}

bool PanelSession::SetWheelCursorPx(float px, float py) {
    if (wheel_context_ == nullptr) return false;
    // 入参是 512 逻辑坐标，RCSS 直接写 1280 纹理的物理 px，这里统一按倍率换算。
    const float scale = static_cast<float>(kWheelSize) / static_cast<float>(kWheelLayoutSize);
    const int x = static_cast<int>(std::lround(px * scale));
    const int y = static_cast<int>(std::lround(py * scale));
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
    wheel_root_ = nullptr;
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
