/*
 * WebView2 控制面板外壳的 C ABI。
 *
 * 外壳只做三件事：Win32 窗口 + WebView2 + JSON 桥；状态和启停转发给
 * `ovrt_engine.dll`，设置落盘与命令执行经回调交回 keel 插件。
 */
#ifndef OVRT_WEBVIEW_H
#define OVRT_WEBVIEW_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(OVRT_WEBVIEW_BUILD)
#    define OVRT_WEBVIEW_API __declspec(dllexport)
#  else
#    define OVRT_WEBVIEW_API
#  endif
#else
#  define OVRT_WEBVIEW_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define OVRT_WEBVIEW_OK 0
#define OVRT_WEBVIEW_E_INVALID_ARG (-1)
#define OVRT_WEBVIEW_E_CAPTURE (-2)
#define OVRT_WEBVIEW_E_RUNTIME (-3)
#define OVRT_WEBVIEW_E_INIT (-4)
#define OVRT_WEBVIEW_E_WINDOW (-5)
#define OVRT_WEBVIEW_E_ALREADY_RUNNING (-6)
#define OVRT_WEBVIEW_E_NOT_RUNNING (-7)
#define OVRT_WEBVIEW_E_TIMEOUT (-8)

typedef struct ovrt_webview_config {
    const char* native_dir;
    const char* web_dir;
    const char* data_dir;
    int32_t width;
    int32_t height;
    int32_t min_width;
    int32_t min_height;
    int32_t enable_devtools;
    int32_t reserved;
    void (*open_console)(void* user_data);
    void* open_console_user;
    const char* settings_json;
    void (*save_settings)(const char* json, void* user_data);
    void* save_settings_user;
    void (*send_command)(const char* json, void* user_data);
    void* send_command_user;
} ovrt_webview_config;

OVRT_WEBVIEW_API int32_t ovrt_webview_start(const ovrt_webview_config* config);
OVRT_WEBVIEW_API int32_t ovrt_webview_stop(void);
OVRT_WEBVIEW_API int32_t ovrt_webview_is_running(void);
OVRT_WEBVIEW_API int32_t ovrt_webview_show(void);
OVRT_WEBVIEW_API const char* ovrt_webview_last_error(void);

#ifdef __cplusplus
}
#endif

#endif /* OVRT_WEBVIEW_H */
