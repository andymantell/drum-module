#pragma once

// Drum-bus effects: a compressor and a reverb with per-group sends.
//
//   group outputs (kick, snare, toms, cymbals, other) --+--> sum --> compressor --+--> drums out
//                                                       |                         |
//                                                       +--> sends --> reverb ----+ (return level = Mix)
//
// The reverb is fed from the uncompressed groups (a parallel send/return, as on
// a mixing desk), so the compressor does not pump the reverb tail.
//
// DrumEngine calls process() for the drums only; the metronome and the
// play-along audio are mixed in afterwards, so these effects never touch them.
//
// Threading: setters are called from the UI thread and only write atomics.
// process() runs on the audio thread and does no allocation, locking or
// system calls. All buffers are allocated in the constructor, sized for
// sample rates up to kMaxSampleRate.
//
// Self-contained (no sfizz, Oboe or Android headers) so it can be unit tested
// on the build machine: see app/src/test/cpp/drum_fx_test.cpp.

#include "Compressor.h"
#include "ConvReverb.h"

#include <array>
#include <memory>
#include <atomic>
#include <cstdint>
#include <vector>

namespace Cloudseed {
class ReverbController;
}

class DrumFx {
public:
    // Pad groups, in the order of the synth's outputs.
    enum Group { Other = 0, Kick, Snare, Toms, Cymbals, kNumGroups };
    enum ReverbType { Room = 0, Studio, Hall, Plate, kNumReverbTypes };

    static constexpr int kMaxBlock = 1024;
    static constexpr int kMaxSampleRate = 192000;

    // Which group a kit note belongs to (General MIDI drum map; hi-hats and
    // the hi-hat pedal count as cymbals). Notes outside the map are Other.
    static int groupForKitNote(int note);

    DrumFx();
    ~DrumFx();
    // Highest sample rate the Cloud Seed reverb runs at; above it the older
    // built-in FDN reverb is used instead.
    static constexpr int kCloudSeedMaxRate = 96000;

    // --- Settings (UI thread). ---
    void setCompressor(bool on, float thresholdDb, float ratio, float attackMs, float releaseMs, float makeupDb);
    // The built-in reverb is Cloud Seed (Ghost Note Audio, MIT; cloudseed/) with
    // one preset per type. size 0..1, decay = RT60 in seconds (0.2..6), mix = reverb return level 0..1
    // (0.5 = the reverb gives back about as much energy as is sent into it).
    void setReverb(bool on, int type, float size, float decaySeconds, float mix);
    // Reverb source: false = the algorithmic reverb above (type/size/decay),
    // true = the impulse response set with setImpulseFile (size and decay do
    // not apply; mix, sends and on/off do). Switching crossfades over 30 ms.
    void setReverbImpulse(bool useImpulse);
    // Impulse response .wav to use when the reverb source is the IR ("" = none).
    // Loads in the background; see ConvReverb.h.
    void setImpulseFile(const std::string& path) { conv_.setImpulseFile(path); }
    std::string impulseStatus() const { return conv_.status(); }
    // Offline rendering only (no audio thread running): loads the IR at once.
    bool loadImpulseNow(const std::string& path, int sampleRate, std::string& err)
    {
        return conv_.loadNow(path, sampleRate, err);
    }
    // Reverb send of a group, 0..1. The Other group uses the average of the four
    // named groups' sends (set automatically).
    void setSend(int group, float level);

    // Parallel mix (0..1, 1 = fully compressed) and sidechain high-pass (Hz, 0 = off).
    void setCompressorExtras(float mix, float sidechainHpfHz);
    // Output limiter on the drums (after compressor and reverb): instant attack,
    // 80 ms release, ceiling in dBFS.
    void setLimiter(bool on, float ceilingDb);
    float takeLimiterReductionDb();
    // The drum bus's recent loud peak (dBFS, before the compressor; holds and
    // falls 0.5 dB/s; -120 = nothing played yet). Presets set thresholds from it.
    float busPeakDb() const { return busPeakDb_.load(std::memory_order_relaxed); }
    // Largest gain reduction (dB, >= 0) since the last call. For the meter.
    float takeGainReductionDb();

    // --- Audio thread. ---
    // groupL/groupR: kNumGroups channel pointers each, n <= kMaxBlock frames.
    // Writes the processed drum mix to outL/outR (may not alias the inputs).
    void process(const float* const* groupL, const float* const* groupR,
                 float* outL, float* outR, int n, int sampleRate);
    // Clears the reverb tail and compressor state (e.g. after a kit change).
    void reset() { resetRequested_.store(true, std::memory_order_relaxed); }

private:
    // A delay line read at a fractional, slowly-moving position.
    struct Delay {
        std::vector<float> buf;
        uint32_t mask = 0;
        uint32_t pos = 0;
        void init(uint32_t sizePow2) { buf.assign(sizePow2, 0.0f); mask = sizePow2 - 1; pos = 0; }
        void clear() { std::fill(buf.begin(), buf.end(), 0.0f); }
        void push(float x) { buf[pos] = x; pos = (pos + 1) & mask; }
        // Sample written `d` pushes ago (d >= 1), linear interpolation.
        float read(float d) const
        {
            const float fl = float(int(d));
            const uint32_t i = uint32_t(int(d));
            const float frac = d - fl;
            const float a = buf[(pos - i) & mask];
            const float b = buf[(pos - i - 1) & mask];
            return a + (b - a) * frac;
        }
    };

    struct Allpass {
        Delay d;
        float len = 1.0f;
        float process(float x, float g)
        {
            const float z = d.read(len);
            const float v = x + g * z;
            d.push(v);
            return z - g * v;
        }
    };

    static constexpr int kLines = 8;
    static constexpr int kDiffusers = 4;

    void applySampleRate(int sampleRate);
    void clearState();
    void clearFdn();
    void applyCloudSeed(int type, float size, float decay);
    bool useCloudSeed() const { return csRate_ > 0; }
    void updateReverbTargets();

    // Settings (atomics, written by the UI).
    Compressor bus_;
    std::atomic<bool> limOn_ { false };
    std::atomic<float> limCeilDb_ { -1.0f }, limGrDb_ { 0.0f }, busPeakDb_ { -120.0f };
    float limGainDb_ = 0.0f; // audio thread
    std::atomic<bool> revOn_ { false };
    std::atomic<int> revType_ { Room };
    std::atomic<float> revSize_ { 0.4f }, revDecay_ { 1.2f }, revMix_ { 0.18f };
    std::array<std::atomic<float>, kNumGroups> send_ {};
    std::atomic<bool> resetRequested_ { false };

    // Audio-thread state.
    int sampleRate_ = 0;
    // Reverb
    std::array<Delay, kLines> lines_;
    std::array<float, kLines> lineLen_ {};     // current length (samples), glides to target
    std::array<float, kLines> lineTarget_ {};
    std::array<float, kLines> lineGain_ {};    // feedback gain from RT60
    std::array<float, kLines> damp_ {};        // in-loop lowpass state
    std::array<float, kLines> lfoRe_ {}, lfoIm_ {}, lfoStepRe_ {}, lfoStepIm_ {};
    std::array<Allpass, kDiffusers> diffL_, diffR_;
    Delay preL_, preR_;
    float preLen_ = 1.0f, preTarget_ = 1.0f;
    float dampCoef_ = 0.3f, diffusion_ = 0.6f, modDepth_ = 0.0f;
    float outNorm_ = 1.0f;
    // Cloud Seed (the built-in reverb at <= kCloudSeedMaxRate).
    std::unique_ptr<Cloudseed::ReverbController> cs_;
    int csRate_ = 0;          // rate Cloud Seed is set up for (0 = not usable at this rate)
    float csNorm_ = 1.0f;     // output scaling, see updateReverbTargets
    int csFlush_ = 0;         // frames of silence still to feed after switching to the IR
    std::array<float, kMaxBlock> csL_ {}, csR_ {};
    float hpL_ = 0.0f, hpR_ = 0.0f, hpCoef_ = 0.0f;
    std::array<float, kNumGroups> sendNow_ {};
    float mixNow_ = 0.0f;
    float revIn_ = 0.0f;   // input fade (reverb on/off)
    int tailLeft_ = 0;     // frames to keep running after the reverb is turned off
    int lastType_ = -1;
    float lastSize_ = -1.0f, lastDecay_ = -1.0f;
    std::array<float, kMaxBlock> revBufL_ {}, revBufR_ {};
    // Impulse-response reverb.
    ConvReverb conv_;
    std::atomic<bool> irOn_ { false };
    float irMode_ = 0.0f;   // 0 = algorithmic, 1 = IR (fades between)
    int convFlush_ = 0;     // frames of silence still to feed the IR after it fades out
    std::array<float, kMaxBlock> convL_ {}, convR_ {}, zeros_ {};
};
