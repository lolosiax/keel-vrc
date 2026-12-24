// 桌面预览窗口：Win32 + D3D11 + RmlUi，把插件推送的模型渲染成好友位置面板。
// 页面、数据模型与动作协议在 vrcp_panel.cpp；OpenVR 悬浮窗模式见 vrcp_openvr.cpp。
#include "vrcp_internal.h"
#include "vrcp_panel.h"

#include <windows.h>

#include "RmlUi_Backend.h"

#include <string>

namespace vrcp {

void TouchModel() {
    EngineShared& s = Shared();
    HWND hwnd = nullptr;
    {
        std::lock_guard<std::mutex> lock(s.mutex);
        ++s.model.revision;
        if (s.running) hwnd = static_cast<HWND>(s.hwnd);
    }
    if (hwnd != nullptr) PostMessageW(hwnd, WM_APP + 0x51, 0, 0);
}

}  // namespace vrcp

namespace {

HWND FindCurrentThreadWindow() {
    HWND found = nullptr;
    EnumThreadWindows(
        GetCurrentThreadId(),
        [](HWND hwnd, LPARAM lparam) -> BOOL {
            *reinterpret_cast<HWND*>(lparam) = hwnd;
            return FALSE;
        },
        reinterpret_cast<LPARAM>(&found));
    return found;
}

int32_t RunUiWindowInternal(const vrcp_config& config) {
    using namespace vrcp;

    std::string document_text;
    std::string error;
    if (!LoadPanelDocument(config, document_text, error)) {
        SetLastError(error);
        return VRCP_E_IO;
    }

    bool backend_ready = false;
    PanelSession session;

    auto cleanup = [&]() {
        session.Shutdown();
        if (backend_ready) {
            Backend::Shutdown();
            backend_ready = false;
        }
    };

    const int width = config.window_width > 0 ? config.window_width : 1120;
    const int height = config.window_height > 0 ? config.window_height : 760;
    if (!Backend::Initialize("VRC Panel", width, height, true)) {
        SetLastError("创建窗口或 D3D11 设备失败");
        cleanup();
        return VRCP_E_INIT;
    }
    backend_ready = true;

    if (!session.Boot(config, width, height, Backend::GetRenderInterface(), Backend::GetSystemInterface(), document_text, error)) {
        SetLastError(error);
        cleanup();
        return VRCP_E_INIT;
    }

    HWND hwnd = FindCurrentThreadWindow();
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        shared.hwnd = hwnd;
    }
    SignalInit(VRCP_OK);

    while (true) {
        session.Sync();
        const bool keep_running = Backend::ProcessEvents(session.context(), nullptr, true);
        if (!keep_running) break;
        // WM_APP 唤醒后模型可能已更新，先同步再渲染
        session.Sync();
        session.context()->Update();
        Backend::BeginFrame();
        session.context()->Render();
        Backend::PresentFrame();
    }

    cleanup();
    return VRCP_OK;
}

}  // namespace

namespace vrcp {

int32_t RunUiWindow(const vrcp_config& config) {
    const int32_t code = config.display_mode == VRCP_DISPLAY_OPENVR
        ? RunUiOverlay(config)
        : RunUiWindowInternal(config);
    bool init_pending = false;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        init_pending = !shared.init_done;
    }
    if (init_pending) SignalInit(code == VRCP_OK ? VRCP_E_INIT : code);
    SignalExit();
    return code;
}

}  // namespace vrcp
