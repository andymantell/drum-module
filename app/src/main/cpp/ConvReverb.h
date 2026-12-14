#pragma once

// Impulse-response (convolution) reverb for DrumFx: the reverb bus is
// convolved with a recording of a real space (a stereo .wav impulse response).
//
// Engine: FFTConvolver's two-stage, zero-latency partitioned convolution
// (fftconvolver/, MIT). The short head of the IR is convolved in the audio
// callback in 128-sample blocks; the long tail in 4096-sample blocks on a
// helper thread, which has a whole tail block (~85 ms at 48 kHz) to finish.
//
// Loading: setImpulseFile() may be called from any thread and returns at once.
// A loader thread reads the .wav, resamples it to the engine's sample rate,
// trims the silence before the first arrival, normalises it (unit energy, so
// Mix 50% gives back about as much energy as is sent in, like the algorithmic
// reverb) and builds the convolvers. The audio thread picks the new IR up at
// the start of a block and crossfades from the old one over 30 ms. If the
// engine's sample rate changes, the loader rebuilds the IR for the new rate;
// until then the IR reverb is silent.
//
// The audio thread never allocates, locks or frees: retired IRs are handed
// back to the loader thread, which deletes them.

#include <atomic>
#include <condition_variable>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

class ConvReverb {
public:
    static constexpr int kMaxSeconds = 8;     // longer IRs are cut (with a fade)
    static constexpr int kMaxBlock = 1024;

    ConvReverb() = default;
    ~ConvReverb();
    ConvReverb(const ConvReverb&) = delete;
    ConvReverb& operator=(const ConvReverb&) = delete;

    // --- Any thread. ---
    // Loads an IR file in the background ("" = none).
    void setImpulseFile(const std::string& path);
    // What the loader is doing: "" (no IR), "loading", "ready", or "error: ...".
    std::string status() const;

    // --- Offline use (no audio thread running; e.g. re-rendering a take). ---
    // Loads and activates at once. Returns false and sets `err` on failure.
    bool loadNow(const std::string& path, int sampleRate, std::string& err);

    // --- Audio thread. ---
    // Convolves inL/inR into outL/outR (n <= kMaxBlock). Writes silence when
    // no IR is ready for this sample rate. Returns true while it is producing
    // sound (an IR is active or fading out).
    bool process(const float* inL, const float* inR, float* outL, float* outR, int n, int sampleRate);
    // Length of the active IR in frames (0 = none): how long a tail can ring.
    int tailFrames() const { return tailFrames_.load(std::memory_order_relaxed); }

    // --- Helpers, public for the host tests. ---
    struct Wav {
        int sampleRate = 0;
        std::vector<float> left, right; // right == left for mono files
    };
    static bool readWav(const std::string& path, Wav& out, std::string& err);
    // Windowed-sinc resampling (offline quality, not real time).
    static std::vector<float> resample(const std::vector<float>& x, int fromRate, int toRate);
    // Resample, trim leading silence, cut to kMaxSeconds, fade the end and
    // normalise to unit average energy per channel.
    static void prepare(const Wav& src, int toRate, std::vector<float>& l, std::vector<float>& r);

    struct Instance; // one loaded IR (convolvers + helper thread), see ConvReverb.cpp

private:

    void loaderLoop();
    void ensureLoader();
    static Instance* build(const Wav& src, int rate, bool background);
    void retire(Instance* p);

    // Loader thread and its inputs.
    mutable std::mutex mutex_;
    std::condition_variable cv_;
    std::thread loader_;
    bool quit_ = false;
    std::string wantPath_;      // guarded by mutex_
    unsigned wantGen_ = 0;      // bumped by setImpulseFile
    std::string status_;        // guarded by mutex_
    std::atomic<int> seenRate_ { 0 }; // last sample rate the audio thread ran at

    // Hand-over between threads.
    std::atomic<Instance*> pending_ { nullptr }; // loader -> audio
    std::atomic<Instance*> retired_ { nullptr }; // audio -> loader (to delete)

    // Audio-thread state.
    Instance* active_ = nullptr;
    Instance* fading_ = nullptr; // previous IR, fading out
    int fadePos_ = 0;
    std::atomic<int> tailFrames_ { 0 };
    float tmpL_[kMaxBlock] = {}, tmpR_[kMaxBlock] = {};
};
