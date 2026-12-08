#include "wasapi_capture.hpp"

#include <mmreg.h>
#include <ks.h>
#include <ksmedia.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <iostream>

#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "avrt.lib")
#pragma comment(lib, "ksuser.lib")

namespace pocketsound {

namespace {

constexpr REFERENCE_TIME kBufferDuration = 200000;  // 20 ms WASAPI buffer (in 100 ns units)
constexpr double kSilenceAfterMs = 40.0;            // start the silence filler after this much quiet
                                                    // (below the phone's 60 ms concealment limit)

template <typename T>
void safe_release(T *&p) {
    if (p) {
        p->Release();
        p = nullptr;
    }
}

double qpc_ms(LARGE_INTEGER a, LARGE_INTEGER b, LARGE_INTEGER freq) {
    return static_cast<double>(b.QuadPart - a.QuadPart) * 1000.0 / static_cast<double>(freq.QuadPart);
}

// Gains for folding one device channel into stereo, by speaker position.
void speaker_gains(DWORD speaker, float &l, float &r) {
    constexpr float h = 0.7071f;
    switch (speaker) {
        case SPEAKER_FRONT_LEFT: l = 1.f; r = 0.f; break;
        case SPEAKER_FRONT_RIGHT: l = 0.f; r = 1.f; break;
        case SPEAKER_FRONT_CENTER: l = h; r = h; break;
        case SPEAKER_LOW_FREQUENCY: l = 0.f; r = 0.f; break;
        case SPEAKER_BACK_LEFT: case SPEAKER_SIDE_LEFT: case SPEAKER_FRONT_LEFT_OF_CENTER:
        case SPEAKER_TOP_FRONT_LEFT: case SPEAKER_TOP_BACK_LEFT:
            l = h; r = 0.f; break;
        case SPEAKER_BACK_RIGHT: case SPEAKER_SIDE_RIGHT: case SPEAKER_FRONT_RIGHT_OF_CENTER:
        case SPEAKER_TOP_FRONT_RIGHT: case SPEAKER_TOP_BACK_RIGHT:
            l = 0.f; r = h; break;
        default: l = 0.5f; r = 0.5f; break;  // centre / top-centre / unknown
    }
}

} // namespace

WasapiCapture::WasapiCapture() = default;

WasapiCapture::~WasapiCapture() {
    stop();
}

bool WasapiCapture::start(AudioCallback callback, bool request_low_period) {
    if (is_running_.load()) return false;
    callback_ = std::move(callback);

    HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    com_initialized_ = SUCCEEDED(hr);
    if (FAILED(hr) && hr != RPC_E_CHANGED_MODE) {
        std::cerr << "[WASAPI] CoInitializeEx failed: 0x" << std::hex << hr << std::dec << "\n";
        return false;
    }

    hr = CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                          __uuidof(IMMDeviceEnumerator), reinterpret_cast<void **>(&enumerator_));
    if (FAILED(hr) || !enumerator_) {
        std::cerr << "[WASAPI] Cannot create device enumerator: 0x" << std::hex << hr << std::dec << "\n";
        release_all();
        return false;
    }

    hr = enumerator_->GetDefaultAudioEndpoint(eRender, eConsole, &device_);
    if (FAILED(hr) || !device_) {
        std::cerr << "[WASAPI] No default output device: 0x" << std::hex << hr << std::dec << "\n";
        release_all();
        return false;
    }

    if (request_low_period) request_minimum_engine_period();

    if (!init_client()) {
        release_all();
        return false;
    }

    hr = audio_client_->Start();
    if (FAILED(hr)) {
        std::cerr << "[WASAPI] Start failed: 0x" << std::hex << hr << std::dec << "\n";
        release_all();
        return false;
    }

    is_running_.store(true);
    capture_thread_ = std::thread(&WasapiCapture::capture_thread_main, this);
    return true;
}

void WasapiCapture::request_minimum_engine_period() {
    // A shared-mode render stream opened at the smallest period the driver allows makes the
    // Windows audio engine run at that period, which shortens the loopback capture interval too.
    IAudioClient3 *client3 = nullptr;
    HRESULT hr = device_->Activate(__uuidof(IAudioClient3), CLSCTX_ALL, nullptr,
                                   reinterpret_cast<void **>(&client3));
    if (FAILED(hr) || !client3) {
        std::cout << "[WASAPI] IAudioClient3 unavailable; using the default engine period\n";
        return;
    }

    WAVEFORMATEX *mix = nullptr;
    UINT32 def_frames = 0, fund_frames = 0, min_frames = 0, max_frames = 0;
    hr = client3->GetMixFormat(&mix);
    if (SUCCEEDED(hr)) {
        hr = client3->GetSharedModeEnginePeriod(mix, &def_frames, &fund_frames, &min_frames, &max_frames);
    }
    if (SUCCEEDED(hr) && min_frames > 0 && min_frames < def_frames) {
        hr = client3->InitializeSharedAudioStream(0, min_frames, mix, nullptr);
        if (SUCCEEDED(hr)) hr = client3->Start();
        if (SUCCEEDED(hr)) {
            period_client_ = client3;  // keep it running; released in release_all()
            client3 = nullptr;
            std::cout << "[WASAPI] Engine period lowered from " << def_frames << " to " << min_frames
                      << " frames (" << (min_frames * 1000.0 / mix->nSamplesPerSec) << " ms)\n";
        } else {
            std::cout << "[WASAPI] Driver refused a low-latency engine period (0x" << std::hex << hr
                      << std::dec << "); using the default\n";
        }
    } else {
        std::cout << "[WASAPI] Driver offers no engine period below the default ("
                  << (mix && def_frames ? def_frames * 1000.0 / mix->nSamplesPerSec : 10.0) << " ms)\n";
    }
    if (mix) CoTaskMemFree(mix);
    safe_release(client3);
}

bool WasapiCapture::init_client() {
    HRESULT hr = device_->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr,
                                   reinterpret_cast<void **>(&audio_client_));
    if (FAILED(hr) || !audio_client_) {
        std::cerr << "[WASAPI] IAudioClient activation failed: 0x" << std::hex << hr << std::dec << "\n";
        return false;
    }

    // Preferred path: ask Windows for 48 kHz stereo float and let the audio engine do any
    // sample-rate, channel and sample-format conversion.
    WAVEFORMATEXTENSIBLE want{};
    want.Format.wFormatTag = WAVE_FORMAT_EXTENSIBLE;
    want.Format.nChannels = kOutChannels;
    want.Format.nSamplesPerSec = kOutRate;
    want.Format.wBitsPerSample = 32;
    want.Format.nBlockAlign = kOutChannels * 4;
    want.Format.nAvgBytesPerSec = kOutRate * want.Format.nBlockAlign;
    want.Format.cbSize = sizeof(WAVEFORMATEXTENSIBLE) - sizeof(WAVEFORMATEX);
    want.Samples.wValidBitsPerSample = 32;
    want.dwChannelMask = SPEAKER_FRONT_LEFT | SPEAKER_FRONT_RIGHT;
    want.SubFormat = KSDATAFORMAT_SUBTYPE_IEEE_FLOAT;

    const DWORD base_flags = AUDCLNT_STREAMFLAGS_LOOPBACK | AUDCLNT_STREAMFLAGS_EVENTCALLBACK;
    hr = audio_client_->Initialize(AUDCLNT_SHAREMODE_SHARED,
                                   base_flags | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM |
                                       AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
                                   kBufferDuration, 0, &want.Format, nullptr);

    WAVEFORMATEX *mix = nullptr;
    if (SUCCEEDED(hr)) {
        native_float_stereo_48k_ = true;
        std::cout << "[WASAPI] Loopback capture: Windows converts to 48000 Hz stereo float\n";
        if (SUCCEEDED(audio_client_->GetMixFormat(&mix)) && mix) {
            std::cout << "[WASAPI] Device mix format: " << mix->nSamplesPerSec << " Hz, " << mix->nChannels
                      << " ch, " << mix->wBitsPerSample << "-bit\n";
            CoTaskMemFree(mix);
            mix = nullptr;
        }
    } else {
        // Fallback: capture in the device's own mix format and convert here.
        std::cout << "[WASAPI] Automatic conversion unavailable (0x" << std::hex << hr << std::dec
                  << "); converting in software\n";
        safe_release(audio_client_);
        hr = device_->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr,
                               reinterpret_cast<void **>(&audio_client_));
        if (SUCCEEDED(hr)) hr = audio_client_->GetMixFormat(&mix);
        if (FAILED(hr) || !mix) {
            std::cerr << "[WASAPI] GetMixFormat failed: 0x" << std::hex << hr << std::dec << "\n";
            return false;
        }
        hr = audio_client_->Initialize(AUDCLNT_SHAREMODE_SHARED, base_flags, kBufferDuration, 0, mix, nullptr);
        if (FAILED(hr)) {
            std::cerr << "[WASAPI] Initialize failed: 0x" << std::hex << hr << std::dec << "\n";
            CoTaskMemFree(mix);
            return false;
        }

        dev_rate_ = mix->nSamplesPerSec;
        dev_channels_ = mix->nChannels;
        dev_bits_ = mix->wBitsPerSample;
        dev_valid_bits_ = mix->wBitsPerSample;
        dev_float_ = mix->wFormatTag == WAVE_FORMAT_IEEE_FLOAT;
        DWORD mask = 0;
        if (mix->wFormatTag == WAVE_FORMAT_EXTENSIBLE) {
            auto *ext = reinterpret_cast<WAVEFORMATEXTENSIBLE *>(mix);
            dev_float_ = IsEqualGUID(ext->SubFormat, KSDATAFORMAT_SUBTYPE_IEEE_FLOAT) != FALSE;
            dev_valid_bits_ = ext->Samples.wValidBitsPerSample ? ext->Samples.wValidBitsPerSample : dev_bits_;
            mask = ext->dwChannelMask;
        }
        CoTaskMemFree(mix);

        // Build the stereo fold-down table.
        downmix_l_.assign(dev_channels_, 0.f);
        downmix_r_.assign(dev_channels_, 0.f);
        if (dev_channels_ == 1) {
            downmix_l_[0] = downmix_r_[0] = 1.f;
        } else if (dev_channels_ == 2 && (mask == 0 || mask == (SPEAKER_FRONT_LEFT | SPEAKER_FRONT_RIGHT))) {
            downmix_l_[0] = 1.f;
            downmix_r_[1] = 1.f;
        } else {
            int ch = 0;
            for (DWORD bit = 1; bit != 0 && ch < dev_channels_; bit <<= 1) {
                if (mask & bit) {
                    speaker_gains(bit, downmix_l_[ch], downmix_r_[ch]);
                    ++ch;
                }
            }
            for (; ch < dev_channels_; ++ch) { downmix_l_[ch] = downmix_r_[ch] = 0.5f; }
            float sum_l = 0.f, sum_r = 0.f;
            for (int c = 0; c < dev_channels_; ++c) { sum_l += downmix_l_[c]; sum_r += downmix_r_[c]; }
            const float norm = 1.f / std::max(1.f, std::max(sum_l, sum_r));
            for (int c = 0; c < dev_channels_; ++c) { downmix_l_[c] *= norm; downmix_r_[c] *= norm; }
        }
        native_float_stereo_48k_ = dev_float_ && dev_channels_ == 2 && dev_rate_ == kOutRate &&
                                   dev_bits_ == 32 && downmix_l_[0] == 1.f && downmix_r_[1] == 1.f;

        std::cout << "[WASAPI] Device format: " << dev_rate_ << " Hz, " << dev_channels_ << " ch, "
                  << dev_valid_bits_ << "-bit " << (dev_float_ ? "float" : "PCM");
        if (dev_rate_ != kOutRate) std::cout << " (resampling to 48000 Hz)";
        if (dev_channels_ != 2) std::cout << " (folding down to stereo)";
        std::cout << "\n";
    }

    REFERENCE_TIME def_period = 0, min_period = 0;
    if (SUCCEEDED(audio_client_->GetDevicePeriod(&def_period, &min_period))) {
        capture_period_ms_ = def_period / 10000.0;
    }

    audio_event_ = CreateEvent(nullptr, FALSE, FALSE, nullptr);
    if (!audio_event_) {
        std::cerr << "[WASAPI] CreateEvent failed\n";
        return false;
    }
    hr = audio_client_->SetEventHandle(audio_event_);
    if (FAILED(hr)) {
        std::cerr << "[WASAPI] SetEventHandle failed: 0x" << std::hex << hr << std::dec << "\n";
        return false;
    }
    hr = audio_client_->GetService(__uuidof(IAudioCaptureClient), reinterpret_cast<void **>(&capture_client_));
    if (FAILED(hr) || !capture_client_) {
        std::cerr << "[WASAPI] GetService(IAudioCaptureClient) failed: 0x" << std::hex << hr << std::dec << "\n";
        return false;
    }
    return true;
}

void WasapiCapture::stop() {
    if (is_running_.exchange(false)) {
        if (audio_event_) SetEvent(audio_event_);
        if (capture_thread_.joinable()) capture_thread_.join();
    }
    release_all();
}

void WasapiCapture::release_all() {
    if (audio_client_) audio_client_->Stop();
    if (period_client_) period_client_->Stop();
    safe_release(capture_client_);
    safe_release(audio_client_);
    safe_release(period_client_);
    safe_release(device_);
    safe_release(enumerator_);
    if (audio_event_) {
        CloseHandle(audio_event_);
        audio_event_ = nullptr;
    }
    if (com_initialized_) {
        CoUninitialize();
        com_initialized_ = false;
    }
}

void WasapiCapture::deliver_silence(size_t frames, bool discontinuity) {
    out_buf_.assign(frames * kOutChannels, 0.f);
    callback_(out_buf_.data(), frames, discontinuity);
}

void WasapiCapture::deliver_device_frames(const BYTE *data, UINT32 frames, bool silent, bool discontinuity) {
    if (frames == 0) return;

    if (native_float_stereo_48k_) {
        if (silent) {
            deliver_silence(frames, discontinuity);
        } else {
            callback_(reinterpret_cast<const float *>(data), frames, discontinuity);
        }
        return;
    }

    // 1. Device samples -> float -> stereo.
    stereo_buf_.resize(static_cast<size_t>(frames) * 2);
    const size_t bytes_per_sample = dev_bits_ / 8;
    for (UINT32 f = 0; f < frames; ++f) {
        float l = 0.f, r = 0.f;
        if (!silent) {
            for (int c = 0; c < dev_channels_; ++c) {
                const BYTE *p = data + (static_cast<size_t>(f) * dev_channels_ + c) * bytes_per_sample;
                float v;
                if (dev_float_) {
                    std::memcpy(&v, p, 4);
                } else if (dev_bits_ == 16) {
                    int16_t s;
                    std::memcpy(&s, p, 2);
                    v = s / 32768.f;
                } else if (dev_bits_ == 24) {
                    const uint32_t u = (static_cast<uint32_t>(p[2]) << 24) | (static_cast<uint32_t>(p[1]) << 16) |
                                       (static_cast<uint32_t>(p[0]) << 8);
                    v = static_cast<int32_t>(u) / 2147483648.f;
                } else if (dev_bits_ == 32) {
                    int32_t s;
                    std::memcpy(&s, p, 4);  // valid bits are left-aligned in the container
                    v = s / 2147483648.f;
                } else {
                    v = 0.f;
                }
                l += v * downmix_l_[c];
                r += v * downmix_r_[c];
            }
        }
        stereo_buf_[f * 2] = l;
        stereo_buf_[f * 2 + 1] = r;
    }

    // 2. Rate conversion (linear; only used when Windows will not convert for us).
    if (dev_rate_ == kOutRate) {
        callback_(stereo_buf_.data(), frames, discontinuity);
        return;
    }
    const double step = static_cast<double>(dev_rate_) / kOutRate;
    out_buf_.clear();
    auto sample = [&](long idx, int ch) -> float {
        return idx < 0 ? resample_prev_[ch] : stereo_buf_[static_cast<size_t>(idx) * 2 + ch];
    };
    double pos = resample_pos_;
    while (pos < static_cast<double>(frames) - 1.0) {
        const long i = static_cast<long>(std::floor(pos));
        const float t = static_cast<float>(pos - i);
        for (int ch = 0; ch < 2; ++ch) {
            const float a = sample(i, ch), b = sample(i + 1, ch);
            out_buf_.push_back(a + (b - a) * t);
        }
        pos += step;
    }
    resample_pos_ = pos - frames;
    resample_prev_[0] = stereo_buf_[(frames - 1) * 2];
    resample_prev_[1] = stereo_buf_[(frames - 1) * 2 + 1];
    if (!out_buf_.empty()) callback_(out_buf_.data(), out_buf_.size() / 2, discontinuity);
}

void WasapiCapture::capture_thread_main() {
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    DWORD task_index = 0;
    HANDLE mm_handle = AvSetMmThreadCharacteristicsW(L"Pro Audio", &task_index);
    if (!mm_handle) mm_handle = AvSetMmThreadCharacteristicsW(L"Audio", &task_index);

    LARGE_INTEGER freq{}, last_data{}, silence_start{}, now{};
    QueryPerformanceFrequency(&freq);
    QueryPerformanceCounter(&last_data);
    bool in_silence = false;
    bool pending_discontinuity = true;
    uint64_t silence_frames_sent = 0;

    while (is_running_.load()) {
        WaitForSingleObject(audio_event_, 5);
        if (!is_running_.load()) break;

        bool got_data = false;
        UINT32 packet_frames = 0;
        while (SUCCEEDED(capture_client_->GetNextPacketSize(&packet_frames)) && packet_frames > 0) {
            BYTE *data = nullptr;
            UINT32 frames = 0;
            DWORD flags = 0;
            if (FAILED(capture_client_->GetBuffer(&data, &frames, &flags, nullptr, nullptr))) break;

            const bool disc = pending_discontinuity || in_silence ||
                              (flags & AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY) != 0;
            deliver_device_frames(data, frames, (flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0, disc);
            capture_client_->ReleaseBuffer(frames);

            pending_discontinuity = false;
            in_silence = false;
            got_data = true;
        }

        QueryPerformanceCounter(&now);
        if (got_data) {
            last_data = now;
            continue;
        }

        // Windows delivers no loopback packets while nothing is playing. Keep the stream
        // continuous with generated silence so the phone stays primed and in sync.
        if (!in_silence && qpc_ms(last_data, now, freq) >= kSilenceAfterMs) {
            in_silence = true;
            silence_start = now;
            silence_frames_sent = 0;
            pending_discontinuity = true;
        }
        if (in_silence) {
            const uint64_t due = static_cast<uint64_t>(qpc_ms(silence_start, now, freq) * kOutRate / 1000.0);
            if (due > silence_frames_sent + 240) {
                const size_t n = static_cast<size_t>(due - silence_frames_sent);
                deliver_silence(n, pending_discontinuity);
                pending_discontinuity = false;
                silence_frames_sent += n;
            }
        }
    }

    if (mm_handle) AvRevertMmThreadCharacteristics(mm_handle);
    CoUninitialize();
}

} // namespace pocketsound
