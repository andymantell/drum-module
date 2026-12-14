#pragma once

// Stereo-linked feed-forward compressor, used on the drum bus (DrumFx) and on
// each kit mixer channel (KitMixer).
//
// Gain computer: peak level in dB, 6 dB soft knee (Giannoulis, Massberg and
// Reiss, "Digital Dynamic Range Compressor Design", JAES 2012), smoothed in the
// dB domain with separate attack and release. Extras:
//  - Mix: parallel ("New York") compression. 1 = fully compressed, 0.5 = half
//    dry, half compressed. Makeup applies to the compressed part only.
//  - Sidechain high-pass: the detector ignores lows below this frequency
//    (2nd-order Butterworth), so a kick doesn't pump the whole kit. 0 = off.
//
// Threading: set*() from any thread (atomics only). process() on the audio
// thread: no allocation, locks or system calls.

#include <algorithm>
#include <atomic>
#include <cmath>

class Compressor {
public:
    void set(bool on, float thresholdDb, float ratio, float attackMs, float releaseMs, float makeupDb)
    {
        thresholdDb_.store(std::clamp(thresholdDb, -60.0f, 0.0f), std::memory_order_relaxed);
        ratio_.store(std::clamp(ratio, 1.0f, 30.0f), std::memory_order_relaxed);
        attackMs_.store(std::clamp(attackMs, 0.05f, 200.0f), std::memory_order_relaxed);
        releaseMs_.store(std::clamp(releaseMs, 5.0f, 2000.0f), std::memory_order_relaxed);
        makeupDb_.store(std::clamp(makeupDb, 0.0f, 24.0f), std::memory_order_relaxed);
        on_.store(on, std::memory_order_relaxed);
    }
    // mix 0..1 (1 = no dry signal), sidechain high-pass in Hz (0 = off, else 20..500).
    void setExtras(float mix, float sidechainHpfHz)
    {
        mix_.store(std::clamp(mix, 0.0f, 1.0f), std::memory_order_relaxed);
        scHz_.store(sidechainHpfHz <= 0.0f ? 0.0f : std::clamp(sidechainHpfHz, 20.0f, 500.0f), std::memory_order_relaxed);
    }
    bool on() const { return on_.load(std::memory_order_relaxed); }
    // True while process() changes the signal (on, or still fading out).
    bool active() const { return on() || fadeOn_ > 1e-4f; }
    // Largest gain reduction (dB, >= 0) since the last call.
    float takeGainReductionDb() { return grMaxDb_.exchange(0.0f, std::memory_order_relaxed); }
    void reset()
    {
        envDb_ = 0.0f;
        for (auto& s : sc_)
            s = Biquad {};
    }

    // In place or out of place (out may equal in). n frames.
    void process(const float* inL, const float* inR, float* outL, float* outR, int n, int sampleRate)
    {
        const float fs = float(std::max(sampleRate, 8000));
        const bool on = on_.load(std::memory_order_relaxed);
        const float onTarget = on ? 1.0f : 0.0f;
        if (!on && fadeOn_ <= 1e-4f) {
            fadeOn_ = 0.0f;
            envDb_ = 0.0f;
            if (outL != inL)
                std::copy(inL, inL + n, outL);
            if (outR != inR)
                std::copy(inR, inR + n, outR);
            return;
        }
        const float thr = thresholdDb_.load(std::memory_order_relaxed);
        const float slope = 1.0f / ratio_.load(std::memory_order_relaxed) - 1.0f;
        const float makeup = makeupDb_.load(std::memory_order_relaxed);
        const float mixT = mix_.load(std::memory_order_relaxed);
        const float aAtt = std::exp(-1.0f / (attackMs_.load(std::memory_order_relaxed) * 0.001f * fs));
        const float aRel = std::exp(-1.0f / (releaseMs_.load(std::memory_order_relaxed) * 0.001f * fs));
        const float aFade = std::exp(-1.0f / (0.005f * fs)); // 5 ms on/off, makeup and mix smoothing
        const float scHz = scHz_.load(std::memory_order_relaxed);
        if (scHz != scHzNow_ || fs != fsNow_) {
            scHzNow_ = scHz;
            fsNow_ = fs;
            if (scHz > 0.0f)
                for (auto& s : sc_)
                    s.highpass(scHz, fs);
        }
        constexpr float knee = 6.0f;
        float env = envDb_, onv = fadeOn_, mk = makeupNow_, mix = mixNow_;
        float maxGr = 0.0f;
        for (int i = 0; i < n; ++i) {
            const float l = inL[i], r = inR[i];
            float dl = l, dr = r;
            if (scHz > 0.0f) {
                dl = sc_[0].run(l);
                dr = sc_[1].run(r);
            }
            const float x = gainToDb(std::max(std::fabs(dl), std::fabs(dr)));
            const float over = x - thr;
            float target;
            if (2.0f * over < -knee)
                target = 0.0f;
            else if (2.0f * over > knee)
                target = slope * over;
            else {
                const float t = over + knee * 0.5f;
                target = slope * t * t / (2.0f * knee);
            }
            const float a = target < env ? aAtt : aRel;
            env = target + a * (env - target);
            maxGr = std::max(maxGr, -env);
            onv = onTarget + aFade * (onv - onTarget);
            mk = makeup + aFade * (mk - makeup);
            mix = mixT + aFade * (mix - mixT);
            // Wet gain, blended with the dry signal by mix; the whole effect fades by onv.
            const float wet = dbToGain(env + mk);
            const float g = 1.0f + onv * mix * (wet - 1.0f);
            outL[i] = l * g;
            outR[i] = r * g;
        }
        envDb_ = env;
        fadeOn_ = onv;
        makeupNow_ = mk;
        mixNow_ = mix;
        if (on) {
            float prev = grMaxDb_.load(std::memory_order_relaxed);
            while (maxGr > prev && !grMaxDb_.compare_exchange_weak(prev, maxGr, std::memory_order_relaxed)) { }
        }
    }

    static float dbToGain(float db) { return std::exp(db * 0.11512925465f); } // ln(10)/20
    static float gainToDb(float g) { return 8.68588963807f * std::log(std::max(g, 1e-9f)); }

private:
    struct Biquad {
        float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
        void highpass(float hz, float fs)
        {
            const float w = 2.0f * 3.14159265f * std::min(hz, 0.45f * fs) / fs;
            const float cw = std::cos(w), alpha = std::sin(w) / (2.0f * 0.70710678f);
            const float a0 = 1.0f + alpha;
            b0 = (1.0f + cw) * 0.5f / a0;
            b1 = -(1.0f + cw) / a0;
            b2 = b0;
            a1 = -2.0f * cw / a0;
            a2 = (1.0f - alpha) / a0;
        }
        float run(float x)
        {
            const float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    };

    std::atomic<bool> on_ { false };
    std::atomic<float> thresholdDb_ { -18.0f }, ratio_ { 4.0f }, attackMs_ { 10.0f }, releaseMs_ { 120.0f },
        makeupDb_ { 0.0f }, mix_ { 1.0f }, scHz_ { 0.0f };
    std::atomic<float> grMaxDb_ { 0.0f };

    // Audio-thread state.
    float envDb_ = 0.0f, fadeOn_ = 0.0f, makeupNow_ = 0.0f, mixNow_ = 1.0f;
    float scHzNow_ = -1.0f, fsNow_ = 0.0f;
    Biquad sc_[2];
};
