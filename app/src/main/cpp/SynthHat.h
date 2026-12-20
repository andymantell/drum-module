#pragma once

// Synthesised hi-hat: a hi-hat rebuilt from measurements of a kit's own
// hi-hat recordings, so every pedal position gives one hat at exactly that
// openness (no crossfade between two recordings).
//
// The model file (assets/hats/<kit>.hat, written by tools/hihat-model/export.py)
// holds, for the kit's recorded openings (closed .. open) at soft and hard:
//  - ~1,600 overtones measured from the open hat's ring, in 32 bands;
//  - each band's level over time (5 ms steps, 10 s);
//  - how much of each band is noise rather than overtones.
// A hit blends the two nearest openings' band curves (in dB, so the decay
// *rate* lands in between) and the soft/hard ones by velocity, and plays
// each band's overtones and noise through them, plus a ~1 ms stick-impact
// pulse. Details and measurements: docs/synth-hihat.md.
//
// At load, each band's overtones and noise are rendered once into loops
// (2^17 samples, exactly periodic), so playing costs a few reads per band
// per sample rather than 1,600 oscillators. Host-tested by
// app/src/test/cpp/synth_hat_test.cpp.

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

class SynthHatModel {
public:
    // Parses a model file and builds the loops. Returns null (and sets err)
    // when the data is not a valid model. Slow (~0.1-0.5 s): not on the audio thread.
    static std::unique_ptr<SynthHatModel> load(const uint8_t* data, size_t size, std::string& err);

    int levels() const { return nLevels_; }
    int bands() const { return nBands_; }
    int frames() const { return nFrames_; }
    int sampleRate() const { return sr_; }
    int hop() const { return hop_; }
    static constexpr int kLoopBits = 17;
    static constexpr int kLoopLen = 1 << kLoopBits;

    // Band amplitude (linear) at a frame for a level and dynamic (0 soft, 1 hard).
    float envDb(int level, int dyn, int frame, int band) const
    {
        return base_ + step_ * float(env_[((size_t(level) * 2 + size_t(dyn)) * size_t(nFrames_) + size_t(frame)) * size_t(nBands_) + size_t(band)]);
    }
    float noiseShare(int level, int dyn, int band) const
    {
        return noise_[(size_t(level) * 2 + size_t(dyn)) * size_t(nBands_) + size_t(band)];
    }
    // Stick-attack band amplitude in dB (measured in the first 4 ms of the real hits).
    float clickDb(int level, int dyn, int band) const
    {
        return click_[(size_t(level) * 2 + size_t(dyn)) * size_t(nBands_) + size_t(band)];
    }
    // Loops are 16-bit, unit RMS = kLoopScale. Several overtone variants (each
    // with its own overtone levels and phases, like hits in different spots).
    static constexpr int kToneVariants = 3;
    static constexpr float kLoopScale = 4096.0f;
    const int16_t* toneLoop(int variant, int band) const
    {
        return tone_.data() + (size_t(variant) * size_t(nBands_) + size_t(band)) * kLoopLen;
    }
    const int16_t* noiseLoop(int band) const { return noiseL_.data() + size_t(band) * kLoopLen; }

private:
    int sr_ = 0, hop_ = 0, nLevels_ = 0, nBands_ = 0, nFrames_ = 0;
    float base_ = 0, step_ = 0;
    std::vector<uint8_t> env_;
    std::vector<float> noise_, click_;
    std::vector<int16_t> tone_, noiseL_; // (variants x) nBands x kLoopLen
};

class SynthHat {
public:
    // The model to play (owned by the caller, must outlive its use; null = off).
    // Call with the audio thread kept out (DrumEngine holds its synth lock).
    void setModel(const SynthHatModel* m);
    bool active() const { return model_ != nullptr; }

    // A hit. openness: 0 = closed .. 1 = fully open. velocity 1..127.
    // ringOn false: the ringing hat hands over to the new hit over
    // handOverSeconds (the pedal closed: the old ring is damped).
    // ringOn true: the hit adds to the hat that is ringing. A gentle hit on a
    // loud ring leaves it as it is and adds its own stick sound; a hit as loud
    // as the ring or louder takes over from it, in proportion (so repeated
    // hits don't pile up without limit).
    void hit(float openness, int velocity, float handOverSeconds, bool ringOn = false);
    // Damps whatever rings (the foot closing the hat).
    void choke(float seconds);

    // Adds n frames of the hat to l and r (mono, same on both). Audio thread.
    void render(float* l, float* r, int n, int sampleRate);

    // Overall level trim (linear). Salamander's own hi-hat groups play at -15 dB.
    void setTrim(float g) { trim_ = g; }
    int activeVoices() const;

private:
    struct Voice {
        bool on = false;
        double pos = 0;          // samples since the hit, at the model's rate
        double stretch = 1;      // this hit's decay length (envelope time scale)
        int variant = 0;         // which overtone loop set
        std::vector<float> colour; // this hit's band level offsets (linear)
        double loopPos[2] = {0, 0}; // read positions in the tone / noise loops
        int level = 0;           // lower of the two openings blended
        float wLevel = 0;        // weight of level + 1
        float wDyn = 0;          // weight of hard
        float gain = 1;          // velocity and trim
        float release = 1;       // 1 = ringing, ramps down on hand-over or choke
        float releaseFloor = 0;  // where the ramp stops (0 = the voice ends)
        float releaseStep = 0;   // per output sample
        int frame = -1;          // frame whose band gains are in g0
        std::vector<float> g0, g1, tone, noise, click;
        float peakDb = -1e9f;
    };
    void frameGains(const Voice& v, int frame, float* out) const;
    void startRelease(Voice& v, float seconds, int sampleRate, float keep = 0.0f);
    float voicePower(const Voice& v, int frame) const;
    static constexpr int kVoices = 4;

    const SynthHatModel* model_ = nullptr;
    Voice voices_[kVoices];
    float trim_ = 0.1778f; // -15 dB
    int lastRate_ = 48000;
    uint32_t seed_ = 12345;
};
