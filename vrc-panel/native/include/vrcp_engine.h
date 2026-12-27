/*
 * VRC Panel 原生引擎的 C ABI。
 *
 * 只保留 OpenVR 后端：加载 openvr_api.dll，渲染本地 Dashboard / HMD 面板、轮盘，
 * 并为其它插件托管通用悬浮 UI surface（RML/RCSS + ViewModel）。
 * 无 VR 设备时的调试由 ovr-mock-plugin 提供的 mock openvr_api.dll 承担。
 *
 * 职责边界：
 *   - 原生只负责 OpenVR 生命周期、D3D11/RmlUi 渲染、输入与通用 surface 管理；
 *   - VRChat API / Pipeline / OSC / 路由表 / 日志监听 / 预设存留在 Kotlin 插件侧；
 *   - 结构体布局唯一来源是本文件，改字段先改这里，再同步 .cpp 与 Kotlin cinterop。
 */
#ifndef VRCP_ENGINE_H
#define VRCP_ENGINE_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(VRCP_ENGINE_BUILD)
#    define VRCP_ENGINE_API __declspec(dllexport)
#  else
#    define VRCP_ENGINE_API
#  endif
#else
#  define VRCP_ENGINE_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define VRCP_OK 0
#define VRCP_E_INVALID_ARG (-1)
#define VRCP_E_NOT_RUNNING (-2)
#define VRCP_E_ALREADY_RUNNING (-3)
#define VRCP_E_NOT_IMPLEMENTED (-4)
#define VRCP_E_INIT (-5)
#define VRCP_E_IO (-6)
#define VRCP_E_NOT_FOUND (-7)

typedef struct vrcp_config {
    char data_dir[520];          /* 插件数据目录（UTF-8） */
    char openvr_dll[520];        /* 手动指定 openvr_api.dll；留空自动从 SteamVR 目录查找 */
    char ui_dir[520];            /* panel.rml / panel.rcss 所在目录（UTF-8） */
    char font_path[520];         /* 指定字体文件；留空自动查找系统 CJK 字体 */
    int32_t overlay_enabled;     /* 非 0 表示启用旧版 HMD 跟随只读悬浮窗（默认关闭） */
    int32_t wheel_enabled;       /* 非 0 启用左 X 径向轮盘（需在 SteamVR 中解绑 VRChat 的左 X 静音） */
    int32_t webview_dashboard;   /* 非 0 时 Dashboard / HMD 悬浮窗显示 Keel WebView 镜像画面，不可用时回退 RmlUi 面板 */
    double overlay_offset_x;     /* HMD 坐标系左右偏移（米） */
    double overlay_offset_y;     /* HMD 坐标系上下偏移（米） */
    double overlay_distance;     /* 到头显距离（米） */
    double overlay_scale;        /* 缩放倍率 */
    double overlay_opacity;      /* 整体不透明度 0.1 ~ 1.0 */
} vrcp_config;

/* 启动 / 停止引擎；start 阻塞到 OpenVR 初始化完成或失败。 */
VRCP_ENGINE_API int32_t vrcp_engine_start(const vrcp_config* config);
VRCP_ENGINE_API int32_t vrcp_engine_stop(void);
VRCP_ENGINE_API int32_t vrcp_engine_is_running(void);
VRCP_ENGINE_API const char* vrcp_engine_last_error(void);

/* ------------------------------------------------------------------------- */
/* 低层逃生口：当前 OpenVR / D3D11 会话的原始指针                              */
/* 调用方每次使用前校验 abi_version 与 generation；引擎重启后旧指针立即失效。   */
/* ------------------------------------------------------------------------- */
#define VRCP_NATIVE_OVERLAY_CONTEXT_VERSION 1

typedef struct vrcp_native_overlay_context {
    uint32_t abi_version;
    uint32_t generation;
    void* vr_system;      /* IVRSystem* */
    void* vr_overlay;     /* IVROverlay* */
    void* vr_input;       /* IVRInput* */
    void* d3d_device;     /* ID3D11Device*，可选 */
    void* d3d_context;    /* ID3D11DeviceContext*，可选，非线程安全 */
} vrcp_native_overlay_context;

VRCP_ENGINE_API int32_t vrcp_engine_get_native_context(vrcp_native_overlay_context* out);

/* 让 SteamVR Dashboard 打开 VRC Panel 主面板（世界内 active 窗口，复用 SteamVR 激光指针）；任意线程可调。 */
VRCP_ENGINE_API int32_t vrcp_engine_show_dashboard(void);

/* ------------------------------------------------------------------------- */
/* 主面板 UI 数据模型（任意线程可调，内部排队到渲染线程应用）                    */
/* ------------------------------------------------------------------------- */

VRCP_ENGINE_API int32_t vrcp_ui_set_account(const char* account);
VRCP_ENGINE_API int32_t vrcp_ui_set_status(const char* status);
VRCP_ENGINE_API int32_t vrcp_ui_set_summary(const char* summary);
VRCP_ENGINE_API int32_t vrcp_ui_set_notice(const char* notice);
VRCP_ENGINE_API int32_t vrcp_ui_set_footer(const char* footer);
VRCP_ENGINE_API int32_t vrcp_ui_set_loading(int32_t loading);

typedef struct vrcp_instance_row {
    char key[192];
    char title[192];
    char meta[192];
    char friends[256];
    char primary_action[32];
    char primary_label[32];
    char secondary_action[32];
    char secondary_label[32];
    char secondary_arg[192];
} vrcp_instance_row;

VRCP_ENGINE_API int32_t vrcp_ui_set_instances(const vrcp_instance_row* rows, int32_t count);
VRCP_ENGINE_API int32_t vrcp_ui_set_empty_hint(const char* title, const char* description);

typedef void (*vrcp_ui_action_callback)(void* user_data, const char* action, const char* arg);
VRCP_ENGINE_API int32_t vrcp_ui_set_action_callback(vrcp_ui_action_callback callback, void* user_data);

/* ------------------------------------------------------------------------- */
/* 通用悬浮 UI Surface（MVVM：View = RML/RCSS，ViewModel = 标量 + 行列表）        */
/* ------------------------------------------------------------------------- */

#define VRCP_SURFACE_INPUT_NONE 0
#define VRCP_SURFACE_INPUT_POINTER 1
#define VRCP_SURFACE_INPUT_TOUCH 2
#define VRCP_SURFACE_INPUT_STEAMVR 3 /* 预留 */

#define VRCP_SCALAR_STRING 0
#define VRCP_SCALAR_NUMBER 1
#define VRCP_SCALAR_BOOL 2

#define VRCP_TOUCH_MOVE 0
#define VRCP_TOUCH_DOWN 1
#define VRCP_TOUCH_UP 2

typedef struct vrcp_surface_desc {
    char key[128];            /* 插件内唯一，如 "vrc-translate.main" */
    char title[192];
    int32_t width;            /* 像素 */
    int32_t height;
    int32_t visible;
    int32_t interactive;
    int32_t click_through;    /* 非 0 表示不参与命中测试/事件穿透 */
    int32_t input_mode;       /* VRCP_SURFACE_INPUT_* */
    double offset_x;          /* HMD 相对变换 */
    double offset_y;
    double distance;
    double scale;
    double opacity;
} vrcp_surface_desc;

/* surface 事件：type = "action" / "pointer" / "touch" / "input"；在渲染线程同步触发。 */
typedef void (*vrcp_surface_event_callback)(void* user_data,
                                            const char* key,
                                            const char* type,
                                            const char* action,
                                            const char* arg,
                                            float x,
                                            float y,
                                            int32_t state);

VRCP_ENGINE_API int32_t vrcp_surface_set_event_callback(vrcp_surface_event_callback callback, void* user_data);

VRCP_ENGINE_API int32_t vrcp_surface_create(const vrcp_surface_desc* desc);
VRCP_ENGINE_API int32_t vrcp_surface_destroy(const char* key);
VRCP_ENGINE_API int32_t vrcp_surface_set_document(const char* key, const char* rml, const char* rcss);

VRCP_ENGINE_API int32_t vrcp_surface_view_model_begin(const char* key);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_scalar(const char* key, const char* name, int32_t kind, const char* text);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_row_begin(const char* key, const char* list_name);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_row_field(const char* key, const char* field, const char* value);
VRCP_ENGINE_API int32_t vrcp_surface_view_model_end(const char* key);

VRCP_ENGINE_API int32_t vrcp_surface_resize(const char* key, int32_t width, int32_t height);
VRCP_ENGINE_API int32_t vrcp_surface_set_transform(const char* key,
                                                   double offset_x,
                                                   double offset_y,
                                                   double distance,
                                                   double scale,
                                                   double opacity);
VRCP_ENGINE_API int32_t vrcp_surface_set_visible(const char* key, int32_t visible);
VRCP_ENGINE_API int32_t vrcp_surface_set_input(const char* key,
                                               int32_t input_mode,
                                               int32_t interactive,
                                               int32_t click_through);
VRCP_ENGINE_API int32_t vrcp_surface_simulate_touch(const char* key, float x, float y, int32_t state);

/* 触觉脉冲：封装 IVRSystem::TriggerHapticPulse；mock 后端在预览窗口回显。 */
VRCP_ENGINE_API int32_t vrcp_haptic_pulse(int32_t hand, double duration_seconds);

/* ------------------------------------------------------------------------- */
/* 轮盘槽位注册表：8 个根扇区（0=右，逆时针每 45° 一个；空项表示该扇区留空）   */
/* ------------------------------------------------------------------------- */

#define VRCP_WHEEL_SLOT_COUNT 8
#define VRCP_WHEEL_CHILD_MAX 32

/* 事件类型：0 = 松开执行后立即关闭轮盘；1 = 多次点击（松开触发但不关闭，可连续点击循环） */
#define VRCP_WHEEL_KIND_SINGLE 0
#define VRCP_WHEEL_KIND_MULTI 1

typedef struct vrcp_wheel_slot {
    char id[64];           /* 注册表项 id；空串表示该扇区留空（不显示、不可选、不触发高亮与震动） */
    char label[64];        /* 扇区主标签（UTF-8） */
    char description[128]; /* 扇区描述文本（UTF-8） */
    char icon[260];        /* 图标名（ui/icons/<icon>.tga）或 32 位 TGA 绝对路径；空串不显示图标 */
    char action[64];       /* 选中时经 action 回调回传的动作名；空串时回退 id */
    char arg[128];         /* 动作参数，可为空 */
    int32_t kind;          /* VRCP_WHEEL_KIND_SINGLE / VRCP_WHEEL_KIND_MULTI */
    int32_t has_submenu;   /* 非 0 时悬停显示外层子菜单；正对槽位默认复用本项作为默认动作 */
} vrcp_wheel_slot;

/* 外层子菜单项：占用父扇区方向外侧的 16 槽位之一（offset=0 正对默认动作，±1..±7 两侧，±8 对面）。 */
typedef struct vrcp_wheel_child {
    int32_t parent_slot;   /* 所属主扇区 0..7 */
    int32_t offset;        /* 相对正对槽位的偏移（半格 22.5°）；0 表示正对主项默认动作 */
    int32_t kind;          /* VRCP_WHEEL_KIND_SINGLE / VRCP_WHEEL_KIND_MULTI */
    char id[64];
    char label[64];
    char description[128];
    char icon[260];
    char action[64];
    char arg[128];
} vrcp_wheel_child;

/* 按扇区槽位索引替换全部 8 项；count < 8 时余下槽位留空，count 超过 8 截断。 */
VRCP_ENGINE_API int32_t vrcp_wheel_set_slots(const vrcp_wheel_slot* slots, int32_t count);

/* 替换全部外层子菜单项（跨父扇区合计最多 VRCP_WHEEL_CHILD_MAX 项）；count = 0 清空。 */
VRCP_ENGINE_API int32_t vrcp_wheel_set_children(const vrcp_wheel_child* children, int32_t count);

/* 主菜单 / 子菜单边界坡强度倍率（1 = 无坡，越大跨层越费力）；自动夹紧到 1~20，任意线程可调。 */
VRCP_ENGINE_API int32_t vrcp_wheel_set_boundary_strength(double strength);

#ifdef __cplusplus
}
#endif

#endif /* VRCP_ENGINE_H */
