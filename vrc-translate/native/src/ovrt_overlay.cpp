#include "internal.h"

#include <d3d11.h>
#include <dxgi.h>
#include <wrl/client.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "openvr.h"

using Microsoft::WRL::ComPtr;

namespace {

constexpr int kOverlayWidth = 1024;
constexpr int kOverlayHeight = 512;
/* 悬浮窗默认参数；实际值由面板滑块写入 ovrt_config，运行期实时生效 */
constexpr float kOverlayBaseWidthMeters = 1.05f;
constexpr float kDefaultOverlayAlpha = 0.58f;
constexpr float kDefaultOverlayDistance = 1.35f;

float OverlayWidthMeters(const ovrt_config& config) {
    float scale = static_cast<float>(config.overlay_scale);
    if (scale <= 0.0f) scale = 1.0f;
    scale = std::clamp(scale, 0.4f, 2.5f);
    return kOverlayBaseWidthMeters * scale;
}

float OverlayAlpha(const ovrt_config& config) {
    float alpha = static_cast<float>(config.overlay_opacity);
    if (alpha <= 0.0f) alpha = kDefaultOverlayAlpha;
    return std::clamp(alpha, 0.1f, 1.0f);
}

float OverlayDistance(const ovrt_config& config) {
    float distance = static_cast<float>(config.overlay_distance);
    if (distance <= 0.0f) distance = kDefaultOverlayDistance;
    return std::clamp(distance, 0.5f, 3.0f);
}

using InitInternalFn = uint32_t (*)(vr::EVRInitError*, vr::EVRApplicationType, const char*);
using ShutdownInternalFn = void (*)();
using GetGenericInterfaceFn = void* (*)(const char*, vr::EVRInitError*);
using GetErrorStringFn = const char* (*)(vr::EVRInitError);

struct OpenVrApi {
    HMODULE module = nullptr;
    InitInternalFn init_internal = nullptr;
    ShutdownInternalFn shutdown_internal = nullptr;
    GetGenericInterfaceFn get_interface = nullptr;
    GetErrorStringFn error_string = nullptr;

    bool loaded() const {
        return module != nullptr && init_internal != nullptr && shutdown_internal != nullptr &&
               get_interface != nullptr;
    }

    void reset() {
        if (module != nullptr) {
            FreeLibrary(module);
        }
        *this = OpenVrApi{};
    }
};

bool FileExistsWide(const std::wstring& path) {
    DWORD attributes = GetFileAttributesW(path.c_str());
    return attributes != INVALID_FILE_ATTRIBUTES && (attributes & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::wstring NormalizeSlashes(std::wstring path) {
    for (wchar_t& c : path) {
        if (c == L'/') c = L'\\';
    }
    return path;
}

std::wstring TrimWide(const std::wstring& text) {
    size_t begin = 0;
    while (begin < text.size() && (text[begin] == L' ' || text[begin] == L'\t' || text[begin] == L'"')) {
        ++begin;
    }
    size_t end = text.size();
    while (end > begin && (text[end - 1] == L' ' || text[end - 1] == L'\t' || text[end - 1] == L'"')) {
        --end;
    }
    return text.substr(begin, end - begin);
}

std::wstring ReadRegistryString(HKEY root, const wchar_t* subkey, const wchar_t* value) {
    HKEY key = nullptr;
    if (RegOpenKeyExW(root, subkey, 0, KEY_READ, &key) != ERROR_SUCCESS) return std::wstring();
    wchar_t buffer[1024] = {};
    DWORD size = sizeof(buffer);
    DWORD type = 0;
    std::wstring result;
    if (RegQueryValueExW(key, value, nullptr, &type, reinterpret_cast<LPBYTE>(buffer), &size) == ERROR_SUCCESS &&
        (type == REG_SZ || type == REG_EXPAND_SZ)) {
        result = TrimWide(std::wstring(buffer));
    }
    RegCloseKey(key);
    return result;
}

void AppendSteamLibraryPaths(const std::wstring& steam_path, std::vector<std::wstring>& libraries) {
    libraries.push_back(steam_path);
    std::wstring vdf_path = steam_path + L"\\steamapps\\libraryfolders.vdf";
    FILE* file = nullptr;
    if (_wfopen_s(&file, vdf_path.c_str(), L"rb") != 0 || file == nullptr) return;
    fseek(file, 0, SEEK_END);
    long length = ftell(file);
    fseek(file, 0, SEEK_SET);
    if (length <= 0 || length > 1024 * 1024) {
        fclose(file);
        return;
    }
    std::string text(static_cast<size_t>(length), '\0');
    fread(text.data(), 1, text.size(), file);
    fclose(file);
    size_t position = 0;
    while (true) {
        size_t found = text.find("\"path\"", position);
        if (found == std::string::npos) break;
        size_t quote_start = text.find('"', found + 6);
        if (quote_start == std::string::npos) break;
        size_t quote_end = text.find('"', quote_start + 1);
        if (quote_end == std::string::npos) break;
        std::string raw = text.substr(quote_start + 1, quote_end - quote_start - 1);
        std::wstring wide = NormalizeSlashes(Utf8ToWideEngine(raw));
        if (!wide.empty()) libraries.push_back(wide);
        position = quote_end + 1;
    }
}

std::wstring FindOpenVrDll(const std::string& configured) {
    if (!configured.empty()) {
        std::wstring wide = NormalizeSlashes(Utf8ToWideEngine(configured));
        if (FileExistsWide(wide)) return wide;
    }

    std::vector<std::wstring> candidates;
    const wchar_t* registry_keys[] = {
        L"Software\\Valve\\Steam",
        L"Software\\WOW6432Node\\Valve\\Steam",
    };
    for (const wchar_t* key : registry_keys) {
        std::wstring steam_path = NormalizeSlashes(ReadRegistryString(HKEY_CURRENT_USER, key, L"SteamPath"));
        if (steam_path.empty()) {
            steam_path = NormalizeSlashes(ReadRegistryString(HKEY_LOCAL_MACHINE, key, L"InstallPath"));
        }
        if (steam_path.empty()) continue;
        std::vector<std::wstring> libraries;
        AppendSteamLibraryPaths(steam_path, libraries);
        for (const std::wstring& library : libraries) {
            std::wstring dll = library + L"\\steamapps\\common\\SteamVR\\bin\\win64\\openvr_api.dll";
            if (FileExistsWide(dll)) return dll;
        }
    }

    const wchar_t* drives[] = {L"C:", L"D:", L"E:", L"F:", L"G:"};
    for (const wchar_t* drive : drives) {
        std::wstring dll = std::wstring(drive) +
                            L"\\Program Files (x86)\\Steam\\steamapps\\common\\SteamVR\\bin\\win64\\openvr_api.dll";
        if (FileExistsWide(dll)) return dll;
    }

    wchar_t local_app_data[MAX_PATH] = {};
    if (GetEnvironmentVariableW(L"LOCALAPPDATA", local_app_data, MAX_PATH) > 0) {
        std::wstring dll = std::wstring(local_app_data) + L"\\VRCOSC\\current\\openvr_api.dll";
        if (FileExistsWide(dll)) return dll;
    }
    return std::wstring();
}

OpenVrApi LoadOpenVrApi(const std::string& configured, std::string& error) {
    OpenVrApi api;
    std::wstring path = FindOpenVrDll(configured);
    HMODULE module = nullptr;
    if (!path.empty()) {
        module = LoadLibraryExW(path.c_str(), nullptr, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
        if (module == nullptr) module = LoadLibraryW(path.c_str());
    }
    if (module == nullptr) {
        module = LoadLibraryW(L"openvr_api.dll");
    }
    if (module == nullptr) {
        error = "未找到 openvr_api.dll（请安装 SteamVR，或在设置中指定 openvr_api.dll 路径）";
        return api;
    }
    api.module = module;
    api.init_internal = reinterpret_cast<InitInternalFn>(GetProcAddress(module, "VR_InitInternal2"));
    if (api.init_internal == nullptr) {
        api.init_internal = reinterpret_cast<InitInternalFn>(GetProcAddress(module, "VR_InitInternal"));
    }
    api.shutdown_internal = reinterpret_cast<ShutdownInternalFn>(GetProcAddress(module, "VR_ShutdownInternal"));
    api.get_interface = reinterpret_cast<GetGenericInterfaceFn>(GetProcAddress(module, "VR_GetGenericInterface"));
    api.error_string = reinterpret_cast<GetErrorStringFn>(GetProcAddress(module, "VR_GetVRInitErrorAsEnglishDescription"));
    if (!api.loaded()) {
        error = "openvr_api.dll 缺少 VR_InitInternal / VR_GetGenericInterface 导出";
        api.reset();
    }
    return api;
}

struct OverlaySession {
    OpenVrApi api;
    bool vr_initialized = false;
    vr::IVRSystem* system = nullptr;
    vr::IVROverlay* overlay = nullptr;
    vr::VROverlayHandle_t handle = vr::k_ulOverlayHandleInvalid;
    bool shown = false;
    bool texture_uploaded = false;
    uint32_t rendered_revision = 0xFFFFFFFFu;
    float applied_width = -1.0f;
    float applied_alpha = -1.0f;

    ComPtr<ID3D11Device> device;
    ComPtr<ID3D11DeviceContext> context;
    ComPtr<ID3D11Texture2D> texture;
    HDC memory_dc = nullptr;
    HBITMAP bitmap = nullptr;
    HGDIOBJ old_bitmap = nullptr;
    void* pixels = nullptr;

    void Release() {
        if (memory_dc != nullptr) {
            if (old_bitmap != nullptr) SelectObject(memory_dc, old_bitmap);
            DeleteDC(memory_dc);
            memory_dc = nullptr;
            old_bitmap = nullptr;
        }
        if (bitmap != nullptr) {
            DeleteObject(bitmap);
            bitmap = nullptr;
            pixels = nullptr;
        }
        if (overlay != nullptr && handle != vr::k_ulOverlayHandleInvalid) {
            overlay->DestroyOverlay(handle);
        }
        handle = vr::k_ulOverlayHandleInvalid;
        texture_uploaded = false;
        texture.Reset();
        context.Reset();
        device.Reset();
        system = nullptr;
        overlay = nullptr;
        shown = false;
        if (vr_initialized && api.shutdown_internal != nullptr) {
            api.shutdown_internal();
        }
        vr_initialized = false;
        api.reset();
    }
};

bool CreateDeviceOnAdapter(vr::IVRSystem* system, ComPtr<ID3D11Device>& device,
                           ComPtr<ID3D11DeviceContext>& context) {
    int32_t adapter_index = -1;
    if (system != nullptr) {
        system->GetDXGIOutputInfo(&adapter_index);
    }
    D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_0, D3D_FEATURE_LEVEL_10_1};
    D3D_FEATURE_LEVEL chosen{};

    auto create_default = [&]() -> bool {
        HRESULT hr = D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr,
                                       D3D11_CREATE_DEVICE_BGRA_SUPPORT, levels,
                                       static_cast<UINT>(sizeof(levels) / sizeof(levels[0])),
                                       D3D11_SDK_VERSION, &device, &chosen, &context);
        return SUCCEEDED(hr);
    };

    if (adapter_index >= 0) {
        ComPtr<IDXGIFactory1> factory;
        if (SUCCEEDED(CreateDXGIFactory1(IID_PPV_ARGS(&factory)))) {
            ComPtr<IDXGIAdapter> adapter;
            if (SUCCEEDED(factory->EnumAdapters(static_cast<UINT>(adapter_index), &adapter))) {
                HRESULT hr = D3D11CreateDevice(
                    adapter.Get(), D3D_DRIVER_TYPE_UNKNOWN, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                    levels, static_cast<UINT>(sizeof(levels) / sizeof(levels[0])),
                    D3D11_SDK_VERSION, &device, &chosen, &context);
                if (SUCCEEDED(hr)) return true;
            }
        }
    }
    return create_default();
}

bool CreateRenderTargets(OverlaySession& session) {
    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = kOverlayWidth;
    desc.Height = kOverlayHeight;
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
    if (FAILED(session.device->CreateTexture2D(&desc, nullptr, &session.texture))) return false;

    session.memory_dc = CreateCompatibleDC(nullptr);
    if (session.memory_dc == nullptr) return false;
    BITMAPINFO info{};
    info.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    info.bmiHeader.biWidth = kOverlayWidth;
    info.bmiHeader.biHeight = -kOverlayHeight;
    info.bmiHeader.biPlanes = 1;
    info.bmiHeader.biBitCount = 32;
    info.bmiHeader.biCompression = BI_RGB;
    session.bitmap = CreateDIBSection(session.memory_dc, &info, DIB_RGB_COLORS, &session.pixels, nullptr, 0);
    if (session.bitmap == nullptr || session.pixels == nullptr) return false;
    session.old_bitmap = SelectObject(session.memory_dc, session.bitmap);
    return true;
}

bool ConnectOpenVr(OverlaySession& session, const ovrt_config& config, std::string& error) {
    session.Release();
    session.api = LoadOpenVrApi(ConfigField(config.openvr_dll, sizeof(config.openvr_dll)), error);
    if (!session.api.loaded()) return false;

    vr::EVRInitError init_error = vr::VRInitError_None;
    session.api.init_internal(&init_error, vr::VRApplication_Overlay, nullptr);
    session.vr_initialized = init_error == vr::VRInitError_None;
    if (init_error != vr::VRInitError_None) {
        const char* desc = session.api.error_string != nullptr ? session.api.error_string(init_error) : nullptr;
        char buffer[256];
        snprintf(buffer, sizeof(buffer), "SteamVR 初始化失败（%s）",
                 desc != nullptr ? desc : "运行时未启动或头显未连接");
        error = buffer;
        session.Release();
        return false;
    }

    vr::EVRInitError interface_error = vr::VRInitError_None;
    session.system = reinterpret_cast<vr::IVRSystem*>(
        session.api.get_interface(vr::IVRSystem_Version, &interface_error));
    session.overlay = reinterpret_cast<vr::IVROverlay*>(
        session.api.get_interface(vr::IVROverlay_Version, &interface_error));
    if (session.system == nullptr || session.overlay == nullptr) {
        error = "获取 OpenVR 接口失败（SteamVR 版本不兼容）";
        session.Release();
        return false;
    }

    if (!CreateDeviceOnAdapter(session.system, session.device, session.context)) {
        error = "创建 D3D11 设备失败（OpenVR 悬浮窗不可用）";
        session.Release();
        return false;
    }
    if (!CreateRenderTargets(session)) {
        error = "创建悬浮窗纹理失败";
        session.Release();
        return false;
    }

    vr::EVROverlayError overlay_error = session.overlay->CreateOverlay(
        "moe.lolosia.ovrtranslate.overlay", "OVR Translate", &session.handle);
    if (overlay_error == vr::VROverlayError_KeyInUse) {
        overlay_error = session.overlay->FindOverlay(
            "moe.lolosia.ovrtranslate.overlay", &session.handle);
    }
    if (overlay_error != vr::VROverlayError_None) {
        error = std::string("创建 OpenVR 悬浮窗失败（") +
                session.overlay->GetOverlayErrorNameFromEnum(overlay_error) + "）";
        session.Release();
        return false;
    }

    session.applied_width = OverlayWidthMeters(config);
    session.applied_alpha = OverlayAlpha(config);
    session.overlay->SetOverlayWidthInMeters(session.handle, session.applied_width);
    session.overlay->SetOverlayAlpha(session.handle, session.applied_alpha);
    session.overlay->SetOverlayInputMethod(session.handle, vr::VROverlayInputMethod_None);
    session.overlay->SetOverlaySortOrder(session.handle, 100);
    vr::VRTextureBounds_t bounds{0.0f, 0.0f, 1.0f, 1.0f};
    session.overlay->SetOverlayTextureBounds(session.handle, &bounds);
    session.texture_uploaded = false;
    session.rendered_revision = 0xFFFFFFFFu;
    session.shown = false;
    error.clear();
    return true;
}

void DrawTextBlock(HDC dc, const std::wstring& text, int x, int y, int width, int height,
                   int font_height, int weight, COLORREF color) {
    if (text.empty() || height <= 0) return;
    HFONT font = CreateFontW(-font_height, 0, 0, 0, weight, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
                             OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                             DEFAULT_PITCH | FF_DONTCARE, L"Microsoft YaHei UI");
    HGDIOBJ old_font = SelectObject(dc, font);
    SetBkMode(dc, TRANSPARENT);
    SetTextColor(dc, color);
    RECT rect{x, y, x + width, y + height};
    DrawTextW(dc, text.c_str(), -1, &rect, DT_WORDBREAK | DT_END_ELLIPSIS | DT_NOPREFIX);
    SelectObject(dc, old_font);
    DeleteObject(font);
}

bool RenderOverlayTexture(OverlaySession& session) {
    if (session.pixels == nullptr || session.memory_dc == nullptr) return false;

    auto* pixels = static_cast<uint32_t*>(session.pixels);
    const uint32_t background = 0xFF14161C; /* BGRA：深色半透明底 */
    std::fill(pixels, pixels + kOverlayWidth * kOverlayHeight, background);

    std::vector<HistoryItemInternal> system_items;
    {
        std::lock_guard<std::mutex> lock(g_engine.history_lock);
        for (auto it = g_engine.history.rbegin(); it != g_engine.history.rend(); ++it) {
            if (it->channel == "system") {
                system_items.push_back(*it);
                if (system_items.size() >= 2) break;
            }
        }
    }

    HDC dc = session.memory_dc;
    const int margin = 40;
    const int content_width = kOverlayWidth - margin * 2;

    DrawTextBlock(dc, L"OVR Translate", margin, 20, 360, 40, 24, FW_BOLD, RGB(124, 165, 255));
    DrawTextBlock(dc, L"实时同传 · 系统音频 → 中文", kOverlayWidth - 400 - margin, 22, 400, 36, 20,
                  FW_NORMAL, RGB(140, 150, 168));
    HPEN pen = CreatePen(PS_SOLID, 1, RGB(45, 52, 66));
    HGDIOBJ old_pen = SelectObject(dc, pen);
    MoveToEx(dc, margin, 62, nullptr);
    LineTo(dc, kOverlayWidth - margin, 62);
    SelectObject(dc, old_pen);
    DeleteObject(pen);

    if (system_items.empty()) {
        DrawTextBlock(dc, L"等待系统音频…", margin, 190, content_width, 80, 38, FW_NORMAL,
                      RGB(150, 160, 178));
    } else {
        const HistoryItemInternal& newest = system_items[0];
        DrawTextBlock(dc, Utf8ToWideEngine(newest.original), margin, 78, content_width, 78, 26,
                      FW_NORMAL, RGB(178, 188, 204));
        DrawTextBlock(dc, Utf8ToWideEngine(newest.translated), margin, 158, content_width, 220, 42,
                      FW_BOLD, RGB(250, 252, 255));
        if (system_items.size() > 1) {
            const HistoryItemInternal& previous = system_items[1];
            std::wstring line = Utf8ToWideEngine(previous.translated);
            DrawTextBlock(dc, line, margin, 396, content_width, 90, 24, FW_NORMAL,
                          RGB(140, 150, 166));
        }
    }

    for (int i = 0; i < kOverlayWidth * kOverlayHeight; ++i) {
        pixels[i] |= 0xFF000000u;
    }

    session.context->UpdateSubresource(session.texture.Get(), 0, nullptr, session.pixels,
                                       kOverlayWidth * 4, 0);
    vr::Texture_t texture{};
    texture.handle = session.texture.Get();
    texture.eType = vr::TextureType_DirectX;
    texture.eColorSpace = vr::ColorSpace_Gamma;
    vr::EVROverlayError error = session.overlay->SetOverlayTexture(session.handle, &texture);
    if (error != vr::VROverlayError_None) return false;
    session.texture_uploaded = true;
    return true;
}

bool UpdateOverlayTransform(OverlaySession& session, const ovrt_config& config) {
    if (session.system == nullptr || session.overlay == nullptr) return false;
    vr::TrackedDevicePose_t poses[vr::k_unMaxTrackedDeviceCount] = {};
    session.system->GetDeviceToAbsoluteTrackingPose(vr::TrackingUniverseStanding, 0.0f, poses,
                                                    vr::k_unMaxTrackedDeviceCount);
    const vr::TrackedDevicePose_t& hmd = poses[vr::k_unTrackedDeviceIndex_Hmd];
    vr::HmdMatrix34_t transform{};
    if (hmd.bPoseIsValid) {
        const vr::HmdMatrix34_t& pose = hmd.mDeviceToAbsoluteTracking;
        const float lx = static_cast<float>(std::clamp(config.overlay_offset_x, -1.5, 1.5));
        const float ly = static_cast<float>(std::clamp(config.overlay_offset_y, -1.5, 1.5));
        const float lz = -OverlayDistance(config);
        transform = pose;
        transform.m[0][3] = pose.m[0][0] * lx + pose.m[0][1] * ly + pose.m[0][2] * lz + pose.m[0][3];
        transform.m[1][3] = pose.m[1][0] * lx + pose.m[1][1] * ly + pose.m[1][2] * lz + pose.m[1][3];
        transform.m[2][3] = pose.m[2][0] * lx + pose.m[2][1] * ly + pose.m[2][2] * lz + pose.m[2][3];
    } else {
        transform.m[0][0] = 1.0f;
        transform.m[1][1] = 1.0f;
        transform.m[2][2] = 1.0f;
        transform.m[0][3] = 0.0f;
        transform.m[1][3] = 1.55f;
        transform.m[2][3] = -1.5f;
    }
    vr::EVROverlayError error =
        session.overlay->SetOverlayTransformAbsolute(session.handle, vr::TrackingUniverseStanding, &transform);
    return error == vr::VROverlayError_None;
}

}  // namespace

void OverlayThreadMain() {
    HRESULT com = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    OverlaySession session;
    auto next_connect = std::chrono::steady_clock::now();
    auto last_transform = std::chrono::steady_clock::now() - std::chrono::seconds(1);

    while (g_engine.running.load()) {
        bool connected = session.overlay != nullptr && session.handle != vr::k_ulOverlayHandleInvalid;
        if (!connected) {
            g_engine.overlay_connected.store(false);
            auto now = std::chrono::steady_clock::now();
            if (now < next_connect) {
                Sleep(50);
                continue;
            }
            ovrt_config config = SnapshotConfig();
            if (config.overlay_enabled == 0) {
                SetOverlayError("");
                Sleep(200);
                continue;
            }
            std::string error;
            if (!ConnectOpenVr(session, config, error)) {
                SetOverlayError(error);
                next_connect = now + std::chrono::seconds(4);
                Sleep(50);
                continue;
            }
            SetOverlayError("");
            g_engine.overlay_connected.store(true);
            continue;
        }

        ovrt_config config = SnapshotConfig();
        if (config.overlay_enabled == 0) {
            if (session.shown) {
                session.overlay->HideOverlay(session.handle);
                session.shown = false;
            }
            Sleep(100);
            continue;
        }

        /* 面板滑块调整后实时应用缩放与不透明度 */
        const float desired_width = OverlayWidthMeters(config);
        if (std::fabs(desired_width - session.applied_width) > 0.001f) {
            session.overlay->SetOverlayWidthInMeters(session.handle, desired_width);
            session.applied_width = desired_width;
        }
        const float desired_alpha = OverlayAlpha(config);
        if (std::fabs(desired_alpha - session.applied_alpha) > 0.001f) {
            session.overlay->SetOverlayAlpha(session.handle, desired_alpha);
            session.applied_alpha = desired_alpha;
        }

        if (!session.shown) {
            vr::EVROverlayError show_error = session.overlay->ShowOverlay(session.handle);
            if (show_error != vr::VROverlayError_None) {
                SetOverlayError("显示 OpenVR 悬浮窗失败");
                session.Release();
                g_engine.overlay_connected.store(false);
                next_connect = std::chrono::steady_clock::now() + std::chrono::seconds(2);
                continue;
            }
            session.shown = true;
        }

        vr::VREvent_t event{};
        bool quit = false;
        while (session.system->PollNextEvent(&event, sizeof(event))) {
            if (event.eventType == vr::VREvent_Quit) {
                quit = true;
            }
        }
        if (quit) {
            session.Release();
            g_engine.overlay_connected.store(false);
            SetOverlayError("SteamVR 已退出，等待重新连接");
            next_connect = std::chrono::steady_clock::now() + std::chrono::seconds(2);
            continue;
        }

        auto now = std::chrono::steady_clock::now();
        if (now - last_transform >= std::chrono::milliseconds(33)) {
            if (!UpdateOverlayTransform(session, config)) {
                SetOverlayError("更新 OpenVR 悬浮窗位姿失败");
                session.Release();
                g_engine.overlay_connected.store(false);
                next_connect = now + std::chrono::seconds(2);
                continue;
            }
            last_transform = now;
        }

        uint32_t revision = g_engine.overlay_revision.load();
        if (!session.texture_uploaded || revision != session.rendered_revision) {
            if (!RenderOverlayTexture(session)) {
                SetOverlayError("上传 OpenVR 悬浮窗纹理失败");
                session.Release();
                g_engine.overlay_connected.store(false);
                next_connect = std::chrono::steady_clock::now() + std::chrono::seconds(2);
                continue;
            }
            session.rendered_revision = revision;
        }
        Sleep(16);
    }

    session.Release();
    g_engine.overlay_connected.store(false);
    if (SUCCEEDED(com)) CoUninitialize();
}
