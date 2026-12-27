// 原生引擎内部共享状态（不属于 C ABI）。
#pragma once

#include "vrcp_engine.h"

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace vrcp {

struct UiRow {
    std::string key;
    std::string title;
    std::string meta;
    std::string friends;
    std::string primary_action;
    std::string primary_label;
    std::string secondary_action;
    std::string secondary_label;
    std::string secondary_arg;
};

// 外部（插件）推给悬浮窗的完整模型；用递增 revision 判断是否需要下发到 RmlUi。
struct UiModel {
    std::string account;
    std::string status;
    std::string summary;
    std::string notice;
    std::string footer;
    std::string empty_title = "暂无在线好友位置";
    std::string empty_desc = "在桌面控制面板登录 VRChat 后，点击右上角「刷新」。";
    bool loading = false;
    std::vector<UiRow> rows;
    uint64_t revision = 0;
};

struct SurfaceScalar {
    int32_t kind = VRCP_SCALAR_STRING;
    std::string text;
};

struct SurfaceRowModel {
    std::string key;
    std::string title;
    std::string meta;
    std::string value;
    std::string state;
    std::string action;
    std::string arg;
};

struct SurfaceModel {
    std::unordered_map<std::string, SurfaceScalar> scalars;
    std::vector<SurfaceRowModel> rows;
    uint64_t revision = 0;
};

struct SurfaceEntry {
    std::string key;
    std::string title;
    int32_t width = 640;
    int32_t height = 360;
    bool visible = true;
    bool interactive = false;
    bool click_through = false;
    int32_t input_mode = VRCP_SURFACE_INPUT_NONE;
    double offset_x = 0.0;
    double offset_y = -0.29;
    double distance = 1.35;
    double scale = 1.0;
    double opacity = 0.85;
    std::string rml;
    std::string rcss;
    uint64_t meta_revision = 0;
    SurfaceModel model;
    SurfaceModel building;
    bool building_model = false;
    bool alive = true;
};

struct PendingTouch {
    std::string key;
    float x = 0.0f;
    float y = 0.0f;
    int32_t state = VRCP_TOUCH_MOVE;
};

// 轮盘根扇区槽位（由插件侧注册表推送），由渲染线程按 revision 同步。
struct WheelSlotModel {
    std::string id;
    std::string label;
    std::string description;
    std::string icon;
    std::string action;
    std::string arg;
    int32_t kind = 0;
    int32_t has_submenu = 0;
};

// 外层子菜单项。
struct WheelChildModel {
    int32_t parent_slot = 0;
    int32_t offset = 0;
    int32_t kind = 0;
    std::string id;
    std::string label;
    std::string description;
    std::string icon;
    std::string action;
    std::string arg;
};

struct EngineShared {
    std::mutex mutex;
    std::condition_variable cv;

    bool running = false;
    bool init_done = false;
    int32_t init_code = VRCP_OK;
    void* hwnd = nullptr;
    std::thread thread;

    UiModel model;
    vrcp_ui_action_callback action_callback = nullptr;
    void* action_user = nullptr;

    // 通用 surface 注册表；渲染线程按 revision 与当前运行态同步。
    std::map<std::string, std::shared_ptr<SurfaceEntry>> surfaces;
    uint64_t surfaces_revision = 0;
    std::vector<PendingTouch> touches;
    vrcp_surface_event_callback surface_event_callback = nullptr;
    void* surface_event_user = nullptr;

    WheelSlotModel wheel_slots[VRCP_WHEEL_SLOT_COUNT] = {};
    uint64_t wheel_slots_revision = 0;
    WheelChildModel wheel_children[VRCP_WHEEL_CHILD_MAX] = {};
    int32_t wheel_child_count = 0;
    uint64_t wheel_children_revision = 0;
    // 主菜单 / 子菜单边界坡强度倍率（1~20），渲染线程每帧读取。
    std::atomic<double> wheel_boundary_strength{8.0};
    // 跨线程请求：渲染线程下一轮处理 ShowDashboard（只在渲染线程碰 OpenVR）。
    bool show_dashboard_requested = false;

    // 当前 OpenVR / D3D11 会话（低层逃生口）；仅渲染线程写入。
    vrcp_native_overlay_context native_context = {};
    uint32_t generation = 0;

    std::string last_error;
    vrcp_config config = {};
};

EngineShared& Shared();

// 复制定长 UTF-8 字段（保证遇 '\0' 截断）。
std::string CopyField(const char* value, size_t capacity);

// 修改错误文案（加锁）。
void SetLastError(const std::string& message);

// 渲染线程初始化结束 / 退出时通知等待中的 start。
void SignalInit(int32_t code);
void SignalExit();

// 把新模型标记为脏并唤醒渲染线程；渲染线程尚未创建时只记录版本。
void TouchModel();

// 清空全部 surface 与待处理触摸（引擎停止时调用）。
void ClearSurfaces();

// 提交一次 Dashboard 显示请求并唤醒渲染线程（任意线程可调）。
void RequestShowDashboard();

// 运行 OpenVR 悬浮窗（vrcp_openvr.cpp），返回进程内退出码（0 = 正常关闭）。
int32_t RunUiOverlay(const vrcp_config& config);

}  // namespace vrcp
