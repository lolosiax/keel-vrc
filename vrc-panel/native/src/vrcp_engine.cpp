// vrcp_engine.dll 的 C ABI 门面：生命周期、线程管理、UI 模型写入。
// OpenVR/RmlUi 细节在 vrcp_openvr.cpp，surface 注册表写入在 vrcp_surfaces.cpp；通过 vrcp_internal.h 共享状态。
#include "vrcp_internal.h"

#include <windows.h>

#include <chrono>
#include <cstring>
#include <utility>

namespace vrcp {

EngineShared& Shared() {
    static EngineShared shared;
    return shared;
}

std::string CopyField(const char* value, size_t capacity) {
    if (value == nullptr || capacity == 0) return {};
    const size_t length = strnlen(value, capacity);
    return std::string(value, length);
}

void SetLastError(const std::string& message) {
    EngineShared& s = Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.last_error = message;
}

void SignalInit(int32_t code) {
    EngineShared& s = Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.init_done = true;
    s.init_code = code;
    s.cv.notify_all();
}

void SignalExit() {
    EngineShared& s = Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.running = false;
    s.hwnd = nullptr;
    s.native_context = {};
    s.cv.notify_all();
}

void ClearSurfaces() {
    EngineShared& s = Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.surfaces.clear();
    s.touches.clear();
    ++s.surfaces_revision;
}

void RequestShowDashboard() {
    EngineShared& s = Shared();
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        s.show_dashboard_requested = true;
        if (s.running) hwnd = static_cast<HWND>(s.hwnd);
    }
    if (hwnd != nullptr) PostMessageW(hwnd, WM_APP + 0x52, 0, 0);
}

}  // namespace vrcp

namespace {

void SetText(std::string vrcp::UiModel::*field, const char* value) {
    vrcp::EngineShared& s = vrcp::Shared();
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        s.model.*field = value == nullptr ? "" : value;
    }
    vrcp::TouchModel();
}

}  // namespace

extern "C" {

int32_t vrcp_engine_start(const vrcp_config* config) {
    if (config == nullptr) {
        vrcp::SetLastError("config 不能为空");
        return VRCP_E_INVALID_ARG;
    }

    vrcp::EngineShared& s = vrcp::Shared();

    // 上一次窗口已自然关闭时线程句柄仍可 join，先收掉再启动新窗口
    std::thread previous;
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        if (s.running) {
            s.last_error = "引擎已在运行";
            return VRCP_E_ALREADY_RUNNING;
        }
        if (s.thread.joinable()) previous = std::move(s.thread);
    }
    if (previous.joinable()) previous.join();

    vrcp_config sanitized = *config;
    sanitized.data_dir[sizeof(sanitized.data_dir) - 1] = '\0';
    sanitized.openvr_dll[sizeof(sanitized.openvr_dll) - 1] = '\0';
    sanitized.ui_dir[sizeof(sanitized.ui_dir) - 1] = '\0';
    sanitized.font_path[sizeof(sanitized.font_path) - 1] = '\0';

    {
        std::lock_guard<std::mutex> lock(s.mutex);
        s.config = sanitized;
        s.last_error.clear();
        s.init_done = false;
        s.init_code = VRCP_OK;
        s.hwnd = nullptr;
        s.running = true;
        s.native_context = {};
        s.generation += 1;
        s.surfaces.clear();
        s.touches.clear();
        ++s.surfaces_revision;
        s.thread = std::thread([sanitized]() { vrcp::RunUiOverlay(sanitized); });
    }

    std::unique_lock<std::mutex> lock(s.mutex);
    const bool ready = s.cv.wait_for(lock, std::chrono::seconds(20), [&s]() { return s.init_done || !s.running; });
    if (!ready) {
        s.last_error = "悬浮窗初始化超时";
        return VRCP_E_INIT;
    }
    if (s.init_code != VRCP_OK) {
        const int32_t code = s.init_code;
        // 等初始化失败的线程彻底收尾，避免紧接着的重试撞上 ALREADY_RUNNING
        std::thread failed = std::move(s.thread);
        lock.unlock();
        if (failed.joinable()) failed.join();
        return code;
    }
    return VRCP_OK;
}

int32_t vrcp_engine_stop(void) {
    vrcp::EngineShared& s = vrcp::Shared();
    std::thread current;
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        if (s.thread.joinable()) {
            hwnd = static_cast<HWND>(s.hwnd);
            if (s.thread.get_id() == std::this_thread::get_id()) {
                // 在窗口线程（例如 action 回调）里请求停止时不能 join 自己
                if (hwnd != nullptr) PostMessageW(hwnd, WM_CLOSE, 0, 0);
                return VRCP_OK;
            }
            current = std::move(s.thread);
        }
    }
    if (current.joinable()) {
        if (hwnd != nullptr) PostMessageW(hwnd, WM_CLOSE, 0, 0);
        current.join();
    }
    std::lock_guard<std::mutex> lock(s.mutex);
    s.running = false;
    s.hwnd = nullptr;
    s.native_context = {};
    s.surfaces.clear();
    s.touches.clear();
    ++s.surfaces_revision;
    return VRCP_OK;
}

int32_t vrcp_engine_is_running(void) {
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    return s.running ? 1 : 0;
}

int32_t vrcp_engine_show_dashboard(void) {
    vrcp::EngineShared& s = vrcp::Shared();
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        if (!s.running) {
            s.last_error = "引擎未运行";
            return VRCP_E_NOT_RUNNING;
        }
    }
    vrcp::RequestShowDashboard();
    return VRCP_OK;
}

const char* vrcp_engine_last_error(void) {
    thread_local std::string buffer;
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    buffer = s.last_error;
    return buffer.c_str();
}

/* ------------------------------ UI 模型写入 ------------------------------ */

int32_t vrcp_ui_set_account(const char* account) {
    SetText(&vrcp::UiModel::account, account);
    return VRCP_OK;
}

int32_t vrcp_ui_set_status(const char* status) {
    SetText(&vrcp::UiModel::status, status);
    return VRCP_OK;
}

int32_t vrcp_ui_set_summary(const char* summary) {
    SetText(&vrcp::UiModel::summary, summary);
    return VRCP_OK;
}

int32_t vrcp_ui_set_notice(const char* notice) {
    SetText(&vrcp::UiModel::notice, notice);
    return VRCP_OK;
}

int32_t vrcp_ui_set_footer(const char* footer) {
    SetText(&vrcp::UiModel::footer, footer);
    return VRCP_OK;
}

int32_t vrcp_ui_set_loading(int32_t loading) {
    vrcp::EngineShared& s = vrcp::Shared();
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        s.model.loading = loading != 0;
    }
    vrcp::TouchModel();
    return VRCP_OK;
}

int32_t vrcp_ui_set_instances(const vrcp_instance_row* rows, int32_t count) {
    vrcp::EngineShared& s = vrcp::Shared();
    std::vector<vrcp::UiRow> next;
    if (rows != nullptr && count > 0) {
        next.reserve(static_cast<size_t>(count));
        for (int32_t i = 0; i < count; ++i) {
            const vrcp_instance_row& row = rows[i];
            vrcp::UiRow item;
            item.key = vrcp::CopyField(row.key, sizeof(row.key));
            item.title = vrcp::CopyField(row.title, sizeof(row.title));
            item.meta = vrcp::CopyField(row.meta, sizeof(row.meta));
            item.friends = vrcp::CopyField(row.friends, sizeof(row.friends));
            item.primary_action = vrcp::CopyField(row.primary_action, sizeof(row.primary_action));
            item.primary_label = vrcp::CopyField(row.primary_label, sizeof(row.primary_label));
            item.secondary_action = vrcp::CopyField(row.secondary_action, sizeof(row.secondary_action));
            item.secondary_label = vrcp::CopyField(row.secondary_label, sizeof(row.secondary_label));
            item.secondary_arg = vrcp::CopyField(row.secondary_arg, sizeof(row.secondary_arg));
            next.push_back(std::move(item));
        }
    }
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        s.model.rows = std::move(next);
    }
    vrcp::TouchModel();
    return VRCP_OK;
}

int32_t vrcp_ui_set_empty_hint(const char* title, const char* description) {
    vrcp::EngineShared& s = vrcp::Shared();
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        s.model.empty_title = title == nullptr ? "" : title;
        s.model.empty_desc = description == nullptr ? "" : description;
    }
    vrcp::TouchModel();
    return VRCP_OK;
}

int32_t vrcp_ui_set_action_callback(vrcp_ui_action_callback callback, void* user_data) {
    vrcp::EngineShared& s = vrcp::Shared();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.action_callback = callback;
    s.action_user = user_data;
    return VRCP_OK;
}

int32_t vrcp_wheel_set_slots(const vrcp_wheel_slot* slots, int32_t count) {
    vrcp::EngineShared& s = vrcp::Shared();
    vrcp::WheelSlotModel next[VRCP_WHEEL_SLOT_COUNT] = {};
    if (slots != nullptr && count > 0) {
        const int32_t limit = count > VRCP_WHEEL_SLOT_COUNT ? VRCP_WHEEL_SLOT_COUNT : count;
        for (int32_t i = 0; i < limit; ++i) {
            next[i].id = vrcp::CopyField(slots[i].id, sizeof(slots[i].id));
            next[i].label = vrcp::CopyField(slots[i].label, sizeof(slots[i].label));
            next[i].description = vrcp::CopyField(slots[i].description, sizeof(slots[i].description));
            next[i].icon = vrcp::CopyField(slots[i].icon, sizeof(slots[i].icon));
            next[i].action = vrcp::CopyField(slots[i].action, sizeof(slots[i].action));
            next[i].arg = vrcp::CopyField(slots[i].arg, sizeof(slots[i].arg));
            next[i].kind = slots[i].kind;
            next[i].has_submenu = slots[i].has_submenu;
        }
    }
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        for (int i = 0; i < VRCP_WHEEL_SLOT_COUNT; ++i) s.wheel_slots[i] = std::move(next[i]);
        ++s.wheel_slots_revision;
    }
    return VRCP_OK;
}

int32_t vrcp_wheel_set_boundary_strength(double strength) {
    if (!(strength >= 1.0)) strength = 1.0;
    if (strength > 20.0) strength = 20.0;
    vrcp::Shared().wheel_boundary_strength.store(strength);
    return VRCP_OK;
}

int32_t vrcp_wheel_set_children(const vrcp_wheel_child* children, int32_t count) {
    vrcp::EngineShared& s = vrcp::Shared();
    vrcp::WheelChildModel next[VRCP_WHEEL_CHILD_MAX] = {};
    int32_t next_count = 0;
    if (children != nullptr && count > 0) {
        const int32_t limit = count > VRCP_WHEEL_CHILD_MAX ? VRCP_WHEEL_CHILD_MAX : count;
        for (int32_t i = 0; i < limit; ++i) {
            vrcp::WheelChildModel& item = next[next_count];
            item.parent_slot = children[i].parent_slot;
            item.offset = children[i].offset;
            item.kind = children[i].kind;
            item.id = vrcp::CopyField(children[i].id, sizeof(children[i].id));
            item.label = vrcp::CopyField(children[i].label, sizeof(children[i].label));
            item.description = vrcp::CopyField(children[i].description, sizeof(children[i].description));
            item.icon = vrcp::CopyField(children[i].icon, sizeof(children[i].icon));
            item.action = vrcp::CopyField(children[i].action, sizeof(children[i].action));
            item.arg = vrcp::CopyField(children[i].arg, sizeof(children[i].arg));
            ++next_count;
        }
    }
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        for (int32_t i = 0; i < VRCP_WHEEL_CHILD_MAX; ++i) s.wheel_children[i] = std::move(next[i]);
        s.wheel_child_count = next_count;
        ++s.wheel_children_revision;
    }
    return VRCP_OK;
}

}  // extern "C"
