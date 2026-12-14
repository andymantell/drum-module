#pragma once

// Drum loops (Loops tab): plays a note sequence through the loaded kit,
// sample-accurately, at the metronome's tempo.
//
// The UI builds a whole sequence (one groove looping, or a song form with
// sections, fills and crashes) as a sorted list of events in beats, using the
// app's internal pad notes (General MIDI drum notes, what every MIDI preset
// produces). A 128-entry table turns those into the loaded kit's own notes,
// so per-kit note maps apply and a kit change is heard straight away. The
// engine hands each note to sfizz with its exact frame offset, so loops go
// through the kit mixer, drum FX and master volume like a pad hit.
//
// Threads: setters and state() run on the UI thread and only touch atomics
// (plus new/delete of sequences, which the audio thread never frees: it hands
// retired sequences back through atomic slots). beginBuffer() and render()
// run on the audio thread: no locks, allocation or system calls.
//
// Self-contained (no sfizz/Oboe/Android headers) so it can be unit tested on
// the build machine: app/src/test/cpp/loop_player_test.cpp.

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <memory>
#include <vector>

class LoopPlayer {
public:
    struct Event {
        double beat;   // from the start of the sequence
        uint8_t note;  // app (GM) pad note
        uint8_t velocity;
    };

    struct Sequence {
        std::vector<Event> events; // sorted by beat
        double lengthBeats = 4.0;  // > 0
        int beatsPerBar = 4;       // beats per bar (one beat = one metronome click)
        bool repeat = true;        // false: plays once, then stops at lengthBeats
        int id = 0;                // echoed in State so the UI knows what is playing
    };

    // How a new sequence takes over while playing (when stopped it replaces
    // the current one straight away).
    enum Switch { NextBarFromStart = 0, NextBarKeepPlace = 1, Now = 2 };

    static constexpr int kHitLogSize = 64;

    LoopPlayer()
    {
        for (int n = 0; n < 128; ++n)
            noteMap_[size_t(n)].store(uint8_t(n), std::memory_order_relaxed);
    }
    ~LoopPlayer()
    {
        delete pending_.exchange(nullptr);
        reclaim();
        delete current_;
        delete next_;
    }
    LoopPlayer(const LoopPlayer&) = delete;
    LoopPlayer& operator=(const LoopPlayer&) = delete;

    // --- UI thread ---

    void setSequence(std::unique_ptr<Sequence> seq, Switch how)
    {
        reclaim();
        if (!seq || !(seq->lengthBeats > 0.0))
            return;
        std::sort(seq->events.begin(), seq->events.end(),
                  [](const Event& a, const Event& b) { return a.beat < b.beat; });
        seq->beatsPerBar = std::max(1, seq->beatsPerBar);
        pendingHow_.store(int(how), std::memory_order_relaxed);
        delete pending_.exchange(seq.release(), std::memory_order_acq_rel);
    }

    void start() { post(CmdStart); }
    void stop() { post(CmdStop); }

    // App note -> kit note; 255 = don't play that note with this kit.
    void setNoteMap(const uint8_t map[128])
    {
        for (int n = 0; n < 128; ++n)
            noteMap_[size_t(n)].store(map[n], std::memory_order_relaxed);
    }
    // Scales every velocity (0.3..1.5), for a softer or harder backing.
    void setDynamics(float scale)
    {
        if (std::isfinite(scale))
            dynamics_.store(std::clamp(scale, 0.3f, 1.5f), std::memory_order_relaxed);
    }
    // true: the click starts and stops with the loop. Either way, a click
    // that is already running restarts with the loop so they line up.
    void setClickAlong(bool on) { clickAlong_.store(on, std::memory_order_relaxed); }
    bool clickAlong() const { return clickAlong_.load(std::memory_order_relaxed); }

    struct State {
        bool running;
        double beat;  // position in the playing sequence, in beats
        int seqId;    // id of the playing sequence (-1 none)
        int64_t endedCount; // goes up each time a non-repeating sequence finishes
    };
    State state() const
    {
        return { running_.load(std::memory_order_relaxed), beatOut_.load(std::memory_order_relaxed),
                 seqIdOut_.load(std::memory_order_relaxed), endedOut_.load(std::memory_order_relaxed) };
    }

    // App notes played since `since` (at most the last kHitLogSize), oldest
    // first. Returns the total count, to pass as `since` next time. For the
    // Play screen's pad flashes.
    int64_t hitsSince(int64_t since, std::vector<uint8_t>& out) const
    {
        const int64_t total = hitCount_.load(std::memory_order_acquire);
        int64_t from = std::max(since, total - kHitLogSize);
        if (from < 0)
            from = 0;
        for (int64_t i = from; i < total; ++i)
            out.push_back(hitLog_[size_t(i % kHitLogSize)].load(std::memory_order_relaxed));
        return total;
    }

    // --- Audio thread ---

    struct BufferInfo {
        bool started;     // the loop (re)started at frame 0 of this buffer
        bool stopped;     // the loop stopped at the start of this buffer
        bool startClick;  // start (or restart) the click now, in step with the loop
        bool stopClick;   // the loop started the click and has now stopped
    };

    // Call once per buffer before render(): applies start/stop and picks up
    // a new sequence. clickRunning = whether the metronome is running now.
    BufferInfo beginBuffer(bool clickRunning)
    {
        BufferInfo info { false, false, false, false };
        if (Sequence* s = pending_.exchange(nullptr, std::memory_order_acq_rel)) {
            const Switch how = Switch(pendingHow_.load(std::memory_order_relaxed));
            if (!running || !current_ || how == Now) {
                const double oldBeat = beat_;
                retire(current_);
                current_ = s;
                retire(next_);
                next_ = nullptr;
                beat_ = (running && how != NextBarFromStart) ? wrapKeep(oldBeat, *s) : 0.0;
                if (!running)
                    beat_ = 0.0;
                cursor_ = lowerBound(*current_, beat_);
            } else {
                retire(next_);
                next_ = s;
                nextHow_ = how;
            }
        }

        const uint32_t c = command_.load(std::memory_order_acquire);
        if ((c >> 4) != seenSeq_) {
            seenSeq_ = c >> 4;
            if ((c & 0xF) == CmdStart) {
                if (next_) { // a sequence waiting for a bar line: start with it
                    retire(current_);
                    current_ = next_;
                    next_ = nullptr;
                }
                running = current_ != nullptr;
                beat_ = 0.0;
                cursor_ = 0;
                if (running) {
                    info.started = true;
                    if (clickAlong_.load(std::memory_order_relaxed) || clickRunning) {
                        info.startClick = true;
                        startedClick_ = clickAlong_.load(std::memory_order_relaxed) || startedClick_;
                    }
                }
            } else if ((c & 0xF) == CmdStop && running) {
                running = false;
                info.stopped = true;
            }
        }
        if (endedLast_) { // the sequence ran out in the last buffer
            endedLast_ = false;
            info.stopped = true;
        }
        if (info.stopped && !info.started) {
            info.stopClick = startedClick_;
            startedClick_ = false;
        }
        publish();
        return info;
    }

    // Plays `frames` frames from where the last call left off. emit(offset,
    // kitNote, velocity) gets each note with its frame offset in [0, frames).
    template <typename Emit>
    void render(int frames, int sampleRate, float bpm, Emit&& emit)
    {
        if (!running || !current_ || frames <= 0 || sampleRate <= 0 || !(bpm > 0.0f)) {
            publish();
            return;
        }
        const double bpf = double(bpm) / 60.0 / double(sampleRate); // beats per frame
        const float dyn = dynamics_.load(std::memory_order_relaxed);
        double done = 0.0; // frames used so far, fractional
        for (int guard = 0; guard < 1024 && running && done < double(frames); ++guard) {
            const Sequence& s = *current_;
            const double end = beat_ + (double(frames) - done) * bpf;
            double limit = std::min(end, s.lengthBeats);
            double barLine = -1.0;
            if (next_) {
                const double bpb = double(s.beatsPerBar);
                barLine = std::ceil(beat_ / bpb - 1e-9) * bpb;
                if (barLine < limit)
                    limit = barLine;
            }
            // A note exactly on `limit` belongs to the next stretch (rounding in
            // beat_ must not pull it one frame early into this buffer).
            while (cursor_ < s.events.size() && s.events[cursor_].beat < limit - 1e-9) {
                const Event& e = s.events[cursor_++];
                if (e.beat < beat_ - 1e-6)
                    continue; // stale (only after a jump)
                // Small epsilon: beat_ accumulates rounding, and a note due on frame k
                // must not come out as k - 1 (the metronome counts exact frames).
                const int offset = std::clamp(int(std::floor(done + (e.beat - beat_) / bpf + 1e-4)), 0, frames - 1);
                const uint8_t kitNote = noteMap_[e.note & 0x7F].load(std::memory_order_relaxed);
                if (kitNote < 128) {
                    const int v = std::clamp(int(std::lround(float(e.velocity) * dyn)), 1, 127);
                    emit(offset, int(kitNote), v);
                    const int64_t h = hitCount_.load(std::memory_order_relaxed);
                    hitLog_[size_t(h % kHitLogSize)].store(e.note, std::memory_order_relaxed);
                    hitCount_.store(h + 1, std::memory_order_release);
                }
            }
            done += (limit - beat_) / bpf;
            beat_ = limit;
            if (limit >= end - 1e-12)
                break; // buffer used up
            if (next_ && barLine >= 0.0 && limit >= barLine - 1e-12) {
                // Bar line: the waiting sequence takes over.
                const int64_t bar = int64_t(std::llround(barLine / double(s.beatsPerBar)));
                Sequence* n = next_;
                next_ = nullptr;
                const bool keep = nextHow_ == NextBarKeepPlace;
                retire(current_);
                current_ = n;
                beat_ = keep ? std::fmod(double(bar) * double(n->beatsPerBar), n->lengthBeats) : 0.0;
                if (beat_ >= n->lengthBeats)
                    beat_ = 0.0;
                cursor_ = lowerBound(*n, beat_);
                continue;
            }
            if (limit >= s.lengthBeats - 1e-12) {
                if (s.repeat) {
                    beat_ = 0.0;
                    cursor_ = 0;
                } else {
                    running = false;
                    endedLast_ = true;
                    endedOut_.fetch_add(1, std::memory_order_relaxed);
                }
            }
        }
        publish();
    }

private:
    enum Cmd : uint32_t { CmdNone = 0, CmdStart = 1, CmdStop = 2 };
    void post(Cmd c)
    {
        const uint32_t seq = seqCounter_.fetch_add(1, std::memory_order_relaxed) + 1;
        command_.store((seq << 4) | uint32_t(c), std::memory_order_release);
    }
    static size_t lowerBound(const Sequence& s, double beat)
    {
        auto it = std::lower_bound(s.events.begin(), s.events.end(), beat - 1e-9,
                                   [](const Event& e, double b) { return e.beat < b; });
        return size_t(it - s.events.begin());
    }
    static double wrapKeep(double beat, const Sequence& s)
    {
        const double b = std::fmod(std::max(0.0, beat), s.lengthBeats);
        return b < s.lengthBeats ? b : 0.0;
    }
    // Audio thread: hand a sequence back to the UI thread for deleting.
    void retire(Sequence* s)
    {
        if (!s)
            return;
        for (auto& slot : retired_) {
            Sequence* expected = nullptr;
            if (slot.compare_exchange_strong(expected, s, std::memory_order_acq_rel))
                return;
        }
        // All slots full (UI not keeping up): leak rather than free here.
    }
    // UI thread: free what the audio thread retired.
    void reclaim()
    {
        for (auto& slot : retired_)
            delete slot.exchange(nullptr, std::memory_order_acq_rel);
    }
    void publish()
    {
        running_.store(running, std::memory_order_relaxed);
        beatOut_.store(beat_, std::memory_order_relaxed);
        seqIdOut_.store(current_ ? current_->id : -1, std::memory_order_relaxed);
    }

    // UI -> audio
    std::atomic<Sequence*> pending_ { nullptr };
    std::atomic<int> pendingHow_ { 0 };
    std::atomic<uint32_t> command_ { 0 };
    std::atomic<uint32_t> seqCounter_ { 0 };
    std::array<std::atomic<uint8_t>, 128> noteMap_ {};
    std::atomic<float> dynamics_ { 1.0f };
    std::atomic<bool> clickAlong_ { false };
    // audio -> UI
    std::array<std::atomic<Sequence*>, 8> retired_ {};
    std::atomic<bool> running_ { false };
    std::atomic<double> beatOut_ { 0.0 };
    std::atomic<int> seqIdOut_ { -1 };
    std::atomic<int64_t> endedOut_ { 0 };
    std::array<std::atomic<uint8_t>, kHitLogSize> hitLog_ {};
    std::atomic<int64_t> hitCount_ { 0 };
    // audio thread only
    Sequence* current_ = nullptr;
    Sequence* next_ = nullptr;
    Switch nextHow_ = NextBarFromStart;
    bool running = false;
    bool endedLast_ = false;
    bool startedClick_ = false;
    double beat_ = 0.0;
    size_t cursor_ = 0;
    uint32_t seenSeq_ = 0;
};
