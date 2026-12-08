#pragma once

#include <cmath>
#include <cstddef>

namespace pocketsound {

constexpr float kPi = 3.14159265358979f;
constexpr int kEqBands = 10;
constexpr float kEqCenterHz[kEqBands] = {31.f, 62.f, 125.f, 250.f, 500.f,
                                         1000.f, 2000.f, 4000.f, 8000.f, 16000.f};

struct BiquadCoeffs {
    float b0 = 1.f, b1 = 0.f, b2 = 0.f, a1 = 0.f, a2 = 0.f;
    bool identity = true;
};

// Robert Bristow-Johnson "Audio EQ Cookbook" filters.
inline BiquadCoeffs makePeaking(float fs, float f0, float q, float gainDb) {
    BiquadCoeffs c;
    if (std::fabs(gainDb) < 0.05f) return c;
    const float A = std::pow(10.f, gainDb / 40.f);
    const float w0 = 2.f * kPi * f0 / fs;
    const float alpha = std::sin(w0) / (2.f * q);
    const float cosw = std::cos(w0);
    const float a0 = 1.f + alpha / A;
    c.b0 = (1.f + alpha * A) / a0;
    c.b1 = (-2.f * cosw) / a0;
    c.b2 = (1.f - alpha * A) / a0;
    c.a1 = (-2.f * cosw) / a0;
    c.a2 = (1.f - alpha / A) / a0;
    c.identity = false;
    return c;
}

inline BiquadCoeffs makeLowShelf(float fs, float f0, float gainDb) {
    BiquadCoeffs c;
    if (std::fabs(gainDb) < 0.05f) return c;
    const float A = std::pow(10.f, gainDb / 40.f);
    const float w0 = 2.f * kPi * f0 / fs;
    const float cosw = std::cos(w0);
    const float alpha = std::sin(w0) / 2.f * std::sqrt(2.f); // shelf slope S = 1
    const float sqA2a = 2.f * std::sqrt(A) * alpha;
    const float a0 = (A + 1.f) + (A - 1.f) * cosw + sqA2a;
    c.b0 = (A * ((A + 1.f) - (A - 1.f) * cosw + sqA2a)) / a0;
    c.b1 = (2.f * A * ((A - 1.f) - (A + 1.f) * cosw)) / a0;
    c.b2 = (A * ((A + 1.f) - (A - 1.f) * cosw - sqA2a)) / a0;
    c.a1 = (-2.f * ((A - 1.f) + (A + 1.f) * cosw)) / a0;
    c.a2 = ((A + 1.f) + (A - 1.f) * cosw - sqA2a) / a0;
    c.identity = false;
    return c;
}

// Parameters set from the UI thread.
struct EqParams {
    bool enabled = false;
    float bandGainDb[kEqBands] = {};
    float bassBoostDb = 0.f;
};

// Stereo 10-band parametric EQ + bass shelf + soft limiter, all in the audio callback.
// Replaces android.media.audiofx Equalizer/BassBoost, which force the stream off the
// low-latency fast path when attached.
class StereoEq {
public:
    void configure(const EqParams &p, float fs) {
        enabled_ = p.enabled;
        float maxBoost = 0.f;
        for (int i = 0; i < kEqBands; ++i) {
            // Keep the top band below Nyquist on 44.1 kHz devices.
            const float f0 = std::fmin(kEqCenterHz[i], fs * 0.45f);
            coeffs_[i] = makePeaking(fs, f0, 1.41f, p.bandGainDb[i]);
            if (p.bandGainDb[i] > maxBoost) maxBoost = p.bandGainDb[i];
        }
        coeffs_[kEqBands] = makeLowShelf(fs, 100.f, p.bassBoostDb);
        maxBoost += p.bassBoostDb > 0.f ? p.bassBoostDb : 0.f;
        // Automatic headroom: pull half of the largest boost back so the limiter rarely engages.
        preGain_ = std::pow(10.f, (-0.5f * maxBoost) / 20.f);
        active_ = false;
        for (const auto &c : coeffs_) active_ |= !c.identity;
    }

    void process(float *interleaved, size_t frames) {
        if (!enabled_ || !active_) return;
        for (int f = 0; f <= kEqBands; ++f) {
            const BiquadCoeffs &c = coeffs_[f];
            if (c.identity) continue;
            float *z = state_[f];
            for (size_t i = 0; i < frames; ++i) {
                for (int ch = 0; ch < 2; ++ch) {
                    float &x = interleaved[i * 2 + ch];
                    // Transposed direct form II
                    const float y = c.b0 * x + z[ch * 2];
                    z[ch * 2] = c.b1 * x - c.a1 * y + z[ch * 2 + 1];
                    z[ch * 2 + 1] = c.b2 * x - c.a2 * y;
                    x = y;
                }
            }
        }
        for (size_t i = 0; i < frames * 2; ++i) {
            interleaved[i] = softLimit(interleaved[i] * preGain_);
        }
    }

    void resetState() {
        for (auto &s : state_) for (float &v : s) v = 0.f;
    }

    static inline float softLimit(float x) {
        constexpr float knee = 0.9f;
        const float ax = std::fabs(x);
        if (ax <= knee) return x;
        const float y = knee + (1.f - knee) * std::tanh((ax - knee) / (1.f - knee));
        return x < 0.f ? -y : y;
    }

private:
    BiquadCoeffs coeffs_[kEqBands + 1];
    float state_[kEqBands + 1][4] = {};
    float preGain_ = 1.f;
    bool enabled_ = false;
    bool active_ = false;
};

} // namespace pocketsound
