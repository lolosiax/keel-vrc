/*
 * OVR Translate 原生引擎的 C ABI。
 *
 * 引擎内部完成：WASAPI 系统音频回环 / 麦克风非独占采集、能量 VAD 分段、
 * whisper.cpp 转写、AUTODL DeepSeek 翻译、OpenVR 悬浮窗渲染与 VRChat OSC 输出。
 * Kotlin 侧只负责生命周期、配置持久化与控制面板。
 */
#ifndef OVRT_ENGINE_H
#define OVRT_ENGINE_H

#include <stdint.h>

#if defined(_WIN32)
#  if defined(OVRT_ENGINE_BUILD)
#    define OVRT_ENGINE_API __declspec(dllexport)
#  else
#    define OVRT_ENGINE_API
#  endif
#else
#  define OVRT_ENGINE_API
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define OVRT_OK 0
#define OVRT_E_INVALID_ARG (-1)
#define OVRT_E_NOT_RUNNING (-2)
#define OVRT_E_ALREADY_RUNNING (-3)
#define OVRT_E_IO (-4)
#define OVRT_E_NETWORK (-5)
#define OVRT_E_TIMEOUT (-6)
#define OVRT_E_LLM (-7)
#define OVRT_E_ASR (-8)

typedef struct ovrt_config {
    char segment_dir[520];
    char whisper_dir[520];
    char whisper_model[520];
    char openvr_dll[520];
    char osc_host[128];
    char llm_base_url[256];
    char llm_path[128];
    char llm_api_key[256];
    char llm_model[128];
    char proxy[256];
    char system_language[16];
    char mic_language[16];
    char mic_target_language[16];
    int32_t osc_port;
    int32_t system_enabled;
    int32_t mic_enabled;
    int32_t overlay_enabled;
    int32_t osc_enabled;
    int32_t llm_timeout_ms;
    int32_t reserved;
    double llm_temperature;
    double overlay_offset_x;
    double overlay_offset_y;
    double overlay_distance;
    double overlay_scale;
    double overlay_opacity;
} ovrt_config;

/* ovrt_config 字符串字段编号；Kotlin 侧通过 ovrt_config_set_text 写入定长数组。 */
#define OVRT_CFG_SEGMENT_DIR 1
#define OVRT_CFG_WHISPER_DIR 2
#define OVRT_CFG_WHISPER_MODEL 3
#define OVRT_CFG_OPENVR_DLL 4
#define OVRT_CFG_OSC_HOST 5
#define OVRT_CFG_LLM_BASE_URL 6
#define OVRT_CFG_LLM_PATH 7
#define OVRT_CFG_LLM_API_KEY 8
#define OVRT_CFG_LLM_MODEL 9
#define OVRT_CFG_PROXY 10
#define OVRT_CFG_SYSTEM_LANGUAGE 11
#define OVRT_CFG_MIC_LANGUAGE 12
#define OVRT_CFG_MIC_TARGET_LANGUAGE 13

/* 初始化配置默认值（全零 + 默认端口 / 开关 / 超时）。 */
OVRT_ENGINE_API void ovrt_config_init(ovrt_config* config);

/* 写入一个字符串字段；field 取 OVRT_CFG_* 常量。 */
OVRT_ENGINE_API void ovrt_config_set_text(ovrt_config* config, int32_t field, const char* value);

/* 文件 / 目录存在性与递归建目录。 */
OVRT_ENGINE_API int32_t ovrt_path_exists(const char* path);
OVRT_ENGINE_API int32_t ovrt_ensure_directory(const char* path);

/* 启动引擎：拉起采集、管线、悬浮窗三个后台线程后立即返回。 */
OVRT_ENGINE_API int32_t ovrt_engine_start(const ovrt_config* config);

/* 停止引擎并等待后台线程退出。 */
OVRT_ENGINE_API int32_t ovrt_engine_stop(void);

OVRT_ENGINE_API int32_t ovrt_engine_is_running(void);

/* 运行期更新配置（开关、模型路径、LLM 配置等），下一次读取即生效。 */
OVRT_ENGINE_API void ovrt_engine_update_config(const ovrt_config* config);

/* 当前状态与最近翻译历史的 JSON 快照；指针在下次调用前有效。 */
OVRT_ENGINE_API const char* ovrt_engine_status_json(void);

/* 最近一次错误的 UTF-8 文案，没有错误时为空串。 */
OVRT_ENGINE_API const char* ovrt_engine_last_error(void);

/* 插件侧状态提示（例如「正在下载 ASR 模型」），显示在面板状态栏。 */
OVRT_ENGINE_API void ovrt_engine_set_note(const char* text);

/* 用给定配置直接翻译一段文本，用于面板「测试连接」；成功返回 0。 */
OVRT_ENGINE_API int32_t ovrt_engine_test_translate(
    const ovrt_config* config,
    const char* text,
    char* out,
    int32_t out_capacity);

/* 通过 WinHTTP 下载文件到 dest_path；proxy 形如 http://127.0.0.1:7890，可为空。 */
OVRT_ENGINE_API int32_t ovrt_download_file(
    const char* url,
    const char* dest_path,
    const char* proxy,
    char* out,
    int32_t out_capacity);

/* 发送 VRChat 聊天框 OSC 消息（/chatbox/input）。 */
OVRT_ENGINE_API int32_t ovrt_osc_send_chatbox(
    const char* host,
    int32_t port,
    const char* text,
    int32_t immediate,
    int32_t sound);

#ifdef __cplusplus
}
#endif

#endif /* OVRT_ENGINE_H */
