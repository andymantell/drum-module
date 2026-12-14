#include "Metronome.h"

#include <algorithm>
#include <cmath>

namespace {

constexpr double kTwoPi = 6.283185307179586;
// Overall click loudness at level 1.0 (peak of a woodblock downbeat ~0.7).
constexpr float kMasterGain = 0.55f;
// Relative loudness of the main accent (beat 1), secondary accents and the
// other beats.
constexpr float kBeatGain[3] = { 1.0f, 1.0f, 0.72f };
// Beat 1 is played at this pitch ratio, as in the approved mockup.
constexpr float kAccentPitch = 1.5f;

struct Partial {
    float freq;   // Hz, before the accent pitch ratio
    float amp;
    float tauMs;  // exponential decay time constant
};

struct SoundDef {
    float attackMs;
    float holdMs;   // partials start decaying after this
    float noise;    // initial noise burst amplitude
    float noiseTauMs;
    int numPartials;
    Partial partials[4];
};

// Short synthesised clicks, so the click needs no sample files and sounds
// the same at any output rate.
constexpr SoundDef kSounds[Metronome::kNumSounds] = {
    // Woodblock: a bright, fast-decaying knock with a little noise transient.
    { 0.2f, 0.0f, 0.25f, 1.5f, 2, { { 1100.0f, 1.0f, 22.0f }, { 2860.0f, 0.3f, 8.0f } } },
    // Beep: a plain 1 kHz tone, 40 ms long.
    { 2.0f, 40.0f, 0.0f, 1.0f, 1, { { 1000.0f, 0.9f, 5.0f } } },
    // Cowbell: two inharmonic square-ish tones (fundamentals + 3rd harmonics).
    { 0.5f, 0.0f, 0.0f, 1.0f, 4,
      { { 562.0f, 0.5f, 90.0f }, { 845.0f, 0.5f, 90.0f }, { 1686.0f, 0.15f, 35.0f }, { 2535.0f, 0.15f, 35.0f } } },
};

constexpr int kMaxVoiceSeconds = 1;
constexpr float kSilent = 1e-4f;

} // namespace

// ---------------------------------------------------------------------------
// Settings and transport (UI thread)
// ---------------------------------------------------------------------------

void Metronome::setBpm(float bpm)
{
    if (!std::isfinite(bpm))
        return;
    bpm_.store(std::clamp(bpm, kMinBpm, kMaxBpm), std::memory_order_relaxed);
}

void Metronome::setTimeSignature(int beatsPerBar, uint32_t accentMask)
{
    beatsPerBar_.store(std::clamp(beatsPerBar, 1, kMaxBeatsPerBar), std::memory_order_relaxed);
    accentMask_.store(accentMask, std::memory_order_relaxed);
}

void Metronome::setSound(int sound)
{
    sound_.store(std::clamp(sound, 0, int(kNumSounds) - 1), std::memory_order_relaxed);
}

void Metronome::setLevel(float level)
{
    const float l = std::clamp(std::isfinite(level) ? level : 0.0f, 0.0f, 1.0f);
    gain_.store(l * l, std::memory_order_relaxed);
}

void Metronome::post(Cmd cmd, int bars, bool keepRunning)
{
    const uint64_t seq = seqCounter_.fetch_add(1, std::memory_order_relaxed) + 1;
    const uint64_t packed = (seq << 16) | (uint64_t(keepRunning ? 1 : 0) << 15)
        | (uint64_t(std::clamp(bars, 0, 255)) << 4) | uint64_t(cmd);
    command_.store(packed, std::memory_order_release);
}

void Metronome::start() { post(CmdStart, 0, true); }
void Metronome::stop() { post(CmdStop, 0, false); }
void Metronome::countIn(int bars, bool keepRunning) { post(CmdCountIn, bars, keepRunning); }

float Metronome::tap(int64_t nowNs)
{
    std::lock_guard<std::mutex> lock(tapMutex_);
    if (tapCount_ > 0) {
        const int64_t gap = nowNs - taps_[size_t(tapCount_ - 1)];
        if (gap < 0 || gap > 2000000000LL)
            tapCount_ = 0; // a new tap sequence
        else if (gap < 150000000LL)
            return 0.0f;   // a double touch, not a beat (faster than 400 BPM)
    }
    if (tapCount_ == int(taps_.size())) {
        std::copy(taps_.begin() + 1, taps_.end(), taps_.begin());
        --tapCount_;
    }
    taps_[size_t(tapCount_++)] = nowNs;
    if (tapCount_ < 2)
        return 0.0f;
    const double avgNs = double(taps_[size_t(tapCount_ - 1)] - taps_[0]) / (tapCount_ - 1);
    const float bpm = std::clamp(float(std::round(60e9 / avgNs)), kMinBpm, kMaxBpm);
    setBpm(bpm);
    return bpm;
}

Metronome::State Metronome::state() const
{
    State s;
    s.running = running_.load(std::memory_order_relaxed);
    s.beat = beat_.load(std::memory_order_relaxed);
    s.beats = beats_.load(std::memory_order_relaxed);
    s.countInLeft = countInLeftOut_.load(std::memory_order_relaxed);
    s.countInsDone = countInsDone_.load(std::memory_order_relaxed);
    s.bpm = bpm_.load(std::memory_order_relaxed);
    return s;
}

// ---------------------------------------------------------------------------
// Audio thread
// ---------------------------------------------------------------------------

void Metronome::applyCommand()
{
    const uint64_t c = command_.load(std::memory_order_acquire);
    const uint64_t seq = c >> 16;
    if (seq == seenSeq_)
        return;
    seenSeq_ = seq;
    const Cmd cmd = Cmd(c & 0xF);
    const int bars = int((c >> 4) & 0xFF);
    const bool keep = (c >> 15) & 1;
    if (cmd == CmdStop) {
        running = false;
        countInLeft_ = 0;
        beat_.store(-1, std::memory_order_relaxed);
        return;
    }
    // Start and count-in both begin on beat 1 at the first frame of this buffer.
    running = true;
    framesToBeat_ = 0.0;
    nextBeat_ = 0;
    beat_.store(-1, std::memory_order_relaxed);
    if (cmd == CmdCountIn) {
        const int clicks = bars * beatsPerBar_.load(std::memory_order_relaxed);
        countInLeft_ = clicks > 0 ? clicks : -1; // 0 bars: done straight away
        countInKeep_ = keep;
    } else {
        countInLeft_ = 0;
    }
}

void Metronome::trigger(int offset, int accent)
{
    // Free voice, else steal the oldest (by then it is nearly silent).
    Voice* v = &voices_[0];
    for (Voice& cand : voices_) {
        if (!cand.active) {
            v = &cand;
            break;
        }
        if (cand.age > v->age)
            v = &cand;
    }
    const SoundDef& def = kSounds[sound_.load(std::memory_order_relaxed)];
    const double sr = double(sampleRate_);
    const float pitch = accent == 0 ? kAccentPitch : 1.0f;

    *v = Voice {};
    v->active = true;
    v->delay = offset;
    v->attack = std::max(1, int(def.attackMs * 0.001 * sr));
    v->hold = int(def.holdMs * 0.001 * sr);
    v->length = kMaxVoiceSeconds * sampleRate_;
    v->gain = kMasterGain * kBeatGain[accent] * gain_.load(std::memory_order_relaxed);
    v->noise = def.noise;
    v->noiseDecay = float(std::exp(-1.0 / (def.noiseTauMs * 0.001 * sr)));
    int n = 0;
    for (int i = 0; i < def.numPartials; ++i) {
        const double f = def.partials[i].freq * pitch;
        if (f >= sr * 0.45)
            continue; // keep clear of Nyquist at low output rates
        const double w = kTwoPi * f / sr;
        v->coef[size_t(n)] = float(2.0 * std::cos(w));
        // y[-1] = sin(-w), y[-2] = sin(-2w), so y[0] = sin(0) = 0.
        v->y1[size_t(n)] = float(std::sin(-w));
        v->y2[size_t(n)] = float(std::sin(-2.0 * w));
        v->amp[size_t(n)] = def.partials[i].amp;
        v->decay[size_t(n)] = float(std::exp(-1.0 / (def.partials[i].tauMs * 0.001 * sr)));
        ++n;
    }
    v->numPartials = n;
}

void Metronome::render(float* out, int numFrames, int channels, int sampleRate)
{
    applyCommand();
    countInEndOffset_ = -1;
    if (sampleRate <= 0 || numFrames <= 0 || channels <= 0)
        return;

    if (sampleRate != sampleRate_) {
        // Output changed (e.g. Oboe <-> direct USB): drop ringing clicks,
        // keep the beat position (rescaled below).
        for (Voice& v : voices_)
            v.active = false;
        sampleRate_ = sampleRate;
    }

    // Tempo or rate change: keep the same fraction of the beat to go.
    const double fpb = double(sampleRate) * 60.0 / double(bpm_.load(std::memory_order_relaxed));
    if (running && framesPerBeat_ > 0.0 && fpb != framesPerBeat_)
        framesToBeat_ *= fpb / framesPerBeat_;
    framesPerBeat_ = fpb;

    if (running) {
        const int bpb = beatsPerBar_.load(std::memory_order_relaxed);
        const uint32_t mask = accentMask_.load(std::memory_order_relaxed);
        while (framesToBeat_ < double(numFrames)) {
            const int offset = std::max(0, int(framesToBeat_));
            if (nextBeat_ >= bpb)
                nextBeat_ = 0; // time signature got shorter
            if (countInLeft_ == -1) {
                // The frame where the bar after the count-in starts.
                countInLeft_ = 0;
                countInEndOffset_ = offset;
                countInsDone_.fetch_add(1, std::memory_order_relaxed);
                if (!countInKeep_) {
                    running = false;
                    beat_.store(-1, std::memory_order_relaxed);
                    break;
                }
            }
            const int accent = nextBeat_ == 0 ? 0 : ((mask >> nextBeat_) & 1) ? 1 : 2;
            trigger(offset, accent);
            beat_.store(nextBeat_, std::memory_order_relaxed);
            beats_.fetch_add(1, std::memory_order_relaxed);
            if (countInLeft_ > 0 && --countInLeft_ == 0)
                countInLeft_ = -1;
            nextBeat_ = (nextBeat_ + 1) % bpb;
            framesToBeat_ += fpb;
        }
        if (running)
            framesToBeat_ -= double(numFrames);
    }
    running_.store(running, std::memory_order_relaxed);
    countInLeftOut_.store(std::max(0, countInLeft_), std::memory_order_relaxed);

    // Mix the ringing clicks into the output.
    for (Voice& v : voices_) {
        if (!v.active)
            continue;
        for (int i = 0; i < numFrames; ++i) {
            if (v.delay > 0) {
                --v.delay;
                continue;
            }
            float s = 0.0f;
            float peak = 0.0f;
            const bool decaying = v.age >= v.hold;
            for (int p = 0; p < v.numPartials; ++p) {
                const float y = v.coef[size_t(p)] * v.y1[size_t(p)] - v.y2[size_t(p)];
                v.y2[size_t(p)] = v.y1[size_t(p)];
                v.y1[size_t(p)] = y;
                s += v.amp[size_t(p)] * y;
                peak = std::max(peak, v.amp[size_t(p)]);
                if (decaying)
                    v.amp[size_t(p)] *= v.decay[size_t(p)];
            }
            if (v.noise > kSilent) {
                noiseState_ = noiseState_ * 1664525u + 1013904223u;
                s += v.noise * (float(int32_t(noiseState_)) * (1.0f / 2147483648.0f));
                v.noise *= v.noiseDecay;
                peak = std::max(peak, v.noise);
            }
            if (v.age < v.attack)
                s *= float(v.age) / float(v.attack);
            s *= v.gain;
            float* frame = out + size_t(i) * size_t(channels);
            frame[0] += s;
            if (channels > 1)
                frame[1] += s;
            ++v.age;
            if (peak < kSilent || v.age >= v.length) {
                v.active = false;
                break;
            }
        }
    }
}
