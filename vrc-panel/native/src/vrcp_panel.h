// RmlUi 面板的公共部分：文件/路径工具、数据模型绑定与文档装载。
// 桌面预览窗口（vrcp_ui.cpp）与 OpenVR 悬浮窗（vrcp_openvr.cpp）共用同一套页面与模型。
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

// RmlUi 侧的面板状态；只在渲染线程（窗口线程 / 悬浮窗线程）访问。
struct PanelRuntime {
    PanelModel model;
    Rml::DataModelHandle handle;
    uint64_t applied_revision = 0;
};

// 径向轮盘数据模型；扇区编号 0=右，逆时针每 45° 一个（1=右上、2=上 …… 7=右下）。
struct WheelState {
    bool active[kWheelSectorCount] = {};
    Rml::String label[kWheelSectorCount];
    Rml::String center_label;
};

// 扇区文案、动作名与动作参数（唯一维护点，RML 只绑定字段）。
const char* WheelSectorLabel(int sector);
const char* WheelSectorAction(int sector);
const char* WheelSectorArg(int sector);

std::wstring Utf8ToWide(const std::string& text);
std::string WideToUtf8(const std::wstring& text);
bool ReadFileUtf8(const std::wstring& path, std::string& out);
bool FileExists(const std::wstring& path);
std::wstring ModuleDirectory();

// 读取 native/ui 下的 panel.rml / panel.rcss，并把样式内联成单文档文本。
bool LoadPanelDocument(const vrcp_config& config, std::string& document_text, std::string& error);

// 读取 native/ui 下的 wheel.rml / wheel.rcss（径向轮盘页面）。
bool LoadWheelDocument(const vrcp_config& config, std::string& document_text, std::string& error);

// 触发插件动作回调（面板点击与轮盘选择共用）。
void DispatchPanelAction(const std::string& action, const std::string& arg);

// 把插件推送的最新 UiModel 同步到 PanelRuntime；模型有变化时返回 true。
// mark_dirty=false 时不调用 DirtyVariable（用于文档加载前填充初始值）。
bool ApplyPendingModel(PanelRuntime& runtime, bool mark_dirty);

// 一个已初始化的 RmlUi 面板：负责 Rml::Initialise、字体、上下文、数据模型与文档装载。
// 渲染循环与系统/渲染接口由调用方提供；Shutdown 只能调用一次（内部幂等）。
class PanelSession {
public:
    bool Boot(const vrcp_config& config, int width, int height,
              Rml::RenderInterface* render_interface, Rml::SystemInterface* system_interface,
              const std::string& document_text, std::string& error);
    // 同步模型；有变化时返回 true。
    bool Sync();
    void Shutdown();
    Rml::Context* context() const { return context_; }

    // 初始化径向轮盘文档（独立上下文 wheel，复用同一个 RmlUi 实例与字体）。
    bool BootWheel(const std::string& document_text, int size, std::string& error);
    // 设置高亮扇区；sector=-1 表示中心死区（无高亮）。模型有变化时返回 true。
    bool SetWheelSector(int sector);
    // 设置轮盘光标位置（nx/ny ∈ [-1,1]，半径归一化，y 向上为正）。位置有变化时返回 true。
    bool SetWheelCursor(float nx, float ny);
    Rml::Context* wheel_context() const { return wheel_context_; }

private:
    Rml::Context* context_ = nullptr;
    Rml::ElementDocument* document_ = nullptr;
    PanelRuntime runtime_;
    bool rml_ready_ = false;

    Rml::Context* wheel_context_ = nullptr;
    Rml::ElementDocument* wheel_document_ = nullptr;
    Rml::Element* wheel_cursor_ = nullptr;
    Rml::DataModelHandle wheel_handle_;
    WheelState wheel_;
    int wheel_sector_ = -1;
    int wheel_cursor_x_ = -1000;
    int wheel_cursor_y_ = -1000;
};

}  // namespace vrcp
