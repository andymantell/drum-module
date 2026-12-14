#pragma once

// Sample-accurate metronome, mixed into the output after the drums.
//
// All setters are called from the UI thread and only write atomics; the
// audio thread (Oboe callback or the direct USB driver thread) reads them in
// render(). Beats are placed at their exact frame inside each buffer, so the
// timing does not depend on the buffer size or on how regularly the audio
// thread wakes up. No allocation, locks or system calls in render().
//
// Self-contained on purpose (no sfizz, Oboe or Android headers) so it can be
// unit tested on the build machine: see app/src/test/cpp/metronome_test.cpp.

#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>

class Metronome {
public:
    enum Sound { Woodblock = 0, Beep = 1, Cowbell = 2, kNumSounds };

    static constexpr float kMinBpm = 20.0f;
    static constexpr float kMaxBpm = 300.0f;
    static constexpr int kMaxBeatsPerBar = 16;

    Metronome() = default;

    // --- Settings (any thread except the audio thread; take effect at the
    //     next buffer). ---

    // Clicks per minute. Each click is one beat of the time signature, so in
    // 6/8 the tempo counts eighth notes.
    void setBpm(float bpm);
    float bpm() const { return bpm_.load(std::memory_order_relaxed); }
    // beatsPerBar 1..16. accentMask: bit i set = beat i (0-based) gets a
    // secondary accent, e.g. 6/8 = bit 3, 7/8 as 2+2+3 = bits 2 and 4. Beat 0
    // always gets the main accent (higher pitch).
    void setTimeSignature(int beatsPerBar, uint32_t accentMask);
    void setSound(int sound);
    // 0..1, applied with a square-law curve so the slider feels even.
    void setLevel(float level);

    // --- Transport. ---

    // Starts from beat 1 at the start of the next buffer. Restarts if running.
    void start();
    void stop();
    // Plays `bars` bars from beat 1 (a count-in). When they are done, the
    // count-in counter (State::countInsDone) goes up at the exact frame where
    // the next bar would start; the click then stops, or keeps going if
    // keepRunning.
    void countIn(int bars, bool keepRunning);

    // Tap tempo. Call on each tap with a monotonic time in nanoseconds.
    // Taps more than 2 s apart start a new measurement. From the second tap
    // on, sets the tempo to the average of the last few intervals (rounded
    // to a whole BPM) and returns it; returns 0 for a first tap.
    float tap(int64_t nowNs);

    struct State {
        bool running;
        int beat;            // 0-based beat in the bar last clicked, -1 if none yet
        int64_t beats;       // total clicks since the app started
        int countInLeft;     // count-in clicks still to play, 0 if none
        int64_t countInsDone;
        float bpm;
    };
    State state() const;

    // --- Audio thread. ---

    // Adds the click into interleaved float audio. Call once per buffer from
    // the audio callback, after the drums have been rendered.
    void render(float* out, int numFrames, int channels, int sampleRate);
    // Audio thread, after render: the frame in the last buffer where a
    // count-in ended (where the next bar starts), or -1. Lets the file
    // player start the song on that exact frame.
    int countInEndOffset() const { return countInEndOffset_; }

private:
    enum Cmd : uint32_t { CmdNone = 0, CmdStart = 1, CmdStop = 2, CmdCountIn = 3 };
    void post(Cmd cmd, int bars, bool keepRunning);
    void applyCommand();
    void trigger(int offset, int accent);

    struct Voice {
        bool active = false;
        int delay = 0;        // frames into this buffer before it starts
        int age = 0;          // frames played
        int length = 0;       // frames until silent
        int attack = 1;
        int hold = 0;
        float gain = 0.0f;
        float noise = 0.0f;   // initial noise burst amplitude
        float noiseDecay = 0.0f;
        int numPartials = 0;
        // Partials as recursive sine oscillators: y[n] = c*y[n-1] - y[n-2].
        std::array<float, 4> y1 {}, y2 {}, coef {}, amp {}, decay {};
    };

    // Settings written by the UI thread.
    std::atomic<float> bpm_ { 100.0f };
    std::atomic<int> beatsPerBar_ { 4 };
    std::atomic<uint32_t> accentMask_ { 0 };
    std::atomic<int> sound_ { Woodblock };
    std::atomic<float> gain_ { 0.49f };
    // Latest transport command: seq << 16 | keepRunning << 15 | bars << 4 | cmd.
    std::atomic<uint64_t> command_ { 0 };

    // State published by the audio thread.
    std::atomic<bool> running_ { false };
    std::atomic<int> beat_ { -1 };
    std::atomic<int64_t> beats_ { 0 };
    std::atomic<int> countInLeftOut_ { 0 };
    std::atomic<int64_t> countInsDone_ { 0 };

    // Audio thread only.
    uint64_t seenSeq_ = 0;
    bool running = false;
    double framesToBeat_ = 0.0; // from the start of the current buffer
    double framesPerBeat_ = 0.0;
    int nextBeat_ = 0;
    int countInLeft_ = 0;       // clicks left; -1 = count-in done, waiting for the bar end
    bool countInKeep_ = false;
    int countInEndOffset_ = -1;
    int sampleRate_ = 0;
    uint32_t noiseState_ = 0x12345678u;
    std::array<Voice, 4> voices_ {};

    // Tap tempo (UI thread).
    std::mutex tapMutex_;
    std::array<int64_t, 6> taps_ {};
    int tapCount_ = 0;

    std::atomic<uint32_t> seqCounter_ { 0 };
};
