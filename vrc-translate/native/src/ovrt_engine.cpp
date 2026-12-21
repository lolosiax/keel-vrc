#include "internal.h"

#include <algorithm>
#include <chrono>
#include <cstring>
#include <cwchar>
#include <iomanip>
#include <sstream>

#include "nlohmann/json.hpp"

EngineState g_engine;

namespace {

using json = nlohmann::json;

void CopyField(char* dest, size_t capacity, const std::string& value) {
    if (dest == nullptr || capacity == 0) return;
    size_t length = std::min(value.size(), capacity - 1);
    memcpy(dest, value.data(), length);
    dest[length] = '\0';
}

bool EnsureDirectory(const std::string& path) {
    if (path.empty()) return false;
    std::wstring wide = Utf8ToWideEngine(path);
    for (size_t i = 0; i < wide.size(); ++i) {
        if (wide[i] == L'\\' || wide[i] == L'/') {
            if (i == 0) continue;
            std::wstring part = wide.substr(0, i);
            if (part.size() == 2 && part[1] == L':') continue;
            CreateDirectoryW(part.c_str(), nullptr);
        }
    }
    if (CreateDirectoryW(wide.c_str(), nullptr)) return true;
    DWORD error = GetLastError();
    if (error == ERROR_ALREADY_EXISTS) return true;
    DWORD attributes = GetFileAttributesW(wide.c_str());
    return attributes != INVALID_FILE_ATTRIBUTES &&
           (attributes & FILE_ATTRIBUTE_DIRECTORY) != 0;
}

std::string NowTimeString() {
    SYSTEMTIME time;
    GetLocalTime(&time);
    char buffer[32];
    snprintf(buffer, sizeof(buffer), "%02u:%02u:%02u", time.wHour, time.wMinute, time.wSecond);
    return buffer;
}

}  // namespace

bool EnsureDirectoryUtf8(const std::string& path) {
    return EnsureDirectory(path);
}

std::wstring Utf8ToWideEngine(const std::string& text) {
    if (text.empty()) return std::wstring();
    int length = MultiByteToWideChar(CP_UTF8, 0, text.c_str(), -1, nullptr, 0);
    if (length <= 1) return std::wstring();
    std::wstring result(static_cast<size_t>(length - 1), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.c_str(), -1, result.data(), length);
    return result;
}

std::string WideToUtf8Engine(const std::wstring& text) {
    if (text.empty()) return std::string();
    int length = WideCharToMultiByte(CP_UTF8, 0, text.c_str(), -1, nullptr, 0, nullptr, nullptr);
    if (length <= 1) return std::string();
    std::string result(static_cast<size_t>(length - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, text.c_str(), -1, result.data(), length, nullptr, nullptr);
    return result;
}

std::string Utf8Trim(const std::string& text) {
    size_t begin = 0;
    while (begin < text.size()) {
        unsigned char c = static_cast<unsigned char>(text[begin]);
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
            ++begin;
        } else {
            break;
        }
    }
    size_t end = text.size();
    while (end > begin) {
        unsigned char c = static_cast<unsigned char>(text[end - 1]);
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
            --end;
        } else {
            break;
        }
    }
    return text.substr(begin, end - begin);
}

std::string ConfigField(const char* data, size_t capacity) {
    if (data == nullptr || capacity == 0) return std::string();
    size_t length = strnlen(data, capacity);
    return std::string(data, length);
}

ovrt_config SnapshotConfig() {
    std::lock_guard<std::mutex> lock(g_engine.config_lock);
    return g_engine.config;
}

void SetLastErrorText(const std::string& text) {
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    if (!text.empty()) g_engine.last_error = text;
}

void ClearLastErrorText() {
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    g_engine.last_error.clear();
}

void SetOverlayError(const std::string& text) {
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    g_engine.overlay_error = text;
}

void SetSystemError(const std::string& text) {
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    g_engine.system_error = text;
}

void SetMicError(const std::string& text) {
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    g_engine.mic_error = text;
}

std::string CurrentNote() {
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    return g_engine.note;
}

void AppendHistory(const std::string& channel,
                   const std::string& language,
                   const std::string& original,
                   const std::string& translated,
                   const std::string& status) {
    HistoryItemInternal item;
    item.time = NowTimeString();
    item.channel = channel;
    item.language = language;
    item.original = original;
    item.translated = translated;
    item.status = status;
    {
        std::lock_guard<std::mutex> lock(g_engine.history_lock);
        g_engine.history.push_back(item);
        constexpr size_t kHistoryLimit = 40;
        if (g_engine.history.size() > kHistoryLimit) {
            g_engine.history.erase(g_engine.history.begin(),
                                   g_engine.history.begin() +
                                       static_cast<ptrdiff_t>(g_engine.history.size() - kHistoryLimit));
        }
    }
    BumpOverlayRevision();
}

void BumpOverlayRevision() {
    g_engine.overlay_revision.fetch_add(1);
}

void EnqueueSegment(int32_t source, const std::string& wav_path, int32_t duration_ms) {
    {
        std::lock_guard<std::mutex> lock(g_engine.queue_lock);
        constexpr size_t kQueueLimit = 6;
        while (g_engine.queue.size() >= kQueueLimit) {
            Segment dropped = std::move(g_engine.queue.front());
            g_engine.queue.pop_front();
            DeleteFileW(Utf8ToWideEngine(dropped.wav_path).c_str());
        }
        g_engine.queue.push_back(Segment{source, wav_path, duration_ms});
    }
    g_engine.segments.fetch_add(1);
    g_engine.queue_cv.notify_one();
}

extern "C" {

void ovrt_config_init(ovrt_config* config) {
    if (config == nullptr) return;
    memset(config, 0, sizeof(ovrt_config));
    config->osc_port = 9000;
    config->system_enabled = 1;
    config->mic_enabled = 1;
    config->overlay_enabled = 1;
    config->osc_enabled = 1;
    config->llm_timeout_ms = 60000;
    config->llm_temperature = 0.2;
    config->overlay_offset_x = 0.0;
    config->overlay_offset_y = -0.29;
    config->overlay_distance = 1.35;
    config->overlay_scale = 1.0;
    config->overlay_opacity = 0.58;
}

void ovrt_config_set_text(ovrt_config* config, int32_t field, const char* value) {
    if (config == nullptr) return;
    std::string text = value != nullptr ? std::string(value) : std::string();
    switch (field) {
        case OVRT_CFG_SEGMENT_DIR:
            CopyField(config->segment_dir, sizeof(config->segment_dir), text);
            break;
        case OVRT_CFG_WHISPER_DIR:
            CopyField(config->whisper_dir, sizeof(config->whisper_dir), text);
            break;
        case OVRT_CFG_WHISPER_MODEL:
            CopyField(config->whisper_model, sizeof(config->whisper_model), text);
            break;
        case OVRT_CFG_OPENVR_DLL:
            CopyField(config->openvr_dll, sizeof(config->openvr_dll), text);
            break;
        case OVRT_CFG_OSC_HOST:
            CopyField(config->osc_host, sizeof(config->osc_host), text);
            break;
        case OVRT_CFG_LLM_BASE_URL:
            CopyField(config->llm_base_url, sizeof(config->llm_base_url), text);
            break;
        case OVRT_CFG_LLM_PATH:
            CopyField(config->llm_path, sizeof(config->llm_path), text);
            break;
        case OVRT_CFG_LLM_API_KEY:
            CopyField(config->llm_api_key, sizeof(config->llm_api_key), text);
            break;
        case OVRT_CFG_LLM_MODEL:
            CopyField(config->llm_model, sizeof(config->llm_model), text);
            break;
        case OVRT_CFG_PROXY:
            CopyField(config->proxy, sizeof(config->proxy), text);
            break;
        case OVRT_CFG_SYSTEM_LANGUAGE:
            CopyField(config->system_language, sizeof(config->system_language), text);
            break;
        case OVRT_CFG_MIC_LANGUAGE:
            CopyField(config->mic_language, sizeof(config->mic_language), text);
            break;
        case OVRT_CFG_MIC_TARGET_LANGUAGE:
            CopyField(config->mic_target_language, sizeof(config->mic_target_language), text);
            break;
        default:
            break;
    }
}

int32_t ovrt_path_exists(const char* path) {
    if (path == nullptr || *path == '\0') return 0;
    std::wstring wide = Utf8ToWideEngine(path);
    DWORD attributes = GetFileAttributesW(wide.c_str());
    return attributes != INVALID_FILE_ATTRIBUTES ? 1 : 0;
}

int32_t ovrt_ensure_directory(const char* path) {
    if (path == nullptr || *path == '\0') return 0;
    return EnsureDirectoryUtf8(path) ? 1 : 0;
}

int32_t ovrt_engine_start(const ovrt_config* config) {
    if (config == nullptr) return OVRT_E_INVALID_ARG;

    std::lock_guard<std::mutex> lifecycle(g_engine.lifecycle_lock);
    if (g_engine.running.load()) return OVRT_E_ALREADY_RUNNING;

    {
        std::lock_guard<std::mutex> lock(g_engine.config_lock);
        g_engine.config = *config;
        g_engine.config.segment_dir[sizeof(g_engine.config.segment_dir) - 1] = '\0';
        g_engine.config.whisper_dir[sizeof(g_engine.config.whisper_dir) - 1] = '\0';
        g_engine.config.whisper_model[sizeof(g_engine.config.whisper_model) - 1] = '\0';
        g_engine.config.openvr_dll[sizeof(g_engine.config.openvr_dll) - 1] = '\0';
        g_engine.config.osc_host[sizeof(g_engine.config.osc_host) - 1] = '\0';
        g_engine.config.llm_base_url[sizeof(g_engine.config.llm_base_url) - 1] = '\0';
        g_engine.config.llm_path[sizeof(g_engine.config.llm_path) - 1] = '\0';
        g_engine.config.llm_api_key[sizeof(g_engine.config.llm_api_key) - 1] = '\0';
        g_engine.config.llm_model[sizeof(g_engine.config.llm_model) - 1] = '\0';
        g_engine.config.proxy[sizeof(g_engine.config.proxy) - 1] = '\0';
    }

    ovrt_config snapshot = SnapshotConfig();
    std::string segment_dir = ConfigField(snapshot.segment_dir, sizeof(snapshot.segment_dir));
    if (segment_dir.empty()) {
        SetLastErrorText("segment_dir 不能为空");
        return OVRT_E_INVALID_ARG;
    }
    if (!EnsureDirectory(segment_dir)) {
        SetLastErrorText("无法创建分段目录：" + segment_dir);
        return OVRT_E_IO;
    }
    if (snapshot.llm_timeout_ms <= 0) snapshot.llm_timeout_ms = 60000;

    {
        std::lock_guard<std::mutex> lock(g_engine.status_lock);
        g_engine.overlay_error.clear();
        g_engine.system_error.clear();
        g_engine.mic_error.clear();
        g_engine.last_error.clear();
        g_engine.note.clear();
    }
    {
        std::lock_guard<std::mutex> lock(g_engine.history_lock);
        g_engine.history.clear();
    }
    {
        std::lock_guard<std::mutex> lock(g_engine.queue_lock);
        g_engine.queue.clear();
    }
    g_engine.segments.store(0);
    g_engine.translations.store(0);
    g_engine.osc_sent.store(0);
    g_engine.overlay_connected.store(false);
    g_engine.system_capturing.store(false);
    g_engine.mic_capturing.store(false);
    BumpOverlayRevision();

    g_engine.running.store(true);
    g_engine.system_thread = std::thread(SystemCaptureThreadMain);
    g_engine.mic_thread = std::thread(MicCaptureThreadMain);
    g_engine.overlay_thread = std::thread(OverlayThreadMain);
    g_engine.pipeline_thread = std::thread(PipelineThreadMain);
    return OVRT_OK;
}

int32_t ovrt_engine_stop(void) {
    std::lock_guard<std::mutex> lifecycle(g_engine.lifecycle_lock);
    if (!g_engine.running.load()) return OVRT_OK;

    g_engine.running.store(false);
    g_engine.queue_cv.notify_all();

    auto join = [](std::thread& thread) {
        if (thread.joinable()) thread.join();
    };
    join(g_engine.system_thread);
    join(g_engine.mic_thread);
    join(g_engine.overlay_thread);
    join(g_engine.pipeline_thread);

    {
        std::lock_guard<std::mutex> lock(g_engine.queue_lock);
        for (const Segment& segment : g_engine.queue) {
            DeleteFileW(Utf8ToWideEngine(segment.wav_path).c_str());
        }
        g_engine.queue.clear();
    }
    g_engine.overlay_connected.store(false);
    g_engine.system_capturing.store(false);
    g_engine.mic_capturing.store(false);
    return OVRT_OK;
}

int32_t ovrt_engine_is_running(void) {
    return g_engine.running.load() ? 1 : 0;
}

void ovrt_engine_update_config(const ovrt_config* config) {
    if (config == nullptr) return;
    std::lock_guard<std::mutex> lock(g_engine.config_lock);
    g_engine.config = *config;
    g_engine.config.segment_dir[sizeof(g_engine.config.segment_dir) - 1] = '\0';
    g_engine.config.whisper_dir[sizeof(g_engine.config.whisper_dir) - 1] = '\0';
    g_engine.config.whisper_model[sizeof(g_engine.config.whisper_model) - 1] = '\0';
    g_engine.config.openvr_dll[sizeof(g_engine.config.openvr_dll) - 1] = '\0';
    g_engine.config.osc_host[sizeof(g_engine.config.osc_host) - 1] = '\0';
    g_engine.config.llm_base_url[sizeof(g_engine.config.llm_base_url) - 1] = '\0';
    g_engine.config.llm_path[sizeof(g_engine.config.llm_path) - 1] = '\0';
    g_engine.config.llm_api_key[sizeof(g_engine.config.llm_api_key) - 1] = '\0';
    g_engine.config.llm_model[sizeof(g_engine.config.llm_model) - 1] = '\0';
    g_engine.config.proxy[sizeof(g_engine.config.proxy) - 1] = '\0';
    {
        std::lock_guard<std::mutex> lock(g_engine.status_lock);
        g_engine.last_error.clear();
    }
    BumpOverlayRevision();
}

const char* ovrt_engine_status_json(void) {
    static thread_local std::string buffer;
    json status;
    status["running"] = g_engine.running.load();
    status["overlayConnected"] = g_engine.overlay_connected.load();
    status["systemCapturing"] = g_engine.system_capturing.load();
    status["micCapturing"] = g_engine.mic_capturing.load();
    status["segments"] = g_engine.segments.load();
    status["translations"] = g_engine.translations.load();
    status["oscSent"] = g_engine.osc_sent.load();

    {
        std::lock_guard<std::mutex> lock(g_engine.status_lock);
        status["overlayError"] = g_engine.overlay_error;
        status["systemError"] = g_engine.system_error;
        status["micError"] = g_engine.mic_error;
        status["lastError"] = g_engine.last_error;
        status["note"] = g_engine.note;
    }

    json history = json::array();
    {
        std::lock_guard<std::mutex> lock(g_engine.history_lock);
        for (auto it = g_engine.history.rbegin(); it != g_engine.history.rend(); ++it) {
            history.push_back(json{
                {"time", it->time},
                {"channel", it->channel},
                {"language", it->language},
                {"original", it->original},
                {"translated", it->translated},
                {"status", it->status},
            });
        }
    }
    status["history"] = std::move(history);
    buffer = status.dump();
    return buffer.c_str();
}

const char* ovrt_engine_last_error(void) {
    static thread_local std::string buffer;
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    buffer = g_engine.last_error;
    return buffer.c_str();
}

void ovrt_engine_set_note(const char* text) {
    std::lock_guard<std::mutex> lock(g_engine.status_lock);
    g_engine.note = text != nullptr ? std::string(text) : std::string();
}

int32_t ovrt_engine_test_translate(const ovrt_config* config,
                                   const char* text,
                                   char* out,
                                   int32_t out_capacity) {
    if (config == nullptr || text == nullptr) return OVRT_E_INVALID_ARG;
    ovrt_config copy = *config;
    if (copy.llm_timeout_ms <= 0) copy.llm_timeout_ms = 60000;
    std::string translated;
    std::string error;
    const std::string prompt = "你是翻译。把用户输入的文本翻译成自然、口语化的简体中文，只输出译文，不要解释。";
    if (!TranslateWithLlm(copy, prompt, text, translated, error)) {
        if (out != nullptr && out_capacity > 0) {
            CopyField(out, static_cast<size_t>(out_capacity), error);
        }
        return OVRT_E_LLM;
    }
    if (out != nullptr && out_capacity > 0) {
        CopyField(out, static_cast<size_t>(out_capacity), translated);
    }
    return OVRT_OK;
}

int32_t ovrt_download_file(const char* url,
                           const char* dest_path,
                           const char* proxy,
                           char* out,
                           int32_t out_capacity) {
    if (url == nullptr || dest_path == nullptr) return OVRT_E_INVALID_ARG;
    std::string error;
    int32_t code = DownloadFileWinHttp(
        url,
        dest_path,
        proxy != nullptr ? std::string(proxy) : std::string(),
        error);
    if (out != nullptr && out_capacity > 0) {
        CopyField(out, static_cast<size_t>(out_capacity), error);
    }
    return code;
}

int32_t ovrt_osc_send_chatbox(const char* host,
                              int32_t port,
                              const char* text,
                              int32_t immediate,
                              int32_t sound) {
    if (host == nullptr || text == nullptr || port <= 0) return OVRT_E_INVALID_ARG;
    return OscSendChatbox(host, port, text, immediate != 0, sound != 0);
}

}  // extern "C"
