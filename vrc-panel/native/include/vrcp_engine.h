/*
 * VRC Panel 原生引擎的 C ABI。
 *
 * 阶段目标：用 Win32 + D3D11 + RmlUi 打开桌面预览窗口，临时替代 OpenVR 悬浮窗；
 * 后续在同一套模型/动作协议上补 OpenVR Overlay 与 VR 输入，Kotlin 侧无需改调用方式。
 *
 * 职责边界：
 *   - 原生只负责窗口/渲染/输入与 RmlUi 数据模型；
 *   - VRChat API / Pipeline / OSC / 日志监听 / 预设存留在 Kotlin 插件侧；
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

/* display_mode：0 按默认（桌面窗口）；1 桌面预览窗口；2 OpenVR 悬浮窗（后续实现） */
#define VRCP_DISPLAY_DEFAULT 0
#define VRCP_DISPLAY_WINDOW 1
#define VRCP_DISPLAY_OPENVR 2

typedef struct vrcp_config {
    char data_dir[520];          /* 插件数据目录（UTF-8） */
    char openvr_dll[520];        /* 手动指定 openvr_api.dll；留空自动从 SteamVR 目录查找 */
    char ui_dir[520];            /* panel.rml / panel.rcss 所在目录（UTF-8） */
    char font_path[520];         /* 指定字体文件；留空自动查找系统 CJK 字体 */
    char osc_host[128];          /* VRChat OSC 目标地址，默认 127.0.0.1 */
    int32_t osc_port;            /* VRChat OSC 输入端口，默认 9000 */
    int32_t overlay_enabled;     /* 非 0 表示启用悬浮窗 */
    int32_t display_mode;        /* VRCP_DISPLAY_* */
    int32_t window_width;        /* 桌面窗口逻辑宽度（dp），<=0 用默认 1120 */
    int32_t window_height;       /* 桌面窗口逻辑高度（dp），<=0 用默认 760 */
    int32_t wheel_enabled;       /* 非 0 启用左 X 径向轮盘（需在 SteamVR 中解绑 VRChat 的左 X 静音） */
    double overlay_offset_x;     /* HMD 坐标系左右偏移（米） */
    double overlay_offset_y;     /* HMD 坐标系上下偏移（米） */
    double overlay_distance;     /* 到头显距离（米） */
    double overlay_scale;        /* 缩放倍率 */
    double overlay_opacity;      /* 整体不透明度 0.1 ~ 1.0 */
} vrcp_config;

/* 启动 / 停止引擎；start 阻塞到窗口线程完成初始化或失败。 */
VRCP_ENGINE_API int32_t vrcp_engine_start(const vrcp_config* config);
VRCP_ENGINE_API int32_t vrcp_engine_stop(void);
VRCP_ENGINE_API int32_t vrcp_engine_is_running(void);
VRCP_ENGINE_API const char* vrcp_engine_last_error(void);

/* ------------------------------------------------------------------------- */
/* 悬浮窗 UI 数据模型（任意线程可调，内部排队到窗口线程应用）                    */
/* ------------------------------------------------------------------------- */

/* 顶部账号标签（如「未登录」或显示名）。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_account(const char* account);
/* 状态行（如「已连接 VRChat API」）。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_status(const char* status);
/* 汇总信息（如「在线 12 · 实例 4」）。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_summary(const char* summary);
/* 提示 / 错误条；空串表示隐藏。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_notice(const char* notice);
/* 底部说明（OSC、模式等）。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_footer(const char* footer);
/* 是否显示「正在加载」占位。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_loading(int32_t loading);

/* 列表行：好友页每行一个实例，换装页每行一个预设；按钮动作由行自带。 */
typedef struct vrcp_instance_row {
    char key[192];               /* 主按钮动作参数（实例 location / 预设 id 等） */
    char title[192];             /* 主标题（世界名 / 预设名） */
    char meta[192];              /* 副标题（实例类型·地区·好友数 / 参数数量） */
    char friends[256];           /* 第三行摘要（好友昵称 / 参数值摘要） */
    char primary_action[32];     /* 主按钮动作名，例如 join / apply-preset */
    char primary_label[32];      /* 主按钮文字，例如 加入 / 应用 */
    char secondary_action[32];   /* 次按钮动作名，例如 request-invite / delete-preset */
    char secondary_label[32];    /* 次按钮文字，例如 求邀 / 删除 */
    char secondary_arg[192];     /* 次按钮动作参数（可为空） */
} vrcp_instance_row;

/* 覆盖列表；rows 为空或 count<=0 表示清空。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_instances(const vrcp_instance_row* rows, int32_t count);

/* 列表为空时的提示标题与说明（切换好友 / 换装页时由插件设置）。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_empty_hint(const char* title, const char* description);

/* 窗口内按钮动作回调；action 为动作名，arg 为附加参数（没有时为空串）。 */
typedef void (*vrcp_ui_action_callback)(void* user_data, const char* action, const char* arg);

/* 注册动作回调；在窗口线程同步触发，回调内不要做阻塞操作。 */
VRCP_ENGINE_API int32_t vrcp_ui_set_action_callback(vrcp_ui_action_callback callback, void* user_data);

#ifdef __cplusplus
}
#endif

#endif /* VRCP_ENGINE_H */
