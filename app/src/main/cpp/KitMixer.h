#pragma once

// Per-pad kit mixer and output routing.
//
//   sfizz pad outputs (one stereo output per mixer channel: kick, snare, ...)
//     -> volume, pan, mute/solo (per channel, ramped)
//     -> main mix: summed by FX group into DrumFx's group inputs (compressor,
//        reverb sends), and/or
//     -> a separate interface output (a stereo pair or one mono output),
//        post-fader and dry (no compressor or reverb).
//
// Other sources (the click and the play-along audio) are routed the same way:
// to the main outputs, to a separate output, or to both.
//
// Threading: setters are called from the UI thread and only write atomics.
// The process functions run on the audio thread and do no allocation,
// locking or system calls.
//
// Self-contained (no sfizz, Oboe or Android headers) so it can be unit tested
// on the build machine: see app/src/test/cpp/kit_mixer_test.cpp.

#include <array>
#include <atomic>
#include <cstdint>

#include "Compressor.h"
#include "DrumFx.h"

class KitMixer {
public:
    // Mixer channels, in the order of the synth's outputs. Output 0 (Other)
    // is where sfizz puts anything that isn't routed, so it comes first.
    enum Channel { Other = 0, Kick, Snare, Tom1, Tom2, Floor, HiHat, Pedal, Crash1, Crash2, Ride, kNumChannels };
    // Sources mixed in after the drums.
    enum Source { Click = 0, PlayAlong, kNumSources };

    static constexpr int kMaxBlock = 1024;
    // Highest interface channel a route may name (0-based).
    static constexpr int kMaxOutputChannels = 64;
    // Route destinations: kMain, or an interface channel (0-based), optionally
    // OR'ed with kMono to use that one output instead of it and the next.
    static constexpr int kMain = -1;
    static constexpr int kMono = 0x100;

    // Default channel of a General MIDI drum note (the app's pad layout).
    static int channelForGmNote(int note);
    // DrumFx group a channel's main-mix signal feeds.
    static int fxGroup(int channel);

    KitMixer();

    // --- Settings (UI thread). ---
    // gain: linear (1 = unity). pan: -1 (left) .. 1 (right), balance law
    // (centre = unity on both sides).
    void setChannel(int channel, float gain, float pan, bool mute, bool solo);
    // dest: kMain or a channel (| kMono). alsoMain: with a separate
    // destination, keep feeding the main mix as well.
    void setRoute(int channel, int dest, bool alsoMain);
    void setSourceRoute(int source, int dest, bool alsoMain);
    // First of the two interface channels the main mix goes to (0 = outputs 1-2).
    void setMainOutput(int firstChannel);
    // Per-channel insert compressor (before the fader, so it also shapes
    // separately routed outputs). See Compressor.h.
    void setChannelComp(int channel, bool on, float thresholdDb, float ratio, float attackMs, float releaseMs,
                        float makeupDb);
    // Largest gain reduction (dB) of a channel's compressor since the last call.
    float takeChannelGainReduction(int channel);
    // Highest post-fader peak of a channel since the last call (linear).
    float takePeak(int channel);
    // Number of interface channels the current routing needs (at least 2).
    int channelsNeeded() const;

    // --- Audio thread. ---
    // padL/padR: kNumChannels channel pointers of n <= kMaxBlock frames.
    // Writes (overwrites) the main-mix group sums to groupL/groupR
    // (DrumFx::kNumGroups pointers each) and ADDS separately routed channels
    // to the interleaved buffer out (`channels` wide, n frames).
    void mixPads(const float* const* padL, const float* const* padR, int n,
                 float* const* groupL, float* const* groupR, float* out, int channels, int sampleRate = 48000);
    // Adds a stereo signal to the main outputs of out.
    void addMain(const float* l, const float* r, int n, float* out, int channels) const;
    // Routes a source given as interleaved stereo (n frames) into out (adds).
    void routeSource(int source, const float* stereo, int n, float* out, int channels) const;
    // The interface channel the main mix starts on for a buffer this wide.
    int mainChannel(int channels) const;

private:
    struct Route {
        std::atomic<int> dest { kMain };
        std::atomic<bool> alsoMain { false };
    };
    // Where a route lands in a buffer `channels` wide: first channel, mono or
    // stereo, and whether the main mix gets it too. Falls back to the main
    // outputs when the destination doesn't exist.
    struct Resolved {
        int first = -1; // -1: no separate output
        bool mono = false;
        bool main = true;
    };
    Resolved resolve(const Route& r, int channels) const;
    static void addTo(const float* l, const float* r, int lStride, int n, float* out, int channels, int first,
                      bool mono);

    std::array<std::atomic<float>, kNumChannels> gain_ {};
    std::array<std::atomic<float>, kNumChannels> pan_ {};
    std::array<std::atomic<bool>, kNumChannels> mute_ {};
    std::array<std::atomic<bool>, kNumChannels> solo_ {};
    std::array<Route, kNumChannels> route_;
    std::array<Route, kNumSources> sourceRoute_;
    std::atomic<int> mainFirst_ { 0 };
    std::array<std::atomic<float>, kNumChannels> peak_ {};

    // Audio-thread state: gains reached at the end of the last block.
    std::array<float, kNumChannels> nowL_ {}, nowR_ {};
    std::array<float, kMaxBlock> tmpL_ {}, tmpR_ {};
    std::array<Compressor, kNumChannels> comp_;
    std::array<float, kMaxBlock> compL_ {}, compR_ {};
};
