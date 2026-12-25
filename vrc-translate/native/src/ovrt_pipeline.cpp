#include "internal.h"

#include <objbase.h>

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

namespace {

struct ProcessResult {
    bool ok = false;
    uint32_t exit_code = 1;
    std::string stdout_text;
    std::string stderr_text;
    std::string error;
};

void ReadPipeToString(HANDLE pipe, std::string& target) {
    char buffer[4096];
    DWORD read = 0;
    while (ReadFile(pipe, buffer, sizeof(buffer), &read, nullptr) && read > 0) {
        target.append(buffer, read);
    }
}

ProcessResult RunProcess(const std::wstring& application,
                         std::wstring command_line,
                         const std::wstring& working_dir,
                         uint32_t timeout_ms) {
    ProcessResult result;
    SECURITY_ATTRIBUTES attributes{};
    attributes.nLength = sizeof(attributes);
    attributes.bInheritHandle = TRUE;

    HANDLE stdout_read = nullptr;
    HANDLE stdout_write = nullptr;
    HANDLE stderr_read = nullptr;
    HANDLE stderr_write = nullptr;
    if (!CreatePipe(&stdout_read, &stdout_write, &attributes, 0) ||
        !CreatePipe(&stderr_read, &stderr_write, &attributes, 0)) {
        result.error = "创建进程管道失败";
        if (stdout_read) CloseHandle(stdout_read);
        if (stdout_write) CloseHandle(stdout_write);
        if (stderr_read) CloseHandle(stderr_read);
        if (stderr_write) CloseHandle(stderr_write);
        return result;
    }
    SetHandleInformation(stdout_read, HANDLE_FLAG_INHERIT, 0);
    SetHandleInformation(stderr_read, HANDLE_FLAG_INHERIT, 0);

    HANDLE nul_input = CreateFileW(L"NUL", GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                                   &attributes, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (nul_input == INVALID_HANDLE_VALUE) nul_input = nullptr;

    STARTUPINFOW startup{};
    startup.cb = sizeof(startup);
    startup.dwFlags = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
    startup.wShowWindow = SW_HIDE;
    startup.hStdOutput = stdout_write;
    startup.hStdError = stderr_write;
    startup.hStdInput = nul_input;

    PROCESS_INFORMATION process{};
    std::vector<wchar_t> mutable_command(command_line.begin(), command_line.end());
    mutable_command.push_back(L'\0');

    BOOL created = CreateProcessW(application.empty() ? nullptr : application.c_str(),
                                  mutable_command.data(), nullptr, nullptr, TRUE,
                                  CREATE_NO_WINDOW, nullptr,
                                  working_dir.empty() ? nullptr : working_dir.c_str(),
                                  &startup, &process);
    CloseHandle(stdout_write);
    CloseHandle(stderr_write);
    if (nul_input != nullptr) CloseHandle(nul_input);

    if (!created) {
        DWORD code = GetLastError();
        CloseHandle(stdout_read);
        CloseHandle(stderr_read);
        result.error = "启动 whisper-cli 失败（GetLastError=" + std::to_string(code) + "）";
        return result;
    }

    std::thread stdout_reader(ReadPipeToString, stdout_read, std::ref(result.stdout_text));
    std::thread stderr_reader(ReadPipeToString, stderr_read, std::ref(result.stderr_text));

    const ULONGLONG started = GetTickCount64();
    bool timed_out = false;
    bool stopped = false;
    while (true) {
        if (!g_engine.running.load()) {
            stopped = true;
            break;
        }
        const ULONGLONG elapsed = GetTickCount64() - started;
        if (elapsed >= timeout_ms) {
            timed_out = true;
            break;
        }
        const DWORD slice = static_cast<DWORD>(std::min<ULONGLONG>(100, timeout_ms - elapsed));
        if (WaitForSingleObject(process.hProcess, slice) != WAIT_TIMEOUT) break;
    }
    if (stopped || timed_out) {
        TerminateProcess(process.hProcess, 1);
        WaitForSingleObject(process.hProcess, 2000);
        result.error = stopped ? "引擎已停止，取消 whisper-cli" : "whisper-cli 执行超时";
    } else {
        DWORD exit_code = 1;
        GetExitCodeProcess(process.hProcess, &exit_code);
        result.exit_code = exit_code;
        result.ok = exit_code == 0;
        if (!result.ok) {
            result.error = "whisper-cli 退出码 " + std::to_string(exit_code);
        }
    }

    stdout_reader.join();
    stderr_reader.join();
    CloseHandle(stdout_read);
    CloseHandle(stderr_read);
    CloseHandle(process.hThread);
    CloseHandle(process.hProcess);
    return result;
}

std::string ExtractDetectedLanguage(const std::string& stderr_text) {
    const std::string marker = "auto-detected language:";
    size_t position = stderr_text.find(marker);
    if (position == std::string::npos) return std::string();
    position += marker.size();
    while (position < stderr_text.size() && (stderr_text[position] == ' ' || stderr_text[position] == '\t')) {
        ++position;
    }
    size_t end = position;
    while (end < stderr_text.size()) {
        unsigned char c = static_cast<unsigned char>(stderr_text[end]);
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
            ++end;
        } else {
            break;
        }
    }
    std::string language = stderr_text.substr(position, end - position);
    for (char& c : language) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return language;
}

bool IsNonSpeechLine(const std::string& line) {
    if (line.empty()) return true;
    if ((line.front() == '[' && line.back() == ']') || (line.front() == '(' && line.back() == ')')) {
        return true;
    }
    const char* markers[] = {"BLANK_AUDIO", "[Music]", "(music)", "[Music]", "[ Silence ]"};
    for (const char* marker : markers) {
        if (line.find(marker) != std::string::npos) return true;
    }
    return false;
}

std::string CleanTranscript(const std::string& raw) {
    std::string result;
    size_t begin = 0;
    while (begin <= raw.size()) {
        size_t end = raw.find('\n', begin);
        std::string line = end == std::string::npos ? raw.substr(begin) : raw.substr(begin, end - begin);
        line = Utf8Trim(line);
        if (!IsNonSpeechLine(line)) {
            if (!result.empty()) result += " ";
            result += line;
        }
        if (end == std::string::npos) break;
        begin = end + 1;
    }
    return Utf8Trim(result);
}

std::string GuessLanguage(const std::string& text) {
    bool has_hiragana_or_katakana = false;
    bool has_han = false;
    for (size_t i = 0; i < text.size();) {
        unsigned char c = static_cast<unsigned char>(text[i]);
        uint32_t cp = 0;
        size_t length = 1;
        if (c < 0x80) {
            cp = c;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < text.size()) {
            cp = ((c & 0x1F) << 6) | (text[i + 1] & 0x3F);
            length = 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < text.size()) {
            cp = ((c & 0x0F) << 12) | ((text[i + 1] & 0x3F) << 6) | (text[i + 2] & 0x3F);
            length = 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < text.size()) {
            cp = ((c & 0x07) << 18) | ((text[i + 1] & 0x3F) << 12) |
                 ((text[i + 2] & 0x3F) << 6) | (text[i + 3] & 0x3F);
            length = 4;
        }
        if (cp >= 0x3040 && cp <= 0x30FF) has_hiragana_or_katakana = true;
        if (cp >= 0x4E00 && cp <= 0x9FFF) has_han = true;
        i += length;
    }
    if (has_hiragana_or_katakana) return "ja";
    if (has_han) return "zh";
    return "en";
}

std::string NormalizeLanguage(const std::string& value, const std::string& fallback_text) {
    std::string language = value;
    for (char& c : language) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    if (language == "jp") language = "ja";
    if (language == "cn" || language == "zh-cn" || language == "zh_cn") language = "zh";
    if (language.empty() || language == "auto") return GuessLanguage(fallback_text);
    return language;
}

std::string TruncateUtf8(const std::string& text, size_t max_codepoints) {
    std::string flattened;
    flattened.reserve(text.size());
    for (char c : text) {
        flattened.push_back(c == '\r' || c == '\n' ? ' ' : c);
    }
    size_t count = 0;
    size_t i = 0;
    while (i < flattened.size() && count < max_codepoints) {
        unsigned char c = static_cast<unsigned char>(flattened[i]);
        size_t length = 1;
        if ((c & 0xE0) == 0xC0) length = 2;
        else if ((c & 0xF0) == 0xE0) length = 3;
        else if ((c & 0xF8) == 0xF0) length = 4;
        if (i + length > flattened.size()) break;
        i += length;
        ++count;
    }
    return flattened.substr(0, i);
}

void ProcessSegment(const Segment& segment, const ovrt_config& config) {
    const bool is_system = segment.source == 0;
    const std::string channel = is_system ? "system" : "mic";

    std::string whisper_dir = ConfigField(config.whisper_dir, sizeof(config.whisper_dir));
    std::string model_path = ConfigField(config.whisper_model, sizeof(config.whisper_model));
    std::string language_config = is_system
                                      ? ConfigField(config.system_language, sizeof(config.system_language))
                                      : ConfigField(config.mic_language, sizeof(config.mic_language));
    if (language_config.empty()) language_config = "auto";

    std::string language;
    std::string error;
    std::string original = TranscribeWav(config, segment.wav_path, segment.source, language, error);
    if (!error.empty()) {
        SetLastErrorText(error);
        if (error.find("ASR 模型尚未就绪") == std::string::npos &&
            error.find("缺少 whisper-cli") == std::string::npos) {
            AppendHistory(channel, language, "", "", "ASR 失败：" + error);
        }
        return;
    }
    original = Utf8Trim(original);
    if (original.empty()) return;
    language = NormalizeLanguage(language, original);

    if (is_system) {
        if (language == "zh") {
            return;
        }
        std::string translated;
        std::string llm_error;
        const std::string system_prompt =
            "你是实时同传翻译。听众使用简体中文。把用户输入的日语或英语翻译成自然、口语化的简体中文。"
            "只输出译文，不要解释，不要加引号或前缀。";
        if (!TranslateWithLlm(config, system_prompt, original, translated, llm_error)) {
            SetLastErrorText(llm_error);
            AppendHistory("system", language, original, "", "翻译失败：" + llm_error);
            return;
        }
        g_engine.translations.fetch_add(1);
        ClearLastErrorText();
        AppendHistory("system", language, original, translated, "ok");
        return;
    }

    /* 麦克风链路：翻译为目标语言后送到 VRChat 聊天框 */
    std::string target_config = ConfigField(config.mic_target_language, sizeof(config.mic_target_language));
    std::string target = NormalizeLanguage(target_config, "");
    if (target.empty()) target = "en";
    std::string translated;
    if (language == target) {
        translated = original;
    } else {
        std::string target_name = target == "ja" ? "日语" : (target == "zh" ? "简体中文" : "英语");
        std::string llm_error;
        const std::string system_prompt =
            "你是实时语音翻译。把用户输入的语音转写文本翻译成自然、口语化的" + target_name +
            "。只输出译文，不要解释，不要加引号或前缀。";
        if (!TranslateWithLlm(config, system_prompt, original, translated, llm_error)) {
            SetLastErrorText(llm_error);
            AppendHistory("mic", language, original, "", "翻译失败：" + llm_error);
            return;
        }
    }
    g_engine.translations.fetch_add(1);
    ClearLastErrorText();
    AppendHistory("mic", language, original, translated, "ok");

    if (config.osc_enabled != 0) {
        std::string chatbox_text = TruncateUtf8(translated, 144);
        if (HasChatboxCallback()) {
            const int32_t osc_result = EmitChatbox(chatbox_text);
            if (osc_result == OVRT_OK) {
                g_engine.osc_sent.fetch_add(1);
            } else {
                SetLastErrorText("经 VRC Panel 发送聊天框消息失败");
            }
        } else {
            SetLastErrorText("VRC Panel 聊天框通道尚未接入");
        }
    }
}

}  // namespace

std::string TranscribeWav(const ovrt_config& config,
                          const std::string& wav_path,
                          int32_t source,
                          std::string& out_language,
                          std::string& out_error) {
    (void)source;
    out_language.clear();
    out_error.clear();

    std::string whisper_dir = ConfigField(config.whisper_dir, sizeof(config.whisper_dir));
    std::string model_path = ConfigField(config.whisper_model, sizeof(config.whisper_model));
    if (whisper_dir.empty() || model_path.empty()) {
        out_error = "未配置 whisper 运行目录或模型路径";
        return std::string();
    }
    std::wstring exe_wide = Utf8ToWideEngine(whisper_dir);
    if (!exe_wide.empty() && exe_wide.back() != L'\\' && exe_wide.back() != L'/') exe_wide += L'\\';
    exe_wide += L"whisper-cli.exe";
    if (GetFileAttributesW(exe_wide.c_str()) == INVALID_FILE_ATTRIBUTES) {
        out_error = "缺少 whisper-cli.exe（" + WideToUtf8Engine(exe_wide) + "）";
        return std::string();
    }
    std::wstring model_wide = Utf8ToWideEngine(model_path);
    if (GetFileAttributesW(model_wide.c_str()) == INVALID_FILE_ATTRIBUTES) {
        out_error = "ASR 模型尚未就绪：" + model_path;
        return std::string();
    }

    std::string language_config = source == 0
                                      ? ConfigField(config.system_language, sizeof(config.system_language))
                                      : ConfigField(config.mic_language, sizeof(config.mic_language));
    if (language_config.empty()) language_config = "auto";

    std::wstring command_line = L"\"" + exe_wide + L"\" -m \"" + model_wide + L"\" -f \"" +
                                Utf8ToWideEngine(wav_path) + L"\" -l " +
                                Utf8ToWideEngine(language_config) + L" -nt -ng -t 4";

    ProcessResult result = RunProcess(exe_wide, command_line, Utf8ToWideEngine(whisper_dir), 45000);
    if (!result.ok) {
        out_error = result.error.empty() ? "whisper-cli 执行失败" : result.error;
        if (!result.stderr_text.empty()) {
            std::string tail = result.stderr_text;
            if (tail.size() > 400) tail = tail.substr(tail.size() - 400);
            out_error += "：" + Utf8Trim(tail);
        }
        return std::string();
    }

    out_language = ExtractDetectedLanguage(result.stderr_text);
    if (out_language.empty() && language_config != "auto") out_language = language_config;
    return CleanTranscript(result.stdout_text);
}

void PipelineThreadMain() {
    HRESULT com = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    while (true) {
        Segment segment;
        bool has_segment = false;
        {
            std::unique_lock<std::mutex> lock(g_engine.queue_lock);
            g_engine.queue_cv.wait_for(lock, std::chrono::milliseconds(200), [&] {
                return !g_engine.queue.empty() || !g_engine.running.load();
            });
            if (!g_engine.queue.empty()) {
                segment = std::move(g_engine.queue.front());
                g_engine.queue.pop_front();
                has_segment = true;
            } else if (!g_engine.running.load()) {
                break;
            }
        }
        if (!has_segment) continue;

        ovrt_config config = SnapshotConfig();
        ProcessSegment(segment, config);
        if (!segment.wav_path.empty()) {
            DeleteFileW(Utf8ToWideEngine(segment.wav_path).c_str());
        }
    }
    if (SUCCEEDED(com)) CoUninitialize();
}
