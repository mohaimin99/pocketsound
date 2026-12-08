#include "wasapi_capture.hpp"
#include "opus_encoder.hpp"
#include "network_server.hpp"

#include <timeapi.h>

#include <atomic>
#include <chrono>
#include <csignal>
#include <cstring>
#include <iostream>
#include <string>
#include <thread>
#include <vector>

static std::atomic<bool> g_running{true};

static void signal_handler(int) {
    g_running.store(false);
}

static uint64_t now_us() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
               std::chrono::steady_clock::now().time_since_epoch()).count();
}

static void print_usage() {
    std::cout << "Usage: pocketsound-server.exe [options]\n"
                 "  --port N          UDP port (default 59100)\n"
                 "  --bitrate KBPS    Opus bitrate, 32-510 (default 320)\n"
                 "  --frame-ms MS     Opus frame length: 2.5, 5 or 10 (default 5)\n"
                 "  --no-redundancy   Do not send each frame twice to capable clients\n"
                 "  --no-low-period   Do not ask Windows for a shorter audio engine period\n";
}

int main(int argc, char *argv[]) {
    std::cout << std::unitbuf;  // logs appear immediately, even when redirected
    // 1 ms timer resolution: keeps the silence filler and waits from batching into 15.6 ms ticks.
    timeBeginPeriod(1);
    std::signal(SIGINT, signal_handler);
    std::signal(SIGTERM, signal_handler);

    uint16_t port = 59100;
    int bitrate_kbps = 320;
    double frame_ms = 5.0;
    bool redundancy = true;
    bool low_period = true;

    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        try {
            if (arg == "--port" && i + 1 < argc) {
                port = static_cast<uint16_t>(std::stoi(argv[++i]));
            } else if (arg == "--bitrate" && i + 1 < argc) {
                bitrate_kbps = std::stoi(argv[++i]);
            } else if (arg == "--frame-ms" && i + 1 < argc) {
                frame_ms = std::stod(argv[++i]);
            } else if (arg == "--no-redundancy") {
                redundancy = false;
            } else if (arg == "--no-low-period") {
                low_period = false;
            } else if (arg == "--help" || arg == "-h") {
                print_usage();
                return 0;
            } else {
                std::cerr << "Unknown option: " << arg << "\n";
                print_usage();
                return 1;
            }
        } catch (...) {
            std::cerr << "Invalid value for " << arg << "\n";
            return 1;
        }
    }

    int frame_samples;
    if (frame_ms == 2.5) frame_samples = 120;
    else if (frame_ms == 5.0) frame_samples = 240;
    else if (frame_ms == 10.0) frame_samples = 480;
    else {
        std::cerr << "--frame-ms must be 2.5, 5 or 10\n";
        return 1;
    }

    std::cout << "================================================================\n"
                 "   POCKETSOUND ENGINE - WINDOWS SERVER\n"
                 "   WASAPI loopback -> Opus (CELT low-delay) -> UDP\n"
                 "================================================================\n";

    pocketsound::NetworkServer network_server;
    network_server.set_redundancy_enabled(redundancy);
    if (!network_server.start(port)) {
        std::cerr << "[Error] Could not open UDP port " << port << "\n";
        return 1;
    }

    pocketsound::AudioFormat format;
    format.sample_rate = pocketsound::WasapiCapture::kOutRate;
    format.channels = pocketsound::WasapiCapture::kOutChannels;
    format.frame_samples = static_cast<uint16_t>(frame_samples);

    pocketsound::OpusAudioEncoder encoder;
    if (!encoder.init(format, bitrate_kbps * 1000)) {
        network_server.stop();
        return 1;
    }
    network_server.send_announce(format, encoder.get_bitrate());

    network_server.set_feedback_callback([&](uint32_t loss_pct_scaled, uint32_t, uint32_t) {
        encoder.set_packet_loss_percent(static_cast<int>(loss_pct_scaled / 100));
    });
    network_server.set_control_callback([&](uint8_t cmd, uint32_t param) {
        if (cmd == psp::CMD_SET_BITRATE && param > 0) {
            encoder.set_bitrate(static_cast<int>(param));
            network_server.send_announce(format, encoder.get_bitrate());
        }
    });

    // PCM accumulator: append at the end, consume from a read offset, compact occasionally.
    // Only touched from the WASAPI capture thread.
    const size_t frame_values = static_cast<size_t>(frame_samples) * format.channels;
    std::vector<float> accum;
    accum.reserve(48000 * 2);
    size_t read_pos = 0;
    bool pending_discontinuity = true;
    uint8_t opus_buf[1400];

    pocketsound::WasapiCapture capture;
    const bool ok = capture.start(
        [&](const float *pcm, size_t frames, bool discontinuity) {
            if (discontinuity) pending_discontinuity = true;
            accum.insert(accum.end(), pcm, pcm + frames * format.channels);

            while (accum.size() - read_pos >= frame_values) {
                const int bytes = encoder.encode(accum.data() + read_pos, frame_samples, opus_buf,
                                                 static_cast<int>(sizeof(opus_buf)));
                read_pos += frame_values;
                if (bytes > 0) {
                    const uint16_t flags = pending_discontinuity ? psp::FLAG_DISCONTINUITY : psp::FLAG_NONE;
                    network_server.broadcast_audio(opus_buf, static_cast<size_t>(bytes), now_us(), flags);
                    pending_discontinuity = false;
                }
            }
            if (read_pos > 0 && read_pos * 2 >= accum.size()) {
                accum.erase(accum.begin(), accum.begin() + static_cast<std::ptrdiff_t>(read_pos));
                read_pos = 0;
            }
        },
        low_period);

    if (!ok) {
        std::cerr << "[Error] Could not start WASAPI loopback capture\n";
        network_server.stop();
        return 1;
    }

    std::cout << "[Main] Streaming. Capture period " << capture.capture_period_ms() << " ms, "
              << (redundancy ? "redundancy on" : "redundancy off") << ". Press Ctrl+C to stop.\n"
              << "----------------------------------------------------------------\n";

    uint64_t last_packets = 0;
    while (g_running.load()) {
        std::this_thread::sleep_for(std::chrono::seconds(2));
        const auto stats = network_server.get_stats();
        const uint64_t pps = (stats.packets_sent - last_packets) / 2;
        last_packets = stats.packets_sent;
        std::cout << "[Telemetry] Clients: " << stats.active_clients << " | Pkts/s: " << pps
                  << " | Loss: " << (stats.client_reported_loss_pct / 100.0) << "%"
                  << " | Jitter: " << (stats.client_reported_jitter_us / 1000.0) << " ms"
                  << " | Phone buffer: " << stats.client_reported_buffer_ms << " ms"
                  << " | RTT: " << stats.client_reported_rtt_ms << " ms\n";
    }

    std::cout << "\n[Main] Stopping...\n";
    capture.stop();
    network_server.stop();
    timeEndPeriod(1);
    return 0;
}
