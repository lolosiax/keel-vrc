#include "internal.h"

#include <winhttp.h>
#include <winsock2.h>
#include <ws2tcpip.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "nlohmann/json.hpp"

namespace {

using json = nlohmann::json;

struct WinHttpSession {
    HINTERNET session = nullptr;
    std::wstring proxy;
    std::wstring proxy_bypass = L"<local>";

    ~WinHttpSession() {
        if (session != nullptr) WinHttpCloseHandle(session);
    }
};

bool OpenSession(const std::string& proxy, int timeout_ms, WinHttpSession& out, std::string& error) {
    const wchar_t* agent = L"ovr-translate/0.1";
    if (!proxy.empty()) {
        out.proxy = Utf8ToWideEngine(proxy);
    }
    DWORD access_type = out.proxy.empty() ? WINHTTP_ACCESS_TYPE_NO_PROXY : WINHTTP_ACCESS_TYPE_NAMED_PROXY;
    out.session = WinHttpOpen(agent, access_type,
                              out.proxy.empty() ? WINHTTP_NO_PROXY_NAME : out.proxy.c_str(),
                              out.proxy.empty() ? WINHTTP_NO_PROXY_BYPASS : out.proxy_bypass.c_str(),
                              0);
    if (out.session == nullptr) {
        error = "初始化 WinHTTP 失败（GetLastError=" + std::to_string(GetLastError()) + "）";
        return false;
    }
    if (!out.proxy.empty()) {
        WINHTTP_PROXY_INFO info{};
        info.dwAccessType = WINHTTP_ACCESS_TYPE_NAMED_PROXY;
        info.lpszProxy = const_cast<LPWSTR>(out.proxy.c_str());
        info.lpszProxyBypass = const_cast<LPWSTR>(out.proxy_bypass.c_str());
        WinHttpSetOption(out.session, WINHTTP_OPTION_PROXY, &info, sizeof(info));
    }
    int clamped = std::max(1000, timeout_ms);
    WinHttpSetTimeouts(out.session, 15000, 15000, clamped, 15000);
    return true;
}

struct ParsedUrl {
    bool https = false;
    std::wstring host;
    uint16_t port = 0;
    std::wstring path;
};

bool ParseUrl(const std::string& url, ParsedUrl& out) {
    std::string rest;
    if (url.rfind("https://", 0) == 0) {
        out.https = true;
        out.port = 443;
        rest = url.substr(8);
    } else if (url.rfind("http://", 0) == 0) {
        out.https = false;
        out.port = 80;
        rest = url.substr(7);
    } else {
        return false;
    }
    size_t slash = rest.find('/');
    std::string authority = slash == std::string::npos ? rest : rest.substr(0, slash);
    std::string path = slash == std::string::npos ? "/" : rest.substr(slash);
    if (authority.empty()) return false;
    size_t colon = authority.rfind(':');
    if (colon != std::string::npos) {
        int port = atoi(authority.substr(colon + 1).c_str());
        if (port > 0) out.port = static_cast<uint16_t>(port);
        authority = authority.substr(0, colon);
    }
    out.host = Utf8ToWideEngine(authority);
    out.path = Utf8ToWideEngine(path);
    return !out.host.empty();
}

void ApplyRedirectPolicy(HINTERNET request) {
    DWORD policy = WINHTTP_OPTION_REDIRECT_POLICY_ALWAYS;
    WinHttpSetOption(request, WINHTTP_OPTION_REDIRECT_POLICY, &policy, sizeof(policy));
}

std::string QueryHttpStatus(HINTERNET request) {
    DWORD status = 0;
    DWORD size = sizeof(status);
    WinHttpQueryHeaders(request, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
                        WINHTTP_HEADER_NAME_BY_INDEX, &status, &size, WINHTTP_NO_HEADER_INDEX);
    return std::to_string(status);
}

DWORD QueryHttpStatusNumber(HINTERNET request) {
    DWORD status = 0;
    DWORD size = sizeof(status);
    WinHttpQueryHeaders(request, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
                        WINHTTP_HEADER_NAME_BY_INDEX, &status, &size, WINHTTP_NO_HEADER_INDEX);
    return status;
}

bool ReadWholeBody(HINTERNET request, std::string& out, size_t max_bytes, std::string& error) {
    out.clear();
    while (true) {
        DWORD available = 0;
        if (!WinHttpQueryDataAvailable(request, &available)) {
            error = "读取 HTTP 响应失败（" + std::to_string(GetLastError()) + "）";
            return false;
        }
        if (available == 0) break;
        char buffer[8192];
        while (available > 0) {
            DWORD chunk = std::min<DWORD>(available, sizeof(buffer));
            DWORD read = 0;
            if (!WinHttpReadData(request, buffer, chunk, &read)) {
                error = "读取 HTTP 响应体失败（" + std::to_string(GetLastError()) + "）";
                return false;
            }
            if (read == 0) break;
            out.append(buffer, read);
            available -= read;
            if (out.size() > max_bytes) {
                error = "HTTP 响应过大";
                return false;
            }
        }
    }
    return true;
}

std::string TruncateForError(const std::string& text, size_t limit = 300) {
    if (text.size() <= limit) return text;
    return text.substr(0, limit) + "...";
}

}  // namespace

bool TranslateWithLlm(const ovrt_config& config,
                      const std::string& system_prompt,
                      const std::string& user_text,
                      std::string& out_text,
                      std::string& out_error) {
    std::string base_url = ConfigField(config.llm_base_url, sizeof(config.llm_base_url));
    std::string path = ConfigField(config.llm_path, sizeof(config.llm_path));
    std::string api_key = ConfigField(config.llm_api_key, sizeof(config.llm_api_key));
    std::string model = ConfigField(config.llm_model, sizeof(config.llm_model));
    std::string proxy = ConfigField(config.proxy, sizeof(config.proxy));

    if (base_url.empty() || model.empty()) {
        out_error = "LLM 配置不完整（baseUrl / model 不能为空）";
        return false;
    }
    while (!base_url.empty() && base_url.back() == '/') base_url.pop_back();
    if (path.empty()) path = "/chat/completions";
    if (path.front() != '/') path = "/" + path;
    const std::string url = base_url + path;

    ParsedUrl parsed;
    if (!ParseUrl(url, parsed)) {
        out_error = "LLM 地址无效：" + url;
        return false;
    }

    json payload;
    payload["model"] = model;
    payload["messages"] = json::array({
        json{{"role", "system"}, {"content", system_prompt}},
        json{{"role", "user"}, {"content", user_text}},
    });
    payload["temperature"] = config.llm_temperature > 0.0 ? config.llm_temperature : 0.2;
    payload["stream"] = false;
    payload["reasoning_effort"] = "none";
    const std::string body = payload.dump();

    WinHttpSession http;
    int timeout_ms = config.llm_timeout_ms > 0 ? config.llm_timeout_ms : 60000;
    if (!OpenSession(proxy, timeout_ms, http, out_error)) return false;

    HINTERNET connect = WinHttpConnect(http.session, parsed.host.c_str(), parsed.port, 0);
    if (connect == nullptr) {
        out_error = "连接 LLM 服务失败（" + std::to_string(GetLastError()) + "）";
        return false;
    }
    DWORD request_flags = parsed.https ? WINHTTP_FLAG_SECURE : 0;
    HINTERNET request = WinHttpOpenRequest(connect, L"POST", parsed.path.c_str(), nullptr,
                                           WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES,
                                           request_flags);
    if (request == nullptr) {
        WinHttpCloseHandle(connect);
        out_error = "创建 HTTP 请求失败（" + std::to_string(GetLastError()) + "）";
        return false;
    }
    ApplyRedirectPolicy(request);

    std::string headers = "Content-Type: application/json; charset=utf-8\r\n";
    headers += "Accept: application/json\r\n";
    if (!api_key.empty()) {
        headers += "Authorization: Bearer " + api_key + "\r\n";
    }
    std::wstring wide_headers = Utf8ToWideEngine(headers);

    BOOL ok = WinHttpSendRequest(request, wide_headers.c_str(), static_cast<DWORD>(-1L),
                                 const_cast<char*>(body.data()), static_cast<DWORD>(body.size()),
                                 static_cast<DWORD>(body.size()), 0);
    if (!ok) {
        DWORD code = GetLastError();
        WinHttpCloseHandle(request);
        WinHttpCloseHandle(connect);
        out_error = "发送 LLM 请求失败（" + std::to_string(code) + "）";
        return false;
    }
    if (!WinHttpReceiveResponse(request, nullptr)) {
        DWORD code = GetLastError();
        WinHttpCloseHandle(request);
        WinHttpCloseHandle(connect);
        out_error = "接收 LLM 响应失败（" + std::to_string(code) + "）";
        return false;
    }

    const DWORD status = QueryHttpStatusNumber(request);
    std::string response;
    std::string read_error;
    bool read_ok = ReadWholeBody(request, response, 4 * 1024 * 1024, read_error);
    WinHttpCloseHandle(request);
    WinHttpCloseHandle(connect);
    if (!read_ok) {
        out_error = read_error;
        return false;
    }
    if (status < 200 || status >= 300) {
        out_error = "LLM 返回 HTTP " + std::to_string(status) + "：" + TruncateForError(response);
        return false;
    }

    json decoded;
    try {
        decoded = json::parse(response);
    } catch (const std::exception& ex) {
        out_error = std::string("LLM 响应不是合法 JSON：") + ex.what();
        return false;
    }
    if (decoded.contains("error")) {
        const auto& err = decoded["error"];
        std::string message = err.is_object() && err.contains("message") && err["message"].is_string()
                                  ? err["message"].get<std::string>()
                                  : err.dump();
        out_error = "LLM 错误：" + TruncateForError(message);
        return false;
    }
    if (!decoded.contains("choices") || !decoded["choices"].is_array() || decoded["choices"].empty()) {
        out_error = "LLM 响应缺少 choices：" + TruncateForError(response);
        return false;
    }
    const auto& message = decoded["choices"][0];
    std::string content;
    if (message.contains("message") && message["message"].is_object()) {
        const auto& body_message = message["message"];
        if (body_message.contains("content") && body_message["content"].is_string()) {
            content = body_message["content"].get<std::string>();
        }
        if (Utf8Trim(content).empty() && body_message.contains("reasoning_content") &&
            body_message["reasoning_content"].is_string()) {
            content = body_message["reasoning_content"].get<std::string>();
        }
    }
    content = Utf8Trim(content);
    if (content.empty()) {
        out_error = "LLM 返回空译文";
        return false;
    }
    out_text = content;
    return true;
}

int32_t DownloadFileWinHttp(const std::string& url,
                            const std::string& dest_path,
                            const std::string& proxy,
                            std::string& out_error) {
    ParsedUrl parsed;
    if (!ParseUrl(url, parsed)) {
        out_error = "下载地址无效：" + url;
        return OVRT_E_INVALID_ARG;
    }
    WinHttpSession http;
    if (!OpenSession(proxy, 0, http, out_error)) return OVRT_E_NETWORK;
    /* 长下载：关闭默认接收超时，只在连接阶段保留超时 */
    WinHttpSetTimeouts(http.session, 15000, 15000, 600000, 15000);

    HINTERNET connect = WinHttpConnect(http.session, parsed.host.c_str(), parsed.port, 0);
    if (connect == nullptr) {
        out_error = "连接下载服务器失败（" + std::to_string(GetLastError()) + "）";
        return OVRT_E_NETWORK;
    }
    HINTERNET request = WinHttpOpenRequest(connect, L"GET", parsed.path.c_str(), nullptr,
                                           WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES,
                                           parsed.https ? WINHTTP_FLAG_SECURE : 0);
    if (request == nullptr) {
        WinHttpCloseHandle(connect);
        out_error = "创建下载请求失败（" + std::to_string(GetLastError()) + "）";
        return OVRT_E_NETWORK;
    }
    ApplyRedirectPolicy(request);
    WinHttpAddRequestHeaders(request, L"User-Agent: ovr-translate/0.1\r\n", static_cast<DWORD>(-1L),
                             WINHTTP_ADDREQ_FLAG_ADD | WINHTTP_ADDREQ_FLAG_REPLACE);

    if (!WinHttpSendRequest(request, WINHTTP_NO_ADDITIONAL_HEADERS, 0, WINHTTP_NO_REQUEST_DATA, 0, 0, 0) ||
        !WinHttpReceiveResponse(request, nullptr)) {
        DWORD code = GetLastError();
        WinHttpCloseHandle(request);
        WinHttpCloseHandle(connect);
        out_error = "下载请求失败（" + std::to_string(code) + "）";
        return OVRT_E_NETWORK;
    }

    const DWORD status = QueryHttpStatusNumber(request);
    if (status < 200 || status >= 300) {
        std::string body;
        std::string ignored;
        ReadWholeBody(request, body, 4096, ignored);
        WinHttpCloseHandle(request);
        WinHttpCloseHandle(connect);
        out_error = "下载返回 HTTP " + std::to_string(status) + "：" + TruncateForError(body);
        return OVRT_E_NETWORK;
    }

    std::wstring dest_wide = Utf8ToWideEngine(dest_path);
    std::wstring temp_wide = dest_wide + L".part";
    size_t slash = dest_path.find_last_of("\\/");
    if (slash != std::string::npos) {
        EnsureDirectoryUtf8(dest_path.substr(0, slash));
    }
    FILE* file = nullptr;
    if (_wfopen_s(&file, temp_wide.c_str(), L"wb") != 0 || file == nullptr) {
        WinHttpCloseHandle(request);
        WinHttpCloseHandle(connect);
        out_error = "无法写入下载文件：" + dest_path;
        return OVRT_E_IO;
    }

    bool ok = true;
    while (true) {
        DWORD available = 0;
        if (!WinHttpQueryDataAvailable(request, &available)) {
            out_error = "读取下载流失败（" + std::to_string(GetLastError()) + "）";
            ok = false;
            break;
        }
        if (available == 0) break;
        std::vector<char> buffer(std::min<DWORD>(available, 256 * 1024));
        while (available > 0) {
            DWORD chunk = std::min<DWORD>(available, static_cast<DWORD>(buffer.size()));
            DWORD read = 0;
            if (!WinHttpReadData(request, buffer.data(), chunk, &read)) {
                out_error = "读取下载数据失败（" + std::to_string(GetLastError()) + "）";
                ok = false;
                break;
            }
            if (read == 0) break;
            if (fwrite(buffer.data(), 1, read, file) != read) {
                out_error = "写入下载文件失败：" + dest_path;
                ok = false;
                break;
            }
            available -= read;
        }
        if (!ok) break;
    }
    fclose(file);
    WinHttpCloseHandle(request);
    WinHttpCloseHandle(connect);

    if (!ok) {
        DeleteFileW(temp_wide.c_str());
        return OVRT_E_IO;
    }
    if (!MoveFileExW(temp_wide.c_str(), dest_wide.c_str(), MOVEFILE_REPLACE_EXISTING)) {
        DeleteFileW(temp_wide.c_str());
        out_error = "替换目标文件失败（" + std::to_string(GetLastError()) + "）";
        return OVRT_E_IO;
    }
    return OVRT_OK;
}

namespace {

void AppendOscString(std::vector<uint8_t>& packet, const std::string& text) {
    packet.insert(packet.end(), text.begin(), text.end());
    packet.push_back(0);
    while (packet.size() % 4 != 0) packet.push_back(0);
}

bool EnsureWinsock() {
    static std::once_flag once;
    static bool ok = false;
    std::call_once(once, [] {
        WSADATA data{};
        ok = WSAStartup(MAKEWORD(2, 2), &data) == 0;
    });
    return ok;
}

}  // namespace

int32_t OscSendChatbox(const std::string& host,
                       int32_t port,
                       const std::string& text,
                       bool immediate,
                       bool sound) {
    if (!EnsureWinsock()) return OVRT_E_NETWORK;

    std::vector<uint8_t> packet;
    AppendOscString(packet, "/chatbox/input");
    std::string type_tag = ",s";
    type_tag += immediate ? 'T' : 'F';
    type_tag += sound ? 'T' : 'F';
    AppendOscString(packet, type_tag);
    AppendOscString(packet, text);

    sockaddr_in address{};
    address.sin_family = AF_INET;
    address.sin_port = htons(static_cast<uint16_t>(port));
    if (inet_pton(AF_INET, host.c_str(), &address.sin_addr) != 1) {
        addrinfo hints{};
        hints.ai_family = AF_INET;
        hints.ai_socktype = SOCK_DGRAM;
        addrinfo* result = nullptr;
        if (getaddrinfo(host.c_str(), nullptr, &hints, &result) != 0 || result == nullptr) {
            return OVRT_E_NETWORK;
        }
        address.sin_addr = reinterpret_cast<sockaddr_in*>(result->ai_addr)->sin_addr;
        freeaddrinfo(result);
    }

    SOCKET socket_handle = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (socket_handle == INVALID_SOCKET) return OVRT_E_NETWORK;
    int sent = sendto(socket_handle, reinterpret_cast<const char*>(packet.data()),
                      static_cast<int>(packet.size()), 0,
                      reinterpret_cast<const sockaddr*>(&address), sizeof(address));
    closesocket(socket_handle);
    return sent == static_cast<int>(packet.size()) ? OVRT_OK : OVRT_E_NETWORK;
}
