#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

#include <oboe/Oboe.h>
#include <opus.h>

#include "dsp_eq.h"
#include "spsc_queue.h"

namespace pocketsound {

constexpr int kSampleRate = 48000;
constexpr int kChannels = 2;
constexpr int kMaxPayload = 1500;
constexpr int kMaxFrameSamples = 5760;  // 120 ms, the largest Opus frame
constexpr int kReorderSlots = 64;       // power of two
constexpr int kFifoFrames = 16384;      // ~340 ms of decoded PCM, power of two

constexpr uint16_t kFlagDiscontinuity = 0x0002;  // psp::FLAG_DISCONTINUITY
constexpr uint16_t kFlagRedundant = 0x0008;      // psp::FLAG_REDUNDANT (copy of an earlier frame)

struct NetPacket {
    uint32_t seq;
    uint16_t size;
    uint16_t flags;
    uint8_t data[kMaxPayload];
};

// Indices of the stats array returned to Kotlin. Keep in sync with NativeAudioEngine.kt.
enum StatIndex : int {
    kStatPacketsReceived = 0,
    kStatPacketsLost,
    kStatFecRecovered,
    kStatPlcFrames,
    kStatLateDropped,
    kStatUnderruns,
    kStatBufferLevelMs,
    kStatTargetMs,
    kStatJitterMs,
    kStatOutputLatencyMs,
    kStatXRuns,
    kStatFramesPerBurst,
    kStatExclusive,
    kStatDeviceId,
    kStatNextSeq,
    kStatAccelerateDrops,
    kStatPlaybackRatio,
    kStatAudioApi,
    kStatStreamRestarts,
    kStatRedundantRecovered,
    kStatCount
};

class PocketEngine : public oboe::AudioStreamDataCallback,
                     public oboe::AudioStreamErrorCallback {
public:
    PocketEngine();
    ~PocketEngine() override;

    bool start();
    void stop();

    // Called from the UDP receive thread only.
    void pushPacket(const uint8_t *payload, int size, uint32_t seq, uint16_t flags);

    void setGamingMode(bool enabled) { gamingMode_.store(enabled, std::memory_order_relaxed); }
    void setEq(const EqParams &params);
    void getStats(double *out, int count);

    // oboe callbacks
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;

private:
    struct Slot {
        bool valid = false;
        bool fromRedundant = false;
        uint32_t seq = 0;
        uint16_t size = 0;
        uint8_t data[kMaxPayload];
    };

    enum class PlayState { Buffering, Playing };

    bool openStreamLocked();
    void resetPlaybackState();

    // ---- audio-callback-thread only ----
    void drainIncoming();
    void insertPacket(const NetPacket &p);
    void clearSlots();
    void enterBuffering();
    bool produceFrame();
    int decodeInto(const Slot &s, float *dst);
    int concealInto(float *dst, const Slot *fecSource);
    void fifoPush(const float *pcm, int frames);
    double computeRatio(int32_t numFrames);
    void render(float *out, int32_t numFrames);

    // ---- network-thread only ----
    void updateArrivalStats(int frameSamples, uint32_t seq, bool discontinuity);

    // Stream lifecycle
    std::mutex streamMutex_;
    std::shared_ptr<oboe::AudioStream> stream_;
    bool running_ = false;

    SpscQueue<NetPacket, 128> queue_;

    // Callback-thread state
    OpusDecoder *decoder_ = nullptr;
    Slot slots_[kReorderSlots];
    int slotCount_ = 0;
    bool haveBase_ = false;
    uint32_t baseSeq_ = 0;
    uint32_t nextSeq_ = 0;
    PlayState state_ = PlayState::Buffering;
    int lastFrameSamples_ = 480;
    int consecutiveExpand_ = 0;
    bool accelerate_ = false;
    int64_t framesSinceDrop_ = 0;
    double smoothedLevelUs_ = 0.0;
    float fifo_[kFifoFrames * kChannels];
    uint64_t writeIdx_ = 0;
    uint64_t readIdx_ = 0;
    double frac_ = 0.0;
    float decodeBuf_[kMaxFrameSamples * kChannels];
    float decodeBuf2_[kMaxFrameSamples * kChannels];
    StereoEq eq_;

    // EQ hand-off from the UI thread
    std::mutex eqMutex_;
    EqParams pendingEq_;
    std::atomic<bool> eqDirty_{false};

    // Network-thread estimator state
    bool estInit_ = false;
    uint32_t estBaseSeq_ = 0;
    int estFrameSamples_ = 0;
    int64_t estBaseUs_ = 0;
    int64_t lastArrivalUs_ = 0;
    int64_t minTransitUs_ = 0;
    int64_t lastTransitUs_ = 0;
    double rfcJitterUs_ = 0.0;
    float relHist_[256] = {};
    int relCount_ = 0;
    int relPos_ = 0;
    int pktSinceTarget_ = 0;
    double targetUsSmoothed_ = 40000.0;

    // Shared atomics
    std::atomic<bool> gamingMode_{true};
    std::atomic<int32_t> framesPerBurst_{192};
    std::atomic<double> targetUs_{40000.0};
    std::atomic<double> jitterMs_{0.0};
    std::atomic<double> levelMs_{0.0};
    std::atomic<double> ratio_{1.0};
    std::atomic<uint32_t> nextSeqStat_{0};
    std::atomic<uint64_t> received_{0};
    std::atomic<uint64_t> lost_{0};
    std::atomic<uint64_t> fecRecovered_{0};
    std::atomic<uint64_t> plcFrames_{0};
    std::atomic<uint64_t> lateDropped_{0};
    std::atomic<uint64_t> underruns_{0};
    std::atomic<uint64_t> accelerateDrops_{0};
    std::atomic<uint64_t> streamRestarts_{0};
    std::atomic<uint64_t> redundantRecovered_{0};
};

} // namespace pocketsound
