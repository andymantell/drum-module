#pragma once

// Plays a recorded take (its stems) back through the engine's output, so it
// is heard on whatever the drums use (direct USB or Android audio).
//
// A reader thread streams the stem WAVs into a lock-free ring; the audio
// thread mixes them at their own gains (so muting the click or the track is
// instant) and resamples if the output runs at another rate than the take
// was recorded at (linear interpolation). Seeking and loading take a mutex
// that the audio thread only ever try_locks: if it's busy, that block plays
// silence for the take, never waits.

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "WavFile.h"

class TakePlayer {
public:
    static constexpr int kMaxStems = 3;
    static constexpr uint32_t kRingFrames = 1u << 16;

    TakePlayer();
    ~TakePlayer();

    // ---- UI thread ----
    // Opens stems (missing files are skipped; at least one must open, all at
    // one sample rate). Stops whatever was playing. Paused at frame 0.
    bool open(const std::vector<std::string>& stemPaths, std::string& error);
    void close();
    void play();
    void pause();
    void seek(int64_t frame);
    // Per stem, 0..2 linear. Applied from the next audio block.
    void setGain(int stem, float gain);

    struct Status {
        bool loaded, playing;
        int sampleRate;
        int64_t position, length;
        float peak; // since the last call
    };
    Status status();

    // ---- audio thread ----
    void mixInto(float* out, int frames, int channels, int outRate);

private:
    void readerLoop();
    void stopReader();
    void flushLocked(int64_t frame);

    std::mutex mutex_; // guards readers_/ring reset; audio thread try_locks
    WavReader readers_[kMaxStems];
    bool present_[kMaxStems] = {};
    int numStems_ = 0;
    std::atomic<bool> loaded_ { false };
    std::atomic<bool> playing_ { false };
    std::atomic<int> rate_ { 0 };
    std::atomic<int64_t> length_ { 0 };
    std::atomic<int64_t> position_ { 0 };
    std::atomic<float> gain_[kMaxStems];
    float gainNow_[kMaxStems] = { 1.0f, 1.0f, 1.0f };
    std::atomic<float> peak_ { 0.0f };

    // Ring: kMaxStems stereo pairs per frame. ringBase_ = take frame of ring index 0's... see .cpp
    std::vector<float> ring_;
    std::atomic<uint64_t> write_ { 0 };
    std::atomic<uint64_t> read_ { 0 };
    int64_t readFrameAtZero_ = 0; // take frame at ring index read_ when last flushed (guarded by mutex_)
    uint64_t readAtFlush_ = 0;
    double frac_ = 0.0;           // audio thread
    std::atomic<bool> eof_ { false };

    std::thread reader_;
    std::atomic<bool> readerStop_ { false };
    std::atomic<int64_t> seekTo_ { -1 };
};
