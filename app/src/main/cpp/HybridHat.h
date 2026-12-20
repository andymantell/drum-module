#pragma once

// Hybrid hi-hat: plays the kit's own hi-hat recordings, reshaped so every pedal
// position is its own hat.
//
// Each hit takes the two recorded openings either side of the pedal position
// and one take of each. Both are filtered in 32 bands over time (short-time
// Fourier transform, 1024-sample Hann windows every 256 samples) so each band
// follows the model's level-over-time curve for the exact pedal position, and
// mixed by distance. The stick attack, the shimmer and the take-to-take
// differences are the recordings' own; only the gradation comes from the model.
// Where the more closed take has died away, the more open one makes up the level.
//
// The model file (assets/hats/<kit>.hyb, written by tools/hihat-model/
// export_hybrid.py) holds the target curves and each take's own band levels;
// the audio is read from the installed kit's sample files. The reference
// implementation is tools/hihat-model/hybrid.py. Host-tested by
// app/src/test/cpp/hybrid_hat_test.cpp. Details: docs/synth-hihat.md.

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace audiofft { class AudioFFT; }

class HybridHatModel {
public:
    // Parses a model file. Null (and err set) when the data is not valid.
    static std::unique_ptr<HybridHatModel> load(const uint8_t* data, size_t size, std::string& err);

    // Reads the takes' audio from the kit folder (the folder of the kit's .sfz).
    // False (and err set) when a file is missing or not a readable WAV at the
    // model's sample rate. Slow: not on the audio thread.
    bool loadAudio(const std::string& kitDir, std::string& err);
    // The same from memory (tests): interleaved stereo for take i, from the
    // start of the file.
    void setTakeAudio(int take, const float* interleavedStereo, size_t frames);
    bool hasAudio() const;

    struct Take {
        int level = 0, dyn = 0;
        uint32_t start = 0;       // samples skipped at the start of the file
        int frames = 0;           // band-level frames stored
        std::string name;         // path relative to the kit folder
        size_t envOffset = 0;     // into bytes_
        std::vector<int16_t> pcm; // interleaved stereo, from `start`
        float scale = 1.0f;       // pcm / 32768 * scale = the take
        std::vector<float> envDb; // recorded takes: band levels measured here (frames x bands)
    };

    // A model without takes of its own says how to record them: each opening's
    // kit note and pedal value, and the velocities to hit it at. The engine plays
    // those through the loaded kit (HatRecorder.h) and hands the audio back.
    struct Recipe {
        struct Opening {
            int key = 0, cc4 = -1;         // cc4 -1: no pedal message
            std::vector<uint8_t> soft, hard;
        };
        std::vector<Opening> openings;     // one per recorded opening, closed first
        float maxSeconds = 8.0f;
    };
    bool needsRecording() const { return !recipe_.openings.empty(); }
    const Recipe& recipe() const { return recipe_; }
    // A recorded take of opening rec (0 .. recorded()-1): interleaved stereo at
    // the model's rate, starting at the note-on, as played at `velocity`. The
    // level is divided by (velocity/127)^2, which the hat applies itself, and
    // the take's band levels are measured as tools/hihat-model does.
    void addRecordedTake(int rec, int dyn, const float* interleavedStereo, size_t frames, int velocity);
    void clearRecordedTakes();
    // The level the hat plays at (linear): -15 dB for Salamander's own files.
    float trim() const { return trim_; }

    int sampleRate() const { return sr_; }
    int hop() const { return hop_; }
    int levels() const { return nLevels_; }
    int recorded() const { return (nLevels_ - 1) / sub_ + 1; }
    int sub() const { return sub_; }
    int bands() const { return nBands_; }
    int frames() const { return nFrames_; }
    int takeCount() const { return int(takes_.size()); }
    const Take& take(int i) const { return takes_[size_t(i)]; }
    float edge(int i) const { return edges_[size_t(i)]; }
    // Takes of a recorded opening (0 .. recorded()-1) and dynamic.
    const std::vector<int>& takesOf(int rec, int dyn) const { return byLevel_[size_t(rec * 2 + dyn)]; }

    float targetDb(int level, int dyn, int frame, int band) const
    {
        return base_ + step_ * float(bytes_[targetOffset_ + ((size_t(level) * 2 + size_t(dyn)) * size_t(nFrames_) + size_t(frame)) * size_t(nBands_) + size_t(band)]);
    }
    // The take's own band level; far below everything once the take has ended.
    float takeDb(const Take& t, int frame, int band) const
    {
        if (frame >= t.frames)
            return base_ - 100.0f;
        if (!t.envDb.empty())
            return t.envDb[size_t(frame) * size_t(nBands_) + size_t(band)];
        return base_ + step_ * float(bytes_[t.envOffset + size_t(frame) * size_t(nBands_) + size_t(band)]);
    }

private:
    int sr_ = 0, hop_ = 0, nLevels_ = 0, sub_ = 1, nBands_ = 0, nFrames_ = 0;
    float base_ = 0, step_ = 0;
    std::vector<float> edges_;
    std::vector<uint8_t> bytes_; // the file
    size_t targetOffset_ = 0;
    std::vector<Take> takes_;
    std::vector<std::vector<int>> byLevel_;
    Recipe recipe_;
    float trim_ = 0.1778f;
};

class HybridHat {
public:
    HybridHat();
    ~HybridHat();
    // The model to play (owned by the caller, must outlive its use; null = off).
    // Call with the audio thread kept out. Allocates the voices' buffers.
    void setModel(const HybridHatModel* m);
    bool active() const { return model_ != nullptr; }

    // A hit. openness: 0 = closed .. 1 = fully open. velocity 1..127.
    // ringOn false: the ringing hat hands over to the new hit over
    // handOverSeconds (the pedal closed). ringOn true: the hit adds to the
    // ringing hat, which keeps old / (old + new) of its power (SynthHat.h).
    void hit(float openness, int velocity, float handOverSeconds, bool ringOn = false);
    // Damps whatever rings (the foot closing the hat).
    void choke(float seconds);
    // Adds n frames of the hat to l and r. Audio thread.
    void render(float* l, float* r, int n, int sampleRate);

    int activeVoices() const;
    // Tests: always use take number n (modulo the count) of each opening; -1 = random.
    void setFixedTake(int n) { fixedTake_ = n; }

    static constexpr int kN = 1024;      // window
    static constexpr int kHop = kN / 4;  // window step
    static constexpr float kMaxBoostDb = 6.0f;
    static constexpr float kMaxCutDb = -60.0f;

private:
    struct Stream {
        const HybridHatModel::Take* take = nullptr;
        std::vector<float> acc[2]; // overlap-add accumulators, kN each
    };
    struct Voice {
        bool on = false;
        Stream s[2];           // 0 = the more closed take, 1 = the more open one
        float w = 0;           // weight of the more open take
        float pos = 0;         // position between the model's levels (0 .. levels-1)
        float wDyn = 0;        // weight of the hard curves
        float gain = 1;
        float release = 1, releaseStep = 0, releaseFloor = 0;
        int block = 0;         // next block of kHop samples to make
        int endBlock = 0;      // voice ends after this many blocks
        std::vector<float> out[2]; // the current block
        int outPos = 0;        // read position in out (kHop = empty)
        // resampling (only when the device rate differs from the model's)
        float hist[2][4] = {{0, 0, 0, 0}, {0, 0, 0, 0}};
        double frac = 0;
        bool primed = false;
    };
    void frameGains(const Voice& v, int frame, float* lo, float* hi) const;
    void makeBlock(Voice& v);
    void addWindow(Voice& v, int k);
    bool pull(Voice& v, float& l, float& r);
    void startRelease(Voice& v, float seconds, int sampleRate, float keep = 0.0f);
    float voicePower(const Voice& v, int frame) const;
    static constexpr int kVoices = 4;

    const HybridHatModel* model_ = nullptr;
    Voice voices_[kVoices];
    int lastRate_ = 48000;
    uint32_t seed_ = 2463534242u;
    int lastTake_[2] = {-1, -1};
    int fixedTake_ = -1;
    std::unique_ptr<audiofft::AudioFFT> fft_;
    std::vector<float> window_, in_, re_, im_, tmp_, binGain_[2];
    std::vector<int> binBand_;    // per FFT bin: lower band-centre index
    std::vector<float> binFrac_;  // and the fraction towards the next
};
