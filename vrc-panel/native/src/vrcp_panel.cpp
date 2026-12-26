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

// 子项（群组展开后的二级轮盘）；按偶数槽位均匀分布（2 项占 0/4，4 项占 0/2/4/6，8 项占满）。
constexpr WheelItemDef kPresetChildren[] = {
    {"预设 1", "apply-preset-index", "0", nullptr, 0},
    {"预设 2", "apply-preset-index", "1", nullptr, 0},
    {"预设 3", "apply-preset-index", "2", nullptr, 0},
    {"保存穿着", "save-preset", "", nullptr, 0},
};

constexpr WheelItemDef kOutfitChildren[] = {
    {"换装页", "show-outfits", "", nullptr, 0},
    {"好友页", "show-friends", "", nullptr, 0},
    {"保存穿着", "save-preset", "", nullptr, 0},
    {"刷新好友", "refresh", "", nullptr, 0},
};

// 扇区 0=右，逆时针每 45° 一个；「扩展」扇区的子项由下游插件动态注册（渲染线程填充）。
WheelItemDef kWheelRootItems[kWheelSectorCount] = {
    {"静音", "toggle-mute", "", nullptr, 0},
    {"预设", "group", "", kPresetChildren, static_cast<int>(std::size(kPresetChildren))},
    {"刷新", "refresh", "", nullptr, 0},
    {"换装", "group", "", kOutfitChildren, static_cast<int>(std::size(kOutfitChildren))},
    {"好友页", "show-friends", "", nullptr, 0},
    {"扩展", "group", "", nullptr, 0},
    {"预设 1", "apply-preset-index", "0", nullptr, 0},
    {"预设 2", "apply-preset-index", "1", nullptr, 0},
};

// 轮盘扩展项存储与定义（仅渲染线程访问；defs 的指针指向 items 内稳定的 std::string 缓冲）。
std::vector<WheelExtensionItem> g_wheel_extension_items;
std::vector<WheelItemDef> g_wheel_extension_defs;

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

const WheelItemDef* WheelRootItems() {
    return kWheelRootItems;
}

int WheelRootCount() {
    return kWheelSectorCount;
}

int WheelChildSlot(int root_slot, int child_index) {
    if (root_slot < 0 || root_slot >= kWheelSectorCount) return -1;
    const WheelItemDef& root = kWheelRootItems[root_slot];
    if (root.children == nullptr || root.child_count <= 0 || child_index < 0 || child_index >= root.child_count) return -1;
    if (root.child_count >= kWheelSectorCount) return child_index;
    return static_cast<int>(std::lround(child_index * static_cast<double>(kWheelSectorCount) / root.child_count)) % kWheelSectorCount;
}

const WheelItemDef* WheelChildItem(int root_slot, int slot) {
    if (root_slot < 0 || root_slot >= kWheelSectorCount || slot < 0 || slot >= kWheelSectorCount) return nullptr;
    const WheelItemDef& root = kWheelRootItems[root_slot];
    if (root.children == nullptr || root.child_count <= 0) return nullptr;
    for (int index = 0; index < root.child_count; ++index) {
        if (WheelChildSlot(root_slot, index) == slot) return &root.children[index];
    }
    return nullptr;
}

int WheelChildSlotCount(int root_slot) {
    if (root_slot < 0 || root_slot >= kWheelSectorCount) return 0;
    const WheelItemDef& root = kWheelRootItems[root_slot];
    return root.children != nullptr ? root.child_count : 0;
}

int WheelExtensionCount() {
    return static_cast<int>(g_wheel_extension_defs.size());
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
    // 每次重建会话都清空旧线程可能遗留的扩展项，随后由 SyncWheelExtensions 按共享 revision 同步
    g_wheel_extension_items.clear();
    g_wheel_extension_defs.clear();
    kWheelRootItems[kWheelExtensionRootSlot].children = nullptr;
    kWheelRootItems[kWheelExtensionRootSlot].child_count = 0;
    wheel_ext_revision_ = 0;

    for (int i = 0; i < kWheelSectorCount; ++i) {
        wheel_.root_label[i] = kWheelRootItems[i].label;
    }
    const bool bound =
        constructor.Bind("rootActive0", &wheel_.root_active[0]) &&
        constructor.Bind("rootActive1", &wheel_.root_active[1]) &&
        constructor.Bind("rootActive2", &wheel_.root_active[2]) &&
        constructor.Bind("rootActive3", &wheel_.root_active[3]) &&
        constructor.Bind("rootActive4", &wheel_.root_active[4]) &&
        constructor.Bind("rootActive5", &wheel_.root_active[5]) &&
        constructor.Bind("rootActive6", &wheel_.root_active[6]) &&
        constructor.Bind("rootActive7", &wheel_.root_active[7]) &&
        constructor.Bind("subActive0", &wheel_.sub_active[0]) &&
        constructor.Bind("subActive1", &wheel_.sub_active[1]) &&
        constructor.Bind("subActive2", &wheel_.sub_active[2]) &&
        constructor.Bind("subActive3", &wheel_.sub_active[3]) &&
        constructor.Bind("subActive4", &wheel_.sub_active[4]) &&
        constructor.Bind("subActive5", &wheel_.sub_active[5]) &&
        constructor.Bind("subActive6", &wheel_.sub_active[6]) &&
        constructor.Bind("subActive7", &wheel_.sub_active[7]) &&
        constructor.Bind("rootLabel0", &wheel_.root_label[0]) &&
        constructor.Bind("rootLabel1", &wheel_.root_label[1]) &&
        constructor.Bind("rootLabel2", &wheel_.root_label[2]) &&
        constructor.Bind("rootLabel3", &wheel_.root_label[3]) &&
        constructor.Bind("rootLabel4", &wheel_.root_label[4]) &&
        constructor.Bind("rootLabel5", &wheel_.root_label[5]) &&
        constructor.Bind("rootLabel6", &wheel_.root_label[6]) &&
        constructor.Bind("rootLabel7", &wheel_.root_label[7]) &&
        constructor.Bind("subLabel0", &wheel_.sub_label[0]) &&
        constructor.Bind("subLabel1", &wheel_.sub_label[1]) &&
        constructor.Bind("subLabel2", &wheel_.sub_label[2]) &&
        constructor.Bind("subLabel3", &wheel_.sub_label[3]) &&
        constructor.Bind("subLabel4", &wheel_.sub_label[4]) &&
        constructor.Bind("subLabel5", &wheel_.sub_label[5]) &&
        constructor.Bind("subLabel6", &wheel_.sub_label[6]) &&
        constructor.Bind("subLabel7", &wheel_.sub_label[7]) &&
        constructor.Bind("centerLabel", &wheel_.center_label);
    if (!bound) {
        error = "绑定轮盘数据模型字段失败";
        Rml::RemoveContext(kWheelContextName);
        wheel_context_ = nullptr;
        return false;
    }
    wheel_handle_ = constructor.GetModelHandle();
    wheel_root_slot_ = -1;
    wheel_sub_slot_ = -1;
    wheel_sub_root_slot_ = -1;
    wheel_sub_visible_ = false;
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
    wheel_sub_ = wheel_document_->GetElementById("sub-wheel");
    if (wheel_sub_ != nullptr) wheel_sub_->SetProperty("display", "none");
    SetWheelCursorPx(kWheelCenterPx - 14.0f, kWheelCenterPx - 14.0f);
    return true;
}

bool PanelSession::SyncWheelExtensions() {
    std::vector<WheelExtensionItem> next;
    uint64_t revision = 0;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        revision = shared.wheel_items_revision;
        if (revision == wheel_ext_revision_) return false;
        next = shared.wheel_items;
    }
    wheel_ext_revision_ = revision;
    g_wheel_extension_items = std::move(next);
    g_wheel_extension_defs.clear();
    g_wheel_extension_defs.reserve(g_wheel_extension_items.size());
    for (const WheelExtensionItem& item : g_wheel_extension_items) {
        WheelItemDef def = {};
        def.label = item.label.c_str();
        def.action = item.action.c_str();
        def.arg = item.arg.c_str();
        g_wheel_extension_defs.push_back(def);
    }
    WheelItemDef& root = kWheelRootItems[kWheelExtensionRootSlot];
    root.children = g_wheel_extension_defs.empty() ? nullptr : g_wheel_extension_defs.data();
    root.child_count = static_cast<int>(g_wheel_extension_defs.size());

    if (wheel_context_ == nullptr) return true;
    if (!wheel_sub_visible_ || wheel_sub_root_slot_ != kWheelExtensionRootSlot) return true;

    for (int slot = 0; slot < kWheelSectorCount; ++slot) {
        const WheelItemDef* child = WheelChildItem(kWheelExtensionRootSlot, slot);
        const Rml::String label = child != nullptr && child->label != nullptr ? child->label : "";
        if (wheel_.sub_label[slot] != label) {
            wheel_.sub_label[slot] = label;
            wheel_handle_.DirtyVariable(("subLabel" + std::to_string(slot)).c_str());
        }
    }
    if (wheel_sub_slot_ >= 0 && WheelChildItem(kWheelExtensionRootSlot, wheel_sub_slot_) == nullptr) {
        wheel_sub_slot_ = -1;
        for (int slot = 0; slot < kWheelSectorCount; ++slot) {
            if (wheel_.sub_active[slot]) {
                wheel_.sub_active[slot] = false;
                wheel_handle_.DirtyVariable(("subActive" + std::to_string(slot)).c_str());
            }
        }
    }
    const WheelItemDef* selected = wheel_sub_slot_ >= 0
        ? WheelChildItem(kWheelExtensionRootSlot, wheel_sub_slot_)
        : nullptr;
    const std::string center = selected != nullptr && selected->label != nullptr ? selected->label : "";
    if (wheel_.center_label != center) {
        wheel_.center_label = center;
        wheel_handle_.DirtyVariable("centerLabel");
    }
    return true;
}

bool PanelSession::SetWheelRootSector(int slot) {
    if (wheel_context_ == nullptr) return false;
    if (slot < 0 || slot >= kWheelSectorCount) slot = -1;
    if (slot == wheel_root_slot_) return false;
    wheel_root_slot_ = slot;
    for (int i = 0; i < kWheelSectorCount; ++i) {
        const bool active = i == slot;
        if (wheel_.root_active[i] != active) {
            wheel_.root_active[i] = active;
            wheel_handle_.DirtyVariable(("rootActive" + std::to_string(i)).c_str());
        }
    }
    if (!wheel_sub_visible_) {
        const std::string center = slot >= 0 ? kWheelRootItems[slot].label : "";
        if (wheel_.center_label != center) {
            wheel_.center_label = center;
            wheel_handle_.DirtyVariable("centerLabel");
        }
    }
    return true;
}

bool PanelSession::SetWheelSubVisible(bool visible, int root_slot) {
    if (wheel_context_ == nullptr) return false;
    const bool changed = visible != wheel_sub_visible_ || (visible && root_slot != wheel_sub_root_slot_);
    wheel_sub_visible_ = visible;
    wheel_sub_root_slot_ = visible ? root_slot : -1;
    if (wheel_sub_ != nullptr) {
        wheel_sub_->SetProperty("display", visible ? "block" : "none");
    }
    if (wheel_root_ != nullptr) {
        wheel_root_->SetProperty("opacity", visible ? "0.32" : "1.0");
    }
    if (visible) {
        for (int slot = 0; slot < kWheelSectorCount; ++slot) {
            const WheelItemDef* child = WheelChildItem(root_slot, slot);
            const Rml::String label = child != nullptr ? child->label : "";
            if (wheel_.sub_label[slot] != label) {
                wheel_.sub_label[slot] = label;
                wheel_handle_.DirtyVariable(("subLabel" + std::to_string(slot)).c_str());
            }
            if (wheel_.sub_active[slot]) {
                wheel_.sub_active[slot] = false;
                wheel_handle_.DirtyVariable(("subActive" + std::to_string(slot)).c_str());
            }
        }
        wheel_sub_slot_ = -1;
        wheel_.center_label = root_slot >= 0 ? kWheelRootItems[root_slot].label : "";
        wheel_handle_.DirtyVariable("centerLabel");
    }
    return changed;
}

bool PanelSession::SetWheelSubSector(int slot) {
    if (wheel_context_ == nullptr || !wheel_sub_visible_) return false;
    if (slot < 0 || slot >= kWheelSectorCount || WheelChildItem(wheel_sub_root_slot_, slot) == nullptr) slot = -1;
    if (slot == wheel_sub_slot_) return false;
    wheel_sub_slot_ = slot;
    for (int i = 0; i < kWheelSectorCount; ++i) {
        const bool active = i == slot;
        if (wheel_.sub_active[i] != active) {
            wheel_.sub_active[i] = active;
            wheel_handle_.DirtyVariable(("subActive" + std::to_string(i)).c_str());
        }
    }
    const WheelItemDef* child = slot >= 0 ? WheelChildItem(wheel_sub_root_slot_, slot) : nullptr;
    const std::string center = child != nullptr ? child->label : "";
    if (wheel_.center_label != center) {
        wheel_.center_label = center;
        wheel_handle_.DirtyVariable("centerLabel");
    }
    return true;
}

bool PanelSession::SetWheelCursorPx(float px, float py) {
    if (wheel_context_ == nullptr) return false;
    const int x = static_cast<int>(std::lround(px));
    const int y = static_cast<int>(std::lround(py));
    if (x == wheel_cursor_x_ && y == wheel_cursor_y_) return false;
    wheel_cursor_x_ = x;
    wheel_cursor_y_ = y;
    if (wheel_cursor_ != nullptr) {
        wheel_cursor_->SetProperty("left", std::to_string(x) + "px");
        wheel_cursor_->SetProperty("top", std::to_string(y) + "px");
    }
    return true;
}

bool PanelSession::SetWheelSubCenterPx(float cx, float cy) {
    if (wheel_context_ == nullptr || wheel_sub_ == nullptr) return false;
    const int cxi = static_cast<int>(std::lround(std::clamp(cx, 120.0f, 392.0f)));
    const int cyi = static_cast<int>(std::lround(std::clamp(cy, 120.0f, 392.0f)));
    if (cxi == wheel_sub_center_x_ && cyi == wheel_sub_center_y_) return false;
    wheel_sub_center_x_ = cxi;
    wheel_sub_center_y_ = cyi;
    wheel_sub_->SetProperty("left", std::to_string(cxi - 256) + "px");
    wheel_sub_->SetProperty("top", std::to_string(cyi - 256) + "px");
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
    wheel_sub_ = nullptr;
    wheel_sub_visible_ = false;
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
