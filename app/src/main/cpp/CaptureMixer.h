#pragma once

// Mixes audio captured from other apps (Android playback capture, e.g. YouTube)
// into the drum output.
//
// The capture side (a Java thread reading an AudioRecord) pushes interleaved
// stereo float frames; the audio thread (Oboe callback or the direct USB
// driver) pulls them. The two run on different clocks: the capture is paced
// by Android's remote submix, the output by the phone's DAC or the USB
// interface's own clock, and they can drift apart by hundreds of ppm. So the
// pull side resamples (linear interpolation) at a ratio that is steered to
// keep the buffer near a target fill. That also converts between rates, e.g.
// 48 kHz capture into a 44.1 kHz USB stream.
//
// Single producer, single consumer, lock-free. Header-only so the host tests
// can build it without the Android toolchain.

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <vector>

class CaptureMixer {
public:
    static constexpr uint32_t kCapacity = 1u << 15; // frames (~680 ms at 48 kHz)

    CaptureMixer() : ring_(size_t(kCapacity) * 2, 0.0f) {}

    // ---- control (any thread) ----
    void setInputRate(int rate) { inRate_.store(rate, std::memory_order_relaxed); }
    void setGain(float g) { gain_.store(g, std::memory_order_relaxed); }
    void setTargetMs(int ms) { targetMs_.store(std::max(5, std::min(300, ms)), std::memory_order_relaxed); }
    // Producer calls setActive(true) before its first push and false when it
    // stops; the consumer then drains and goes quiet.
    void setActive(bool on)
    {
        active_.store(on, std::memory_order_release);
        if (!on)
            resetRequested_.store(true, std::memory_order_release);
    }
    bool active() const { return active_.load(std::memory_order_acquire); }

    // ---- producer (capture thread) ----
    // Returns the number of frames dropped because the ring was full.
    int push(const float* stereo, int frames)
    {
        const uint64_t w = write_.load(std::memory_order_relaxed);
        const uint64_t r = read_.load(std::memory_order_acquire);
        const uint64_t space = kCapacity - (w - r) - 1;
        const int n = int(std::min<uint64_t>(space, uint64_t(std::max(0, frames))));
        float peak = 0.0f;
        for (int i = 0; i < n; ++i) {
            const size_t idx = size_t((w + uint64_t(i)) & (kCapacity - 1)) * 2;
            ring_[idx] = stereo[2 * i];
            ring_[idx + 1] = stereo[2 * i + 1];
            peak = std::max(peak, std::max(std::fabs(stereo[2 * i]), std::fabs(stereo[2 * i + 1])));
        }
        write_.store(w + uint64_t(n), std::memory_order_release);
        pushedFrames_.fetch_add(n, std::memory_order_relaxed);
        if (peak > inPeak_.load(std::memory_order_relaxed))
            inPeak_.store(peak, std::memory_order_relaxed);
        const int dropped = frames - n;
        if (dropped > 0)
            overflowFrames_.fetch_add(dropped, std::memory_order_relaxed);
        return dropped;
    }

    // ---- consumer (audio thread) ----
    // Adds captured audio to the first two channels of out. Never blocks.
    void mixInto(float* out, int frames, int channels, int outRate)
    {
        if (resetRequested_.exchange(false, std::memory_order_acq_rel)) {
            read_.store(write_.load(std::memory_order_acquire), std::memory_order_release);
            primed_ = false;
            frac_ = 0.0;
            fillAvg_ = -1.0;
            integral_ = 0.0;
        }
        if (!active_.load(std::memory_order_acquire) || frames <= 0 || outRate <= 0)
            return;

        const int inRate = inRate_.load(std::memory_order_relaxed);
        const double target = double(targetMs_.load(std::memory_order_relaxed)) * inRate / 1000.0;
        uint64_t r = read_.load(std::memory_order_relaxed);
        const uint64_t w = write_.load(std::memory_order_acquire);
        double fill = double(w - r);

        if (!primed_) {
            // Wait for the target fill before starting, so the first moments
            // don't underrun straight away.
            if (fill < target)
                return;
            primed_ = true;
            fillAvg_ = fill;
        }
        // Far too much buffered (e.g. the audio thread stalled, or the output
        // restarted): skip ahead to the target rather than play late.
        if (fill > target * 2.0 + inRate * 0.1) {
            r = w - uint64_t(target);
            fill = target;
            fillAvg_ = target;
            frac_ = 0.0;
            skips_.fetch_add(1, std::memory_order_relaxed);
        }

        // Smoothed fill drives the rate correction: more than target -> read
        // a little faster. Time constant ~1 s whatever the block size.
        const double alpha = std::min(1.0, double(frames) / outRate);
        fillAvg_ = fillAvg_ < 0 ? fill : fillAvg_ + alpha * (fill - fillAvg_);
        // PI controller: the proportional part reacts within a second or
        // two, the integral part (~10 s) removes the steady offset a constant
        // clock difference would otherwise leave.
        const double p = (fillAvg_ - target) * kGainPerFrame;
        integral_ += p * alpha / kIntegralSeconds;
        integral_ = std::max(-kMaxCorrection, std::min(kMaxCorrection, integral_));
        const double correction = std::max(-kMaxCorrection, std::min(kMaxCorrection, p + integral_));
        const double step = double(inRate) / outRate * (1.0 + correction);
        ratioPpm_.store(int(std::lround(correction * 1e6)), std::memory_order_relaxed);

        const float g = gain_.load(std::memory_order_relaxed);
        float outPeak = 0.0f;
        int i = 0;
        for (; i < frames; ++i) {
            // Need samples r and r + 1.
            if (r + 1 >= w)
                break;
            const size_t a = size_t(r & (kCapacity - 1)) * 2;
            const size_t b = size_t((r + 1) & (kCapacity - 1)) * 2;
            const float f = float(frac_);
            const float L = (ring_[a] + (ring_[b] - ring_[a]) * f) * g;
            const float R = (ring_[a + 1] + (ring_[b + 1] - ring_[a + 1]) * f) * g;
            float* dst = out + size_t(i) * size_t(channels);
            dst[0] += L;
            if (channels > 1)
                dst[1] += R;
            outPeak = std::max(outPeak, std::max(std::fabs(L), std::fabs(R)));
            frac_ += step;
            const double whole = std::floor(frac_);
            r += uint64_t(whole);
            frac_ -= whole;
        }
        if (i < frames) {
            // Ran dry: play what we had, then wait to refill to the target.
            underruns_.fetch_add(1, std::memory_order_relaxed);
            primed_ = false;
        }
        read_.store(std::min(r, w), std::memory_order_release);
        fillShownFrames_.store(int(w - std::min(r, w)), std::memory_order_relaxed);
        if (outPeak > outPeak_.load(std::memory_order_relaxed))
            outPeak_.store(outPeak, std::memory_order_relaxed);
    }

    // ---- stats (UI thread) ----
    struct Stats {
        int fillFrames, ratioPpm;
        int64_t pushedFrames, underruns, overflowFrames, skips;
        float inPeak, outPeak; // since the last call
    };
    Stats takeStats()
    {
        Stats s;
        s.fillFrames = fillShownFrames_.load(std::memory_order_relaxed);
        s.ratioPpm = ratioPpm_.load(std::memory_order_relaxed);
        s.pushedFrames = pushedFrames_.load(std::memory_order_relaxed);
        s.underruns = underruns_.load(std::memory_order_relaxed);
        s.overflowFrames = overflowFrames_.load(std::memory_order_relaxed);
        s.skips = skips_.load(std::memory_order_relaxed);
        s.inPeak = inPeak_.exchange(0.0f, std::memory_order_relaxed);
        s.outPeak = outPeak_.exchange(0.0f, std::memory_order_relaxed);
        return s;
    }
    int inputRate() const { return inRate_.load(std::memory_order_relaxed); }
    int targetMs() const { return targetMs_.load(std::memory_order_relaxed); }

    // Exposed for tests.
    static constexpr double kGainPerFrame = 2e-6;  // 480 frames (10 ms) over target -> +0.1 %
    static constexpr double kMaxCorrection = 0.005; // +-5000 ppm
    static constexpr double kIntegralSeconds = 10.0;

private:
    std::vector<float> ring_;
    std::atomic<uint64_t> write_ { 0 };
    std::atomic<uint64_t> read_ { 0 };
    std::atomic<bool> active_ { false };
    std::atomic<bool> resetRequested_ { false };
    std::atomic<int> inRate_ { 48000 };
    std::atomic<float> gain_ { 1.0f };
    std::atomic<int> targetMs_ { 40 };

    // Consumer-only state.
    bool primed_ = false;
    double frac_ = 0.0;
    double fillAvg_ = -1.0;
    double integral_ = 0.0;

    std::atomic<int> fillShownFrames_ { 0 };
    std::atomic<int> ratioPpm_ { 0 };
    std::atomic<int64_t> pushedFrames_ { 0 }, underruns_ { 0 }, overflowFrames_ { 0 }, skips_ { 0 };
    std::atomic<float> inPeak_ { 0.0f }, outPeak_ { 0.0f };
};
