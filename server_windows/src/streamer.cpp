#include "streamer.hpp"

#include <chrono>
#include <iostream>

namespace pocketsound {

namespace {
uint64_t now_us() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
               std::chrono::steady_clock::now().time_since_epoch()).count();
}
}  // namespace

int frame_samples_for_ms(double ms) {
    if (ms == 2.5) return 120;
    if (ms == 5.0) return 240;
    if (ms == 10.0) return 480;
    return 0;
}

void Streamer::set_error(const std::string &e) {
    std::lock_guard<std::mutex> lock(error_mutex_);
    error_ = e;
    if (!e.empty()) std::cerr << "[Error] " << e << "\n";
}

bool Streamer::start(const Options &o) {
    stop();
    set_error("");

    network_ = std::make_unique<NetworkServer>();
    network_->set_redundancy_enabled(o.redundancy);
    network_->set_server_name(o.name);
    if (!network_->start(o.port)) {
        set_error("Could not open UDP port " + std::to_string(o.port) +
                  ". Is another PocketSound server already running?");
        network_.reset();
        return false;
    }

    format_ = AudioFormat{};
    format_.sample_rate = WasapiCapture::kOutRate;
    format_.channels = WasapiCapture::kOutChannels;
    format_.frame_samples = static_cast<uint16_t>(o.frame_samples);

    encoder_ = std::make_unique<OpusAudioEncoder>();
    if (!encoder_->init(format_, o.bitrate_kbps * 1000)) {
        set_error("Could not create the Opus encoder.");
        stop();
        return false;
    }
    network_->send_announce(format_, encoder_->get_bitrate());

    NetworkServer *net = network_.get();
    OpusAudioEncoder *enc = encoder_.get();
    network_->set_feedback_callback([enc](uint32_t loss_pct_scaled, uint32_t, uint32_t) {
        enc->set_packet_loss_percent(static_cast<int>(loss_pct_scaled / 100));
    });
    network_->set_control_callback([this, net, enc](uint8_t cmd, uint32_t param) {
        if (cmd == psp::CMD_SET_BITRATE && param > 0) {
            enc->set_bitrate(static_cast<int>(param));
            net->send_announce(format_, enc->get_bitrate());
        }
    });

    accum_.clear();
    accum_.reserve(48000 * 2);
    read_pos_ = 0;
    pending_discontinuity_ = true;

    capture_ = std::make_unique<WasapiCapture>();
    if (!capture_->start([this](const float *pcm, size_t frames, bool disc) { on_pcm(pcm, frames, disc); },
                         o.low_period)) {
        set_error("Could not capture Windows audio. Check that an output device is enabled.");
        stop();
        return false;
    }

    running_.store(true);
    std::cout << "[Main] Streaming. Capture period " << capture_->capture_period_ms() << " ms, "
              << (o.redundancy ? "redundancy on" : "redundancy off") << ".\n";
    return true;
}

void Streamer::stop() {
    running_.store(false);
    if (capture_) { capture_->stop(); capture_.reset(); }
    if (network_) { network_->stop(); network_.reset(); }
    encoder_.reset();
}

// Runs on the WASAPI capture thread: cut the PCM into Opus frames and send them.
void Streamer::on_pcm(const float *pcm, size_t frames, bool discontinuity) {
    if (discontinuity) pending_discontinuity_ = true;
    accum_.insert(accum_.end(), pcm, pcm + frames * format_.channels);

    const size_t frame_values = static_cast<size_t>(format_.frame_samples) * format_.channels;
    while (accum_.size() - read_pos_ >= frame_values) {
        const int bytes = encoder_->encode(accum_.data() + read_pos_, format_.frame_samples, opus_buf_,
                                           static_cast<int>(sizeof(opus_buf_)));
        read_pos_ += frame_values;
        if (bytes > 0) {
            const uint16_t flags = pending_discontinuity_ ? psp::FLAG_DISCONTINUITY : psp::FLAG_NONE;
            network_->broadcast_audio(opus_buf_, static_cast<size_t>(bytes), now_us(), flags);
            pending_discontinuity_ = false;
        }
    }
    if (read_pos_ > 0 && read_pos_ * 2 >= accum_.size()) {
        accum_.erase(accum_.begin(), accum_.begin() + static_cast<std::ptrdiff_t>(read_pos_));
        read_pos_ = 0;
    }
}

void Streamer::set_bitrate_kbps(int kbps) {
    if (!encoder_ || !network_) return;
    encoder_->set_bitrate(kbps * 1000);
    network_->send_announce(format_, encoder_->get_bitrate());
}

void Streamer::set_redundancy(bool enabled) {
    if (network_) network_->set_redundancy_enabled(enabled);
}

Streamer::Status Streamer::status() const {
    Status s;
    s.running = running_.load();
    {
        std::lock_guard<std::mutex> lock(error_mutex_);
        s.error = error_;
    }
    if (s.running && network_) {
        s.clients = network_->get_clients();
        s.stats = network_->get_stats();
    }
    if (s.running && encoder_) s.bitrate_kbps = encoder_->get_bitrate() / 1000;
    if (s.running && capture_) s.capture_period_ms = capture_->capture_period_ms();
    return s;
}

}  // namespace pocketsound
