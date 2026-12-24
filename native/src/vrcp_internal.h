// 原生引擎内部共享状态（在 vrcp_engine.cpp 与 vrcp_ui.cpp 之间使用，不属于 C ABI）。
#pragma once

#include "vrcp_engine.h"

#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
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

    std::string last_error;
    vrcp_config config = {};
};

EngineShared& Shared();

// 复制定长 UTF-8 字段（保证遇 '\0' 截断）。
std::string CopyField(const char* value, size_t capacity);

// 修改错误文案（加锁）。
void SetLastError(const std::string& message);

// 窗口线程初始化结束 / 退出时通知等待中的 start。
void SignalInit(int32_t code);
void SignalExit();

// 把新模型标记为脏并唤醒窗口线程；window 线程尚未创建时只记录版本。
void TouchModel();

// 在窗口线程上运行桌面 UI，返回进程内退出码（0 = 正常关闭）。
int32_t RunUiWindow(const vrcp_config& config);

// OpenVR 悬浮窗模式（vrcp_openvr.cpp）；同样返回进程内退出码。
int32_t RunUiOverlay(const vrcp_config& config);

}  // namespace vrcp
