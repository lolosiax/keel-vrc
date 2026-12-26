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
// 轮盘布局以 512 CSS px 设计；纹理按 kWheelPixelRatio 放大渲染，避免 VR 中放大发虚。
constexpr int kWheelLayoutSize = 512;
constexpr float kWheelPixelRatio = 2.5f;
constexpr int kWheelSize = 1280;
constexpr int kWheelSectorCount = 8;
constexpr float kWheelCenterPx = 256.0f;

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

    bool Present() const { return !id.empty() && !label.empty(); }
};

const WheelSlotDef& WheelSlotAt(int index);
int WheelSlotCount();

// 径向轮盘数据模型：8 个根扇区槽位。
struct WheelState {
    bool root_active[kWheelSectorCount] = {};
    bool root_visible[kWheelSectorCount] = {};
    Rml::String root_label[kWheelSectorCount];
    Rml::String root_desc[kWheelSectorCount];
    Rml::String root_icon[kWheelSectorCount];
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
    // 同步 Shared() 里的轮盘槽位注册表；有变化时返回 true。
    bool SyncWheelSlots();
    // 根层高亮；slot=-1 表示中心死区或空扇区。
    bool SetWheelRootSector(int slot);
    // 光标像素位置（相对 512x512 纹理）。
    bool SetWheelCursorPx(float px, float py);
    Rml::Context* wheel_context() const { return wheel_context_; }

private:
    Rml::Context* context_ = nullptr;
    Rml::ElementDocument* document_ = nullptr;
    PanelRuntime runtime_;
    bool rml_ready_ = false;

    uint64_t wheel_slots_revision_ = 0;
    Rml::Context* wheel_context_ = nullptr;
    Rml::ElementDocument* wheel_document_ = nullptr;
    Rml::Element* wheel_cursor_ = nullptr;
    Rml::Element* wheel_root_ = nullptr;
    Rml::DataModelHandle wheel_handle_;
    WheelState wheel_;
    int wheel_root_slot_ = -1;
    int wheel_cursor_x_ = -1000;
    int wheel_cursor_y_ = -1000;
};

}  // namespace vrcp
