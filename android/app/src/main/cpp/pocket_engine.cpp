#include "pocket_engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <ctime>

#include <android/log.h>

#define LOG_TAG "PocketSoundNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace pocketsound {

namespace {

constexpr int kCrossfadeFrames = 120;          // 2.5 ms splice when dropping a frame
constexpr int64_t kMaxExpandUs = 60000;        // conceal up to 60 ms of starvation before re-buffering
constexpr double kMaxRatioDeviation = 0.004;   // ±0.4 % playback-rate trim (≈ ±7 cents)
constexpr double kRatioGainPerUs = 2e-7;       // 10 ms of excess buffer -> 0.2 % faster

int64_t nowUs() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000LL + ts.tv_nsec / 1000;
}

inline int32_t seqDiff(uint32_t a, uint32_t b) { return static_cast<int32_t>(a - b); }

} // namespace

PocketEngine::PocketEngine() {
    int err = OPUS_OK;
    decoder_ = opus_decoder_create(kSampleRate, kChannels, &err);
    if (err != OPUS_OK) {
        LOGE("opus_decoder_create failed: %s", opus_strerror(err));
        decoder_ = nullptr;
    }
    eq_.configure(EqParams{}, static_cast<float>(kSampleRate));
}

PocketEngine::~PocketEngine() {
    stop();
    if (decoder_) opus_decoder_destroy(decoder_);
}

// ---------------------------------------------------------------------------
// Lifecycle
// ---------------------------------------------------------------------------

void PocketEngine::resetPlaybackState() {
    queue_.clear();
    clearSlots();
    haveBase_ = false;
    state_ = PlayState::Buffering;
    lastFrameSamples_ = 480;
    consecutiveExpand_ = 0;
    accelerate_ = false;
    framesSinceDrop_ = 0;
    smoothedLevelUs_ = 0.0;
    std::memset(fifo_, 0, sizeof(fifo_));
    writeIdx_ = 1;  // one frame of zero history for the interpolator
    readIdx_ = 1;
    frac_ = 0.0;
    eq_.resetState();
    if (decoder_) opus_decoder_ctl(decoder_, OPUS_RESET_STATE);

    estInit_ = false;
    relCount_ = 0;
    relPos_ = 0;
    pktSinceTarget_ = 0;
    rfcJitterUs_ = 0.0;
    targetUsSmoothed_ = gamingMode_.load() ? 15000.0 : 40000.0;
    targetUs_.store(targetUsSmoothed_);

    received_ = 0;
    redundantRecovered_ = 0;
    lastArrivalUs_ = 0;
    lost_ = 0;
    fecRecovered_ = 0;
    plcFrames_ = 0;
    lateDropped_ = 0;
    underruns_ = 0;
    accelerateDrops_ = 0;
}

bool PocketEngine::start() {
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (running_) return true;
    if (!decoder_) return false;
    resetPlaybackState();
    running_ = true;
    if (!openStreamLocked()) {
        running_ = false;
        return false;
    }
    return true;
}

void PocketEngine::stop() {
    std::lock_guard<std::mutex> lock(streamMutex_);
    running_ = false;
    if (stream_) {
        stream_->requestStop();
        stream_->close();
        stream_.reset();
    }
}

bool PocketEngine::openStreamLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setFormatConversionAllowed(true)
        ->setChannelCount(kChannels)
        ->setChannelConversionAllowed(true)
        ->setSampleRate(kSampleRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);

    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK || !stream_) {
        LOGE("openStream failed: %s", oboe::convertToText(result));
        stream_.reset();
        return false;
    }

    const int32_t burst = stream_->getFramesPerBurst();
    framesPerBurst_.store(burst > 0 ? burst : 192);
    // Two bursts is the usual floor for glitch-free low-latency output.
    if (burst > 0) stream_->setBufferSizeInFrames(burst * 2);

    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("requestStart failed: %s", oboe::convertToText(result));
        stream_->close();
        stream_.reset();
        return false;
    }

    LOGI("Stream open: api=%d sharing=%s rate=%d burst=%d buffer=%d",
         static_cast<int>(stream_->getAudioApi()),
         stream_->getSharingMode() == oboe::SharingMode::Exclusive ? "exclusive" : "shared",
         stream_->getSampleRate(), burst, stream_->getBufferSizeInFrames());
    return true;
}

void PocketEngine::onErrorAfterClose(oboe::AudioStream * /*stream*/, oboe::Result error) {
    // Output device changed (headphones plugged, BT connected, ...). Oboe allows
    // reopening the stream from this callback.
    LOGW("Stream closed with error %s; reopening", oboe::convertToText(error));
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (!running_) return;
    stream_.reset();
    streamRestarts_.fetch_add(1, std::memory_order_relaxed);
    openStreamLocked();
}

// ---------------------------------------------------------------------------
// Network thread
// ---------------------------------------------------------------------------

void PocketEngine::pushPacket(const uint8_t *payload, int size, uint32_t seq, uint16_t flags) {
    if (size <= 0 || size > kMaxPayload) return;
    const int frameSamples = opus_packet_get_nb_samples(payload, size, kSampleRate);
    if (frameSamples <= 0 || frameSamples > kMaxFrameSamples) return;

    // Redundant copies arrive alongside a newer frame, so they say nothing about network timing.
    if ((flags & kFlagRedundant) == 0) {
        received_.fetch_add(1, std::memory_order_relaxed);
        updateArrivalStats(frameSamples, seq, (flags & kFlagDiscontinuity) != 0);
    }

    NetPacket *slot = queue_.beginPush();
    if (!slot) return;  // consumer stalled; dropping is the only safe option
    slot->seq = seq;
    slot->size = static_cast<uint16_t>(size);
    slot->flags = flags;
    std::memcpy(slot->data, payload, static_cast<size_t>(size));
    queue_.commitPush();
}

void PocketEngine::updateArrivalStats(int frameSamples, uint32_t seq, bool discontinuity) {
    const int64_t arrival = nowUs();
    const double frameUs = frameSamples * 1e6 / kSampleRate;
    const int64_t gapUs = arrival - lastArrivalUs_;
    lastArrivalUs_ = arrival;

    // Re-base when the stream starts, the server marks a discontinuity, the frame size changes,
    // the sequence jumps, or the stream paused (nothing for 1 s) - none of those are jitter.
    const int32_t sinceBase = seqDiff(seq, estBaseSeq_);
    if (!estInit_ || discontinuity || gapUs > 1000000 || frameSamples != estFrameSamples_ ||
        sinceBase < -1000 || sinceBase > 1000000) {
        estInit_ = true;
        estBaseSeq_ = seq;
        estFrameSamples_ = frameSamples;
        estBaseUs_ = arrival;
        minTransitUs_ = 0;
        lastTransitUs_ = 0;
        relCount_ = 0;
        relPos_ = 0;
        return;
    }

    // Transit relative to the ideal send schedule (seq * frame duration). The constant
    // clock offset cancels out; only the variation matters.
    const int64_t expected = estBaseUs_ + static_cast<int64_t>(sinceBase * frameUs);
    const int64_t transit = arrival - expected;

    // Slowly-rising floor tracks clock drift and route changes (≈200 µs/s at 10 ms frames).
    minTransitUs_ = std::min(transit, minTransitUs_ + std::max<int64_t>(1, static_cast<int64_t>(frameUs / 5000.0)));
    const double rel = static_cast<double>(transit - minTransitUs_);

    // RFC 3550 interarrival jitter, for display and server feedback.
    const double d = std::fabs(static_cast<double>(transit - lastTransitUs_));
    lastTransitUs_ = transit;
    rfcJitterUs_ += (d - rfcJitterUs_) / 16.0;
    jitterMs_.store(rfcJitterUs_ / 1000.0, std::memory_order_relaxed);

    relHist_[relPos_] = static_cast<float>(rel);
    relPos_ = (relPos_ + 1) & 255;
    if (relCount_ < 256) ++relCount_;

    if (++pktSinceTarget_ < 16 || relCount_ < 32) return;
    pktSinceTarget_ = 0;

    // Target buffer = a high percentile of how late packets arrive, plus one frame of
    // decode granularity and one audio burst.
    const bool gaming = gamingMode_.load(std::memory_order_relaxed);
    float tmp[256];
    std::copy(relHist_, relHist_ + relCount_, tmp);
    const double pct = gaming ? 0.95 : 0.995;
    const int k = std::min(relCount_ - 1, static_cast<int>(pct * relCount_));
    std::nth_element(tmp, tmp + k, tmp + relCount_);
    const double lateUs = tmp[k];

    const double burstUs = framesPerBurst_.load(std::memory_order_relaxed) * 1e6 / kSampleRate;
    double target = lateUs + frameUs + burstUs + (gaming ? 1000.0 : 10000.0);
    const double lo = gaming ? frameUs + burstUs : 30000.0;
    const double hi = gaming ? 60000.0 : 150000.0;
    target = std::clamp(target, lo, hi);

    // Fast attack, slow release.
    if (target > targetUsSmoothed_) targetUsSmoothed_ = target;
    else targetUsSmoothed_ = targetUsSmoothed_ * 0.9 + target * 0.1;
    targetUs_.store(targetUsSmoothed_, std::memory_order_relaxed);
}

// ---------------------------------------------------------------------------
// UI thread
// ---------------------------------------------------------------------------

void PocketEngine::setEq(const EqParams &params) {
    std::lock_guard<std::mutex> lock(eqMutex_);
    pendingEq_ = params;
    eqDirty_.store(true, std::memory_order_release);
}

void PocketEngine::getStats(double *out, int count) {
    double s[kStatCount] = {};
    s[kStatPacketsReceived] = static_cast<double>(received_.load());
    s[kStatPacketsLost] = static_cast<double>(lost_.load());
    s[kStatFecRecovered] = static_cast<double>(fecRecovered_.load());
    s[kStatPlcFrames] = static_cast<double>(plcFrames_.load());
    s[kStatLateDropped] = static_cast<double>(lateDropped_.load());
    s[kStatUnderruns] = static_cast<double>(underruns_.load());
    s[kStatBufferLevelMs] = levelMs_.load();
    s[kStatTargetMs] = targetUs_.load() / 1000.0;
    s[kStatJitterMs] = jitterMs_.load();
    s[kStatOutputLatencyMs] = -1.0;
    s[kStatFramesPerBurst] = framesPerBurst_.load();
    s[kStatDeviceId] = -1.0;
    s[kStatNextSeq] = nextSeqStat_.load();
    s[kStatAccelerateDrops] = static_cast<double>(accelerateDrops_.load());
    s[kStatPlaybackRatio] = ratio_.load();
    s[kStatStreamRestarts] = static_cast<double>(streamRestarts_.load());
    s[kStatRedundantRecovered] = static_cast<double>(redundantRecovered_.load());
    {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (stream_) {
            auto latency = stream_->calculateLatencyMillis();
            if (latency) s[kStatOutputLatencyMs] = latency.value();
            auto xruns = stream_->getXRunCount();
            if (xruns) s[kStatXRuns] = xruns.value();
            s[kStatExclusive] = stream_->getSharingMode() == oboe::SharingMode::Exclusive ? 1.0 : 0.0;
            s[kStatDeviceId] = stream_->getDeviceId();
            s[kStatAudioApi] = static_cast<double>(stream_->getAudioApi());
        }
    }
    std::memcpy(out, s, sizeof(double) * static_cast<size_t>(std::min(count, static_cast<int>(kStatCount))));
}

// ---------------------------------------------------------------------------
// Audio callback thread
// ---------------------------------------------------------------------------

void PocketEngine::clearSlots() {
    for (auto &s : slots_) s.valid = false;
    slotCount_ = 0;
}

void PocketEngine::enterBuffering() {
    state_ = PlayState::Buffering;
    haveBase_ = false;
    consecutiveExpand_ = 0;
    accelerate_ = false;
    if (slotCount_ == 0 && decoder_) opus_decoder_ctl(decoder_, OPUS_RESET_STATE);
}

void PocketEngine::drainIncoming() {
    while (const NetPacket *p = queue_.front()) {
        insertPacket(*p);
        queue_.commitPop();
    }
}

void PocketEngine::insertPacket(const NetPacket &p) {
    if (state_ == PlayState::Playing) {
        const int32_t d = seqDiff(p.seq, nextSeq_);
        if (d < 0) {
            if (d < -3000) {
                // Server restarted and its sequence numbers went back to zero.
                clearSlots();
                enterBuffering();
            } else {
                lateDropped_.fetch_add(1, std::memory_order_relaxed);
                return;
            }
        } else if (d >= kReorderSlots) {
            // Far ahead of the play head (long stall or a forward jump): resync.
            clearSlots();
            enterBuffering();
        }
    }

    if (state_ == PlayState::Buffering) {
        if (!haveBase_) {
            haveBase_ = true;
            baseSeq_ = p.seq;
        }
        const int32_t d = seqDiff(p.seq, baseSeq_);
        if (d < 0) {
            if (d <= -kReorderSlots) return;
            // Earlier than anything buffered: lower the base, evicting entries that no longer fit.
            baseSeq_ = p.seq;
            for (auto &s : slots_) {
                if (s.valid && seqDiff(s.seq, baseSeq_) >= kReorderSlots) {
                    s.valid = false;
                    --slotCount_;
                }
            }
        } else if (d >= kReorderSlots) {
            // Window overflow while still pre-buffering: slide the window forward.
            baseSeq_ = p.seq - (kReorderSlots - 1);
            for (auto &s : slots_) {
                if (s.valid && seqDiff(s.seq, baseSeq_) < 0) {
                    s.valid = false;
                    --slotCount_;
                }
            }
        }
    }

    Slot &slot = slots_[p.seq & (kReorderSlots - 1)];
    if (slot.valid) {
        if (slot.seq == p.seq) return;  // duplicate
        --slotCount_;                   // stale occupant
    }
    slot.valid = true;
    slot.fromRedundant = (p.flags & kFlagRedundant) != 0;
    slot.seq = p.seq;
    slot.size = p.size;
    std::memcpy(slot.data, p.data, p.size);
    ++slotCount_;
}

int PocketEngine::decodeInto(const Slot &s, float *dst) {
    if (s.fromRedundant) redundantRecovered_.fetch_add(1, std::memory_order_relaxed);
    const int n = opus_decode_float(decoder_, s.data, s.size, dst, kMaxFrameSamples, 0);
    if (n > 0) lastFrameSamples_ = n;
    return n;
}

int PocketEngine::concealInto(float *dst, const Slot *fecSource) {
    if (fecSource && opus_packet_has_lbrr(fecSource->data, fecSource->size) == 1) {
        // Rebuild the lost frame from the in-band FEC (LBRR) data carried by the next packet.
        const int n = opus_decode_float(decoder_, fecSource->data, fecSource->size, dst, lastFrameSamples_, 1);
        if (n > 0) {
            fecRecovered_.fetch_add(1, std::memory_order_relaxed);
            return n;
        }
    }
    // Packet loss concealment: libopus extrapolates and fades instead of a hard gap.
    plcFrames_.fetch_add(1, std::memory_order_relaxed);
    return opus_decode_float(decoder_, nullptr, 0, dst, lastFrameSamples_, 0);
}

void PocketEngine::fifoPush(const float *pcm, int frames) {
    if (frames <= 0) return;
    // Keep one frame of history behind readIdx_ for the interpolator.
    const uint64_t used = writeIdx_ - (readIdx_ - 1);
    if (used + static_cast<uint64_t>(frames) > kFifoFrames) {
        readIdx_ += used + frames - kFifoFrames;  // should never happen; drop oldest
    }
    for (int i = 0; i < frames; ++i) {
        const size_t idx = static_cast<size_t>((writeIdx_ + i) & (kFifoFrames - 1)) * kChannels;
        fifo_[idx] = pcm[i * 2];
        fifo_[idx + 1] = pcm[i * 2 + 1];
    }
    writeIdx_ += frames;
}

bool PocketEngine::produceFrame() {
    if (!decoder_) return false;

    if (state_ == PlayState::Buffering) {
        if (slotCount_ == 0) return false;
        const double bufferedUs = slotCount_ * lastFrameSamples_ * 1e6 / kSampleRate;
        if (bufferedUs < targetUs_.load(std::memory_order_relaxed)) return false;
        // Start from the oldest buffered packet.
        int32_t best = kReorderSlots;
        for (const auto &s : slots_) {
            if (s.valid) best = std::min(best, seqDiff(s.seq, baseSeq_));
        }
        nextSeq_ = baseSeq_ + static_cast<uint32_t>(best);
        state_ = PlayState::Playing;
        consecutiveExpand_ = 0;
        smoothedLevelUs_ = bufferedUs;
    }

    Slot &cur = slots_[nextSeq_ & (kReorderSlots - 1)];
    if (cur.valid && cur.seq == nextSeq_) {
        int n = decodeInto(cur, decodeBuf_);
        cur.valid = false;
        --slotCount_;
        ++nextSeq_;
        consecutiveExpand_ = 0;
        if (n <= 0) n = concealInto(decodeBuf_, nullptr);

        Slot &nxt = slots_[nextSeq_ & (kReorderSlots - 1)];
        if (accelerate_ && nxt.valid && nxt.seq == nextSeq_ && n > kCrossfadeFrames) {
            // Latency trim: skip this frame, splicing into the next one with a short crossfade.
            const int n2 = decodeInto(nxt, decodeBuf2_);
            nxt.valid = false;
            --slotCount_;
            ++nextSeq_;
            accelerate_ = false;
            if (n2 > kCrossfadeFrames) {
                for (int i = 0; i < kCrossfadeFrames; ++i) {
                    const float g = static_cast<float>(i + 1) / (kCrossfadeFrames + 1);
                    for (int ch = 0; ch < 2; ++ch) {
                        const int k = i * 2 + ch;
                        decodeBuf2_[k] = decodeBuf_[k] * (1.f - g) + decodeBuf2_[k] * g;
                    }
                }
                fifoPush(decodeBuf2_, n2);
                accelerateDrops_.fetch_add(1, std::memory_order_relaxed);
                smoothedLevelUs_ -= n * 1e6 / kSampleRate;
                return true;
            }
            fifoPush(decodeBuf_, n);
            fifoPush(decodeBuf2_, std::max(n2, 0));
            return true;
        }
        fifoPush(decodeBuf_, n);
        return true;
    }

    if (slotCount_ > 0) {
        // The expected packet is missing but later ones are here: it is lost.
        Slot &nxt = slots_[(nextSeq_ + 1) & (kReorderSlots - 1)];
        const Slot *fec = (nxt.valid && nxt.seq == nextSeq_ + 1) ? &nxt : nullptr;
        const int n = concealInto(decodeBuf_, fec);
        lost_.fetch_add(1, std::memory_order_relaxed);
        ++nextSeq_;
        consecutiveExpand_ = 0;
        fifoPush(decodeBuf_, n);
        return n > 0;
    }

    // Nothing buffered: the network is late. Conceal without advancing, so the packet
    // still plays if it arrives shortly (latency grows briefly; the rate trim recovers it).
    const int64_t expandedUs = static_cast<int64_t>(consecutiveExpand_) * lastFrameSamples_ * 1000000LL / kSampleRate;
    if (expandedUs < kMaxExpandUs) {
        const int n = concealInto(decodeBuf_, nullptr);
        ++consecutiveExpand_;
        fifoPush(decodeBuf_, n);
        return n > 0;
    }

    underruns_.fetch_add(1, std::memory_order_relaxed);
    enterBuffering();
    return false;
}

double PocketEngine::computeRatio(int32_t numFrames) {
    if (state_ != PlayState::Playing) {
        levelMs_.store(0.0, std::memory_order_relaxed);
        ratio_.store(1.0, std::memory_order_relaxed);
        return 1.0;
    }
    const double fifoUs = static_cast<double>(writeIdx_ - readIdx_) * 1e6 / kSampleRate;
    const double queuedUs = slotCount_ * lastFrameSamples_ * 1e6 / kSampleRate;
    const double levelUs = fifoUs + queuedUs;
    const double alpha = std::min(1.0, numFrames / (kSampleRate * 0.3));
    smoothedLevelUs_ += alpha * (levelUs - smoothedLevelUs_);

    const double targetUs = targetUs_.load(std::memory_order_relaxed);
    const double errUs = smoothedLevelUs_ - targetUs;

    // Large excess (e.g. a burst after a Wi-Fi stall): drop a whole frame, at most every 300 ms.
    framesSinceDrop_ += numFrames;
    if (errUs > std::max(15000.0, targetUs * 0.75) && framesSinceDrop_ > kSampleRate * 3 / 10) {
        accelerate_ = true;
        framesSinceDrop_ = 0;
    }

    const double ratio = 1.0 + std::clamp(errUs * kRatioGainPerUs, -kMaxRatioDeviation, kMaxRatioDeviation);
    levelMs_.store(levelUs / 1000.0, std::memory_order_relaxed);
    ratio_.store(ratio, std::memory_order_relaxed);
    return ratio;
}

void PocketEngine::render(float *out, int32_t numFrames) {
    const double ratio = computeRatio(numFrames);
    int32_t i = 0;
    while (i < numFrames) {
        if (writeIdx_ - readIdx_ < 3) {
            if (!produceFrame()) break;
            continue;
        }
        // 4-point, 3rd-order Hermite interpolation at readIdx_ + frac_.
        const float t = static_cast<float>(frac_);
        const size_t im1 = static_cast<size_t>((readIdx_ - 1) & (kFifoFrames - 1)) * kChannels;
        const size_t i0 = static_cast<size_t>(readIdx_ & (kFifoFrames - 1)) * kChannels;
        const size_t i1 = static_cast<size_t>((readIdx_ + 1) & (kFifoFrames - 1)) * kChannels;
        const size_t i2 = static_cast<size_t>((readIdx_ + 2) & (kFifoFrames - 1)) * kChannels;
        for (int ch = 0; ch < kChannels; ++ch) {
            const float xm1 = fifo_[im1 + ch], x0 = fifo_[i0 + ch], x1 = fifo_[i1 + ch], x2 = fifo_[i2 + ch];
            const float c1 = 0.5f * (x1 - xm1);
            const float c2 = xm1 - 2.5f * x0 + 2.f * x1 - 0.5f * x2;
            const float c3 = 0.5f * (x2 - xm1) + 1.5f * (x0 - x1);
            out[i * kChannels + ch] = ((c3 * t + c2) * t + c1) * t + x0;
        }
        frac_ += ratio;
        while (frac_ >= 1.0) {
            frac_ -= 1.0;
            ++readIdx_;
        }
        ++i;
    }
    if (i < numFrames) {
        std::memset(out + i * kChannels, 0, sizeof(float) * static_cast<size_t>((numFrames - i) * kChannels));
    }
    nextSeqStat_.store(nextSeq_, std::memory_order_relaxed);
}

oboe::DataCallbackResult PocketEngine::onAudioReady(oboe::AudioStream * /*stream*/, void *audioData,
                                                    int32_t numFrames) {
    auto *out = static_cast<float *>(audioData);

    if (eqDirty_.load(std::memory_order_acquire) && eqMutex_.try_lock()) {
        const EqParams p = pendingEq_;
        eqDirty_.store(false, std::memory_order_relaxed);
        eqMutex_.unlock();
        eq_.configure(p, static_cast<float>(kSampleRate));
    }

    drainIncoming();
    render(out, numFrames);
    eq_.process(out, static_cast<size_t>(numFrames));
    return oboe::DataCallbackResult::Continue;
}

} // namespace pocketsound
