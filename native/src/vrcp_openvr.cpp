// OpenVR 悬浮窗：SteamVR Dashboard 入口 + HMD 跟随面板。
// 页面/数据模型/动作协议复用 vrcp_panel.cpp；RmlUi 通过 RenderInterface_DX11 渲染到
// 一张 D3D11 离屏纹理，再以 TextureType_DirectX 提交给 IVROverlay。
#include "vrcp_internal.h"
#include "vrcp_panel.h"

#include <windows.h>
#include <d3d11.h>

#include "RmlUi_Renderer_DX11.h"
#include <openvr.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {

constexpr const char* kDashboardKey = "moe.lolosia.vrcpanel.main";
constexpr const char* kHmdOverlayKey = "moe.lolosia.vrcpanel.hmd";
constexpr const wchar_t* kHostWindowClass = L"VrcPanelOverlayHost";
constexpr int kDefaultWidth = 1120;
constexpr int kDefaultHeight = 760;
// 悬浮窗基准宽度（米），最终乘以 overlay_scale；高度按纹理比例由 OpenVR 推导
constexpr float kBaseWidthMeters = 1.25f;
// Dashboard 内显示的悬浮窗按 HMD 面板宽度再放大一倍（SteamVR 里默认观感偏小）
constexpr float kDashboardWidthFactor = 2.0f;

// 径向轮盘：按住左 X 在面前展开，左手柄相对按下点位移选择扇区
constexpr const char* kWheelOverlayKey = "moe.lolosia.vrcpanel.wheel";
constexpr float kWheelWidthMeters = 0.54f;
constexpr float kWheelForwardMeters = 0.62f;
constexpr float kWheelUpOffsetMeters = -0.02f;
constexpr float kWheelDeadzoneMeters = 0.06f;
// 指针最大位移（也是切换到「手柄带动原点」的边界）；再往外移动时原点跟着手走
constexpr float kWheelMaxRadiusMeters = 0.15f;
// 手柄旋转（指向变化）叠加到光标：每单位方向分量变化折算的米数
constexpr float kWheelAimGainMeters = 0.16f;
constexpr const wchar_t* kWheelActionsDirName = L"openvr";
constexpr const wchar_t* kWheelManifestName = L"vrcp_actions.json";
constexpr const wchar_t* kWheelBindingsName = L"vrcp_bindings_oculus_touch.json";

// 写入数据目录的 OpenVR Input 动作清单（默认绑定 PICO Connect 暴露的 oculus_touch：左 X → OpenWheel）
constexpr const char* kActionManifestJson = R"JSON({
  "default_bindings": [
    {
      "controller_type": "oculus_touch",
      "binding_url": "vrcp_bindings_oculus_touch.json"
    }
  ],
  "actions": [
    {
      "name": "/actions/vrcp/in/OpenWheel",
      "type": "boolean",
      "requirement": "optional"
    }
  ],
  "action_sets": [
    {
      "name": "/actions/vrcp",
      "usage": "leftright"
    }
  ],
  "localization": [
    {
      "language_tag": "en_US",
      "vrcp": "VRC Panel",
      "/actions/vrcp": "VRC Panel",
      "/actions/vrcp/in/OpenWheel": "按住打开轮盘"
    }
  ]
})JSON";

constexpr const char* kBindingsOculusTouchJson = R"JSON({
  "bindings": {
    "/actions/vrcp": {
      "sources": [
        {
          "path": "/user/hand/left/input/x/click",
          "mode": "button",
          "inputs": {
            "click": {
              "output": "/actions/vrcp/in/OpenWheel"
            }
          }
        }
      ]
    }
  },
  "controller_type": "oculus_touch"
})JSON";

struct Vec3f {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

Vec3f PosePosition(const vr::HmdMatrix34_t& m) {
    return {m.m[0][3], m.m[1][3], m.m[2][3]};
}

Vec3f PoseAxis(const vr::HmdMatrix34_t& m, int column) {
    return {m.m[0][column], m.m[1][column], m.m[2][column]};
}

float Dot(const Vec3f& a, const Vec3f& b) {
    return a.x * b.x + a.y * b.y + a.z * b.z;
}

Vec3f Cross(const Vec3f& a, const Vec3f& b) {
    return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x};
}

Vec3f Normalize(const Vec3f& v) {
    const float length = std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
    if (length < 1e-6f) return {0.0f, 0.0f, -1.0f};
    return {v.x / length, v.y / length, v.z / length};
}

// 只取头显朝向的水平分量（Yaw），用于轮盘输入平面（手柄左右/上下不跟随俯仰）
void YawOnlyBasis(const vr::HmdMatrix34_t& hmd, Vec3f& right, Vec3f& up, Vec3f& forward) {
    up = {0.0f, 1.0f, 0.0f};
    const Vec3f raw_right = PoseAxis(hmd, 0);
    right = {raw_right.x, 0.0f, raw_right.z};
    const float right_length = std::sqrt(right.x * right.x + right.z * right.z);
    if (right_length > 1e-4f) {
        right = {right.x / right_length, 0.0f, right.z / right_length};
    } else {
        const Vec3f back = PoseAxis(hmd, 2);
        const Vec3f flat_forward = Normalize({-back.x, 0.0f, -back.z});
        right = Normalize(Cross(flat_forward, up));
    }
    forward = Normalize(Cross(up, right));
}

// 地平线锁定公告板：朝向跟随视线俯仰/偏航（低头也能看到），但不跟随头部横滚，
// 轮盘的左右方向保持水平（ground-aligned），不会随歪头倾斜。
void HorizonLockedBasis(const vr::HmdMatrix34_t& hmd, Vec3f& right, Vec3f& up, Vec3f& forward) {
    const Vec3f back = PoseAxis(hmd, 2);
    forward = Normalize({-back.x, -back.y, -back.z});
    const Vec3f world_up = {0.0f, 1.0f, 0.0f};
    const Vec3f flat_right = Cross(forward, world_up);
    const float right_length = std::sqrt(flat_right.x * flat_right.x + flat_right.z * flat_right.z);
    if (right_length > 1e-4f) {
        right = {flat_right.x / right_length, 0.0f, flat_right.z / right_length};
    } else {
        // 视线正对天/地时用头显右向量的水平分量兜底
        const Vec3f raw_right = PoseAxis(hmd, 0);
        const Vec3f horizontal = {raw_right.x, 0.0f, raw_right.z};
        const float length = std::sqrt(horizontal.x * horizontal.x + horizontal.z * horizontal.z);
        right = length > 1e-4f ? Vec3f{horizontal.x / length, 0.0f, horizontal.z / length} : Vec3f{1.0f, 0.0f, 0.0f};
    }
    up = Normalize(Cross(right, forward));
}

bool WriteTextFile(const std::wstring& path, const char* text) {
    FILE* file = _wfopen(path.c_str(), L"wb");
    if (file == nullptr) return false;
    const size_t length = strlen(text);
    const bool ok = fwrite(text, 1, length, file) == length;
    fclose(file);
    return ok;
}

// 写到插件数据目录的简易诊断日志，便于无控制台时排查原生初始化问题
class OverlayTrace {
public:
    void Open(const std::string& data_dir) {
        if (data_dir.empty()) return;
        const std::wstring path = vrcp::Utf8ToWide(data_dir) + L"\\openvr.log";
        file_ = _wfopen(path.c_str(), L"wb");
    }

    void Write(const std::string& line) {
        if (file_ == nullptr) return;
        SYSTEMTIME st = {};
        GetLocalTime(&st);
        fprintf(file_, "[%02d:%02d:%02d] ", st.wHour, st.wMinute, st.wSecond);
        fwrite(line.data(), 1, line.size(), file_);
        fputc('\n', file_);
        fflush(file_);
    }

    ~OverlayTrace() {
        if (file_ != nullptr) fclose(file_);
    }

private:
    FILE* file_ = nullptr;
};

std::wstring ReadRegistryString(HKEY root, const wchar_t* subkey, const wchar_t* name) {
    DWORD type = 0;
    DWORD size = 0;
    if (RegGetValueW(root, subkey, name, RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ, &type, nullptr, &size) != ERROR_SUCCESS || size == 0) {
        return {};
    }
    std::wstring value(size / sizeof(wchar_t), L'\0');
    if (RegGetValueW(root, subkey, name, RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ, &type, value.data(), &size) != ERROR_SUCCESS) {
        return {};
    }
    while (!value.empty() && value.back() == L'\0') value.pop_back();
    return value;
}

std::vector<std::wstring> OpenVrDllCandidates(const std::string& configured) {
    std::vector<std::wstring> candidates;
    if (!configured.empty()) candidates.push_back(vrcp::Utf8ToWide(configured));

    auto addVrRoot = [&](const std::wstring& root) {
        if (!root.empty()) candidates.push_back(root + L"\\bin\\win64\\openvr_api.dll");
    };
    addVrRoot(ReadRegistryString(HKEY_LOCAL_MACHINE, L"SOFTWARE\\WOW6432Node\\Valve\\OpenVR", L"InstallPath"));
    addVrRoot(ReadRegistryString(HKEY_LOCAL_MACHINE, L"SOFTWARE\\Valve\\OpenVR", L"InstallPath"));

    auto addSteamRoot = [&](const std::wstring& root) {
        if (!root.empty()) candidates.push_back(root + L"\\steamapps\\common\\SteamVR\\bin\\win64\\openvr_api.dll");
    };
    addSteamRoot(ReadRegistryString(HKEY_LOCAL_MACHINE, L"SOFTWARE\\WOW6432Node\\Valve\\Steam", L"InstallPath"));
    addSteamRoot(ReadRegistryString(HKEY_CURRENT_USER, L"Software\\Valve\\Steam", L"SteamPath"));

    const wchar_t* drives[] = {L"C:", L"D:", L"E:", L"F:", L"G:", L"H:"};
    for (const wchar_t* drive : drives) {
        candidates.push_back(std::wstring(drive) + L"\\Program Files (x86)\\Steam\\steamapps\\common\\SteamVR\\bin\\win64\\openvr_api.dll");
    }
    candidates.push_back(L"openvr_api.dll");
    return candidates;
}

struct OpenVrLibrary {
    HMODULE module = nullptr;
    decltype(&vr::VR_IsHmdPresent) is_hmd_present = nullptr;
    decltype(&vr::VR_IsRuntimeInstalled) is_runtime_installed = nullptr;
    decltype(&vr::VR_InitInternal2) init_internal2 = nullptr;
    decltype(&vr::VR_ShutdownInternal) shutdown_internal = nullptr;
    decltype(&vr::VR_GetGenericInterface) get_generic_interface = nullptr;
    decltype(&vr::VR_GetVRInitErrorAsSymbol) init_error_symbol = nullptr;
    decltype(&vr::VR_GetVRInitErrorAsEnglishDescription) init_error_description = nullptr;

    bool Load(const std::string& configured, std::string& error) {
        const std::vector<std::wstring> candidates = OpenVrDllCandidates(configured);
        for (const std::wstring& candidate : candidates) {
            if (candidate != L"openvr_api.dll" && !vrcp::FileExists(candidate)) continue;
            module = LoadLibraryExW(candidate.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
            if (module != nullptr) break;
        }
        if (module == nullptr) {
            error = "未找到 openvr_api.dll（请安装 SteamVR，或在设置中指定路径）";
            return false;
        }
        is_hmd_present = reinterpret_cast<decltype(is_hmd_present)>(GetProcAddress(module, "VR_IsHmdPresent"));
        is_runtime_installed = reinterpret_cast<decltype(is_runtime_installed)>(GetProcAddress(module, "VR_IsRuntimeInstalled"));
        init_internal2 = reinterpret_cast<decltype(init_internal2)>(GetProcAddress(module, "VR_InitInternal2"));
        shutdown_internal = reinterpret_cast<decltype(shutdown_internal)>(GetProcAddress(module, "VR_ShutdownInternal"));
        get_generic_interface = reinterpret_cast<decltype(get_generic_interface)>(GetProcAddress(module, "VR_GetGenericInterface"));
        init_error_symbol = reinterpret_cast<decltype(init_error_symbol)>(GetProcAddress(module, "VR_GetVRInitErrorAsSymbol"));
        init_error_description =
            reinterpret_cast<decltype(init_error_description)>(GetProcAddress(module, "VR_GetVRInitErrorAsEnglishDescription"));
        if (is_hmd_present == nullptr || is_runtime_installed == nullptr || init_internal2 == nullptr || shutdown_internal == nullptr ||
            get_generic_interface == nullptr) {
            Unload();
            error = "openvr_api.dll 版本过旧（缺少 VR_InitInternal2 等导出）";
            return false;
        }
        return true;
    }

    void Unload() {
        if (module != nullptr) {
            FreeLibrary(module);
            module = nullptr;
        }
        is_hmd_present = nullptr;
        is_runtime_installed = nullptr;
        init_internal2 = nullptr;
        shutdown_internal = nullptr;
        get_generic_interface = nullptr;
        init_error_symbol = nullptr;
        init_error_description = nullptr;
    }

    std::string ErrorText(vr::EVRInitError code) const {
        const char* symbol = init_error_symbol != nullptr ? init_error_symbol(code) : nullptr;
        const char* description = init_error_description != nullptr ? init_error_description(code) : nullptr;
        std::string text = symbol != nullptr && symbol[0] != '\0' ? symbol : "UnknownError";
        if (description != nullptr && description[0] != '\0') text += std::string("（") + description + "）";
        return text;
    }
};

// RmlUi 需要一个系统接口；悬浮窗没有桌面窗口，只实现时间与日志输出即可。
class OverlaySystemInterface final : public Rml::SystemInterface {
public:
    OverlaySystemInterface() {
        LARGE_INTEGER frequency = {};
        QueryPerformanceFrequency(&frequency);
        frequency_ = frequency.QuadPart > 0 ? static_cast<double>(frequency.QuadPart) : 1.0;
        LARGE_INTEGER counter = {};
        QueryPerformanceCounter(&counter);
        start_ = static_cast<double>(counter.QuadPart);
    }

    double GetElapsedTime() override {
        LARGE_INTEGER counter = {};
        QueryPerformanceCounter(&counter);
        return (static_cast<double>(counter.QuadPart) - start_) / frequency_;
    }

private:
    double frequency_ = 1.0;
    double start_ = 0.0;
};

struct OverlayWindowState {
    bool running = true;
};

LRESULT CALLBACK OverlayWndProc(HWND hwnd, UINT message, WPARAM wparam, LPARAM lparam) {
    if (message == WM_CLOSE || message == WM_DESTROY) {
        auto* state = reinterpret_cast<OverlayWindowState*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
        if (state != nullptr) state->running = false;
        return 0;
    }
    return DefWindowProcW(hwnd, message, wparam, lparam);
}

HWND CreateHostWindow() {
    HINSTANCE instance = GetModuleHandleW(nullptr);
    WNDCLASSEXW wc = {};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = &OverlayWndProc;
    wc.hInstance = instance;
    wc.lpszClassName = kHostWindowClass;
    // 同一进程内重复启动引擎时类已注册，忽略 ERROR_CLASS_ALREADY_EXISTS
    RegisterClassExW(&wc);
    return CreateWindowExW(0, kHostWindowClass, L"VRC Panel Overlay Host", 0, 0, 0, 0, 0, nullptr, nullptr, instance, nullptr);
}

std::string FormatHex(const char* what, long value) {
    char buffer[128] = {};
    snprintf(buffer, sizeof(buffer), "%s 0x%08lX", what, value);
    return std::string(buffer);
}

// 把离屏纹理读回并写成 BMP（32 位 BGRA，自下而上），用于无头显时核对渲染结果。
bool DumpTextureBmp(ID3D11Device* device, ID3D11DeviceContext* context, ID3D11Texture2D* texture, int width, int height,
                    const std::wstring& path) {
    D3D11_TEXTURE2D_DESC desc = {};
    texture->GetDesc(&desc);
    desc.Usage = D3D11_USAGE_STAGING;
    desc.BindFlags = 0;
    desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
    desc.MiscFlags = 0;
    ID3D11Texture2D* staging = nullptr;
    if (FAILED(device->CreateTexture2D(&desc, nullptr, &staging)) || staging == nullptr) return false;
    context->CopyResource(staging, texture);
    D3D11_MAPPED_SUBRESOURCE mapped = {};
    if (FAILED(context->Map(staging, 0, D3D11_MAP_READ, 0, &mapped))) {
        staging->Release();
        return false;
    }
    FILE* file = _wfopen(path.c_str(), L"wb");
    if (file == nullptr) {
        context->Unmap(staging, 0);
        staging->Release();
        return false;
    }
    BITMAPFILEHEADER file_header = {};
    BITMAPINFOHEADER info_header = {};
    file_header.bfType = 0x4D42;
    file_header.bfOffBits = sizeof(BITMAPFILEHEADER) + sizeof(BITMAPINFOHEADER);
    file_header.bfSize = file_header.bfOffBits + static_cast<DWORD>(width) * static_cast<DWORD>(height) * 4;
    info_header.biSize = sizeof(BITMAPINFOHEADER);
    info_header.biWidth = width;
    info_header.biHeight = height;
    info_header.biPlanes = 1;
    info_header.biBitCount = 32;
    info_header.biCompression = BI_RGB;
    info_header.biSizeImage = static_cast<DWORD>(width) * static_cast<DWORD>(height) * 4;
    fwrite(&file_header, sizeof(file_header), 1, file);
    fwrite(&info_header, sizeof(info_header), 1, file);
    const uint8_t* base = static_cast<const uint8_t*>(mapped.pData);
    std::vector<uint8_t> row(static_cast<size_t>(width) * 4);
    for (int y = height - 1; y >= 0; --y) {
        const uint8_t* source = base + static_cast<size_t>(y) * mapped.RowPitch;
        for (int x = 0; x < width; ++x) {
            row[x * 4 + 0] = source[x * 4 + 2];
            row[x * 4 + 1] = source[x * 4 + 1];
            row[x * 4 + 2] = source[x * 4 + 0];
            row[x * 4 + 3] = source[x * 4 + 3];
        }
        fwrite(row.data(), row.size(), 1, file);
    }
    fclose(file);
    context->Unmap(staging, 0);
    staging->Release();
    return true;
}

// 把 SteamVR 悬浮窗事件映射为 RmlUi 鼠标事件。
// OpenVR 鼠标坐标以左下角为原点，RmlUi 以左上角为原点。
bool ProcessOverlayEvents(vr::IVROverlay* overlay, vr::VROverlayHandle_t handle, Rml::Context* context, int width, int height,
                          OverlayTrace& trace) {
    bool handled = false;
    vr::VREvent_t event = {};
    while (overlay->PollNextOverlayEvent(handle, &event, sizeof(event))) {
        switch (event.eventType) {
            case vr::VREvent_MouseMove: {
                const int x = std::clamp(static_cast<int>(event.data.mouse.x), 0, std::max(width - 1, 0));
                const int y = height - 1 - std::clamp(static_cast<int>(event.data.mouse.y), 0, std::max(height - 1, 0));
                context->ProcessMouseMove(x, y, 0);
                handled = true;
                break;
            }
            case vr::VREvent_MouseButtonDown:
            case vr::VREvent_MouseButtonUp: {
                const int x = std::clamp(static_cast<int>(event.data.mouse.x), 0, std::max(width - 1, 0));
                const int y = height - 1 - std::clamp(static_cast<int>(event.data.mouse.y), 0, std::max(height - 1, 0));
                context->ProcessMouseMove(x, y, 0);
                int button = -1;
                if ((event.data.mouse.button & vr::VRMouseButton_Left) != 0) {
                    button = 0;
                } else if ((event.data.mouse.button & vr::VRMouseButton_Right) != 0) {
                    button = 1;
                } else if ((event.data.mouse.button & vr::VRMouseButton_Middle) != 0) {
                    button = 2;
                }
                if (button >= 0) {
                    if (event.eventType == vr::VREvent_MouseButtonDown) {
                        context->ProcessMouseButtonDown(button, 0);
                    } else {
                        context->ProcessMouseButtonUp(button, 0);
                    }
                }
                handled = true;
                break;
            }
            case vr::VREvent_MouseLeave: {
                context->ProcessMouseLeave();
                handled = true;
                break;
            }
            case vr::VREvent_ScrollDiscrete:
            case vr::VREvent_ScrollSmooth: {
                // 与 Win32 后端一致：滚轮向上（ydelta 为正）对应 RmlUi 负增量
                context->ProcessMouseWheel(-event.data.scroll.ydelta, 0);
                handled = true;
                break;
            }
            case vr::VREvent_OverlayShown:
            case vr::VREvent_OverlayHidden: {
                trace.Write(event.eventType == vr::VREvent_OverlayShown ? "悬浮窗显示" : "悬浮窗隐藏");
                handled = true;
                break;
            }
            default:
                break;
        }
    }
    return handled;
}

struct OverlayResources {
    HWND hwnd = nullptr;
    OverlayWindowState window_state;
    OpenVrLibrary lib;
    bool vr_started = false;
    vr::IVROverlay* overlay = nullptr;
    vr::IVRSystem* system = nullptr;
    ID3D11Device* device = nullptr;
    ID3D11DeviceContext* device_context = nullptr;
    ID3D11Texture2D* texture = nullptr;
    ID3D11RenderTargetView* rtv = nullptr;
    std::unique_ptr<RenderInterface_DX11> renderer;
    OverlaySystemInterface system_interface;
    vrcp::PanelSession session;
    vr::VROverlayHandle_t dashboard_main = vr::k_ulOverlayHandleInvalid;
    vr::VROverlayHandle_t dashboard_thumb = vr::k_ulOverlayHandleInvalid;
    vr::VROverlayHandle_t hmd_overlay = vr::k_ulOverlayHandleInvalid;

    vr::IVRInput* input = nullptr;
    vr::VRActionSetHandle_t wheel_action_set = vr::k_ulInvalidActionSetHandle;
    vr::VRActionHandle_t wheel_action = vr::k_ulInvalidActionHandle;
    vr::VROverlayHandle_t wheel_overlay = vr::k_ulOverlayHandleInvalid;
    ID3D11Texture2D* wheel_texture = nullptr;
    ID3D11RenderTargetView* wheel_rtv = nullptr;
    bool wheel_ready = false;
    bool wheel_visible = false;
    bool wheel_held_prev = false;
    bool wheel_last_active = false;
    bool wheel_last_state = false;
    int wheel_sector = -1;
    Vec3f wheel_ctrl_origin = {};
    Vec3f wheel_axis_right = {};
    Vec3f wheel_axis_up = {};
    float wheel_ctrl_press_aim_x = 0.0f;
    float wheel_ctrl_press_aim_y = 0.0f;
};

int32_t RunOverlayInternal(const vrcp_config& config) {
    using namespace vrcp;

    const std::string data_dir = CopyField(config.data_dir, sizeof(config.data_dir));
    OverlayTrace trace;
    trace.Open(data_dir);
    // 调试开关：设置环境变量 VRCP_OVERLAY_DUMP=1 后每次重绘导出 overlay-preview.bmp
    wchar_t dump_env[8] = {};
    const bool dump_frames = GetEnvironmentVariableW(L"VRCP_OVERLAY_DUMP", dump_env, static_cast<DWORD>(std::size(dump_env))) > 0 &&
                             dump_env[0] != L'0' && !data_dir.empty();

    std::string document_text;
    std::string error;
    if (!LoadPanelDocument(config, document_text, error)) {
        SetLastError(error);
        trace.Write("加载面板失败：" + error);
        return VRCP_E_IO;
    }
    std::string wheel_document_text;
    std::string wheel_document_error;
    const bool wheel_document_loaded = LoadWheelDocument(config, wheel_document_text, wheel_document_error);
    if (!wheel_document_loaded) trace.Write("加载轮盘界面失败：" + wheel_document_error);

    OverlayResources res;
    auto cleanup = [&]() {
        res.session.Shutdown();
        if (res.overlay != nullptr) {
            if (res.dashboard_main != vr::k_ulOverlayHandleInvalid) res.overlay->DestroyOverlay(res.dashboard_main);
            if (res.dashboard_thumb != vr::k_ulOverlayHandleInvalid) res.overlay->DestroyOverlay(res.dashboard_thumb);
            if (res.hmd_overlay != vr::k_ulOverlayHandleInvalid) res.overlay->DestroyOverlay(res.hmd_overlay);
            if (res.wheel_overlay != vr::k_ulOverlayHandleInvalid) res.overlay->DestroyOverlay(res.wheel_overlay);
            res.dashboard_main = vr::k_ulOverlayHandleInvalid;
            res.dashboard_thumb = vr::k_ulOverlayHandleInvalid;
            res.hmd_overlay = vr::k_ulOverlayHandleInvalid;
            res.wheel_overlay = vr::k_ulOverlayHandleInvalid;
        }
        res.renderer.reset();
        if (res.wheel_rtv != nullptr) {
            res.wheel_rtv->Release();
            res.wheel_rtv = nullptr;
        }
        if (res.wheel_texture != nullptr) {
            res.wheel_texture->Release();
            res.wheel_texture = nullptr;
        }
        if (res.rtv != nullptr) {
            res.rtv->Release();
            res.rtv = nullptr;
        }
        if (res.texture != nullptr) {
            res.texture->Release();
            res.texture = nullptr;
        }
        if (res.device_context != nullptr) {
            res.device_context->Release();
            res.device_context = nullptr;
        }
        if (res.device != nullptr) {
            res.device->Release();
            res.device = nullptr;
        }
        if (res.lib.module != nullptr) {
            if (res.vr_started) {
                res.lib.shutdown_internal();
                res.vr_started = false;
            }
            res.overlay = nullptr;
            res.system = nullptr;
            res.lib.Unload();
        }
        if (res.hwnd != nullptr) {
            DestroyWindow(res.hwnd);
            res.hwnd = nullptr;
        }
    };

    // 1) 初始化 OpenVR（不抢占 VRChat 输入焦点，只创建悬浮窗）
    const std::string configured_dll = CopyField(config.openvr_dll, sizeof(config.openvr_dll));
    if (!res.lib.Load(configured_dll, error)) {
        SetLastError(error);
        trace.Write("加载 OpenVR 失败：" + error);
        cleanup();
        return VRCP_E_INIT;
    }
    if (!res.lib.is_runtime_installed()) {
        SetLastError("未检测到 SteamVR 运行时（请先安装/启动 SteamVR）");
        trace.Write("SteamVR 运行时未安装");
        cleanup();
        return VRCP_E_INIT;
    }
    if (!res.lib.is_hmd_present()) {
        SetLastError("未检测到 SteamVR 头显（请先启动 SteamVR 并连接头显）");
        trace.Write("未检测到 SteamVR 头显或 SteamVR 未启动");
        cleanup();
        return VRCP_E_INIT;
    }

    vr::EVRInitError init_error = vr::VRInitError_None;
    res.lib.init_internal2(&init_error, vr::VRApplication_Overlay, nullptr);
    res.vr_started = true;
    if (init_error != vr::VRInitError_None) {
        SetLastError("OpenVR 初始化失败：" + res.lib.ErrorText(init_error));
        trace.Write("OpenVR 初始化失败：" + res.lib.ErrorText(init_error));
        cleanup();
        return VRCP_E_INIT;
    }
    vr::EVRInitError interface_error = vr::VRInitError_None;
    res.overlay = reinterpret_cast<vr::IVROverlay*>(res.lib.get_generic_interface(vr::IVROverlay_Version, &interface_error));
    if (res.overlay == nullptr) {
        SetLastError("无法获取 IVROverlay 接口：" + res.lib.ErrorText(interface_error));
        trace.Write("无法获取 IVROverlay 接口：" + res.lib.ErrorText(interface_error));
        cleanup();
        return VRCP_E_INIT;
    }
    res.system = reinterpret_cast<vr::IVRSystem*>(res.lib.get_generic_interface(vr::IVRSystem_Version, &interface_error));
    if (res.system != nullptr) res.system->SetSDKVersion(vr::k_nSteamVRVersionMajor, vr::k_nSteamVRVersionMinor, vr::k_nSteamVRVersionBuild);

    // 1.5) OpenVR Input 动作清单：左 X → 轮盘开关（需在 SetActionManifestPath 之后才能 PollNextEvent / UpdateActionState）
    if (config.wheel_enabled != 0) {
        vr::EVRInitError input_error = vr::VRInitError_None;
        res.input = reinterpret_cast<vr::IVRInput*>(res.lib.get_generic_interface(vr::IVRInput_Version, &input_error));
        if (res.input != nullptr && !data_dir.empty()) {
            const std::wstring input_dir = Utf8ToWide(data_dir) + L"\\" + kWheelActionsDirName;
            CreateDirectoryW(input_dir.c_str(), nullptr);
            const std::wstring manifest_path = input_dir + L"\\" + kWheelManifestName;
            const std::wstring bindings_path = input_dir + L"\\" + kWheelBindingsName;
            const bool wrote_manifest = WriteTextFile(manifest_path, kActionManifestJson);
            const bool wrote_bindings = WriteTextFile(bindings_path, kBindingsOculusTouchJson);
            const vr::EVRInputError manifest_error = res.input->SetActionManifestPath(WideToUtf8(manifest_path).c_str());
            const vr::EVRInputError set_error = res.input->GetActionSetHandle("/actions/vrcp", &res.wheel_action_set);
            const vr::EVRInputError action_error = res.input->GetActionHandle("/actions/vrcp/in/OpenWheel", &res.wheel_action);
            char line[256] = {};
            snprintf(line, sizeof(line), "OpenVR Input 初始化：manifest=%d set=%d action=%d files=%d/%d",
                     static_cast<int>(manifest_error), static_cast<int>(set_error), static_cast<int>(action_error),
                     wrote_manifest ? 1 : 0, wrote_bindings ? 1 : 0);
            trace.Write(line);
        } else {
            trace.Write("OpenVR Input 不可用（跳过轮盘绑定）");
        }
    }

    // 2) 隐藏窗口：承载消息循环，vrcp_engine_stop 通过 WM_CLOSE 结束
    res.hwnd = CreateHostWindow();
    if (res.hwnd == nullptr) {
        SetLastError("创建悬浮窗消息循环窗口失败");
        trace.Write("创建悬浮窗消息循环窗口失败");
        cleanup();
        return VRCP_E_INIT;
    }
    SetWindowLongPtrW(res.hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(&res.window_state));

    // 3) D3D11 设备与离屏纹理（RmlUi 渲染目标 + OpenVR 纹理）
    const int width = config.window_width > 0 ? config.window_width : kDefaultWidth;
    const int height = config.window_height > 0 ? config.window_height : kDefaultHeight;
    const D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_0, D3D_FEATURE_LEVEL_10_0};
    D3D_FEATURE_LEVEL level = D3D_FEATURE_LEVEL_11_0;
    HRESULT hr = D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, 0, levels, 2, D3D11_SDK_VERSION, &res.device, &level,
                                   &res.device_context);
    if (FAILED(hr) || res.device == nullptr || res.device_context == nullptr) {
        SetLastError(FormatHex("创建 D3D11 设备失败：", static_cast<long>(hr)));
        trace.Write(FormatHex("创建 D3D11 设备失败：", static_cast<long>(hr)));
        cleanup();
        return VRCP_E_INIT;
    }
    D3D11_TEXTURE2D_DESC texture_desc = {};
    texture_desc.Width = static_cast<UINT>(width);
    texture_desc.Height = static_cast<UINT>(height);
    texture_desc.MipLevels = 1;
    texture_desc.ArraySize = 1;
    texture_desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    texture_desc.SampleDesc.Count = 1;
    texture_desc.Usage = D3D11_USAGE_DEFAULT;
    texture_desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    hr = res.device->CreateTexture2D(&texture_desc, nullptr, &res.texture);
    if (FAILED(hr) || res.texture == nullptr) {
        SetLastError(FormatHex("创建悬浮窗纹理失败：", static_cast<long>(hr)));
        trace.Write(FormatHex("创建悬浮窗纹理失败：", static_cast<long>(hr)));
        cleanup();
        return VRCP_E_INIT;
    }
    hr = res.device->CreateRenderTargetView(res.texture, nullptr, &res.rtv);
    if (FAILED(hr) || res.rtv == nullptr) {
        SetLastError(FormatHex("创建悬浮窗渲染目标失败：", static_cast<long>(hr)));
        trace.Write(FormatHex("创建悬浮窗渲染目标失败：", static_cast<long>(hr)));
        cleanup();
        return VRCP_E_INIT;
    }

    // 4) RmlUi 面板会话
    res.renderer = std::make_unique<RenderInterface_DX11>(res.device);
    res.renderer->SetViewport(width, height);
    if (!res.session.Boot(config, width, height, res.renderer.get(), &res.system_interface, document_text, error)) {
        SetLastError(error);
        trace.Write("初始化 RmlUi 面板失败：" + error);
        cleanup();
        return VRCP_E_INIT;
    }
    bool wheel_session_ready = false;
    if (wheel_document_loaded) {
        std::string wheel_error;
        if (res.session.BootWheel(wheel_document_text, vrcp::kWheelSize, wheel_error)) {
            wheel_session_ready = true;
        } else {
            trace.Write("初始化轮盘 RmlUi 失败：" + wheel_error);
        }
    }

    // 5) 创建 Dashboard 悬浮窗（SteamVR Dashboard → Add-ons 入口，可交互）
    auto set_mouse_input = [&](vr::VROverlayHandle_t handle) {
        res.overlay->SetOverlayInputMethod(handle, vr::VROverlayInputMethod_Mouse);
        vr::HmdVector2_t mouse_scale = {};
        mouse_scale.v[0] = static_cast<float>(width);
        mouse_scale.v[1] = static_cast<float>(height);
        res.overlay->SetOverlayMouseScale(handle, &mouse_scale);
        res.overlay->SetOverlayFlag(handle, vr::VROverlayFlags_SendVRDiscreteScrollEvents, true);
    };

    const float opacity = static_cast<float>(std::clamp(config.overlay_opacity, 0.1, 1.0));
    const double scale = std::clamp(config.overlay_scale, 0.4, 4.0);
    const double distance = std::clamp(config.overlay_distance, 0.4, 6.0);
    const float width_meters = static_cast<float>(kBaseWidthMeters * scale);

    vr::EVROverlayError overlay_error =
        res.overlay->CreateDashboardOverlay(kDashboardKey, "VRC Panel", &res.dashboard_main, &res.dashboard_thumb);
    if (overlay_error != vr::VROverlayError_None) {
        SetLastError(std::string("创建 SteamVR Dashboard 悬浮窗失败：") +
                     res.overlay->GetOverlayErrorNameFromEnum(overlay_error));
        trace.Write("创建 Dashboard 悬浮窗失败：" + std::string(res.overlay->GetOverlayErrorNameFromEnum(overlay_error)));
        cleanup();
        return VRCP_E_INIT;
    }
    trace.Write("Dashboard 悬浮窗已创建：" + std::string(kDashboardKey));
    set_mouse_input(res.dashboard_main);
    res.overlay->SetOverlayWidthInMeters(res.dashboard_main, width_meters * kDashboardWidthFactor);
    res.overlay->SetOverlayAlpha(res.dashboard_main, opacity);

    // 入口缩略图：native/ui/icon.png（可选，缺失时 SteamVR 显示默认占位）
    const std::string ui_dir = CopyField(config.ui_dir, sizeof(config.ui_dir));
    const std::wstring icon_path = (ui_dir.empty() ? ModuleDirectory() + L"\\ui" : Utf8ToWide(ui_dir)) + L"\\icon.png";
    if (FileExists(icon_path)) {
        const std::string icon_utf8 = WideToUtf8(icon_path);
        res.overlay->SetOverlayFromFile(res.dashboard_thumb, icon_utf8.c_str());
    }

    // 6) HMD 跟随悬浮窗（可选，由 overlay_enabled 控制；只读展示，交互走 Dashboard）
    if (config.overlay_enabled != 0) {
        overlay_error = res.overlay->CreateOverlay(kHmdOverlayKey, "VRC Panel（HMD）", &res.hmd_overlay);
        if (overlay_error != vr::VROverlayError_None) {
            trace.Write("创建 HMD 悬浮窗失败：" + std::string(res.overlay->GetOverlayErrorNameFromEnum(overlay_error)));
            res.hmd_overlay = vr::k_ulOverlayHandleInvalid;
        } else {
            res.overlay->SetOverlayInputMethod(res.hmd_overlay, vr::VROverlayInputMethod_None);
            res.overlay->SetOverlayWidthInMeters(res.hmd_overlay, width_meters);
            res.overlay->SetOverlayAlpha(res.hmd_overlay, opacity);
            vr::HmdMatrix34_t transform = {};
            transform.m[0][0] = 1.0f;
            transform.m[1][1] = 1.0f;
            transform.m[2][2] = 1.0f;
            transform.m[0][3] = static_cast<float>(config.overlay_offset_x);
            transform.m[1][3] = static_cast<float>(config.overlay_offset_y);
            transform.m[2][3] = static_cast<float>(-distance);
            overlay_error = res.overlay->SetOverlayTransformTrackedDeviceRelative(
                res.hmd_overlay, vr::k_unTrackedDeviceIndex_Hmd, &transform);
            if (overlay_error != vr::VROverlayError_None) {
                trace.Write("设置 HMD 悬浮窗变换失败：" + std::string(res.overlay->GetOverlayErrorNameFromEnum(overlay_error)));
            }
            res.overlay->ShowOverlay(res.hmd_overlay);
            trace.Write("HMD 悬浮窗已创建并显示");
        }
    }

    // 6.5) 轮盘悬浮窗（常驻隐藏，按住左 X 时显示在面前；透明背景使用预乘 alpha）
    const bool wheel_input_ready = res.input != nullptr &&
        res.wheel_action_set != vr::k_ulInvalidActionSetHandle &&
        res.wheel_action != vr::k_ulInvalidActionHandle;
    if (wheel_session_ready && wheel_input_ready) {
        D3D11_TEXTURE2D_DESC wheel_desc = texture_desc;
        wheel_desc.Width = static_cast<UINT>(vrcp::kWheelSize);
        wheel_desc.Height = static_cast<UINT>(vrcp::kWheelSize);
        wheel_desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        hr = res.device->CreateTexture2D(&wheel_desc, nullptr, &res.wheel_texture);
        if (FAILED(hr) || res.wheel_texture == nullptr) {
            trace.Write(FormatHex("创建轮盘纹理失败：", static_cast<long>(hr)));
        } else if (FAILED(res.device->CreateRenderTargetView(res.wheel_texture, nullptr, &res.wheel_rtv)) ||
                   res.wheel_rtv == nullptr) {
            trace.Write("创建轮盘渲染目标失败");
        } else {
            overlay_error = res.overlay->CreateOverlay(kWheelOverlayKey, "VRC Panel 轮盘", &res.wheel_overlay);
            if (overlay_error != vr::VROverlayError_None) {
                trace.Write("创建轮盘悬浮窗失败：" + std::string(res.overlay->GetOverlayErrorNameFromEnum(overlay_error)));
                res.wheel_overlay = vr::k_ulOverlayHandleInvalid;
            } else {
                res.overlay->SetOverlayInputMethod(res.wheel_overlay, vr::VROverlayInputMethod_None);
                res.overlay->SetOverlayWidthInMeters(res.wheel_overlay, kWheelWidthMeters);
                res.overlay->SetOverlayFlag(res.wheel_overlay, vr::VROverlayFlags_IsPremultiplied, true);
                res.overlay->HideOverlay(res.wheel_overlay);
                res.wheel_ready = true;
                trace.Write("轮盘悬浮窗已创建（默认绑定左 X → OpenWheel）");
            }
        }
    } else if (config.wheel_enabled != 0) {
        trace.Write("轮盘未启用：轮盘界面或 OpenVR 输入动作未就绪");
    }

    // 7) 首帧渲染并提交纹理
    bool dumped_once = false;
    auto submit_texture = [&]() {
        res.renderer->Clear(res.rtv);
        res.renderer->BeginFrame();
        res.session.context()->Render();
        res.renderer->EndFrame(res.rtv);
        vr::Texture_t texture = {};
        texture.handle = res.texture;
        texture.eType = vr::TextureType_DirectX;
        texture.eColorSpace = vr::ColorSpace_Auto;
        const vr::EVROverlayError dashboard_result = res.overlay->SetOverlayTexture(res.dashboard_main, &texture);
        if (dashboard_result != vr::VROverlayError_None) {
            trace.Write("SetOverlayTexture(Dashboard) 失败：" +
                        std::string(res.overlay->GetOverlayErrorNameFromEnum(dashboard_result)));
        }
        if (res.hmd_overlay != vr::k_ulOverlayHandleInvalid) {
            const vr::EVROverlayError hmd_result = res.overlay->SetOverlayTexture(res.hmd_overlay, &texture);
            if (hmd_result != vr::VROverlayError_None) {
                trace.Write("SetOverlayTexture(HMD) 失败：" +
                            std::string(res.overlay->GetOverlayErrorNameFromEnum(hmd_result)));
            }
        }
        if (dump_frames) {
            const std::wstring dump_path = Utf8ToWide(data_dir) + L"\\overlay-preview.bmp";
            if (DumpTextureBmp(res.device, res.device_context, res.texture, width, height, dump_path) && !dumped_once) {
                dumped_once = true;
                trace.Write("已导出预览：overlay-preview.bmp");
            }
        }
    };
    // 轮盘渲染：透明清屏 + 预乘 alpha（与 RmlUi DX11 混合模式一致）
    auto submit_wheel_texture = [&]() {
        if (!res.wheel_ready || res.session.wheel_context() == nullptr) return;
        res.renderer->SetViewport(vrcp::kWheelSize, vrcp::kWheelSize);
        const float transparent[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        res.device_context->ClearRenderTargetView(res.wheel_rtv, transparent);
        res.renderer->BeginFrame();
        res.session.wheel_context()->Update();
        res.session.wheel_context()->Render();
        res.renderer->EndFrame(res.wheel_rtv);
        res.renderer->SetViewport(width, height);
        vr::Texture_t wheel_texture = {};
        wheel_texture.handle = res.wheel_texture;
        wheel_texture.eType = vr::TextureType_DirectX;
        wheel_texture.eColorSpace = vr::ColorSpace_Auto;
        const vr::EVROverlayError wheel_result = res.overlay->SetOverlayTexture(res.wheel_overlay, &wheel_texture);
        if (wheel_result != vr::VROverlayError_None) {
            trace.Write("SetOverlayTexture(轮盘) 失败：" +
                        std::string(res.overlay->GetOverlayErrorNameFromEnum(wheel_result)));
        }
        if (dump_frames) {
            const std::wstring wheel_dump = Utf8ToWide(data_dir) + L"\\overlay-wheel-preview.bmp";
            DumpTextureBmp(res.device, res.device_context, res.wheel_texture, vrcp::kWheelSize, vrcp::kWheelSize, wheel_dump);
        }
    };

    res.session.Sync();
    res.session.context()->Update();
    submit_texture();

    if (res.wheel_ready && dump_frames) {
        // 预览导出右扇区激活 + 光标在右侧的状态，便于核对高亮、光标与文字居中
        res.session.SetWheelSector(0);
        res.session.SetWheelCursor(1.0f, 0.0f);
        submit_wheel_texture();
        res.session.SetWheelSector(-1);
        res.session.SetWheelCursor(0.0f, 0.0f);
        trace.Write("已导出轮盘预览：overlay-wheel-preview.bmp");
    }

    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        shared.hwnd = res.hwnd;
    }
    // 不自动抢占 SteamVR Dashboard；入口常驻 Dashboard → Add-ons → VRC Panel
    trace.Write("OpenVR 悬浮窗初始化完成（" + std::to_string(width) + "x" + std::to_string(height) +
                "）；入口：SteamVR Dashboard → Add-ons → VRC Panel");
    SignalInit(VRCP_OK);

    // 轮盘输入：按住左 X 在面前展开；左手柄相对按下点的位移映射扇区；松开执行，死区取消
    auto process_wheel_input = [&]() {
        if (!res.wheel_ready || res.input == nullptr) return;
        vr::VRActiveActionSet_t active_set = {};
        active_set.ulActionSet = res.wheel_action_set;
        active_set.ulRestrictedToDevice = vr::k_ulInvalidInputValueHandle;
        active_set.ulSecondaryActionSet = vr::k_ulInvalidActionSetHandle;
        res.input->UpdateActionState(&active_set, sizeof(active_set), 1);
        vr::InputDigitalActionData_t action_data = {};
        const vr::EVRInputError action_error =
            res.input->GetDigitalActionData(res.wheel_action, &action_data, sizeof(action_data), vr::k_ulInvalidInputValueHandle);
        const bool held = action_error == vr::VRInputError_None && action_data.bActive && action_data.bState;
        if (action_data.bActive != res.wheel_last_active || action_data.bState != res.wheel_last_state) {
            res.wheel_last_active = action_data.bActive;
            res.wheel_last_state = action_data.bState;
            trace.Write("轮盘按键状态：active=" + std::to_string(action_data.bActive ? 1 : 0) +
                        " state=" + std::to_string(action_data.bState ? 1 : 0));
        }
        vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
        auto sample_poses = [&]() {
            if (res.system != nullptr) {
                res.system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses, vr::k_unMaxTrackedDeviceCount);
            }
        };
        auto read_pose = [&](int index, Vec3f& position, Vec3f& right, Vec3f& up, Vec3f& forward) -> bool {
            if (index < 0 || index >= static_cast<int>(vr::k_unMaxTrackedDeviceCount)) return false;
            const vr::TrackedDevicePose_t& pose = poses[index];
            if (!pose.bPoseIsValid) return false;
            position = PosePosition(pose.mDeviceToAbsoluteTracking);
            right = PoseAxis(pose.mDeviceToAbsoluteTracking, 0);
            up = PoseAxis(pose.mDeviceToAbsoluteTracking, 1);
            const Vec3f back = PoseAxis(pose.mDeviceToAbsoluteTracking, 2);
            forward = {-back.x, -back.y, -back.z};
            return true;
        };
        auto left_controller_index = [&]() -> int {
            if (res.system == nullptr) return -1;
            return static_cast<int>(res.system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand));
        };
        // 轮盘位置/朝向跟随当前 HMD 视线：地平线锁定公告板（低头/抬头都在视野里，但不随歪头 Roll 倾斜）
        auto apply_wheel_transform = [&]() {
            const vr::TrackedDevicePose_t& hmd = poses[vr::k_unTrackedDeviceIndex_Hmd];
            if (!hmd.bPoseIsValid) return;
            Vec3f right, up, forward;
            HorizonLockedBasis(hmd.mDeviceToAbsoluteTracking, right, up, forward);
            const Vec3f head = PosePosition(hmd.mDeviceToAbsoluteTracking);
            vr::HmdMatrix34_t transform = {};
            transform.m[0][0] = right.x;
            transform.m[1][0] = right.y;
            transform.m[2][0] = right.z;
            transform.m[0][1] = up.x;
            transform.m[1][1] = up.y;
            transform.m[2][1] = up.z;
            transform.m[0][2] = -forward.x;
            transform.m[1][2] = -forward.y;
            transform.m[2][2] = -forward.z;
            transform.m[0][3] = head.x + forward.x * kWheelForwardMeters + up.x * kWheelUpOffsetMeters;
            transform.m[1][3] = head.y + forward.y * kWheelForwardMeters + up.y * kWheelUpOffsetMeters;
            transform.m[2][3] = head.z + forward.z * kWheelForwardMeters + up.z * kWheelUpOffsetMeters;
            res.overlay->SetOverlayTransformAbsolute(res.wheel_overlay, vr::TrackingUniverseStanding, &transform);
        };

        if (held && !res.wheel_held_prev) {
            sample_poses();
            Vec3f hmd_pos, hmd_right, hmd_up, hmd_forward;
            Vec3f ctrl_pos, ctrl_right, ctrl_up, ctrl_forward;
            const bool hmd_ok = read_pose(static_cast<int>(vr::k_unTrackedDeviceIndex_Hmd), hmd_pos, hmd_right, hmd_up, hmd_forward);
            const bool ctrl_ok = read_pose(left_controller_index(), ctrl_pos, ctrl_right, ctrl_up, ctrl_forward);
            if (hmd_ok && ctrl_ok) {
                Vec3f basis_right, basis_up, basis_forward;
                YawOnlyBasis(poses[vr::k_unTrackedDeviceIndex_Hmd].mDeviceToAbsoluteTracking, basis_right, basis_up, basis_forward);
                res.wheel_ctrl_origin = ctrl_pos;
                res.wheel_axis_right = basis_right;
                res.wheel_axis_up = basis_up;
                res.wheel_ctrl_press_aim_x = Dot(ctrl_forward, basis_right);
                res.wheel_ctrl_press_aim_y = Dot(ctrl_forward, basis_up);
                apply_wheel_transform();
                res.wheel_sector = -1;
                res.session.SetWheelSector(-1);
                res.session.SetWheelCursor(0.0f, 0.0f);
                submit_wheel_texture();
                res.overlay->ShowOverlay(res.wheel_overlay);
                res.wheel_visible = true;
                trace.Write("轮盘展开");
            } else {
                trace.Write("轮盘未展开：手柄或头显姿态无效");
            }
        } else if (held && res.wheel_visible) {
            sample_poses();
            Vec3f ctrl_pos, ctrl_right, ctrl_up, ctrl_forward;
            int sector = -1;
            float dx = 0.0f;
            float dy = 0.0f;
            if (read_pose(left_controller_index(), ctrl_pos, ctrl_right, ctrl_up, ctrl_forward)) {
                const Vec3f delta = {ctrl_pos.x - res.wheel_ctrl_origin.x, ctrl_pos.y - res.wheel_ctrl_origin.y,
                                     ctrl_pos.z - res.wheel_ctrl_origin.z};
                dx = Dot(delta, res.wheel_axis_right);
                dy = Dot(delta, res.wheel_axis_up);
                float distance = std::sqrt(dx * dx + dy * dy);
                if (distance > kWheelMaxRadiusMeters) {
                    // 超过边界后不再增加差值：把原点（死区中心）向手柄方向拖动，保持指针贴在边界，
                    // 这样往回移动 0.15m 即可回到死区。
                    const float scale = kWheelMaxRadiusMeters / distance;
                    dx *= scale;
                    dy *= scale;
                    res.wheel_ctrl_origin.x = ctrl_pos.x - delta.x * scale;
                    res.wheel_ctrl_origin.y = ctrl_pos.y - delta.y * scale;
                    res.wheel_ctrl_origin.z = ctrl_pos.z - delta.z * scale;
                    distance = kWheelMaxRadiusMeters;
                }
                // 手柄旋转（指向变化）也叠加到光标：取相对按下时朝向在轮盘平面上的变化量
                dx += (Dot(ctrl_forward, res.wheel_axis_right) - res.wheel_ctrl_press_aim_x) * kWheelAimGainMeters;
                dy += (Dot(ctrl_forward, res.wheel_axis_up) - res.wheel_ctrl_press_aim_y) * kWheelAimGainMeters;
                distance = std::sqrt(dx * dx + dy * dy);
                if (distance > kWheelMaxRadiusMeters) {
                    const float clamp_scale = kWheelMaxRadiusMeters / distance;
                    dx *= clamp_scale;
                    dy *= clamp_scale;
                    distance = kWheelMaxRadiusMeters;
                }
                if (distance >= kWheelDeadzoneMeters) {
                    const double degrees = std::atan2(static_cast<double>(dy), static_cast<double>(dx)) * 180.0 / 3.14159265358979323846;
                    int index = static_cast<int>(std::lround(degrees / 45.0));
                    index = ((index % vrcp::kWheelSectorCount) + vrcp::kWheelSectorCount) % vrcp::kWheelSectorCount;
                    sector = index;
                }
            }
            bool changed = false;
            if (sector != res.wheel_sector) {
                res.wheel_sector = sector;
                changed |= res.session.SetWheelSector(sector);
            }
            changed |= res.session.SetWheelCursor(dx / kWheelMaxRadiusMeters, dy / kWheelMaxRadiusMeters);
            if (changed) submit_wheel_texture();
        } else if (!held && res.wheel_held_prev && res.wheel_visible) {
            res.overlay->HideOverlay(res.wheel_overlay);
            res.wheel_visible = false;
            const int sector = res.wheel_sector;
            res.wheel_sector = -1;
            if (sector >= 0 && sector < vrcp::kWheelSectorCount) {
                const char* label = vrcp::WheelSectorLabel(sector);
                const char* action = vrcp::WheelSectorAction(sector);
                const char* arg = vrcp::WheelSectorArg(sector);
                trace.Write("轮盘选择：" + std::string(label != nullptr ? label : "") + " → " +
                            std::string(action != nullptr ? action : ""));
                if (action != nullptr) vrcp::DispatchPanelAction(action, arg != nullptr ? arg : "");
            } else {
                trace.Write("轮盘取消（死区）");
            }
        }
        res.wheel_held_prev = held;
    };

    // 8) 事件与渲染循环：仅在数据/交互变化或 RmlUi 需要动画更新时重绘
    bool dirty = true;
    double next_scheduled_render = 0.0;
    ULONGLONG last_hmd_check = GetTickCount64();
    while (res.window_state.running) {
        MSG msg = {};
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (!res.window_state.running) break;

        if (res.session.Sync()) dirty = true;
        if (ProcessOverlayEvents(res.overlay, res.dashboard_main, res.session.context(), width, height, trace)) dirty = true;
        if (res.hmd_overlay != vr::k_ulOverlayHandleInvalid &&
            ProcessOverlayEvents(res.overlay, res.hmd_overlay, res.session.context(), width, height, trace)) {
            dirty = true;
        }
        process_wheel_input();

        vr::VREvent_t system_event = {};
        while (res.system != nullptr && res.system->PollNextEvent(&system_event, sizeof(system_event))) {
            if (system_event.eventType == vr::VREvent_Quit) {
                trace.Write("收到 SteamVR 退出事件");
                res.window_state.running = false;
            }
        }
        if (!res.window_state.running) break;

        const ULONGLONG now_tick = GetTickCount64();
        if (now_tick - last_hmd_check >= 1000) {
            last_hmd_check = now_tick;
            if (!res.lib.is_hmd_present()) {
                trace.Write("SteamVR 头显已断开");
                res.window_state.running = false;
                break;
            }
        }

        const double now = res.system_interface.GetElapsedTime();
        if (dirty || now >= next_scheduled_render) {
            res.session.context()->Update();
            submit_texture();
            dirty = false;
            const double delay = res.session.context()->GetNextUpdateDelay();
            next_scheduled_render = std::isfinite(delay) ? now + std::max(delay, 0.008) : 1e30;
        }
        Sleep(8);
    }

    trace.Write("OpenVR 悬浮窗退出");
    cleanup();
    return VRCP_OK;
}

}  // namespace

namespace vrcp {

int32_t RunUiOverlay(const vrcp_config& config) {
    return RunOverlayInternal(config);
}

}  // namespace vrcp
