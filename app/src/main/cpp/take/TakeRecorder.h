#pragma once

// Records what the engine plays, as three time-aligned stems:
//   drums.wav  - the kit after the drum-bus FX (24-bit)
//   click.wav  - the metronome (16-bit)
//   track.wav  - the play-along audio (16-bit)
// plus events.bin: every note/CC the synth was given, with its frame, so a
// take can be exported as MIDI or re-rendered with another kit.
// Stems are recorded before the master volume, so the take doesn't depend on
// how loud you were monitoring. Stems that stayed silent are deleted.
//
// Real-time safety: the audio thread only copies into a lock-free ring
// (single producer / single consumer); a writer thread drains it to disk. If
// the disk falls behind by more than the ring (~2.7 s at 48 kHz) whole blocks
// are dropped and counted, never waited for.
//
// The engine calls, per audio block:
//   beginBlock(frames, rate)        first thing in the block
//   midi(status, d1, d2)            for each event given to the synth
//   tap(kDrums, out, ...)           after the drums are rendered
//   tap(kClick, out, ...)           after the metronome is mixed in
//   tap(kTrack, out, ...)           after the play-along is mixed in
// Each tap sees the cumulative output; the recorder keeps the differences.
// Only the first two channels are recorded.

#include <atomic>
#include <cstdint>
#include <string>
#include <thread>
#include <vector>

class TakeRecorder {
public:
    enum Stem { kDrums = 0, kClick, kTrack, kNumStems };
    static constexpr uint32_t kRingFrames = 1u << 17;
    static constexpr uint32_t kEventCapacity = 1u << 12;
    // events.bin record: int64 frame (little-endian), status, data1, data2, 0.
    static constexpr int kEventBytes = 12;

    TakeRecorder();
    ~TakeRecorder();

    // ---- UI thread ----
    // Starts recording into `dir` (created by the caller). The first audio
    // block after this is frame 0. maxSeconds caps the length (0 = 3 h).
    bool start(const std::string& dir, int maxSeconds, std::string& error);
    // Stops and finishes the files. Blocks until the writer is done
    // (normally a few tens of ms). Safe to call when not recording.
    void stop();
    bool recording() const { return writer_.joinable() && !writerDone_.load(std::memory_order_acquire); }

    struct Status {
        bool recording;
        int sampleRate;     // 0 until the first block
        int64_t frames;     // recorded so far
        int64_t dropped;    // frames lost because the disk was too slow
        float peak[kNumStems]; // since the last call
        int64_t events;
        std::string endReason; // why it stopped by itself ("" if it didn't)
        std::string error;
    };
    Status status();

    // ---- audio thread ----
    void beginBlock(int frames, int sampleRate);
    void midi(uint8_t status, uint8_t d1, uint8_t d2);
    void tap(int stem, const float* out, int frames, int channels);

private:
    void writerLoop(std::string dir, uint64_t gen);

    // Requested state (UI thread) and the audio thread's view of it.
    std::atomic<bool> want_ { false };
    std::atomic<uint64_t> gen_ { 0 };
    uint64_t myGen_ = 0;
    bool active_ = false;          // audio thread
    bool blockOk_ = false;         // audio thread: this block is being recorded
    int blockFrames_ = 0;
    int64_t frame_ = 0;            // audio thread: frames recorded in this take
    std::atomic<int> rate_ { 0 };
    std::atomic<uint64_t> startedGen_ { 0 }; // set by the audio thread on frame 0
    std::atomic<uint64_t> endedGen_ { 0 };   // set when it stops writing
    std::atomic<int> endCode_ { 0 };         // 1 rate changed, 2 length cap
    std::atomic<int> maxSeconds_ { 3 * 3600 };

    // Audio ring: kNumStems stereo pairs per frame.
    std::vector<float> ring_;
    std::atomic<uint64_t> write_ { 0 };
    std::atomic<uint64_t> read_ { 0 };
    struct Event {
        int64_t frame;
        uint8_t status, d1, d2;
    };
    std::vector<Event> events_;
    std::atomic<uint64_t> evWrite_ { 0 };
    std::atomic<uint64_t> evRead_ { 0 };

    std::atomic<int64_t> frames_ { 0 }, dropped_ { 0 }, eventCount_ { 0 };
    std::atomic<float> peak_[kNumStems];

    std::thread writer_;
    std::atomic<bool> writerDone_ { true };
    std::atomic<bool> stopRequested_ { false };
    std::string error_; // written by the writer before writerDone_
};
