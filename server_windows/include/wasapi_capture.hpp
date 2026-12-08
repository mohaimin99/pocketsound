#pragma once

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <winsock2.h>
#include <windows.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <avrt.h>
#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <thread>
#include <vector>

namespace pocketsound {

// Captures whatever Windows is playing (WASAPI loopback on the default output device) and
// always delivers 48 kHz, stereo, interleaved float, whatever the device's own format is.
class WasapiCapture {
public:
    static constexpr uint32_t kOutRate = 48000;
    static constexpr uint16_t kOutChannels = 2;

    // pcm: interleaved stereo float at 48 kHz. discontinuity: set on the first block after a
    // gap (silence filler starting/stopping, device glitch).
    using AudioCallback = std::function<void(const float *pcm, size_t frames, bool discontinuity)>;

    WasapiCapture();
    ~WasapiCapture();

    bool start(AudioCallback callback, bool request_low_period = true);
    void stop();

    bool is_running() const { return is_running_.load(); }
    double capture_period_ms() const { return capture_period_ms_; }

private:
    bool init_client();
    void request_minimum_engine_period();
    void capture_thread_main();
    void deliver_device_frames(const BYTE *data, UINT32 frames, bool silent, bool discontinuity);
    void deliver_silence(size_t frames, bool discontinuity);
    void release_all();

    AudioCallback callback_;
    std::atomic<bool> is_running_{false};
    std::thread capture_thread_;

    IMMDeviceEnumerator *enumerator_ = nullptr;
    IMMDevice *device_ = nullptr;
    IAudioClient *audio_client_ = nullptr;
    IAudioCaptureClient *capture_client_ = nullptr;
    IAudioClient *period_client_ = nullptr;  // silent render stream that lowers the engine period
    HANDLE audio_event_ = nullptr;
    bool com_initialized_ = false;

    // Format actually delivered by WASAPI.
    bool native_float_stereo_48k_ = false;  // AUTOCONVERTPCM path: no conversion needed
    uint32_t dev_rate_ = 48000;
    uint16_t dev_channels_ = 2;
    uint16_t dev_bits_ = 32;        // container bits per sample
    uint16_t dev_valid_bits_ = 32;
    bool dev_float_ = true;
    std::vector<float> downmix_l_, downmix_r_;  // per-device-channel gains
    double capture_period_ms_ = 10.0;

    // Fallback linear resampler state (only used if Windows refuses to convert for us).
    double resample_pos_ = 0.0;
    float resample_prev_[2] = {0.f, 0.f};

    std::vector<float> stereo_buf_;
    std::vector<float> out_buf_;
};

} // namespace pocketsound
