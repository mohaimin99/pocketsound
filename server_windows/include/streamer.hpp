#pragma once

#include "network_server.hpp"
#include "opus_encoder.hpp"
#include "wasapi_capture.hpp"

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace pocketsound {

// The whole server pipeline: WASAPI loopback -> Opus -> UDP. Used by both the console
// server (pocketsound-server.exe) and the tray app (PocketSound.exe).
class Streamer {
public:
    struct Options {
        uint16_t port = psp::DEFAULT_PORT;
        int bitrate_kbps = 320;
        int frame_samples = 240;  // 120 = 2.5 ms, 240 = 5 ms, 480 = 10 ms at 48 kHz
        bool redundancy = true;
        bool low_period = true;
        std::string name;  // shown on phones; empty = computer name
    };

    struct Status {
        bool running = false;
        std::string error;                 // empty unless start() failed
        int bitrate_kbps = 0;
        double capture_period_ms = 0.0;
        std::vector<ClientInfo> clients;
        TransportStats stats;
    };

    Streamer() = default;
    ~Streamer() { stop(); }
    Streamer(const Streamer &) = delete;
    Streamer &operator=(const Streamer &) = delete;

    // Opens the port, creates the encoder and starts capturing. On failure returns false and
    // status().error says why.
    bool start(const Options &options);
    void stop();
    bool running() const { return running_.load(); }

    // Takes effect immediately (the phone can also change it).
    void set_bitrate_kbps(int kbps);
    void set_redundancy(bool enabled);

    Status status() const;

private:
    std::unique_ptr<NetworkServer> network_;
    std::unique_ptr<OpusAudioEncoder> encoder_;
    std::unique_ptr<WasapiCapture> capture_;
    AudioFormat format_{};
    std::atomic<bool> running_{false};

    mutable std::mutex error_mutex_;
    std::string error_;

    // Capture-thread state.
    std::vector<float> accum_;
    size_t read_pos_ = 0;
    bool pending_discontinuity_ = true;
    uint8_t opus_buf_[1400] = {};

    void on_pcm(const float *pcm, size_t frames, bool discontinuity);
    void set_error(const std::string &e);
};

// Frame size in samples for a frame length in ms (2.5, 5 or 10); 0 if unsupported.
int frame_samples_for_ms(double ms);

} // namespace pocketsound
