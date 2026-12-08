#include "opus_encoder.hpp"
#include <iostream>

namespace pocketsound {

OpusAudioEncoder::OpusAudioEncoder() = default;

OpusAudioEncoder::~OpusAudioEncoder() {
    std::lock_guard<std::mutex> lock(encoder_mutex_);
    if (encoder_) {
        opus_encoder_destroy(encoder_);
        encoder_ = nullptr;
    }
}

int OpusAudioEncoder::clamp_bitrate(int bitrate_bps) {
    if (bitrate_bps < 32000) return 32000;
    if (bitrate_bps > 510000) return 510000;
    return bitrate_bps;
}

bool OpusAudioEncoder::init(const AudioFormat &format, int target_bitrate_bps) {
    std::lock_guard<std::mutex> lock(encoder_mutex_);
    if (encoder_) {
        opus_encoder_destroy(encoder_);
        encoder_ = nullptr;
    }

    format_ = format;
    frame_samples_ = format.frame_samples;
    target_bitrate_bps = clamp_bitrate(target_bitrate_bps);
    current_bitrate_.store(target_bitrate_bps);

    int error = OPUS_OK;
    encoder_ = opus_encoder_create(static_cast<opus_int32>(format.sample_rate), format.channels,
                                   OPUS_APPLICATION_RESTRICTED_LOWDELAY, &error);
    if (error != OPUS_OK || !encoder_) {
        std::cerr << "[Opus] Failed to create encoder: " << opus_strerror(error) << "\n";
        encoder_ = nullptr;
        return false;
    }

    opus_encoder_ctl(encoder_, OPUS_SET_BITRATE(target_bitrate_bps));
    opus_encoder_ctl(encoder_, OPUS_SET_COMPLEXITY(8));
    opus_encoder_ctl(encoder_, OPUS_SET_SIGNAL(OPUS_SIGNAL_MUSIC));
    // RESTRICTED_LOWDELAY is CELT-only, which never carries in-band FEC (LBRR). Loss protection
    // is done instead by sending every frame twice (see NetworkServer::broadcast_audio).
    opus_encoder_ctl(encoder_, OPUS_SET_INBAND_FEC(0));

    std::cout << "[Opus] Encoder: " << format.sample_rate << " Hz, " << format.channels << " ch, "
              << (target_bitrate_bps / 1000) << " kbps, "
              << (frame_samples_ * 1000.0 / format.sample_rate) << " ms frames (CELT low-delay)\n";
    return true;
}

int OpusAudioEncoder::encode(const float *pcm_interleaved, int frame_samples,
                             uint8_t *out_buffer, int max_bytes) {
    std::lock_guard<std::mutex> lock(encoder_mutex_);
    if (!encoder_) return -1;

    const int res = opus_encode_float(encoder_, pcm_interleaved, frame_samples, out_buffer, max_bytes);
    if (res < 0) {
        std::cerr << "[Opus] Encode error: " << opus_strerror(res) << "\n";
    }
    return res;
}

int OpusAudioEncoder::encode16(const int16_t *pcm_interleaved, int frame_samples,
                               uint8_t *out_buffer, int max_bytes) {
    std::lock_guard<std::mutex> lock(encoder_mutex_);
    if (!encoder_) return -1;

    const int res = opus_encode(encoder_, pcm_interleaved, frame_samples, out_buffer, max_bytes);
    if (res < 0) {
        std::cerr << "[Opus] Encode int16 error: " << opus_strerror(res) << "\n";
    }
    return res;
}

void OpusAudioEncoder::set_bitrate(int bitrate_bps) {
    std::lock_guard<std::mutex> lock(encoder_mutex_);
    if (!encoder_) return;

    bitrate_bps = clamp_bitrate(bitrate_bps);
    if (bitrate_bps == current_bitrate_.load()) return;
    current_bitrate_.store(bitrate_bps);
    opus_encoder_ctl(encoder_, OPUS_SET_BITRATE(bitrate_bps));
    std::cout << "[Opus] Bitrate changed to " << (bitrate_bps / 1000) << " kbps\n";
}

void OpusAudioEncoder::set_packet_loss_percent(int loss_perc) {
    std::lock_guard<std::mutex> lock(encoder_mutex_);
    if (!encoder_) return;

    if (loss_perc < 0) loss_perc = 0;
    if (loss_perc > 100) loss_perc = 100;
    packet_loss_perc_.store(loss_perc);
    opus_encoder_ctl(encoder_, OPUS_SET_PACKET_LOSS_PERC(loss_perc));
}

} // namespace pocketsound
