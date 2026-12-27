// OpenVR 悬浮窗：Dashboard 入口、HMD 跟随面板、粘滞子轮盘与通用插件 surface。
// 只保留 OpenVR 后端；桌面调试由 ovr-mock-plugin 提供的 mock openvr_api.dll 承担。
#include "vrcp_internal.h"
#include "vrcp_panel.h"

#include <windows.h>
#include <d3d11.h>

#include "RmlUi_Renderer_DX11.h"
#include <RmlUi/Core.h>
#include <openvr.h>

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <iterator>
#include <map>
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
constexpr float kDashboardWidthFactor = 2.0f;
constexpr float kSurfaceBaseWidthMeters = 1.05f;

// 径向轮盘：按住左 X 在面前展开，左手柄相对按下点位移选择扇区；群组松手进入粘滞子轮盘。
constexpr const char* kWheelOverlayKey = "moe.lolosia.vrcpanel.wheel";
constexpr float kWheelWidthMeters = 0.54f;
constexpr float kWheelForwardMeters = 0.62f;
constexpr float kWheelUpOffsetMeters = -0.02f;
constexpr float kWheelMaxRadiusMeters = 0.15f;
constexpr float kWheelCursorHalfPx = 12.0f;
// 层间边界坡：同一层内光标位置与手部位移成严格线性比例（cursor = center + k * hand_delta），
// 只在主菜单层与子菜单层之间的环带压低增益。层内增益 g 由边界坡倍率决定：总行程固定，
// 倍率越大跨层需要的手部位移越多。主菜单层从圆心开始线性，不设手部死区，选区由光标半径决定。
constexpr float kWheelInnerLayerEdgePx = 215.0f;
constexpr float kWheelOuterLayerStartPx = 255.0f;
constexpr float kWheelCursorOuterMaxPx = 336.0f;
constexpr float kWheelOuterBarrierPx = kWheelOuterLayerStartPx - kWheelInnerLayerEdgePx;
constexpr float kWheelBoundaryStrengthMin = 1.0f;
constexpr float kWheelBoundaryStrengthMax = 20.0f;
constexpr float kWheelBoundaryStrengthDefault = 8.0f;
constexpr float kWheelCursorSmoothTau = 0.015f;
constexpr float kWheelCursorInnerVisibleMaxPx = kWheelInnerLayerEdgePx;

struct WheelFieldMetrics {
    float factor = kWheelBoundaryStrengthDefault; // 边界坡倍率 = 层内增益 / 边界增益
    float layer_gain = 0.0f;                      // 层内增益 px / 归一化行程
    float inner_end_norm = 0.0f;                  // 主菜单层外缘
    float crest_norm = 0.0f;                      // 边界坡顶（进入子菜单阈值）

    float radius_at(float norm) const {
        if (norm <= 0.0f) return 0.0f;
        if (norm <= inner_end_norm) return norm * layer_gain;
        const float barrier_gain = layer_gain / factor;
        if (norm <= crest_norm) {
            return kWheelInnerLayerEdgePx + (norm - inner_end_norm) * barrier_gain;
        }
        return kWheelOuterLayerStartPx + (norm - crest_norm) * layer_gain;
    }
};

WheelFieldMetrics MakeWheelFieldMetrics(float strength) {
    const float factor = std::clamp(strength, kWheelBoundaryStrengthMin, kWheelBoundaryStrengthMax);
    const float layer_visual_px = kWheelInnerLayerEdgePx + (kWheelCursorOuterMaxPx - kWheelOuterLayerStartPx);
    // 归一化行程上限为 1.0（0.15m），全部用于主菜单层 / 边界坡 / 子菜单层。
    WheelFieldMetrics metrics;
    metrics.factor = factor;
    metrics.layer_gain = layer_visual_px + kWheelOuterBarrierPx * factor;
    metrics.inner_end_norm = kWheelInnerLayerEdgePx / metrics.layer_gain;
    metrics.crest_norm = (kWheelInnerLayerEdgePx + kWheelOuterBarrierPx * factor) / metrics.layer_gain;
    return metrics;
}
// 选区死区按光标显示半径判定：光标必须越过中心空白区、到达主按钮环才触发菜单项，避免光标还在中心就误触。
constexpr float kWheelSelectEnterRadiusPx = 165.0f;
constexpr float kWheelSelectExitRadiusPx = 120.0f;
constexpr const wchar_t* kWheelActionsDirName = L"openvr";
constexpr const wchar_t* kWheelManifestName = L"vrcp_actions.json";
constexpr const wchar_t* kWheelBindingsName = L"vrcp_bindings_oculus_touch.json";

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
    },
    {
      "name": "/actions/vrcp/in/OpenWheelTouch",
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
      "/actions/vrcp/in/OpenWheel": "按住打开轮盘",
      "/actions/vrcp/in/OpenWheelTouch": "轮盘按钮触摸状态"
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
        },
        {
          "path": "/user/hand/left/input/x/touch",
          "mode": "button",
          "inputs": {
            "click": {
              "output": "/actions/vrcp/in/OpenWheelTouch"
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

void HorizonLockedBasis(const vr::HmdMatrix34_t& hmd, Vec3f& right, Vec3f& up, Vec3f& forward) {
    const Vec3f back = PoseAxis(hmd, 2);
    forward = Normalize({-back.x, -back.y, -back.z});
    const Vec3f world_up = {0.0f, 1.0f, 0.0f};
    const Vec3f flat_right = Cross(forward, world_up);
    const float right_length = std::sqrt(flat_right.x * flat_right.x + flat_right.z * flat_right.z);
    if (right_length > 1e-4f) {
        right = {flat_right.x / right_length, 0.0f, flat_right.z / right_length};
    } else {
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
    if (!configured.empty()) {
        candidates.push_back(vrcp::Utf8ToWide(configured));
        // 明确指定了 DLL（例如 mock 运行时）时不再回退 SteamVR，避免配错路径悄悄切到真实运行时
        return candidates;
    }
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
            error = configured.empty()
                ? "未找到 openvr_api.dll（请安装 SteamVR，或在设置中指定路径）"
                : "加载 openvr_api.dll 失败：" + configured;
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

    // 相对路径（例如图标 icons/xxx.tga）统一解析到界面资源目录，绝对路径原样透传。
    void SetResourceRoot(const std::string& root) { resource_root_ = root; }

    void JoinPath(Rml::String& translated_path, const Rml::String& document_path, const Rml::String& path) override {
        (void)document_path;
        if (path.empty()) {
            translated_path.clear();
            return;
        }
        const bool absolute = path[0] == '/' || path[0] == '\\' ||
            (path.size() >= 2 && path[1] == ':');
        if (absolute) {
            translated_path = path;
            return;
        }
        translated_path = resource_root_ + "/" + path;
    }

private:
    double frequency_ = 1.0;
    double start_ = 0.0;
    std::string resource_root_;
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
    RegisterClassExW(&wc);
    return CreateWindowExW(0, kHostWindowClass, L"VRC Panel Overlay Host", 0, 0, 0, 0, 0, nullptr, nullptr, instance, nullptr);
}

std::string FormatHex(const char* what, long value) {
    char buffer[128] = {};
    snprintf(buffer, sizeof(buffer), "%s 0x%08lX", what, value);
    return std::string(buffer);
}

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
                if ((event.data.mouse.button & vr::VRMouseButton_Left) != 0) button = 0;
                else if ((event.data.mouse.button & vr::VRMouseButton_Right) != 0) button = 1;
                else if ((event.data.mouse.button & vr::VRMouseButton_Middle) != 0) button = 2;
                if (button >= 0) {
                    if (event.eventType == vr::VREvent_MouseButtonDown) context->ProcessMouseButtonDown(button, 0);
                    else context->ProcessMouseButtonUp(button, 0);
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

constexpr int32_t kWebViewMirrorFps = 12;
constexpr int32_t kWebViewMirrorBufferTooSmall = -8;
constexpr int32_t kWebViewMirrorUnchanged = -9;
constexpr int kWebViewPointerMove = 0;
constexpr int kWebViewPointerDown = 1;
constexpr int kWebViewPointerUp = 2;
constexpr int kWebViewPointerWheel = 3;
constexpr int kWebViewPointerLeave = 4;
constexpr int kWebViewButtonLeft = 1;
constexpr int kWebViewButtonRight = 2;
constexpr int kWebViewButtonMiddle = 4;

/**
 * 动态解析同进程 keel_webview.dll 的镜像取帧与指针注入导出。
 *
 * 不硬链接上游 DLL：WebView 插件未加载时面板正常回退 RmlUi；解析成功后持有模块引用，
 * 避免 WebView 插件停用卸载 DLL 后留下悬空函数指针。
 */
class WebViewMirrorApi {
public:
    using SetEnabledFn = int32_t (*)(int32_t, int32_t);
    using CopyFrameFn = int32_t (*)(uint64_t, uint8_t*, int32_t, int32_t*, int32_t*, uint64_t*);
    using InputPointerFn = int32_t (*)(int32_t, float, float, int32_t, int32_t);

    bool EnsureResolved() {
        if (set_enabled_ != nullptr && copy_frame_ != nullptr && input_pointer_ != nullptr) return true;
        HMODULE loaded = GetModuleHandleW(L"keel_webview.dll");
        if (loaded == nullptr) return false;
        auto set_enabled = reinterpret_cast<SetEnabledFn>(GetProcAddress(loaded, "keel_webview_mirror_set_enabled"));
        auto copy_frame = reinterpret_cast<CopyFrameFn>(GetProcAddress(loaded, "keel_webview_mirror_copy_frame"));
        auto input_pointer = reinterpret_cast<InputPointerFn>(GetProcAddress(loaded, "keel_webview_input_pointer"));
        if (set_enabled == nullptr || copy_frame == nullptr || input_pointer == nullptr) return false;
        HMODULE pinned = nullptr;
        if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS, reinterpret_cast<LPCWSTR>(set_enabled), &pinned) ||
            pinned == nullptr) {
            return false;
        }
        module_ = pinned;
        set_enabled_ = set_enabled;
        copy_frame_ = copy_frame;
        input_pointer_ = input_pointer;
        return true;
    }

    /** 请求上游按帧率持续截屏；WebView 尚未运行、重启或长时间无新帧时重试。 */
    void RequestEnabled(bool receiving_frames) {
        if (!EnsureResolved()) return;
        const ULONGLONG now = GetTickCount64();
        const bool stale = enabled_sent_ && !receiving_frames && now - last_request_ >= 2000;
        if (!enabled_sent_ || stale) {
            set_enabled_(1, kWebViewMirrorFps);
            enabled_sent_ = true;
            last_request_ = now;
        }
    }

    int32_t CopyFrame(uint64_t known_seq,
                      uint8_t* dst,
                      int32_t capacity,
                      int32_t& width,
                      int32_t& height,
                      uint64_t& seq) const {
        if (copy_frame_ == nullptr) return -2;
        return copy_frame_(known_seq, dst, capacity, &width, &height, &seq);
    }

    bool InputPointer(int32_t action, float x, float y, int32_t button, int32_t wheel_delta) const {
        if (input_pointer_ == nullptr) return false;
        return input_pointer_(action, x, y, button, wheel_delta) == 0;
    }

    void Shutdown() {
        if (set_enabled_ != nullptr && enabled_sent_) set_enabled_(0, kWebViewMirrorFps);
        enabled_sent_ = false;
        if (module_ != nullptr) {
            FreeLibrary(module_);
            module_ = nullptr;
        }
        set_enabled_ = nullptr;
        copy_frame_ = nullptr;
        input_pointer_ = nullptr;
    }

private:
    HMODULE module_ = nullptr;
    SetEnabledFn set_enabled_ = nullptr;
    CopyFrameFn copy_frame_ = nullptr;
    InputPointerFn input_pointer_ = nullptr;
    bool enabled_sent_ = false;
    ULONGLONG last_request_ = 0;
};

// WebView 镜像模式下的 Dashboard / HMD 输入：经 CDP 注入页面，不依赖桌面窗口焦点。
bool ProcessWebViewEvents(vr::IVROverlay* overlay,
                          vr::VROverlayHandle_t handle,
                          int width,
                          int height,
                          WebViewMirrorApi& mirror,
                          float& last_x,
                          float& last_y,
                          OverlayTrace& trace) {
    if (overlay == nullptr) return false;
    bool handled = false;
    auto update_cursor = [&](const vr::VREvent_t& event) {
        const int x = std::clamp(static_cast<int>(event.data.mouse.x), 0, std::max(width - 1, 0));
        const int y = height - 1 - std::clamp(static_cast<int>(event.data.mouse.y), 0, std::max(height - 1, 0));
        last_x = width > 1 ? static_cast<float>(x) / static_cast<float>(width - 1) : 0.0f;
        last_y = height > 1 ? static_cast<float>(y) / static_cast<float>(height - 1) : 0.0f;
    };
    vr::VREvent_t event = {};
    while (overlay->PollNextOverlayEvent(handle, &event, sizeof(event))) {
        switch (event.eventType) {
            case vr::VREvent_MouseMove: {
                update_cursor(event);
                mirror.InputPointer(kWebViewPointerMove, last_x, last_y, 0, 0);
                handled = true;
                break;
            }
            case vr::VREvent_MouseButtonDown:
            case vr::VREvent_MouseButtonUp: {
                update_cursor(event);
                int32_t button = 0;
                if ((event.data.mouse.button & vr::VRMouseButton_Left) != 0) button = kWebViewButtonLeft;
                else if ((event.data.mouse.button & vr::VRMouseButton_Right) != 0) button = kWebViewButtonRight;
                else if ((event.data.mouse.button & vr::VRMouseButton_Middle) != 0) button = kWebViewButtonMiddle;
                if (button != 0) {
                    mirror.InputPointer(event.eventType == vr::VREvent_MouseButtonDown ? kWebViewPointerDown : kWebViewPointerUp,
                                        last_x, last_y, button, 0);
                }
                handled = true;
                break;
            }
            case vr::VREvent_MouseLeave: {
                mirror.InputPointer(kWebViewPointerLeave, last_x, last_y, 0, 0);
                handled = true;
                break;
            }
            case vr::VREvent_ScrollDiscrete:
            case vr::VREvent_ScrollSmooth: {
                const int32_t wheel_delta = static_cast<int32_t>(std::lround(-event.data.scroll.ydelta * 100.0f));
                mirror.InputPointer(kWebViewPointerWheel, last_x, last_y, 0, wheel_delta);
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

std::string InlineSurfaceStyles(const std::string& rml, const std::string& rcss) {
    if (rcss.empty()) return rml;
    std::string doc = rml;
    const std::string style = "<style>\n" + rcss + "\n</style>";
    const std::string placeholder = "<!--STYLE-->";
    const size_t pos = doc.find(placeholder);
    if (pos != std::string::npos) {
        doc.replace(pos, placeholder.size(), style);
        return doc;
    }
    const size_t head = doc.find("<head>");
    if (head != std::string::npos) doc.insert(head + 6, style);
    return doc;
}

struct SurfaceRowRuntime {
    Rml::String key;
    Rml::String title;
    Rml::String meta;
    Rml::String value;
    Rml::String state;
    Rml::String action;
    Rml::String arg;
};

struct SurfaceRuntime {
    std::string key;
    std::string title;
    int width = 640;
    int height = 360;
    bool visible = true;
    bool interactive = false;
    bool click_through = false;
    int input_mode = VRCP_SURFACE_INPUT_NONE;
    double offset_x = 0.0;
    double offset_y = -0.29;
    double distance = 1.35;
    double scale = 1.0;
    double opacity = 0.85;
    std::string rml;
    std::string rcss;
    uint64_t applied_meta_revision = 0;
    uint64_t applied_model_revision = 0;

    Rml::Context* context = nullptr;
    Rml::ElementDocument* document = nullptr;
    Rml::DataModelHandle handle;
    Rml::String title_text;
    Rml::String subtitle;
    Rml::String status;
    Rml::String source;
    Rml::String target;
    Rml::String original;
    Rml::String translated;
    Rml::String previous;
    Rml::String note;
    Rml::String error;
    bool has_error = false;
    bool has_content = false;
    bool has_previous = false;
    bool rows_empty = true;
    std::vector<SurfaceRowRuntime> rows;

    int tex_width = 0;
    int tex_height = 0;
    ID3D11Texture2D* texture = nullptr;
    ID3D11RenderTargetView* rtv = nullptr;
    vr::VROverlayHandle_t overlay = vr::k_ulOverlayHandleInvalid;
    bool needs_render = true;
    double next_scheduled_render = 0.0;
};

struct SurfaceSnapshot {
    std::string key;
    std::string title;
    int width = 640;
    int height = 360;
    bool visible = true;
    bool interactive = false;
    bool click_through = false;
    int input_mode = VRCP_SURFACE_INPUT_NONE;
    double offset_x = 0.0;
    double offset_y = -0.29;
    double distance = 1.35;
    double scale = 1.0;
    double opacity = 0.85;
    std::string rml;
    std::string rcss;
    uint64_t meta_revision = 0;
    uint64_t model_revision = 0;
    vrcp::SurfaceModel model;
};

struct OverlayResources {
    HWND hwnd = nullptr;
    OverlayWindowState window_state;
    OpenVrLibrary lib;
    bool vr_started = false;
    vr::IVROverlay* overlay = nullptr;
    vr::IVRSystem* system = nullptr;
    vr::IVRInput* input = nullptr;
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

    vr::VRActionSetHandle_t wheel_action_set = vr::k_ulInvalidActionSetHandle;
    vr::VRActionHandle_t wheel_action = vr::k_ulInvalidActionHandle;
    vr::VRActionHandle_t wheel_touch_action = vr::k_ulInvalidActionHandle;
    vr::VROverlayHandle_t wheel_overlay = vr::k_ulOverlayHandleInvalid;
    ID3D11Texture2D* wheel_texture = nullptr;
    ID3D11RenderTargetView* wheel_rtv = nullptr;
    bool wheel_ready = false;
    bool wheel_visible = false;

    // 轮盘状态机：Idle / RootHold 主轮盘按住 / SubActive 粘滞子轮盘
    int wheel_mode = 0;
    int wheel_root_slot = -1;
    int wheel_outer_slot = -1;
    int wheel_submenu_parent = -1;
    bool wheel_submenu_latched = false;
    bool wheel_sticky = false;
    bool wheel_outer_engaged = false;
    std::string wheel_sticky_id;
    bool wheel_touch_seen = false;
    bool wheel_touch_prev = false;
    bool wheel_action_prev = false;
    Vec3f wheel_ctrl_origin = {};
    Vec3f wheel_axis_right = {};
    Vec3f wheel_axis_up = {};
    float wheel_cursor_center_x = vrcp::kWheelCenterPx;
    float wheel_cursor_center_y = vrcp::kWheelCenterPx;
    bool wheel_last_state = false;

    std::map<std::string, std::unique_ptr<SurfaceRuntime>> surfaces;
    std::unique_ptr<RenderInterface_DX11> shared_renderer_owner;

    // Dashboard / HMD 的 WebView 镜像画面（RmlUi 面板作为回退）
    WebViewMirrorApi webview_mirror;
    ID3D11Texture2D* webview_texture = nullptr;
    int webview_tex_width = 0;
    int webview_tex_height = 0;
    std::vector<uint8_t> webview_frame;
    uint64_t webview_seq = 0;
    ULONGLONG webview_last_frame_tick = 0;
    bool webview_active = false;
    float webview_cursor_x = 0.5f;
    float webview_cursor_y = 0.5f;
};

SurfaceSnapshot MakeSurfaceSnapshot(const vrcp::SurfaceEntry& entry) {
    SurfaceSnapshot snap;
    snap.key = entry.key;
    snap.title = entry.title;
    snap.width = entry.width;
    snap.height = entry.height;
    snap.visible = entry.visible;
    snap.interactive = entry.interactive;
    snap.click_through = entry.click_through;
    snap.input_mode = entry.input_mode;
    snap.offset_x = entry.offset_x;
    snap.offset_y = entry.offset_y;
    snap.distance = entry.distance;
    snap.scale = entry.scale;
    snap.opacity = entry.opacity;
    snap.rml = entry.rml;
    snap.rcss = entry.rcss;
    snap.meta_revision = entry.meta_revision;
    snap.model_revision = entry.model.revision;
    snap.model = entry.model;
    return snap;
}

void EmitSurfaceEvent(const std::string& key,
                      const char* type,
                      const std::string& action,
                      const std::string& arg,
                      float x,
                      float y,
                      int32_t state) {
    vrcp_surface_event_callback callback = nullptr;
    void* user = nullptr;
    {
        vrcp::EngineShared& shared = vrcp::Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        callback = shared.surface_event_callback;
        user = shared.surface_event_user;
    }
    if (callback != nullptr) {
        callback(user, key.c_str(), type, action.c_str(), arg.c_str(), x, y, state);
    }
}

bool ParseBoolText(const std::string& text) {
    return text == "1" || text == "true" || text == "True" || text == "TRUE" || text == "yes";
}

bool ApplySurfaceModelValues(SurfaceRuntime& rt, const vrcp::SurfaceModel& model, bool mark_dirty) {
    bool changed = false;
    auto dirty = [&](const char* name) {
        if (mark_dirty) rt.handle.DirtyVariable(name);
    };
    auto scalar_text = [&](const char* name) -> const std::string* {
        auto it = model.scalars.find(name);
        return it == model.scalars.end() ? nullptr : &it->second.text;
    };
    auto assign_string = [&](const char* variable, Rml::String& field) {
        const std::string* value = scalar_text(variable);
        const Rml::String next = value != nullptr ? Rml::String(value->c_str()) : Rml::String();
        if (field != next) {
            field = next;
            dirty(variable);
            changed = true;
        }
    };
    assign_string("title", rt.title_text);
    assign_string("subtitle", rt.subtitle);
    assign_string("status", rt.status);
    assign_string("source", rt.source);
    assign_string("target", rt.target);
    assign_string("original", rt.original);
    assign_string("translated", rt.translated);
    assign_string("previous", rt.previous);
    assign_string("note", rt.note);
    assign_string("error", rt.error);

    auto assign_bool = [&](const char* variable, bool& field, bool fallback) {
        const std::string* explicit_value = scalar_text(variable);
        const bool next = explicit_value != nullptr ? ParseBoolText(*explicit_value) : fallback;
        if (field != next) {
            field = next;
            dirty(variable);
            changed = true;
        }
    };
    assign_bool("hasError", rt.has_error, !rt.error.empty());
    assign_bool("hasContent", rt.has_content, !rt.original.empty() || !rt.translated.empty());
    assign_bool("hasPrevious", rt.has_previous, !rt.previous.empty());

    std::vector<SurfaceRowRuntime> next_rows;
    next_rows.reserve(model.rows.size());
    for (const vrcp::SurfaceRowModel& source : model.rows) {
        SurfaceRowRuntime row;
        row.key = source.key.c_str();
        row.title = source.title.c_str();
        row.meta = source.meta.c_str();
        row.value = source.value.c_str();
        row.state = source.state.c_str();
        row.action = source.action.c_str();
        row.arg = source.arg.c_str();
        next_rows.push_back(std::move(row));
    }
    bool rows_changed = next_rows.size() != rt.rows.size();
    if (!rows_changed) {
        for (size_t i = 0; i < next_rows.size(); ++i) {
            const SurfaceRowRuntime& a = next_rows[i];
            const SurfaceRowRuntime& b = rt.rows[i];
            if (a.key != b.key || a.title != b.title || a.meta != b.meta || a.value != b.value ||
                a.state != b.state || a.action != b.action || a.arg != b.arg) {
                rows_changed = true;
                break;
            }
        }
    }
    if (rows_changed) {
        rt.rows = std::move(next_rows);
        dirty("rows");
        changed = true;
    }
    const bool rows_empty = rt.rows.empty();
    if (rt.rows_empty != rows_empty) {
        rt.rows_empty = rows_empty;
        dirty("rowsEmpty");
        changed = true;
    }
    return changed;
}

bool CreateSurfaceContext(RenderInterface_DX11* renderer,
                          ID3D11Device* device,
                          ID3D11DeviceContext* device_context,
                          OverlayResources& res,
                          SurfaceRuntime& rt,
                          const SurfaceSnapshot& snap,
                          OverlayTrace& trace) {
    (void)renderer;
    (void)device;
    (void)device_context;
    const std::string context_name = "surface:" + rt.key;
    Rml::Context* context = Rml::CreateContext(context_name, Rml::Vector2i(rt.width, rt.height));
    if (context == nullptr) {
        trace.Write("创建 surface 上下文失败：" + rt.key);
        return false;
    }
    Rml::DataModelConstructor constructor = context->CreateDataModel("surface");
    if (!constructor) {
        Rml::RemoveContext(context_name);
        trace.Write("创建 surface 数据模型失败：" + rt.key);
        return false;
    }
    auto row_handle = constructor.RegisterStruct<SurfaceRowRuntime>();
    if (!row_handle) {
        Rml::RemoveContext(context_name);
        return false;
    }
    row_handle.RegisterMember("key", &SurfaceRowRuntime::key);
    row_handle.RegisterMember("title", &SurfaceRowRuntime::title);
    row_handle.RegisterMember("meta", &SurfaceRowRuntime::meta);
    row_handle.RegisterMember("value", &SurfaceRowRuntime::value);
    row_handle.RegisterMember("state", &SurfaceRowRuntime::state);
    row_handle.RegisterMember("action", &SurfaceRowRuntime::action);
    row_handle.RegisterMember("arg", &SurfaceRowRuntime::arg);

    const bool bound =
        constructor.RegisterArray<std::vector<SurfaceRowRuntime>>() &&
        constructor.Bind("title", &rt.title_text) &&
        constructor.Bind("subtitle", &rt.subtitle) &&
        constructor.Bind("status", &rt.status) &&
        constructor.Bind("source", &rt.source) &&
        constructor.Bind("target", &rt.target) &&
        constructor.Bind("original", &rt.original) &&
        constructor.Bind("translated", &rt.translated) &&
        constructor.Bind("previous", &rt.previous) &&
        constructor.Bind("note", &rt.note) &&
        constructor.Bind("error", &rt.error) &&
        constructor.Bind("hasError", &rt.has_error) &&
        constructor.Bind("hasContent", &rt.has_content) &&
        constructor.Bind("hasPrevious", &rt.has_previous) &&
        constructor.Bind("rowsEmpty", &rt.rows_empty) &&
        constructor.Bind("rows", &rt.rows) &&
        constructor.BindEventCallback("action", [&res, key = rt.key](Rml::DataModelHandle, Rml::Event&, const Rml::VariantList& arguments) {
            (void)res;
            std::string action;
            std::string arg;
            if (!arguments.empty() && arguments[0].GetType() == Rml::Variant::STRING) action = arguments[0].Get<Rml::String>();
            if (arguments.size() > 1 && arguments[1].GetType() == Rml::Variant::STRING) arg = arguments[1].Get<Rml::String>();
            EmitSurfaceEvent(key, "action", action, arg, 0.0f, 0.0f, 0);
        });
    if (!bound) {
        Rml::RemoveContext(context_name);
        trace.Write("绑定 surface 数据模型失败：" + rt.key);
        return false;
    }
    rt.context = context;
    rt.document = nullptr;
    rt.handle = constructor.GetModelHandle();
    rt.title_text.clear();
    rt.subtitle.clear();
    rt.status.clear();
    rt.source.clear();
    rt.target.clear();
    rt.original.clear();
    rt.translated.clear();
    rt.previous.clear();
    rt.note.clear();
    rt.error.clear();
    rt.has_error = false;
    rt.has_content = false;
    rt.has_previous = false;
    rt.rows.clear();
    rt.rows_empty = true;
    ApplySurfaceModelValues(rt, snap.model, false);

    const std::string document = InlineSurfaceStyles(rt.rml, rt.rcss);
    const std::string url = "vrcpanel://surface/" + rt.key + ".rml";
    rt.document = context->LoadDocumentFromMemory(document, url);
    if (rt.document == nullptr) {
        Rml::RemoveContext(context_name);
        rt.context = nullptr;
        rt.document = nullptr;
        trace.Write("加载 surface RML 失败：" + rt.key);
        return false;
    }
    rt.document->Show();
    rt.needs_render = true;
    return true;
}

}  // namespace

namespace {

int32_t RunOverlayInternal(const vrcp_config& config) {
    using namespace vrcp;

    const std::string data_dir = CopyField(config.data_dir, sizeof(config.data_dir));
    OverlayTrace trace;
    trace.Open(data_dir);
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
    auto destroy_surface = [&](const std::string& key, SurfaceRuntime& rt) {
        if (res.overlay != nullptr && rt.overlay != vr::k_ulOverlayHandleInvalid) {
            res.overlay->DestroyOverlay(rt.overlay);
        }
        rt.overlay = vr::k_ulOverlayHandleInvalid;
        if (rt.context != nullptr) {
            Rml::RemoveContext(("surface:" + key).c_str());
            rt.context = nullptr;
            rt.document = nullptr;
        }
        if (rt.rtv != nullptr) {
            rt.rtv->Release();
            rt.rtv = nullptr;
        }
        if (rt.texture != nullptr) {
            rt.texture->Release();
            rt.texture = nullptr;
        }
    };
    auto cleanup = [&]() {
        for (auto& item : res.surfaces) destroy_surface(item.first, *item.second);
        res.surfaces.clear();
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
        res.webview_mirror.Shutdown();
        if (res.webview_texture != nullptr) {
            res.webview_texture->Release();
            res.webview_texture = nullptr;
        }
        res.webview_frame.clear();
        res.webview_active = false;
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
            res.input = nullptr;
            res.lib.Unload();
        }
        if (res.hwnd != nullptr) {
            DestroyWindow(res.hwnd);
            res.hwnd = nullptr;
        }
        {
            EngineShared& shared = Shared();
            std::lock_guard<std::mutex> lock(shared.mutex);
            shared.hwnd = nullptr;
            shared.native_context = {};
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
        SetLastError("未检测到 OpenVR 运行时（请先安装/启动 SteamVR）");
        trace.Write("OpenVR 运行时未安装");
        cleanup();
        return VRCP_E_INIT;
    }
    if (!res.lib.is_hmd_present()) {
        SetLastError("未检测到 OpenVR 头显（请先启动 SteamVR 并连接头显）");
        trace.Write("未检测到 OpenVR 头显或 SteamVR 未启动");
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

    // 1.5) OpenVR Input 动作清单：左 X → 轮盘开关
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
            res.input->GetActionHandle("/actions/vrcp/in/OpenWheelTouch", &res.wheel_touch_action);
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

    // 3) D3D11 设备与离屏纹理
    const int width = kDefaultWidth;
    const int height = kDefaultHeight;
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
    {
        const std::string configured_ui = CopyField(config.ui_dir, sizeof(config.ui_dir));
        const std::wstring resolved_ui = configured_ui.empty() ? ModuleDirectory() + L"\\ui" : Utf8ToWide(configured_ui);
        res.system_interface.SetResourceRoot(WideToUtf8(resolved_ui));
    }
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

    // 5) Dashboard / HMD / 轮盘悬浮窗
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

    const std::string ui_dir = CopyField(config.ui_dir, sizeof(config.ui_dir));
    const std::wstring icon_path = (ui_dir.empty() ? ModuleDirectory() + L"\\ui" : Utf8ToWide(ui_dir)) + L"\\icon.png";
    if (FileExists(icon_path)) {
        const std::string icon_utf8 = WideToUtf8(icon_path);
        res.overlay->SetOverlayFromFile(res.dashboard_thumb, icon_utf8.c_str());
    }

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

    // 6) 首帧渲染并提交纹理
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

    uint64_t webview_dump_counter = 0;
    auto ensure_webview_texture = [&](int frame_width, int frame_height) -> bool {
        if (res.webview_texture != nullptr && res.webview_tex_width == frame_width && res.webview_tex_height == frame_height) {
            return true;
        }
        if (res.webview_texture != nullptr) {
            res.webview_texture->Release();
            res.webview_texture = nullptr;
        }
        D3D11_TEXTURE2D_DESC desc = {};
        desc.Width = static_cast<UINT>(frame_width);
        desc.Height = static_cast<UINT>(frame_height);
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
        const HRESULT create_result = res.device->CreateTexture2D(&desc, nullptr, &res.webview_texture);
        if (FAILED(create_result) || res.webview_texture == nullptr) {
            res.webview_texture = nullptr;
            trace.Write("创建 WebView 镜像纹理失败");
            return false;
        }
        res.webview_tex_width = frame_width;
        res.webview_tex_height = frame_height;
        return true;
    };
    auto submit_webview_texture = [&](int frame_width, int frame_height) {
        if (!ensure_webview_texture(frame_width, frame_height)) return;
        res.device_context->UpdateSubresource(res.webview_texture, 0, nullptr, res.webview_frame.data(),
                                              static_cast<UINT>(std::max(frame_width, 1) * 4), 0);
        vr::Texture_t texture = {};
        texture.handle = res.webview_texture;
        texture.eType = vr::TextureType_DirectX;
        texture.eColorSpace = vr::ColorSpace_Auto;
        const vr::EVROverlayError dashboard_result = res.overlay->SetOverlayTexture(res.dashboard_main, &texture);
        if (dashboard_result != vr::VROverlayError_None) {
            trace.Write("SetOverlayTexture(Dashboard/WebView) 失败：" +
                        std::string(res.overlay->GetOverlayErrorNameFromEnum(dashboard_result)));
        }
        if (res.hmd_overlay != vr::k_ulOverlayHandleInvalid) {
            res.overlay->SetOverlayTexture(res.hmd_overlay, &texture);
        }
        if (dump_frames && (webview_dump_counter++ % 4) == 0) {
            const std::wstring dump_path = Utf8ToWide(data_dir) + L"\\overlay-webview-preview.bmp";
            if (DumpTextureBmp(res.device, res.device_context, res.webview_texture, frame_width, frame_height, dump_path) &&
                webview_dump_counter == 1) {
                trace.Write("已导出 WebView 镜像预览：overlay-webview-preview.bmp");
            }
        }
    };
    auto poll_webview = [&]() -> bool {
        const bool was_active = res.webview_active;
        if (config.webview_dashboard == 0) {
            if (was_active) res.webview_active = false;
            return was_active;
        }
        if (!res.webview_mirror.EnsureResolved()) {
            if (was_active) res.webview_active = false;
            return was_active;
        }
        const bool receiving_frames = res.webview_active && GetTickCount64() - res.webview_last_frame_tick < 1500;
        res.webview_mirror.RequestEnabled(receiving_frames);
        int32_t frame_width = 0;
        int32_t frame_height = 0;
        uint64_t frame_seq = 0;
        int32_t code = kWebViewMirrorUnchanged;
        if (res.webview_frame.empty()) {
            code = res.webview_mirror.CopyFrame(res.webview_seq, nullptr, 0, frame_width, frame_height, frame_seq);
            if (code == kWebViewMirrorBufferTooSmall && frame_width > 0 && frame_height > 0) {
                res.webview_frame.resize(static_cast<size_t>(frame_width) * static_cast<size_t>(frame_height) * 4);
            }
        }
        if (!res.webview_frame.empty()) {
            const int32_t capacity = static_cast<int32_t>(std::min<size_t>(res.webview_frame.size(), 0x7FFFFFFF));
            code = res.webview_mirror.CopyFrame(res.webview_seq, res.webview_frame.data(), capacity, frame_width, frame_height,
                                                frame_seq);
            if (code == kWebViewMirrorBufferTooSmall && frame_width > 0 && frame_height > 0) {
                const int32_t required = static_cast<int32_t>(static_cast<size_t>(frame_width) * frame_height * 4);
                res.webview_frame.resize(static_cast<size_t>(required));
                code = res.webview_mirror.CopyFrame(res.webview_seq, res.webview_frame.data(), required, frame_width,
                                                    frame_height, frame_seq);
            }
        }
        if (code == 0 && frame_width > 0 && frame_height > 0) {
            res.webview_seq = frame_seq;
            submit_webview_texture(frame_width, frame_height);
            res.webview_last_frame_tick = GetTickCount64();
            if (!was_active) {
                res.webview_active = true;
                trace.Write("悬浮窗已切换到 WebView 控制面板画面");
            }
            return !was_active;
        }
        if (was_active && GetTickCount64() - res.webview_last_frame_tick > 2500) {
            res.webview_active = false;
            trace.Write("WebView 画面超时，回退内置面板");
            return true;
        }
        return false;
    };

    res.session.Sync();
    res.session.context()->Update();
    submit_texture();

    if (res.wheel_ready && dump_frames) {
        // 预览根层 + 翻译子菜单锁定态：主项 3（左上）正对槽位为外层 6，指针停在该默认动作项上。
        res.session.SetWheelRootSector(3);
        res.session.SetWheelSubmenuLatched(true);
        res.session.SetWheelOuterSector(6);
        const float kOuterPreviewCx = kWheelCenterPx + kWheelOuterRadiusPx * (-0.70710678f);
        const float kOuterPreviewCy = kWheelCenterPx - kWheelOuterRadiusPx * 0.70710678f;
        res.session.SetWheelCursorPx(kOuterPreviewCx - kWheelCursorHalfPx, kOuterPreviewCy - kWheelCursorHalfPx);
        submit_wheel_texture();
        DumpTextureBmp(res.device, res.device_context, res.wheel_texture, vrcp::kWheelSize, vrcp::kWheelSize,
                       Utf8ToWide(data_dir) + L"\\overlay-wheel-root-preview.bmp");
        res.session.SetWheelSubmenuLatched(false);
        res.session.SetWheelOuterSector(-1);
        res.session.SetWheelRootSector(-1);
        res.session.SetWheelCursorPx(kWheelCenterPx - kWheelCursorHalfPx, kWheelCenterPx - kWheelCursorHalfPx);
        submit_wheel_texture();
        trace.Write("已导出轮盘预览：overlay-wheel-preview.bmp / overlay-wheel-root-preview.bmp");
    }

    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        shared.hwnd = res.hwnd;
        shared.native_context.abi_version = VRCP_NATIVE_OVERLAY_CONTEXT_VERSION;
        shared.native_context.generation = shared.generation;
        shared.native_context.vr_system = res.system;
        shared.native_context.vr_overlay = res.overlay;
        shared.native_context.vr_input = res.input;
        shared.native_context.d3d_device = res.device;
        shared.native_context.d3d_context = res.device_context;
    }
    trace.Write("OpenVR 悬浮窗初始化完成（" + std::to_string(width) + "x" + std::to_string(height) +
                "）；入口：SteamVR Dashboard → Add-ons → VRC Panel");
    SignalInit(VRCP_OK);

    // 7) 通用 surface 同步与渲染
    auto ensure_surface_texture = [&](SurfaceRuntime& rt) -> bool {
        if (rt.texture != nullptr && rt.rtv != nullptr && rt.tex_width == rt.width && rt.tex_height == rt.height) return true;
        if (rt.rtv != nullptr) {
            rt.rtv->Release();
            rt.rtv = nullptr;
        }
        if (rt.texture != nullptr) {
            rt.texture->Release();
            rt.texture = nullptr;
        }
        D3D11_TEXTURE2D_DESC desc = {};
        desc.Width = static_cast<UINT>(std::max(rt.width, 1));
        desc.Height = static_cast<UINT>(std::max(rt.height, 1));
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        HRESULT create_result = res.device->CreateTexture2D(&desc, nullptr, &rt.texture);
        if (FAILED(create_result) || rt.texture == nullptr) {
            trace.Write("创建 surface 纹理失败：" + rt.key);
            return false;
        }
        create_result = res.device->CreateRenderTargetView(rt.texture, nullptr, &rt.rtv);
        if (FAILED(create_result) || rt.rtv == nullptr) {
            trace.Write("创建 surface 渲染目标失败：" + rt.key);
            rt.texture->Release();
            rt.texture = nullptr;
            return false;
        }
        rt.tex_width = rt.width;
        rt.tex_height = rt.height;
        if (rt.context != nullptr) rt.context->SetDimensions(Rml::Vector2i(rt.width, rt.height));
        rt.needs_render = true;
        return true;
    };
    auto update_surface_overlay = [&](SurfaceRuntime& rt) {
        if (res.overlay == nullptr) return;
        if (rt.overlay == vr::k_ulOverlayHandleInvalid) {
            vr::EVROverlayError create_error = res.overlay->CreateOverlay(rt.key.c_str(), rt.title.c_str(), &rt.overlay);
            if (create_error == vr::VROverlayError_KeyInUse) {
                create_error = res.overlay->FindOverlay(rt.key.c_str(), &rt.overlay);
            }
            if (create_error != vr::VROverlayError_None) {
                trace.Write("创建 surface 悬浮窗失败：" + rt.key + " " + res.overlay->GetOverlayErrorNameFromEnum(create_error));
                rt.overlay = vr::k_ulOverlayHandleInvalid;
                return;
            }
            res.overlay->SetOverlaySortOrder(rt.overlay, 120);
        }
        if (rt.input_mode == VRCP_SURFACE_INPUT_STEAMVR) {
            res.overlay->SetOverlayInputMethod(rt.overlay, vr::VROverlayInputMethod_Mouse);
            vr::HmdVector2_t mouse_scale = {};
            mouse_scale.v[0] = static_cast<float>(rt.width);
            mouse_scale.v[1] = static_cast<float>(rt.height);
            res.overlay->SetOverlayMouseScale(rt.overlay, &mouse_scale);
        } else {
            res.overlay->SetOverlayInputMethod(rt.overlay, vr::VROverlayInputMethod_None);
        }
        res.overlay->SetOverlayWidthInMeters(rt.overlay, static_cast<float>(kSurfaceBaseWidthMeters * std::clamp(rt.scale, 0.2, 4.0)));
        res.overlay->SetOverlayAlpha(rt.overlay, static_cast<float>(std::clamp(rt.opacity, 0.1, 1.0)));
        vr::HmdMatrix34_t transform = {};
        transform.m[0][0] = 1.0f;
        transform.m[1][1] = 1.0f;
        transform.m[2][2] = 1.0f;
        transform.m[0][3] = static_cast<float>(rt.offset_x);
        transform.m[1][3] = static_cast<float>(rt.offset_y);
        transform.m[2][3] = static_cast<float>(-std::clamp(rt.distance, 0.4, 6.0));
        res.overlay->SetOverlayTransformTrackedDeviceRelative(rt.overlay, vr::k_unTrackedDeviceIndex_Hmd, &transform);
        if (rt.visible) {
            res.overlay->ShowOverlay(rt.overlay);
        } else {
            res.overlay->HideOverlay(rt.overlay);
        }
    };
    auto render_surface = [&](SurfaceRuntime& rt) {
        if (rt.context == nullptr || rt.texture == nullptr || rt.rtv == nullptr) return;
        res.renderer->SetViewport(rt.width, rt.height);
        const float transparent[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        res.device_context->ClearRenderTargetView(rt.rtv, transparent);
        res.renderer->BeginFrame();
        rt.context->Update();
        rt.context->Render();
        res.renderer->EndFrame(rt.rtv);
        res.renderer->SetViewport(width, height);
        if (rt.overlay != vr::k_ulOverlayHandleInvalid && rt.visible) {
            vr::Texture_t texture = {};
            texture.handle = rt.texture;
            texture.eType = vr::TextureType_DirectX;
            texture.eColorSpace = vr::ColorSpace_Auto;
            res.overlay->SetOverlayTexture(rt.overlay, &texture);
        }
        if (dump_frames && rt.visible) {
            std::string safe_key = rt.key;
            for (char& c : safe_key) {
                if (!(isalnum(static_cast<unsigned char>(c)) || c == '-' || c == '_')) c = '_';
            }
            const std::wstring dump_path = Utf8ToWide(data_dir) + L"\\overlay-surface-" + Utf8ToWide(safe_key) + L".bmp";
            DumpTextureBmp(res.device, res.device_context, rt.texture, rt.width, rt.height, dump_path);
        }
        rt.needs_render = false;
        const double delay = rt.context->GetNextUpdateDelay();
        rt.next_scheduled_render = std::isfinite(delay) ? res.system_interface.GetElapsedTime() + std::max(delay, 0.008) : 1e30;
    };
    auto sync_surfaces = [&]() {
        std::vector<SurfaceSnapshot> snapshots;
        std::map<std::string, bool> live_keys;
        std::vector<vrcp::PendingTouch> touches;
        {
            EngineShared& shared = Shared();
            std::lock_guard<std::mutex> lock(shared.mutex);
            for (const auto& item : shared.surfaces) {
                live_keys[item.first] = true;
                const SurfaceEntry& entry = *item.second;
                auto found = res.surfaces.find(item.first);
                if (found != res.surfaces.end()) {
                    const SurfaceRuntime& existing = *found->second;
                    if (existing.applied_meta_revision == entry.meta_revision &&
                        existing.applied_model_revision == entry.model.revision) {
                        continue;
                    }
                }
                snapshots.push_back(MakeSurfaceSnapshot(entry));
            }
            touches = std::move(shared.touches);
            shared.touches.clear();
        }
        for (auto it = res.surfaces.begin(); it != res.surfaces.end();) {
            if (live_keys.find(it->first) == live_keys.end()) {
                destroy_surface(it->first, *it->second);
                it = res.surfaces.erase(it);
            } else {
                ++it;
            }
        }
        for (const SurfaceSnapshot& snap : snapshots) {
            std::unique_ptr<SurfaceRuntime> created;
            SurfaceRuntime* runtime_ptr = nullptr;
            auto found = res.surfaces.find(snap.key);
            if (found == res.surfaces.end()) {
                created = std::make_unique<SurfaceRuntime>();
                created->key = snap.key;
                runtime_ptr = created.get();
                res.surfaces[snap.key] = std::move(created);
            } else {
                runtime_ptr = found->second.get();
            }
            SurfaceRuntime& rt = *runtime_ptr;
            bool geometry_changed = false;
            if (rt.width != snap.width || rt.height != snap.height) {
                rt.width = snap.width;
                rt.height = snap.height;
                geometry_changed = true;
            }
            const bool document_changed = rt.rml != snap.rml || rt.rcss != snap.rcss;
            if (rt.context == nullptr || document_changed) {
                if (rt.context != nullptr) {
                    Rml::RemoveContext(("surface:" + rt.key).c_str());
                    rt.context = nullptr;
                    rt.document = nullptr;
                }
                rt.rml = snap.rml;
                rt.rcss = snap.rcss;
                rt.title = snap.title;
                if (CreateSurfaceContext(res.renderer.get(), res.device, res.device_context, res, rt, snap, trace)) {
                    rt.applied_model_revision = snap.model_revision;
                    geometry_changed = true;
                }
            } else if (rt.applied_model_revision != snap.model_revision) {
                if (ApplySurfaceModelValues(rt, snap.model, true)) rt.needs_render = true;
                rt.applied_model_revision = snap.model_revision;
            }
            if (rt.applied_meta_revision != snap.meta_revision || found == res.surfaces.end()) {
                rt.title = snap.title;
                rt.visible = snap.visible;
                rt.interactive = snap.interactive;
                rt.click_through = snap.click_through;
                rt.input_mode = snap.input_mode;
                rt.offset_x = snap.offset_x;
                rt.offset_y = snap.offset_y;
                rt.distance = snap.distance;
                rt.scale = snap.scale;
                rt.opacity = snap.opacity;
                rt.applied_meta_revision = snap.meta_revision;
                if (ensure_surface_texture(rt)) update_surface_overlay(rt);
                rt.needs_render = true;
            } else if (geometry_changed) {
                if (ensure_surface_texture(rt)) update_surface_overlay(rt);
                rt.needs_render = true;
            }
        }
        for (const vrcp::PendingTouch& touch : touches) {
            auto found = res.surfaces.find(touch.key);
            if (found == res.surfaces.end()) continue;
            SurfaceRuntime& rt = *found->second;
            if (rt.context == nullptr) continue;
            const float norm_x = std::clamp(touch.x, 0.0f, 1.0f);
            const float norm_y = std::clamp(touch.y, 0.0f, 1.0f);
            const int px = std::clamp(static_cast<int>(std::lround(norm_x * std::max(rt.width - 1, 1))), 0, std::max(rt.width - 1, 0));
            const int py = std::clamp(static_cast<int>(std::lround(norm_y * std::max(rt.height - 1, 1))), 0, std::max(rt.height - 1, 0));
            rt.context->ProcessMouseMove(px, py, 0);
            if (touch.state == VRCP_TOUCH_DOWN) {
                rt.context->ProcessMouseButtonDown(0, 0);
            } else if (touch.state == VRCP_TOUCH_UP) {
                rt.context->ProcessMouseButtonUp(0, 0);
            }
            EmitSurfaceEvent(rt.key, "touch", "", "", norm_x, norm_y, touch.state);
            rt.needs_render = true;
        }
    };

    // 8) 轮盘输入状态机
    auto pulse_haptic = [&]() {
        if (res.system == nullptr) return;
        const vr::TrackedDeviceIndex_t index = res.system->GetTrackedDeviceIndexForControllerRole(vr::TrackedControllerRole_LeftHand);
        if (index != vr::k_unTrackedDeviceIndexInvalid && index < vr::k_unMaxTrackedDeviceCount) {
            res.system->TriggerHapticPulse(index, 0, 2500);
        }
    };
    auto wheel_sector_index = [&](float dx, float dy, float step_deg, int count) -> int {
        const double degrees = std::atan2(static_cast<double>(dy), static_cast<double>(dx)) * 180.0 / 3.14159265358979323846;
        int index = static_cast<int>(std::lround(degrees / step_deg));
        index = ((index % count) + count) % count;
        return index;
    };
    double last_wheel_cursor_time = 0.0;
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
        bool touch = false;
        if (res.wheel_touch_action != vr::k_ulInvalidActionHandle) {
            vr::InputDigitalActionData_t touch_data = {};
            if (res.input->GetDigitalActionData(res.wheel_touch_action, &touch_data, sizeof(touch_data),
                                                vr::k_ulInvalidInputValueHandle) == vr::VRInputError_None &&
                touch_data.bActive && touch_data.bState) {
                touch = true;
            }
        }
        if (touch) res.wheel_touch_seen = true;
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
        auto show_wheel = [&]() {
            if (res.wheel_overlay == vr::k_ulOverlayHandleInvalid) return;
            apply_wheel_transform();
            res.overlay->ShowOverlay(res.wheel_overlay);
            res.wheel_visible = true;
            submit_wheel_texture();
        };
        auto hide_wheel = [&]() {
            if (res.wheel_overlay != vr::k_ulOverlayHandleInvalid) res.overlay->HideOverlay(res.wheel_overlay);
            res.wheel_visible = false;
        };
        auto reset_wheel_state = [&]() {
            res.session.SetWheelSubmenuLatched(false);
            res.session.SetWheelOuterSector(-1);
            res.session.SetWheelRootSector(-1);
            res.wheel_root_slot = -1;
            res.wheel_outer_slot = -1;
            res.wheel_submenu_parent = -1;
            res.wheel_submenu_latched = false;
            res.wheel_sticky = false;
            res.wheel_outer_engaged = false;
            res.wheel_sticky_id.clear();
        };
        auto close_wheel = [&](const char* reason) {
            reset_wheel_state();
            hide_wheel();
            res.wheel_mode = 0;
            if (reason != nullptr && *reason != '\0') trace.Write(reason);
        };
        const bool press_edge = held && !res.wheel_action_prev;
        const bool release_edge = !held && res.wheel_action_prev;

        if (press_edge && res.wheel_mode == 0) {
            sample_poses();
            Vec3f hmd_pos, hmd_right, hmd_up, hmd_forward;
            Vec3f ctrl_pos, ctrl_right, ctrl_up, ctrl_forward;
            const bool hmd_ok = read_pose(static_cast<int>(vr::k_unTrackedDeviceIndex_Hmd), hmd_pos, hmd_right, hmd_up, hmd_forward);
            const bool ctrl_ok = read_pose(left_controller_index(), ctrl_pos, ctrl_right, ctrl_up, ctrl_forward);
            if (hmd_ok && ctrl_ok) {
                Vec3f basis_right, basis_up, basis_forward;
                YawOnlyBasis(poses[vr::k_unTrackedDeviceIndex_Hmd].mDeviceToAbsoluteTracking, basis_right, basis_up, basis_forward);
                reset_wheel_state();
                res.wheel_ctrl_origin = ctrl_pos;
                res.wheel_axis_right = basis_right;
                res.wheel_axis_up = basis_up;
                res.wheel_cursor_center_x = kWheelCenterPx;
                res.wheel_cursor_center_y = kWheelCenterPx;
                last_wheel_cursor_time = res.system_interface.GetElapsedTime();
                res.session.SetWheelCursorPx(kWheelCenterPx - kWheelCursorHalfPx, kWheelCenterPx - kWheelCursorHalfPx);
                res.wheel_mode = 1;
                show_wheel();
                trace.Write("轮盘展开");
            } else {
                trace.Write("轮盘未展开：手柄或头显姿态无效");
            }
        }

        if (res.wheel_mode == 1 && (held || res.wheel_sticky)) {
            sample_poses();
            Vec3f ctrl_pos, ctrl_right, ctrl_up, ctrl_forward;
            float normalized_x = 0.0f;
            float normalized_y = 0.0f;
            bool pose_ok = read_pose(left_controller_index(), ctrl_pos, ctrl_right, ctrl_up, ctrl_forward);
            if (pose_ok) {
                Vec3f delta = {ctrl_pos.x - res.wheel_ctrl_origin.x, ctrl_pos.y - res.wheel_ctrl_origin.y,
                               ctrl_pos.z - res.wheel_ctrl_origin.z};
                float dx = Dot(delta, res.wheel_axis_right);
                float dy = Dot(delta, res.wheel_axis_up);
                float distance_value = std::sqrt(dx * dx + dy * dy);
                if (distance_value > kWheelMaxRadiusMeters) {
                    const float clamp_scale = kWheelMaxRadiusMeters / distance_value;
                    dx *= clamp_scale;
                    dy *= clamp_scale;
                    res.wheel_ctrl_origin.x = ctrl_pos.x - delta.x * clamp_scale;
                    res.wheel_ctrl_origin.y = ctrl_pos.y - delta.y * clamp_scale;
                    res.wheel_ctrl_origin.z = ctrl_pos.z - delta.z * clamp_scale;
                }
                const float result_distance = std::sqrt(dx * dx + dy * dy);
                if (result_distance > kWheelMaxRadiusMeters) {
                    const float clamp_scale = kWheelMaxRadiusMeters / result_distance;
                    dx *= clamp_scale;
                    dy *= clamp_scale;
                }
                normalized_x = dx / kWheelMaxRadiusMeters;
                normalized_y = dy / kWheelMaxRadiusMeters;

                const float norm = std::sqrt(normalized_x * normalized_x + normalized_y * normalized_y);
                const float boundary_strength = static_cast<float>(vrcp::Shared().wheel_boundary_strength.load());
                const WheelFieldMetrics field = MakeWheelFieldMetrics(boundary_strength);
                const float mapped_radius = field.radius_at(norm);
                // 以光标实际显示半径判定选区，回退时留滞回，避免光标还在中心就高亮菜单项。
                const bool had_selection = res.wheel_root_slot >= 0 || res.wheel_submenu_latched || res.wheel_sticky;
                const float select_threshold = had_selection ? kWheelSelectExitRadiusPx : kWheelSelectEnterRadiusPx;
                const bool select_zone = mapped_radius >= select_threshold;
                const int sector45 = select_zone ? wheel_sector_index(dx, dy, 45.0f, vrcp::kWheelSectorCount) : -1;
                const int sector225 = select_zone ? wheel_sector_index(dx, dy, 22.5f, vrcp::kWheelOuterSlotCount) : -1;
                int candidate_root = res.wheel_root_slot >= 0 ? res.wheel_root_slot : sector45;
                if (sector45 >= 0 && vrcp::WheelSlotAt(sector45).has_submenu) candidate_root = sector45;
                const bool candidate_submenu = candidate_root >= 0 && candidate_root < vrcp::kWheelSectorCount &&
                    vrcp::WheelSlotAt(candidate_root).has_submenu;
                const bool can_outer = select_zone &&
                    (res.wheel_submenu_latched || res.wheel_sticky || res.wheel_submenu_parent >= 0 || candidate_submenu);
                const float outer_release_norm = field.crest_norm - 6.0f * field.factor / field.layer_gain;
                if (!can_outer) {
                    res.wheel_outer_engaged = false;
                } else if (res.wheel_outer_engaged) {
                    if (norm <= outer_release_norm) res.wheel_outer_engaged = false;
                } else if (norm >= field.crest_norm) {
                    res.wheel_outer_engaged = true;
                }
                const bool outer_zone = res.wheel_outer_engaged && select_zone;

                bool changed = false;
                if (res.wheel_sticky) {
                    std::string hover_id;
                    int hover_outer = -1;
                    int hover_root = res.wheel_root_slot;
                    if (select_zone) {
                        if (outer_zone && res.wheel_submenu_parent >= 0) {
                            const vrcp::WheelSlotDef* def = vrcp::WheelOuterSlotAt(res.wheel_submenu_parent, sector225);
                            if (def != nullptr && def->Present()) {
                                hover_id = def->id;
                                hover_outer = sector225;
                                hover_root = res.wheel_submenu_parent;
                            }
                        } else if (!outer_zone) {
                            const vrcp::WheelSlotDef& def = vrcp::WheelSlotAt(sector45);
                            if (def.Present()) {
                                hover_id = def.id;
                                hover_outer = -1;
                                hover_root = sector45;
                            }
                        }
                    }
                    if (hover_id != res.wheel_sticky_id) {
                        close_wheel("轮盘关闭（离开多点击按钮）");
                    } else {
                        if (hover_root != res.wheel_root_slot) {
                            res.wheel_root_slot = hover_root;
                            changed |= res.session.SetWheelRootSector(hover_root);
                        }
                        if (hover_outer != res.wheel_outer_slot) {
                            res.wheel_outer_slot = hover_outer;
                            changed |= res.session.SetWheelOuterSector(hover_outer);
                        }
                    }
                } else if (held) {
                    if (!select_zone) {
                        if (res.wheel_submenu_latched) {
                            res.wheel_submenu_latched = false;
                            res.session.SetWheelSubmenuLatched(false);
                            res.wheel_submenu_parent = -1;
                            res.wheel_outer_slot = -1;
                            res.wheel_root_slot = -1;
                            changed |= res.session.SetWheelRootSector(-1);
                        } else if (res.wheel_root_slot != -1) {
                            res.wheel_root_slot = -1;
                            res.wheel_outer_slot = -1;
                            changed |= res.session.SetWheelRootSector(-1);
                        }
                    } else if (outer_zone) {
                        int parent = res.wheel_submenu_parent >= 0 ? res.wheel_submenu_parent : res.wheel_root_slot;
                        if (parent < 0 && sector45 >= 0 && vrcp::WheelSlotAt(sector45).has_submenu) parent = sector45;
                        if (parent >= 0 && parent < vrcp::kWheelSectorCount && vrcp::WheelSlotAt(parent).has_submenu) {
                            if (res.wheel_root_slot != parent) {
                                res.wheel_root_slot = parent;
                                res.wheel_outer_slot = -1;
                                changed |= res.session.SetWheelRootSector(parent);
                            }
                            if (!res.wheel_submenu_latched) {
                                res.wheel_submenu_latched = true;
                                res.wheel_submenu_parent = parent;
                                changed |= res.session.SetWheelSubmenuLatched(true);
                                pulse_haptic();
                            }
                            const vrcp::WheelSlotDef* def = vrcp::WheelOuterSlotAt(parent, sector225);
                            const int outer = (def != nullptr && def->Present()) ? sector225 : -1;
                            if (outer != res.wheel_outer_slot) {
                                res.wheel_outer_slot = outer;
                                changed |= res.session.SetWheelOuterSector(outer);
                                if (outer >= 0) pulse_haptic();
                            }
                        } else if (res.wheel_outer_slot != -1) {
                            res.wheel_outer_slot = -1;
                            changed |= res.session.SetWheelOuterSector(-1);
                        }
                    } else if (res.wheel_submenu_latched) {
                        if (res.wheel_outer_slot != -1) {
                            res.wheel_outer_slot = -1;
                            changed |= res.session.SetWheelOuterSector(-1);
                        }
                    } else {
                        int sector = sector45;
                        if (sector >= 0 && !vrcp::WheelSlotAt(sector).Present()) sector = -1;
                        if (sector != res.wheel_root_slot) {
                            res.wheel_root_slot = sector;
                            res.wheel_outer_slot = -1;
                            changed |= res.session.SetWheelRootSector(sector);
                            if (sector >= 0) pulse_haptic();
                        }
                    }
                }
                if (res.wheel_mode == 1) {
                    const bool submenu_shown_now = res.wheel_submenu_latched ||
                        (res.wheel_root_slot >= 0 && vrcp::WheelSlotAt(res.wheel_root_slot).has_submenu);
                    const float visible_max = submenu_shown_now ? kWheelCursorOuterMaxPx : kWheelCursorInnerVisibleMaxPx;
                    float target_x = kWheelCenterPx;
                    float target_y = kWheelCenterPx;
                    if (mapped_radius > 1e-3f && norm > 1e-4f) {
                        const float radius = std::min(mapped_radius, visible_max);
                        const float dir_x = normalized_x / norm;
                        const float dir_y = normalized_y / norm;
                        target_x = kWheelCenterPx + dir_x * radius;
                        target_y = kWheelCenterPx - dir_y * radius;
                    }
                    const double now_input = res.system_interface.GetElapsedTime();
                    const float dt = static_cast<float>(std::clamp(now_input - last_wheel_cursor_time, 0.0, 0.1));
                    last_wheel_cursor_time = now_input;
                    const float alpha = dt > 0.0f ? 1.0f - std::exp(-dt / kWheelCursorSmoothTau) : 1.0f;
                    float visual_x = res.wheel_cursor_center_x + (target_x - res.wheel_cursor_center_x) * alpha;
                    float visual_y = res.wheel_cursor_center_y + (target_y - res.wheel_cursor_center_y) * alpha;
                    const float rx = visual_x - kWheelCenterPx;
                    const float ry = visual_y - kWheelCenterPx;
                    const float visual_radius = std::sqrt(rx * rx + ry * ry);
                    if (visual_radius > visible_max) {
                        const float scale = visible_max / visual_radius;
                        visual_x = kWheelCenterPx + rx * scale;
                        visual_y = kWheelCenterPx + ry * scale;
                    }
                    res.wheel_cursor_center_x = visual_x;
                    res.wheel_cursor_center_y = visual_y;
                    changed |= res.session.SetWheelCursorPx(visual_x - kWheelCursorHalfPx, visual_y - kWheelCursorHalfPx);
                }
                if (changed && res.wheel_mode == 1) submit_wheel_texture();
            }
        }

        if (release_edge && res.wheel_mode == 1) {
            if (res.wheel_sticky) {
                const vrcp::WheelSlotDef* item = nullptr;
                if (res.wheel_outer_slot >= 0 && res.wheel_submenu_parent >= 0) {
                    item = vrcp::WheelOuterSlotAt(res.wheel_submenu_parent, res.wheel_outer_slot);
                } else if (res.wheel_root_slot >= 0) {
                    item = &vrcp::WheelSlotAt(res.wheel_root_slot);
                }
                if (item != nullptr && item->Present() && !item->action.empty()) {
                    const std::string label = item->label;
                    const std::string action = item->action;
                    const std::string arg = item->arg;
                    trace.Write("轮盘多点击触发：" + label + " → " + action + (arg.empty() ? "" : "(" + arg + ")"));
                    vrcp::DispatchPanelAction(action, arg);
                }
            } else {
                const vrcp::WheelSlotDef* item = nullptr;
                if (res.wheel_outer_slot >= 0 && res.wheel_submenu_parent >= 0) {
                    item = vrcp::WheelOuterSlotAt(res.wheel_submenu_parent, res.wheel_outer_slot);
                }
                if (item == nullptr && res.wheel_root_slot >= 0) {
                    item = &vrcp::WheelSlotAt(res.wheel_root_slot);
                }
                if (item != nullptr && item->Present() && !item->action.empty()) {
                    const std::string label = item->label;
                    const std::string action = item->action;
                    const std::string arg = item->arg;
                    trace.Write("轮盘选择：" + label + " → " + action + (arg.empty() ? "" : "(" + arg + ")"));
                    if (item->IsMulti()) {
                        res.wheel_sticky = true;
                        res.wheel_sticky_id = item->id;
                        vrcp::DispatchPanelAction(action, arg);
                        trace.Write("轮盘多点击触发（保持打开）：" + label);
                    } else {
                        vrcp::DispatchPanelAction(action, arg);
                        close_wheel(nullptr);
                    }
                } else {
                    close_wheel("轮盘取消（死区或空扇区）");
                }
            }
        }
        if (res.wheel_mode == 1 && res.wheel_touch_seen && res.wheel_touch_prev && !touch && !held) {
            close_wheel("轮盘关闭（手离开 X 键）");
        }
        res.wheel_touch_prev = touch;
        res.wheel_action_prev = held;
    };

    // 9) 事件与渲染循环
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

        const bool webview_changed = poll_webview();
        if (webview_changed && !res.webview_active) dirty = true;
        if (res.session.Sync()) dirty = true;
        if (res.session.SyncWheelSlots()) {
            if (res.wheel_visible) submit_wheel_texture();
            trace.Write("轮盘槽位已更新");
        }
        if (res.webview_active) {
            ProcessWebViewEvents(res.overlay, res.dashboard_main, width, height, res.webview_mirror, res.webview_cursor_x,
                                 res.webview_cursor_y, trace);
        } else if (ProcessOverlayEvents(res.overlay, res.dashboard_main, res.session.context(), width, height, trace)) {
            dirty = true;
        }
        if (!res.webview_active && res.hmd_overlay != vr::k_ulOverlayHandleInvalid &&
            ProcessOverlayEvents(res.overlay, res.hmd_overlay, res.session.context(), width, height, trace)) {
            dirty = true;
        }
        process_wheel_input();
        sync_surfaces();

        vr::VREvent_t system_event = {};
        while (res.system != nullptr && res.system->PollNextEvent(&system_event, sizeof(system_event))) {
            if (system_event.eventType == vr::VREvent_Quit) {
                trace.Write("收到 SteamVR 退出事件");
                res.window_state.running = false;
            }
        }
        if (!res.window_state.running) break;

        {
            bool show_dashboard = false;
            {
                EngineShared& shared = Shared();
                std::lock_guard<std::mutex> lock(shared.mutex);
                if (shared.show_dashboard_requested) {
                    shared.show_dashboard_requested = false;
                    show_dashboard = true;
                }
            }
            if (show_dashboard) {
                res.overlay->ShowDashboard(kDashboardKey);
                trace.Write("已请求显示 SteamVR Dashboard 主面板");
            }
        }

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
        if (!res.webview_active && (dirty || now >= next_scheduled_render)) {
            res.session.context()->Update();
            submit_texture();
            dirty = false;
            const double delay = res.session.context()->GetNextUpdateDelay();
            next_scheduled_render = std::isfinite(delay) ? now + std::max(delay, 0.008) : 1e30;
        }
        for (auto& item : res.surfaces) {
            SurfaceRuntime& rt = *item.second;
            if (rt.needs_render || now >= rt.next_scheduled_render) render_surface(rt);
        }
        Sleep(8);
    }

    trace.Write("OpenVR 悬浮窗退出");
    cleanup();
    return VRCP_OK;
}

}  // namespace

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

int32_t RunUiOverlay(const vrcp_config& config) {
    const int32_t code = [&]() { return RunOverlayInternal(config); }();
    bool init_pending = false;
    {
        EngineShared& shared = Shared();
        std::lock_guard<std::mutex> lock(shared.mutex);
        init_pending = !shared.init_done;
        shared.native_context = {};
        shared.hwnd = nullptr;
    }
    if (init_pending) SignalInit(code == VRCP_OK ? VRCP_E_INIT : code);
    SignalExit();
    ClearSurfaces();
    return code;
}

}  // namespace vrcp
