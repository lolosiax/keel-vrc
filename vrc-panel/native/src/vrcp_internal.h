// 原生引擎内部共享状态（不属于 C ABI）。
#pragma once

#include "vrcp_engine.h"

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

// 下游插件注册的轮盘扩展项（「扩展」扇区的粘滞子项），由渲染线程按 revision 同步。
struct WheelExtensionItem {
    std::string label;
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

    std::vector<WheelExtensionItem> wheel_items;
    uint64_t wheel_items_revision = 0;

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

// 运行 OpenVR 悬浮窗（vrcp_openvr.cpp），返回进程内退出码（0 = 正常关闭）。
int32_t RunUiOverlay(const vrcp_config& config);

}  // namespace vrcp
