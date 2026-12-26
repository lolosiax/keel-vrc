// RmlUi 面板的公共部分：文件/路径工具、数据模型绑定与文档装载。
// 主面板与轮盘共用同一套 RmlUi 实例与字体。
#pragma once

#include "vrcp_internal.h"

#include <RmlUi/Core/Context.h>
#include <RmlUi/Core/DataModelHandle.h>
#include <RmlUi/Core/Element.h>
#include <RmlUi/Core/ElementDocument.h>
#include <RmlUi/Core/RenderInterface.h>
#include <RmlUi/Core/SystemInterface.h>

#include <cstdint>
#include <string>
#include <vector>

namespace vrcp {

constexpr const char* kPanelFontFamily = "vrcpanel-ui";
constexpr const char* kPanelContextName = "main";
constexpr const char* kPanelModelName = "main";
constexpr const char* kWheelContextName = "wheel";
constexpr const char* kWheelModelName = "wheel";
constexpr int kWheelSize = 512;
constexpr int kWheelSectorCount = 8;
constexpr float kWheelCenterPx = 256.0f;
// 根层「扩展」扇区，子项由插件经 vrcp_wheel_set_items 动态注册（最多 VRCP_WHEEL_MAX_ITEMS 项）。
constexpr int kWheelExtensionRootSlot = 5;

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

// RmlUi 侧的面板状态；只在渲染线程访问。
struct PanelRuntime {
    PanelModel model;
    Rml::DataModelHandle handle;
    uint64_t applied_revision = 0;
};

// 轮盘项：label/action/arg 与可选子项列表（根层 8 项、子层 2~8 项）。
struct WheelItemDef {
    const char* label;
    const char* action;
    const char* arg;
    const WheelItemDef* children;
    int child_count;
};

// 根层 8 个扇区（0=右，逆时针每 45° 一个）；子项按偶数槽位均匀分布。
const WheelItemDef* WheelRootItems();
int WheelRootCount();
int WheelChildSlot(int root_slot, int child_index);
const WheelItemDef* WheelChildItem(int root_slot, int slot);
int WheelChildSlotCount(int root_slot);
int WheelExtensionCount();

// 径向轮盘数据模型：根层与粘滞子轮盘共用 8 个扇区槽位。
struct WheelState {
    bool root_active[kWheelSectorCount] = {};
    bool sub_active[kWheelSectorCount] = {};
    Rml::String root_label[kWheelSectorCount];
    Rml::String sub_label[kWheelSectorCount];
    Rml::String center_label;
};

std::wstring Utf8ToWide(const std::string& text);
std::string WideToUtf8(const std::wstring& text);
bool ReadFileUtf8(const std::wstring& path, std::string& out);
bool FileExists(const std::wstring& path);
std::wstring ModuleDirectory();

bool LoadPanelDocument(const vrcp_config& config, std::string& document_text, std::string& error);
bool LoadWheelDocument(const vrcp_config& config, std::string& document_text, std::string& error);

// 触发插件动作回调（面板点击与轮盘选择共用）。
void DispatchPanelAction(const std::string& action, const std::string& arg);

// 把插件推送的最新 UiModel 同步到 PanelRuntime；模型有变化时返回 true。
bool ApplyPendingModel(PanelRuntime& runtime, bool mark_dirty);

class PanelSession {
public:
    bool Boot(const vrcp_config& config, int width, int height,
              Rml::RenderInterface* render_interface, Rml::SystemInterface* system_interface,
              const std::string& document_text, std::string& error);
    bool Sync();
    void Shutdown();
    Rml::Context* context() const { return context_; }

    bool BootWheel(const std::string& document_text, int size, std::string& error);
    // 同步 Shared() 里的轮盘扩展项；有变化时返回 true。
    bool SyncWheelExtensions();
    // 根层高亮；slot=-1 表示中心死区。
    bool SetWheelRootSector(int slot);
    // 进入/退出粘滞子轮盘；root_slot 为根层群组扇区。
    bool SetWheelSubVisible(bool visible, int root_slot);
    // 子轮盘高亮；slot=-1 表示未选中。
    bool SetWheelSubSector(int slot);
    // 光标像素位置与子轮盘圆心像素位置（均相对 512x512 纹理）。
    bool SetWheelCursorPx(float px, float py);
    bool SetWheelSubCenterPx(float cx, float cy);
    Rml::Context* wheel_context() const { return wheel_context_; }

private:
    Rml::Context* context_ = nullptr;
    Rml::ElementDocument* document_ = nullptr;
    PanelRuntime runtime_;
    bool rml_ready_ = false;

    uint64_t wheel_ext_revision_ = 0;
    Rml::Context* wheel_context_ = nullptr;
    Rml::ElementDocument* wheel_document_ = nullptr;
    Rml::Element* wheel_cursor_ = nullptr;
    Rml::Element* wheel_root_ = nullptr;
    Rml::Element* wheel_sub_ = nullptr;
    Rml::DataModelHandle wheel_handle_;
    WheelState wheel_;
    int wheel_root_slot_ = -1;
    int wheel_sub_slot_ = -1;
    int wheel_sub_root_slot_ = -1;
    bool wheel_sub_visible_ = false;
    int wheel_cursor_x_ = -1000;
    int wheel_cursor_y_ = -1000;
    int wheel_sub_center_x_ = 256;
    int wheel_sub_center_y_ = 256;
};

}  // namespace vrcp
