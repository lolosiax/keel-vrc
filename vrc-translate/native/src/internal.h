#pragma once

#include "ovrt_engine.h"

#include <windows.h>

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

struct Segment {
    int32_t source = 0; /* 0 = 系统音频，1 = 麦克风 */
    std::string wav_path;
    int32_t duration_ms = 0;
};

struct HistoryItemInternal {
    std::string time;
    std::string channel;
    std::string language;
    std::string original;
    std::string translated;
    std::string status;
};

struct EngineState {
    std::mutex lifecycle_lock;

    std::mutex config_lock;
    ovrt_config config{};

    std::atomic<bool> running{false};

    std::atomic<bool> overlay_connected{false};
    std::atomic<bool> system_capturing{false};
    std::atomic<bool> mic_capturing{false};
    std::atomic<uint64_t> segments{0};
    std::atomic<uint64_t> translations{0};
    std::atomic<uint64_t> osc_sent{0};
    std::atomic<uint32_t> overlay_revision{0};

    std::mutex status_lock;
    std::string overlay_error;
    std::string system_error;
    std::string mic_error;
    std::string last_error;
    std::string note;

    std::mutex history_lock;
    std::vector<HistoryItemInternal> history;

    std::mutex queue_lock;
    std::condition_variable queue_cv;
    std::deque<Segment> queue;

    uint64_t segment_sequence = 0;

    std::thread system_thread;
    std::thread mic_thread;
    std::thread overlay_thread;
    std::thread pipeline_thread;
};

extern EngineState g_engine;

/* 配置访问：返回副本，避免跨线程读取字符数组时撕裂。 */
ovrt_config SnapshotConfig();
std::string ConfigField(const char* data, size_t capacity);

/* 状态写入。 */
void SetLastErrorText(const std::string& text);
void ClearLastErrorText();
void SetOverlayError(const std::string& text);
void SetSystemError(const std::string& text);
void SetMicError(const std::string& text);
std::string CurrentNote();

/* 历史与悬浮窗。 */
void AppendHistory(const std::string& channel,
                   const std::string& language,
                   const std::string& original,
                   const std::string& translated,
                   const std::string& status);
void BumpOverlayRevision();

/* 分段队列。 */
void EnqueueSegment(int32_t source, const std::string& wav_path, int32_t duration_ms);

/* 后台线程入口。 */
void SystemCaptureThreadMain();
void MicCaptureThreadMain();
void OverlayThreadMain();
void PipelineThreadMain();

/* 管线与网络工具。 */
std::string TranscribeWav(const ovrt_config& config,
                          const std::string& wav_path,
                          int32_t source,
                          std::string& out_language,
                          std::string& out_error);
bool TranslateWithLlm(const ovrt_config& config,
                      const std::string& system_prompt,
                      const std::string& user_text,
                      std::string& out_text,
                      std::string& out_error);
int32_t DownloadFileWinHttp(const std::string& url,
                            const std::string& dest_path,
                            const std::string& proxy,
                            std::string& out_error);
int32_t OscSendChatbox(const std::string& host,
                       int32_t port,
                       const std::string& text,
                       bool immediate,
                       bool sound);

std::wstring Utf8ToWideEngine(const std::string& text);
std::string WideToUtf8Engine(const std::wstring& text);
std::string Utf8Trim(const std::string& text);
bool EnsureDirectoryUtf8(const std::string& path);
