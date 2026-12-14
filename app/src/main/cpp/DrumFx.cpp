#include "DrumFx.h"

#include <algorithm>
#include <cmath>

namespace {

constexpr float kPi = 3.14159265358979f;

float dbToGain(float db) { return std::exp(db * 0.11512925465f); } // ln(10)/20
float gainToDb(float g) { return 8.68588963807f * std::log(std::max(g, 1e-9f)); }

// Character of each reverb type. Size scales the line lengths (0.4x .. 1.4x).
struct TypeShape {
    float minMs, maxMs;  // shortest / longest feedback line at size factor 1
    float preDelayMs;
    float damping;       // in-loop one-pole lowpass amount, 0 = bright
    float diffusion;     // input allpass gain
    float modMs;         // line length modulation depth (avoids metallic ringing)
};
constexpr TypeShape kShapes[DrumFx::kNumReverbTypes] = {
    /* Room   */ { 12.0f, 40.0f, 4.0f, 0.35f, 0.60f, 0.15f },
    /* Studio */ { 15.0f, 50.0f, 8.0f, 0.25f, 0.65f, 0.20f },
    /* Hall   */ { 35.0f, 105.0f, 22.0f, 0.45f, 0.70f, 0.35f },
    /* Plate  */ { 10.0f, 32.0f, 1.0f, 0.10f, 0.75f, 0.25f },
};
constexpr float kMinSizeFactor = 0.4f, kMaxSizeFactor = 1.4f;

// Input diffuser lengths (ms), fixed so a type change never jumps them.
constexpr float kDiffMsL[4] = { 4.77f, 3.59f, 1.27f, 0.93f };
constexpr float kDiffMsR[4] = { 4.29f, 3.13f, 1.53f, 0.81f };
// LFO rates (Hz) per feedback line.
constexpr float kLfoHz[8] = { 0.31f, 0.43f, 0.57f, 0.67f, 0.79f, 0.89f, 0.97f, 1.09f };

// Output scaling so that at Mix 50% the reverb's impulse response carries
// about as much energy as its input, whatever the type, size and decay
// (measured in drum_fx_test.cpp). sqrt(1 - g^2) cancels the energy build-up of
// the feedback lines; the two power terms correct for in-loop damping, which
// removes more energy the longer the decay and the shorter the lines.
constexpr float kOutNormBase = 2.37f;
constexpr float kDecayExp = 0.215f, kSizeExp = -0.215f;

uint32_t pow2AtLeast(uint32_t n)
{
    uint32_t p = 1;
    while (p < n)
        p <<= 1;
    return p;
}

// In-place 8-point Walsh-Hadamard transform, scaled to be orthonormal.
inline void hadamard8(float* x)
{
    for (int h = 1; h < 8; h <<= 1) {
        for (int i = 0; i < 8; i += h << 1) {
            for (int j = i; j < i + h; ++j) {
                const float a = x[j], b = x[j + h];
                x[j] = a + b;
                x[j + h] = a - b;
            }
        }
    }
    constexpr float s = 0.35355339059f; // 1/sqrt(8)
    for (int i = 0; i < 8; ++i)
        x[i] *= s;
}

} // namespace

int DrumFx::groupForKitNote(int note)
{
    switch (note) {
    case 35: case 36:
        return Kick;
    case 37: case 38: case 39: case 40:
        return Snare;
    case 41: case 43: case 45: case 47: case 48: case 50:
        return Toms;
    case 42: case 44: case 46: case 49: case 51: case 52: case 53: case 55: case 57: case 59:
        return Cymbals;
    default:
        return Other;
    }
}

DrumFx::DrumFx()
{
    // Longest line: Hall at the largest size plus modulation, at kMaxSampleRate.
    const float maxLineMs = kShapes[Hall].maxMs * kMaxSizeFactor + kShapes[Hall].modMs + 1.0f;
    const uint32_t lineSize = pow2AtLeast(uint32_t(maxLineMs * 0.001f * kMaxSampleRate) + 4);
    for (auto& l : lines_)
        l.init(lineSize);
    float maxPre = 0.0f;
    for (const auto& s : kShapes)
        maxPre = std::max(maxPre, s.preDelayMs);
    const uint32_t preSize = pow2AtLeast(uint32_t((maxPre + 1.0f) * 0.001f * kMaxSampleRate) + 4);
    preL_.init(preSize);
    preR_.init(preSize);
    const uint32_t diffSize = pow2AtLeast(uint32_t(5.0f * 0.001f * kMaxSampleRate) + 4);
    for (int i = 0; i < kDiffusers; ++i) {
        diffL_[size_t(i)].d.init(diffSize);
        diffR_[size_t(i)].d.init(diffSize);
    }
    for (auto& s : send_)
        s.store(0.0f, std::memory_order_relaxed);
}

void DrumFx::setCompressor(bool on, float thresholdDb, float ratio, float attackMs, float releaseMs, float makeupDb)
{
    thresholdDb_.store(std::clamp(thresholdDb, -60.0f, 0.0f), std::memory_order_relaxed);
    ratio_.store(std::clamp(ratio, 1.0f, 30.0f), std::memory_order_relaxed);
    attackMs_.store(std::clamp(attackMs, 0.05f, 200.0f), std::memory_order_relaxed);
    releaseMs_.store(std::clamp(releaseMs, 5.0f, 2000.0f), std::memory_order_relaxed);
    makeupDb_.store(std::clamp(makeupDb, 0.0f, 24.0f), std::memory_order_relaxed);
    compOn_.store(on, std::memory_order_relaxed);
}

void DrumFx::setReverb(bool on, int type, float size, float decaySeconds, float mix)
{
    revType_.store(std::clamp(type, 0, kNumReverbTypes - 1), std::memory_order_relaxed);
    revSize_.store(std::clamp(size, 0.0f, 1.0f), std::memory_order_relaxed);
    revDecay_.store(std::clamp(decaySeconds, 0.1f, 10.0f), std::memory_order_relaxed);
    revMix_.store(std::clamp(mix, 0.0f, 1.0f), std::memory_order_relaxed);
    revOn_.store(on, std::memory_order_relaxed);
}

void DrumFx::setSend(int group, float level)
{
    if (group <= Other || group >= kNumGroups)
        return;
    send_[size_t(group)].store(std::clamp(level, 0.0f, 1.0f), std::memory_order_relaxed);
    float sum = 0.0f;
    for (int g = Kick; g < kNumGroups; ++g)
        sum += send_[size_t(g)].load(std::memory_order_relaxed);
    send_[Other].store(sum / float(kNumGroups - 1), std::memory_order_relaxed);
}

void DrumFx::setReverbImpulse(bool useImpulse)
{
    irOn_.store(useImpulse, std::memory_order_relaxed);
}

float DrumFx::takeGainReductionDb()
{
    return grMaxDb_.exchange(0.0f, std::memory_order_relaxed);
}

void DrumFx::clearFdn()
{
    for (auto& l : lines_)
        l.clear();
    for (int i = 0; i < kDiffusers; ++i) {
        diffL_[size_t(i)].d.clear();
        diffR_[size_t(i)].d.clear();
    }
    damp_.fill(0.0f);
}

void DrumFx::clearState()
{
    clearFdn();
    preL_.clear();
    preR_.clear();
    hpL_ = hpR_ = 0.0f;
    envDb_ = 0.0f;
}

void DrumFx::applySampleRate(int sampleRate)
{
    sampleRate_ = std::clamp(sampleRate, 8000, kMaxSampleRate);
    const float fs = float(sampleRate_);
    for (int i = 0; i < kDiffusers; ++i) {
        diffL_[size_t(i)].len = kDiffMsL[i] * 0.001f * fs;
        diffR_[size_t(i)].len = kDiffMsR[i] * 0.001f * fs;
    }
    for (int i = 0; i < kLines; ++i) {
        const float w = 2.0f * kPi * kLfoHz[i] / fs;
        lfoStepRe_[size_t(i)] = std::cos(w);
        lfoStepIm_[size_t(i)] = std::sin(w);
        // Spread the start phases so the lines don't move together.
        lfoRe_[size_t(i)] = std::cos(float(i) * 0.785f);
        lfoIm_[size_t(i)] = std::sin(float(i) * 0.785f);
    }
    hpCoef_ = 1.0f - std::exp(-2.0f * kPi * 120.0f / fs); // 120 Hz high-pass on the reverb input
    clearState();
    lastType_ = -1; // recompute targets, then jump straight to them
    updateReverbTargets();
    lineLen_ = lineTarget_;
    preLen_ = preTarget_;
}

void DrumFx::updateReverbTargets()
{
    const int type = revType_.load(std::memory_order_relaxed);
    const float size = revSize_.load(std::memory_order_relaxed);
    const float decay = revDecay_.load(std::memory_order_relaxed);
    if (type == lastType_ && size == lastSize_ && decay == lastDecay_)
        return;
    lastType_ = type;
    lastSize_ = size;
    lastDecay_ = decay;

    const TypeShape& s = kShapes[type];
    const float fs = float(sampleRate_);
    const float factor = kMinSizeFactor + (kMaxSizeFactor - kMinSizeFactor) * size;
    const float modSamples = s.modMs * 0.001f * fs;
    const float maxLen = float(lines_[0].mask) - modSamples - 4.0f;
    float gainSq = 0.0f;
    for (int i = 0; i < kLines; ++i) {
        // Exponential spread between the shortest and longest line.
        const float ms = s.minMs * std::pow(s.maxMs / s.minMs, float(i) / float(kLines - 1)) * factor;
        const float len = std::clamp(ms * 0.001f * fs, modSamples + 2.0f, maxLen);
        lineTarget_[size_t(i)] = len;
        // RT60: each pass through a line of length L loses 60 dB * L / (T60 * fs).
        const float g = std::pow(10.0f, -3.0f * len / (decay * fs));
        lineGain_[size_t(i)] = g;
        gainSq += g * g;
    }
    gainSq /= float(kLines);
    outNorm_ = kOutNormBase * std::sqrt(std::max(1.0f - gainSq, 1e-4f)) * std::pow(decay / 1.2f, kDecayExp)
        * std::pow(factor / 0.8f, kSizeExp);
    preTarget_ = std::max(1.0f, s.preDelayMs * 0.001f * fs);
    dampCoef_ = s.damping;
    diffusion_ = s.diffusion;
    modDepth_ = modSamples;
}

void DrumFx::process(const float* const* groupL, const float* const* groupR,
                     float* outL, float* outR, int n, int sampleRate)
{
    n = std::min(n, kMaxBlock);
    if (n <= 0)
        return;
    if (sampleRate != sampleRate_)
        applySampleRate(sampleRate);
    if (resetRequested_.exchange(false, std::memory_order_relaxed)) {
        clearState();
        tailLeft_ = 0;
    }
    const float fs = float(sampleRate_);
    const float invN = 1.0f / float(n);

    // ---- Reverb send bus (pre-compressor), with per-block gain ramps. ----
    const bool revOn = revOn_.load(std::memory_order_relaxed);
    const bool irOn = irOn_.load(std::memory_order_relaxed);
    const float revInTarget = revOn ? 1.0f : 0.0f;
    if (revOn) {
        float tail = std::min(revDecay_.load(std::memory_order_relaxed) * 1.5f, 15.0f) * fs;
        if (irOn || irMode_ > 0.0f)
            tail = std::max(tail, float(conv_.tailFrames()) + 0.05f * fs);
        tailLeft_ = int(tail);
    }
    const bool runReverb = revOn || revIn_ > 0.0f || tailLeft_ > 0;

    if (runReverb) {
        std::fill(revBufL_.begin(), revBufL_.begin() + n, 0.0f);
        std::fill(revBufR_.begin(), revBufR_.begin() + n, 0.0f);
        for (int g = 0; g < kNumGroups; ++g) {
            const float target = send_[size_t(g)].load(std::memory_order_relaxed) * revInTarget;
            const float start = sendNow_[size_t(g)] * revIn_;
            const float step = (target - start) * invN;
            if (start == 0.0f && target == 0.0f) {
                sendNow_[size_t(g)] = send_[size_t(g)].load(std::memory_order_relaxed);
                continue;
            }
            const float* l = groupL[g];
            const float* r = groupR[g];
            float a = start;
            for (int i = 0; i < n; ++i) {
                a += step;
                revBufL_[size_t(i)] += l[i] * a;
                revBufR_[size_t(i)] += r[i] * a;
            }
            sendNow_[size_t(g)] = send_[size_t(g)].load(std::memory_order_relaxed);
        }
        revIn_ = revInTarget;

        updateReverbTargets();
        const float mixTarget = revMix_.load(std::memory_order_relaxed);
        const float mixStep = (mixTarget - mixNow_) * invN;
        float mix = mixNow_;
        const float slew = 0.08f; // samples per sample while a length glides
        const float diff = diffusion_;
        const float dc = dampCoef_;
        const float norm = outNorm_;

        // Source crossfade (algorithmic <-> impulse response) over 30 ms.
        const float modeStart = irMode_;
        const float modeTarget = irOn ? 1.0f : 0.0f;
        const float maxModeStep = float(n) / (0.03f * fs);
        const float modeEnd = modeStart + std::clamp(modeTarget - modeStart, -maxModeStep, maxModeStep);
        const float modeStep = (modeEnd - modeStart) * invN;
        const bool runFdn = modeStart < 1.0f || modeEnd < 1.0f;
        const bool runConv = modeStart > 0.0f || modeEnd > 0.0f;

        // Input: high-pass and pre-delay (shared by both sources).
        for (int i = 0; i < n; ++i) {
            float xl = revBufL_[size_t(i)], xr = revBufR_[size_t(i)];
            hpL_ += hpCoef_ * (xl - hpL_);
            hpR_ += hpCoef_ * (xr - hpR_);
            xl -= hpL_;
            xr -= hpR_;
            preLen_ += std::clamp(preTarget_ - preLen_, -slew, slew);
            preL_.push(xl);
            preR_.push(xr);
            revBufL_[size_t(i)] = preL_.read(preLen_);
            revBufR_[size_t(i)] = preR_.read(preLen_);
        }

        if (runConv) {
            conv_.process(revBufL_.data(), revBufR_.data(), convL_.data(), convR_.data(), n, sampleRate_);
            convFlush_ = conv_.tailFrames();
        } else if (convFlush_ > 0) {
            // Feed silence until the IR's tail has run out, so turning it back on
            // later doesn't replay an old tail. Output discarded.
            conv_.process(zeros_.data(), zeros_.data(), convL_.data(), convR_.data(), n, sampleRate_);
            convFlush_ -= n;
        }

        float wm = modeStart;
        for (int i = 0; i < n; ++i) {
            mix += mixStep;
            wm += modeStep;
            float fdnL = 0.0f, fdnR = 0.0f;
            if (runFdn) {
                // Diffusion, then the feedback delay network.
                float xl = revBufL_[size_t(i)], xr = revBufR_[size_t(i)];
                for (int d = 0; d < kDiffusers; ++d) {
                    xl = diffL_[size_t(d)].process(xl, diff);
                    xr = diffR_[size_t(d)].process(xr, diff);
                }
                float v[kLines], fb[kLines];
                for (int k = 0; k < kLines; ++k) {
                    float& len = lineLen_[size_t(k)];
                    len += std::clamp(lineTarget_[size_t(k)] - len, -slew, slew);
                    // Rotate the LFO phasor.
                    const float re = lfoRe_[size_t(k)], im = lfoIm_[size_t(k)];
                    lfoRe_[size_t(k)] = re * lfoStepRe_[size_t(k)] - im * lfoStepIm_[size_t(k)];
                    lfoIm_[size_t(k)] = re * lfoStepIm_[size_t(k)] + im * lfoStepRe_[size_t(k)];
                    v[k] = lines_[size_t(k)].read(len + modDepth_ * re);
                    float& z = damp_[size_t(k)];
                    z = v[k] + dc * (z - v[k]); // one-pole lowpass
                    fb[k] = z * lineGain_[size_t(k)];
                }
                hadamard8(fb);
                for (int k = 0; k < kLines; ++k)
                    lines_[size_t(k)].push(fb[k] + ((k & 1) ? xr : xl));
                fdnL = (v[0] - v[2] + v[4] - v[6]) * norm;
                fdnR = (v[1] - v[3] + v[5] - v[7]) * norm;
            }
            float outLv = fdnL * (1.0f - wm), outRv = fdnR * (1.0f - wm);
            if (runConv) {
                // Unit-energy IR: x2 so Mix 50% returns about the input energy, as above.
                outLv += convL_[size_t(i)] * 2.0f * wm;
                outRv += convR_[size_t(i)] * 2.0f * wm;
            }
            revBufL_[size_t(i)] = outLv * mix;
            revBufR_[size_t(i)] = outRv * mix;
        }
        mixNow_ = mixTarget;
        irMode_ = modeEnd;
        if (runFdn && modeEnd >= 1.0f)
            clearFdn(); // fully on the IR now: drop the algorithmic tail
        // Keep the phasors on the unit circle.
        for (int k = 0; k < kLines; ++k) {
            const float re = lfoRe_[size_t(k)], im = lfoIm_[size_t(k)];
            const float m = 1.0f / std::sqrt(re * re + im * im);
            lfoRe_[size_t(k)] = re * m;
            lfoIm_[size_t(k)] = im * m;
        }
        if (!revOn) {
            tailLeft_ -= n;
            if (tailLeft_ <= 0) {
                tailLeft_ = 0;
                // Tail has died away: clear so the next "on" starts clean.
                clearState();
            }
        }
    }

    // ---- Dry drum sum -> compressor. ----
    for (int i = 0; i < n; ++i) {
        float l = 0.0f, r = 0.0f;
        for (int g = 0; g < kNumGroups; ++g) {
            l += groupL[g][i];
            r += groupR[g][i];
        }
        outL[i] = l;
        outR[i] = r;
    }

    const bool compOn = compOn_.load(std::memory_order_relaxed);
    const float thr = thresholdDb_.load(std::memory_order_relaxed);
    const float ratio = ratio_.load(std::memory_order_relaxed);
    const float slope = 1.0f / ratio - 1.0f;
    const float makeup = makeupDb_.load(std::memory_order_relaxed);
    const float aAtt = std::exp(-1.0f / (attackMs_.load(std::memory_order_relaxed) * 0.001f * fs));
    const float aRel = std::exp(-1.0f / (releaseMs_.load(std::memory_order_relaxed) * 0.001f * fs));
    const float aFade = std::exp(-1.0f / (0.005f * fs)); // 5 ms on/off and makeup smoothing
    constexpr float knee = 6.0f;
    float env = envDb_;
    float on = compOnMix_, mk = makeupNow_;
    const float onTarget = compOn ? 1.0f : 0.0f;
    float maxGr = 0.0f;
    for (int i = 0; i < n; ++i) {
        // Stereo-linked peak level, soft-knee gain computer (dB domain).
        const float peak = std::max(std::fabs(outL[i]), std::fabs(outR[i]));
        const float x = gainToDb(peak);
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
        // Attack when the reduction deepens, release when it recovers.
        const float a = target < env ? aAtt : aRel;
        env = target + a * (env - target);
        maxGr = std::max(maxGr, -env);
        // On/off and makeup changes fade over ~5 ms; the envelope itself is not smoothed further.
        on = onTarget + aFade * (on - onTarget);
        mk = makeup + aFade * (mk - makeup);
        const float cg = dbToGain(on * (env + mk));
        outL[i] = outL[i] * cg + (runReverb ? revBufL_[size_t(i)] : 0.0f);
        outR[i] = outR[i] * cg + (runReverb ? revBufR_[size_t(i)] : 0.0f);
    }
    envDb_ = env;
    compOnMix_ = on;
    makeupNow_ = mk;
    if (compOn) {
        float prev = grMaxDb_.load(std::memory_order_relaxed);
        while (maxGr > prev && !grMaxDb_.compare_exchange_weak(prev, maxGr, std::memory_order_relaxed)) { }
    }
}
