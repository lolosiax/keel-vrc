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
// 双层轮盘：768 逻辑 px 设计，纹理按 2 倍渲染为 1536。
constexpr int kWheelLayoutSize = 768;
constexpr float kWheelPixelRatio = 2.0f;
constexpr int kWheelSize = 1536;
constexpr int kWheelSectorCount = 8;
constexpr int kWheelOuterSlotCount = 16;
constexpr float kWheelCenterPx = 384.0f;
// 光标位置由输入层按逻辑半径映射，最大值取外层按钮中心半径。
constexpr float kWheelOuterRadiusPx = 330.0f;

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

// 轮盘根扇区槽位（0=右，逆时针每 45° 一个）；空 id 端口表示该扇区留空。
struct WheelSlotDef {
    std::string id;
    std::string label;
    std::string description;
    std::string icon;
    std::string action;
    std::string arg;
    int kind = 0;          // 0 single / 1 multi
    bool has_submenu = false;

    bool Present() const { return !id.empty() && !label.empty(); }
    bool IsMulti() const { return kind == 1; }
};

const WheelSlotDef& WheelSlotAt(int index);
int WheelSlotCount();

// 外层槽位：outer_slot 为 0..15 绝对角度槽位（0=右，逆时针每 22.5° 一个）。
// 返回 nullptr 表示该外层槽位留空；offset==0 的默认动作项自动复用父主项。
const WheelSlotDef* WheelOuterSlotAt(int parent_slot, int outer_slot);
int WheelOuterSlotForChild(int parent_slot, int offset);

// 径向轮盘数据模型：8 个内层主扇区 + 16 个外层子菜单槽位。
struct WheelState {
    bool root_active[kWheelSectorCount] = {};
    bool root_visible[kWheelSectorCount] = {};
    bool root_inactive[kWheelSectorCount] = {};
    Rml::String root_label[kWheelSectorCount];
    Rml::String root_desc[kWheelSectorCount];
    Rml::String root_icon[kWheelSectorCount];
    bool outer_shown = false;
    bool main_shown = true;
    bool outer_visible[kWheelOuterSlotCount] = {};
    bool outer_active[kWheelOuterSlotCount] = {};
    Rml::String outer_label[kWheelOuterSlotCount];
    Rml::String outer_desc[kWheelOuterSlotCount];
    Rml::String outer_icon[kWheelOuterSlotCount];
    Rml::String center_label;
    Rml::String center_desc;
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
    // 同步 Shared() 里的轮盘槽位与子菜单注册表；有变化时返回 true。
    bool SyncWheelSlots();
    // 根层高亮；slot=-1 表示中心死区或空扇区。自动按 has_submenu 显示/隐藏外层。
    bool SetWheelRootSector(int slot);
    // 外层当前高亮槽位 0..15；-1 表示未指向任何外层项。
    bool SetWheelOuterSector(int outer_slot);
    // 子菜单锁定态：为 true 时内层除当前主项外全部 deactive。
    bool SetWheelSubmenuLatched(bool latched);
    // 按当前活动主项重新填充/隐藏 16 个外层槽位并更新内层 deactive 状态。
    void RefreshWheelOuter();
    void ApplyWheelRootInactive();
    void UpdateWheelCenter();
    // 光标像素位置（512 逻辑坐标，内部换算到 1536 纹理）。
    bool SetWheelCursorPx(float px, float py);
    Rml::Context* wheel_context() const { return wheel_context_; }

private:
    Rml::Context* context_ = nullptr;
    Rml::ElementDocument* document_ = nullptr;
    PanelRuntime runtime_;
    bool rml_ready_ = false;

    uint64_t wheel_slots_revision_ = 0;
    uint64_t wheel_children_revision_ = 0;
    Rml::Context* wheel_context_ = nullptr;
    Rml::ElementDocument* wheel_document_ = nullptr;
    Rml::Element* wheel_cursor_ = nullptr;
    Rml::Element* wheel_root_ = nullptr;
    Rml::DataModelHandle wheel_handle_;
    WheelState wheel_;
    int wheel_root_slot_ = -1;
    int wheel_outer_slot_ = -1;
    bool wheel_submenu_latched_ = false;
    int wheel_cursor_x_ = -1000;
    int wheel_cursor_y_ = -1000;
};

}  // namespace vrcp
