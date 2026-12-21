#include "internal.h"

#include <audioclient.h>
#include <mmdeviceapi.h>
#include <objbase.h>
#include <wrl/client.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

using Microsoft::WRL::ComPtr;

namespace {

constexpr int kTargetRate = 16000;
constexpr int kFrameSamples = 320; /* 20ms @ 16k */

std::atomic<uint64_t> g_wav_sequence{0};

bool WriteWavFile(const std::string& path, const std::vector<int16_t>& samples) {
    FILE* file = nullptr;
    if (_wfopen_s(&file, Utf8ToWideEngine(path).c_str(), L"wb") != 0 || file == nullptr) {
        return false;
    }
    const uint32_t data_bytes = static_cast<uint32_t>(samples.size() * sizeof(int16_t));
    const uint32_t riff_size = 36 + data_bytes;
    const uint16_t format = 1;
    const uint16_t channels = 1;
    const uint32_t rate = kTargetRate;
    const uint32_t byte_rate = rate * channels * 2;
    const uint16_t block_align = channels * 2;
    const uint16_t bits = 16;
    fwrite("RIFF", 1, 4, file);
    fwrite(&riff_size, 4, 1, file);
    fwrite("WAVE", 1, 4, file);
    fwrite("fmt ", 1, 4, file);
    const uint32_t fmt_size = 16;
    fwrite(&fmt_size, 4, 1, file);
    fwrite(&format, 2, 1, file);
    fwrite(&channels, 2, 1, file);
    fwrite(&rate, 4, 1, file);
    fwrite(&byte_rate, 4, 1, file);
    fwrite(&block_align, 2, 1, file);
    fwrite(&bits, 2, 1, file);
    fwrite("data", 1, 4, file);
    fwrite(&data_bytes, 4, 1, file);
    if (!samples.empty()) {
        fwrite(samples.data(), sizeof(int16_t), samples.size(), file);
    }
    fclose(file);
    return true;
}

class Resampler {
public:
    explicit Resampler(int source_rate) {
        step_ = static_cast<double>(source_rate) / static_cast<double>(kTargetRate);
    }

    void Feed(const float* input, size_t count, std::vector<float>& output) {
        if (step_ <= 0.0) return;
        buffer_.insert(buffer_.end(), input, input + count);
        while (position_ + 1.0 < static_cast<double>(buffer_.size())) {
            size_t index = static_cast<size_t>(position_);
            double fraction = position_ - static_cast<double>(index);
            float value = static_cast<float>(
                buffer_[index] * (1.0 - fraction) + buffer_[index + 1] * fraction);
            output.push_back(value);
            position_ += step_;
        }
        size_t drop = static_cast<size_t>(position_);
        if (drop > 0 && drop <= buffer_.size()) {
            buffer_.erase(buffer_.begin(), buffer_.begin() + static_cast<ptrdiff_t>(drop));
            position_ -= static_cast<double>(drop);
        }
    }

private:
    double step_ = 1.0;
    double position_ = 0.0;
    std::vector<float> buffer_;
};

float FrameRms(const float* samples, size_t count) {
    if (count == 0) return 0.0f;
    double sum = 0.0;
    for (size_t i = 0; i < count; ++i) {
        sum += static_cast<double>(samples[i]) * static_cast<double>(samples[i]);
    }
    return static_cast<float>(std::sqrt(sum / static_cast<double>(count)));
}

class Segmenter {
public:
    Segmenter(int32_t source, std::string directory)
        : source_(source), directory_(std::move(directory)) {}

    void Feed(const std::vector<float>& samples) {
        pending_.insert(pending_.end(), samples.begin(), samples.end());
        size_t offset = 0;
        while (offset + kFrameSamples <= pending_.size()) {
            ProcessFrame(pending_.data() + offset);
            offset += kFrameSamples;
        }
        if (offset > 0) {
            pending_.erase(pending_.begin(), pending_.begin() + static_cast<ptrdiff_t>(offset));
        }
    }

    void Reset() {
        pending_.clear();
        preroll_.clear();
        speech_.clear();
        active_ = false;
        silence_frames_ = 0;
    }

private:
    void ProcessFrame(const float* frame) {
        float rms = FrameRms(frame, kFrameSamples);
        if (!active_) {
            noise_floor_ = noise_floor_ * 0.995f + rms * 0.005f;
            float threshold = std::max(0.0045f, noise_floor_ * 2.8f);
            if (rms > threshold) {
                active_ = true;
                silence_frames_ = 0;
                speech_.clear();
                speech_.reserve(preroll_.size() + kFrameSamples * 4);
                speech_.insert(speech_.end(), preroll_.begin(), preroll_.end());
                AppendFrame(frame);
                preroll_.clear();
            } else {
                preroll_.insert(preroll_.end(), frame, frame + kFrameSamples);
                constexpr size_t kPrerollLimit = kTargetRate * 300 / 1000;
                if (preroll_.size() > kPrerollLimit) {
                    preroll_.erase(preroll_.begin(),
                                   preroll_.begin() +
                                       static_cast<ptrdiff_t>(preroll_.size() - kPrerollLimit));
                }
            }
            return;
        }

        AppendFrame(frame);
        float threshold = std::max(0.0045f, noise_floor_ * 2.8f);
        if (rms < threshold * 0.75f) {
            ++silence_frames_;
        } else {
            silence_frames_ = 0;
        }

        const int max_frames = kTargetRate * 8 / kFrameSamples;
        const int silence_limit = kTargetRate * 600 / 1000 / kFrameSamples;
        const int speech_frames = static_cast<int>(speech_.size()) / kFrameSamples;
        if (silence_frames_ >= silence_limit || speech_frames >= max_frames) {
            Finalize();
        }
    }

    void AppendFrame(const float* frame) {
        int16_t* target = nullptr;
        size_t old_size = speech_.size();
        speech_.resize(old_size + kFrameSamples);
        target = speech_.data() + old_size;
        for (int i = 0; i < kFrameSamples; ++i) {
            float value = std::clamp(frame[i], -1.0f, 1.0f);
            target[i] = static_cast<int16_t>(value * 32767.0f);
        }
    }

    void Finalize() {
        const size_t min_samples = kTargetRate * 350 / 1000;
        if (speech_.size() >= min_samples) {
            uint64_t seq = g_wav_sequence.fetch_add(1);
            char name[128];
            snprintf(name, sizeof(name), "seg_%d_%llu_%llu.wav", source_,
                     static_cast<unsigned long long>(GetTickCount64()),
                     static_cast<unsigned long long>(seq));
            std::string path = directory_;
            if (!path.empty() && path.back() != '\\' && path.back() != '/') path += '\\';
            path += name;
            if (WriteWavFile(path, speech_)) {
                int duration_ms = static_cast<int32_t>(speech_.size() * 1000 / kTargetRate);
                EnqueueSegment(source_, path, duration_ms);
            } else {
                SetLastErrorText("写入音频分段失败：" + path);
            }
        }
        speech_.clear();
        silence_frames_ = 0;
        active_ = false;
    }

    int32_t source_;
    std::string directory_;
    std::vector<float> pending_;
    std::vector<float> preroll_;
    std::vector<int16_t> speech_;
    bool active_ = false;
    int silence_frames_ = 0;
    float noise_floor_ = 0.0035f;
};

bool IsFloatFormat(const WAVEFORMATEX* format) {
    if (format->wFormatTag == WAVE_FORMAT_IEEE_FLOAT) return true;
    if (format->wFormatTag != WAVE_FORMAT_EXTENSIBLE) return false;
    if (format->cbSize < 22) return false;
    const auto* extensible = reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(format);
    return IsEqualGUID(extensible->SubFormat, KSDATAFORMAT_SUBTYPE_IEEE_FLOAT) != 0;
}

bool IsPcm16Format(const WAVEFORMATEX* format) {
    if (format->wFormatTag == WAVE_FORMAT_PCM) return format->wBitsPerSample == 16;
    if (format->wFormatTag != WAVE_FORMAT_EXTENSIBLE) return false;
    if (format->cbSize < 22) return false;
    const auto* extensible = reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(format);
    return IsEqualGUID(extensible->SubFormat, KSDATAFORMAT_SUBTYPE_PCM) != 0 &&
           format->wBitsPerSample == 16;
}

std::string CaptureErrorText(const char* stage, HRESULT hr) {
    char buffer[256];
    snprintf(buffer, sizeof(buffer), "%s失败（HRESULT=0x%08lX）", stage,
             static_cast<unsigned long>(hr));
    return buffer;
}

void CaptureLoop(EDataFlow flow, bool loopback, int32_t source) {
    HRESULT com = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    bool need_uninitialize = SUCCEEDED(com);

    auto set_error = [source](const std::string& text) {
        if (source == 0) {
            SetSystemError(text);
        } else {
            SetMicError(text);
        }
    };
    auto set_capturing = [source](bool value) {
        if (source == 0) {
            g_engine.system_capturing.store(value);
        } else {
            g_engine.mic_capturing.store(value);
        }
    };

    while (g_engine.running.load()) {
        ovrt_config config = SnapshotConfig();
        bool enabled = source == 0 ? config.system_enabled != 0 : config.mic_enabled != 0;
        std::string segment_dir = ConfigField(config.segment_dir, sizeof(config.segment_dir));

        ComPtr<IMMDeviceEnumerator> enumerator;
        HRESULT hr = CoCreateInstance(
            __uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, IID_PPV_ARGS(&enumerator));
        if (FAILED(hr)) {
            set_error(CaptureErrorText("创建音频设备枚举器", hr));
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        ComPtr<IMMDevice> device;
        hr = enumerator->GetDefaultAudioEndpoint(flow, eConsole, &device);
        if (FAILED(hr)) {
            set_error(CaptureErrorText("获取默认音频设备", hr));
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        ComPtr<IAudioClient> client;
        hr = device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr,
                              reinterpret_cast<void**>(client.GetAddressOf()));
        if (FAILED(hr)) {
            set_error(CaptureErrorText("激活音频客户端", hr));
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        WAVEFORMATEX* mix_format = nullptr;
        hr = client->GetMixFormat(&mix_format);
        if (FAILED(hr) || mix_format == nullptr) {
            set_error(CaptureErrorText("读取混音格式", hr));
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        const bool is_float = IsFloatFormat(mix_format);
        const bool is_pcm16 = IsPcm16Format(mix_format);
        if (!is_float && !is_pcm16) {
            char message[128];
            snprintf(message, sizeof(message), "不支持的音频采样格式（tag=%u bits=%u）",
                     mix_format->wFormatTag, mix_format->wBitsPerSample);
            set_error(message);
            CoTaskMemFree(mix_format);
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        const int channels = std::max(1, static_cast<int>(mix_format->nChannels));
        const int sample_rate = static_cast<int>(mix_format->nSamplesPerSec);
        const int block_align = static_cast<int>(mix_format->nBlockAlign);

        DWORD flags = loopback ? AUDCLNT_STREAMFLAGS_LOOPBACK : 0;
        hr = client->Initialize(AUDCLNT_SHAREMODE_SHARED, flags, 1000000, 0, mix_format, nullptr);
        if (FAILED(hr)) {
            set_error(CaptureErrorText(loopback ? "初始化系统音频回环" : "初始化麦克风共享采集", hr));
            CoTaskMemFree(mix_format);
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        ComPtr<IAudioCaptureClient> capture;
        hr = client->GetService(IID_PPV_ARGS(&capture));
        if (FAILED(hr)) {
            set_error(CaptureErrorText("获取音频采集服务", hr));
            CoTaskMemFree(mix_format);
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        hr = client->Start();
        if (FAILED(hr)) {
            set_error(CaptureErrorText("启动音频采集", hr));
            CoTaskMemFree(mix_format);
            set_capturing(false);
            Sleep(2000);
            continue;
        }

        Resampler resampler(sample_rate);
        Segmenter segmenter(source, segment_dir);
        std::vector<float> mono;
        std::vector<float> resampled_16k;
        bool last_enabled = enabled;
        if (enabled) {
            set_capturing(true);
            set_error("");
        }

        while (g_engine.running.load()) {
            ovrt_config latest = SnapshotConfig();
            bool now_enabled = source == 0 ? latest.system_enabled != 0 : latest.mic_enabled != 0;
            if (now_enabled != last_enabled) {
                last_enabled = now_enabled;
                set_capturing(now_enabled);
                segmenter.Reset();
                if (now_enabled) set_error("");
            }

            UINT32 packet_frames = 0;
            hr = capture->GetNextPacketSize(&packet_frames);
            if (FAILED(hr)) {
                set_error(CaptureErrorText("读取采集包大小", hr));
                break;
            }
            if (packet_frames == 0) {
                Sleep(10);
                continue;
            }

            BYTE* data = nullptr;
            UINT32 frames = 0;
            DWORD buffer_flags = 0;
            hr = capture->GetBuffer(&data, &frames, &buffer_flags, nullptr, nullptr);
            if (FAILED(hr)) {
                set_error(CaptureErrorText("读取采集缓冲", hr));
                break;
            }

            if (now_enabled && frames > 0 && block_align > 0) {
                mono.resize(frames);
                const bool silent = (buffer_flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0;
                for (UINT32 i = 0; i < frames; ++i) {
                    if (silent || data == nullptr) {
                        mono[i] = 0.0f;
                        continue;
                    }
                    float sum = 0.0f;
                    for (int channel = 0; channel < channels; ++channel) {
                        if (is_float) {
                            const auto* sample = reinterpret_cast<const float*>(
                                data + static_cast<size_t>(i) * block_align);
                            sum += sample[channel];
                        } else {
                            const auto* sample = reinterpret_cast<const int16_t*>(
                                data + static_cast<size_t>(i) * block_align);
                            sum += static_cast<float>(sample[channel]) / 32768.0f;
                        }
                    }
                    mono[i] = sum / static_cast<float>(channels);
                }
                resampled_16k.clear();
                resampler.Feed(mono.data(), mono.size(), resampled_16k);
                if (!resampled_16k.empty()) segmenter.Feed(resampled_16k);
            }

            capture->ReleaseBuffer(frames);
        }

        client->Stop();
        CoTaskMemFree(mix_format);
        set_capturing(false);
        if (g_engine.running.load()) {
            // 设备切换 / 流失效后等一会再重试，避免高频空转
            Sleep(500);
        }
    }

    set_capturing(false);
    if (need_uninitialize) CoUninitialize();
}

}  // namespace

void SystemCaptureThreadMain() {
    CaptureLoop(eRender, true, 0);
}

void MicCaptureThreadMain() {
    CaptureLoop(eCapture, false, 1);
}
