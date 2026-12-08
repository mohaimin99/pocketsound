// pocketsound-server.exe: console version of the PocketSound server, for scripts and
// troubleshooting. The tray app (tray_main.cpp) runs the same Streamer.
#include "streamer.hpp"

#include <timeapi.h>

#include <atomic>
#include <chrono>
#include <csignal>
#include <iostream>
#include <string>
#include <thread>

static std::atomic<bool> g_running{true};

static void signal_handler(int) { g_running.store(false); }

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

    pocketsound::Streamer::Options opt;
    double frame_ms = 5.0;

    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        try {
            if (arg == "--port" && i + 1 < argc) {
                opt.port = static_cast<uint16_t>(std::stoi(argv[++i]));
            } else if (arg == "--bitrate" && i + 1 < argc) {
                opt.bitrate_kbps = std::stoi(argv[++i]);
            } else if (arg == "--frame-ms" && i + 1 < argc) {
                frame_ms = std::stod(argv[++i]);
            } else if (arg == "--name" && i + 1 < argc) {
                opt.name = argv[++i];
            } else if (arg == "--no-redundancy") {
                opt.redundancy = false;
            } else if (arg == "--no-low-period") {
                opt.low_period = false;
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

    opt.frame_samples = pocketsound::frame_samples_for_ms(frame_ms);
    if (opt.frame_samples == 0) {
        std::cerr << "--frame-ms must be 2.5, 5 or 10\n";
        return 1;
    }

    std::cout << "================================================================\n"
                 "   POCKETSOUND SERVER (Windows)\n"
                 "   WASAPI loopback -> Opus (CELT low-delay) -> UDP\n"
                 "================================================================\n";

    pocketsound::Streamer streamer;
    if (!streamer.start(opt)) {
        timeEndPeriod(1);
        return 1;
    }
    std::cout << "Press Ctrl+C to stop.\n"
              << "----------------------------------------------------------------\n";

    uint64_t last_packets = 0;
    while (g_running.load()) {
        std::this_thread::sleep_for(std::chrono::seconds(2));
        const auto st = streamer.status();
        const uint64_t pps = (st.stats.packets_sent - last_packets) / 2;
        last_packets = st.stats.packets_sent;
        std::cout << "[Telemetry] Clients: " << st.stats.active_clients << " | Pkts/s: " << pps
                  << " | Loss: " << (st.stats.client_reported_loss_pct / 100.0) << "%"
                  << " | Jitter: " << (st.stats.client_reported_jitter_us / 1000.0) << " ms"
                  << " | Phone buffer: " << st.stats.client_reported_buffer_ms << " ms"
                  << " | RTT: " << st.stats.client_reported_rtt_ms << " ms\n";
    }

    std::cout << "\n[Main] Stopping...\n";
    streamer.stop();
    timeEndPeriod(1);
    return 0;
}
