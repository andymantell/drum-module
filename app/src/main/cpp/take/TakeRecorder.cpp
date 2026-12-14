#include "TakeRecorder.h"

#include "WavFile.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>

namespace {
constexpr float kSilent = 1.0f / 65536.0f; // below one 16-bit step
const char* kStemFiles[TakeRecorder::kNumStems] = { "drums.wav", "click.wav", "track.wav" };
const int kStemBits[TakeRecorder::kNumStems] = { 24, 16, 16 };

void atomicMaxF(std::atomic<float>& a, float v)
{
    float cur = a.load(std::memory_order_relaxed);
    while (v > cur && !a.compare_exchange_weak(cur, v, std::memory_order_relaxed)) { }
}
} // namespace

TakeRecorder::TakeRecorder()
    : ring_(size_t(kRingFrames) * 2 * kNumStems, 0.0f)
    , events_(kEventCapacity)
{
    for (auto& p : peak_)
        p.store(0.0f, std::memory_order_relaxed);
}

TakeRecorder::~TakeRecorder()
{
    stop();
}

bool TakeRecorder::start(const std::string& dir, int maxSeconds, std::string& error)
{
    stop();
    // No writer is running, so this thread may act as the consumer: start
    // from an empty ring.
    read_.store(write_.load(std::memory_order_acquire), std::memory_order_release);
    evRead_.store(evWrite_.load(std::memory_order_acquire), std::memory_order_release);
    frames_.store(0, std::memory_order_relaxed);
    dropped_.store(0, std::memory_order_relaxed);
    eventCount_.store(0, std::memory_order_relaxed);
    endCode_.store(0, std::memory_order_relaxed);
    rate_.store(0, std::memory_order_relaxed);
    error_.clear();
    for (auto& p : peak_)
        p.store(0.0f, std::memory_order_relaxed);
    const int secs = maxSeconds > 0 ? maxSeconds : 3 * 3600;
    maxSeconds_.store(secs, std::memory_order_relaxed);

    // Check the folder is writable before saying we're recording.
    const std::string probe = dir + "/.probe";
    FILE* f = std::fopen(probe.c_str(), "wb");
    if (!f) {
        error = "Can't write to " + dir;
        return false;
    }
    std::fclose(f);
    std::remove(probe.c_str());

    const uint64_t gen = gen_.load(std::memory_order_relaxed) + 1;
    stopRequested_.store(false, std::memory_order_relaxed);
    writerDone_.store(false, std::memory_order_release);
    writer_ = std::thread(&TakeRecorder::writerLoop, this, dir, gen);
    gen_.store(gen, std::memory_order_release);
    want_.store(true, std::memory_order_release);
    return true;
}

void TakeRecorder::stop()
{
    want_.store(false, std::memory_order_release);
    stopRequested_.store(true, std::memory_order_release);
    if (writer_.joinable())
        writer_.join();
}

TakeRecorder::Status TakeRecorder::status()
{
    Status s;
    s.recording = recording();
    s.sampleRate = rate_.load(std::memory_order_relaxed);
    s.frames = frames_.load(std::memory_order_relaxed);
    s.dropped = dropped_.load(std::memory_order_relaxed);
    s.events = eventCount_.load(std::memory_order_relaxed);
    for (int i = 0; i < kNumStems; ++i)
        s.peak[i] = peak_[i].exchange(0.0f, std::memory_order_relaxed);
    switch (endCode_.load(std::memory_order_relaxed)) {
    case 1: s.endReason = "the audio output changed sample rate"; break;
    case 2: s.endReason = "it reached the length limit"; break;
    default: break;
    }
    if (writerDone_.load(std::memory_order_acquire))
        s.error = error_;
    return s;
}

// ---------------------------------------------------------------------------
// Audio thread
// ---------------------------------------------------------------------------

void TakeRecorder::beginBlock(int frames, int sampleRate)
{
    blockOk_ = false;
    const bool want = want_.load(std::memory_order_acquire);
    const uint64_t gen = gen_.load(std::memory_order_acquire);
    if (active_ && (!want || gen != myGen_)) {
        active_ = false;
        endedGen_.store(myGen_, std::memory_order_release);
    }
    if (want && !active_ && gen != myGen_) {
        myGen_ = gen;
        active_ = true;
        frame_ = 0;
        rate_.store(sampleRate, std::memory_order_relaxed);
        startedGen_.store(gen, std::memory_order_release);
    }
    if (!active_)
        return;
    if (sampleRate != rate_.load(std::memory_order_relaxed)) {
        // Output switched (e.g. phone speaker <-> USB at another rate): the
        // stems can't change rate mid-file, so the take ends here.
        endCode_.store(1, std::memory_order_relaxed);
        active_ = false;
        endedGen_.store(myGen_, std::memory_order_release);
        return;
    }
    if (frame_ >= int64_t(maxSeconds_.load(std::memory_order_relaxed)) * sampleRate) {
        endCode_.store(2, std::memory_order_relaxed);
        active_ = false;
        endedGen_.store(myGen_, std::memory_order_release);
        return;
    }
    const uint64_t w = write_.load(std::memory_order_relaxed);
    const uint64_t r = read_.load(std::memory_order_acquire);
    if (frames <= 0 || uint64_t(frames) > kRingFrames - (w - r)) {
        dropped_.fetch_add(std::max(0, frames), std::memory_order_relaxed);
        return;
    }
    blockFrames_ = frames;
    blockOk_ = true;
}

void TakeRecorder::midi(uint8_t status, uint8_t d1, uint8_t d2)
{
    if (!active_)
        return;
    const uint64_t w = evWrite_.load(std::memory_order_relaxed);
    if (w - evRead_.load(std::memory_order_acquire) >= kEventCapacity)
        return;
    events_[size_t(w & (kEventCapacity - 1))] = Event { frame_, status, d1, d2 };
    evWrite_.store(w + 1, std::memory_order_release);
    eventCount_.fetch_add(1, std::memory_order_relaxed);
}

void TakeRecorder::tap(int stem, const float* out, int frames, int channels)
{
    if (!blockOk_ || frames != blockFrames_ || stem < 0 || stem >= kNumStems)
        return;
    const uint64_t w = write_.load(std::memory_order_relaxed);
    float peak = 0.0f;
    for (int i = 0; i < frames; ++i) {
        float* d = &ring_[size_t((w + uint64_t(i)) & (kRingFrames - 1)) * (2 * kNumStems)];
        const float* s = out + size_t(i) * size_t(channels);
        float L = s[0];
        float R = channels > 1 ? s[1] : s[0];
        for (int k = 0; k < stem; ++k) {
            L -= d[2 * k];
            R -= d[2 * k + 1];
        }
        d[2 * stem] = L;
        d[2 * stem + 1] = R;
        peak = std::max(peak, std::max(std::fabs(L), std::fabs(R)));
    }
    atomicMaxF(peak_[stem], peak);
    if (stem == kNumStems - 1) {
        write_.store(w + uint64_t(frames), std::memory_order_release);
        frame_ += frames;
        frames_.store(frame_, std::memory_order_relaxed);
        blockOk_ = false;
    }
}

// ---------------------------------------------------------------------------
// Writer thread
// ---------------------------------------------------------------------------

void TakeRecorder::writerLoop(std::string dir, uint64_t gen)
{
    using clock = std::chrono::steady_clock;

    // Wait for the audio thread's first block.
    clock::time_point stopAt {};
    while (startedGen_.load(std::memory_order_acquire) != gen) {
        if (stopRequested_.load(std::memory_order_acquire)) {
            if (stopAt == clock::time_point {})
                stopAt = clock::now();
            else if (clock::now() - stopAt > std::chrono::milliseconds(300)) {
                error_ = "No audio was playing, so nothing was recorded. Start the audio output first.";
                writerDone_.store(true, std::memory_order_release);
                return;
            }
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    const int rate = rate_.load(std::memory_order_relaxed);

    WavWriter wav[kNumStems];
    for (int i = 0; i < kNumStems; ++i) {
        if (!wav[i].open(dir + "/" + kStemFiles[i], rate, 2, kStemBits[i])) {
            error_ = std::string("Couldn't create ") + kStemFiles[i];
            want_.store(false, std::memory_order_release);
            writerDone_.store(true, std::memory_order_release);
            return;
        }
    }
    FILE* ev = std::fopen((dir + "/events.bin").c_str(), "wb");

    constexpr int kChunk = 4096;
    std::vector<float> stem[kNumStems];
    for (auto& s : stem)
        s.resize(size_t(kChunk) * 2);
    float maxPeak[kNumStems] = {};
    bool writeFailed = false;
    auto lastHeader = clock::now();
    stopAt = {};

    auto drain = [&]() {
        bool any = false;
        for (;;) {
            const uint64_t r = read_.load(std::memory_order_relaxed);
            const uint64_t w = write_.load(std::memory_order_acquire);
            const int n = int(std::min<uint64_t>(w - r, kChunk));
            if (n <= 0)
                break;
            any = true;
            for (int i = 0; i < n; ++i) {
                const float* d = &ring_[size_t((r + uint64_t(i)) & (kRingFrames - 1)) * (2 * kNumStems)];
                for (int k = 0; k < kNumStems; ++k) {
                    stem[k][size_t(2 * i)] = d[2 * k];
                    stem[k][size_t(2 * i + 1)] = d[2 * k + 1];
                }
            }
            read_.store(r + uint64_t(n), std::memory_order_release);
            for (int k = 0; k < kNumStems; ++k) {
                float p = maxPeak[k];
                for (int i = 0; i < 2 * n; ++i)
                    p = std::max(p, std::fabs(stem[k][size_t(i)]));
                maxPeak[k] = p;
                if (!wav[k].write(stem[k].data(), n))
                    writeFailed = true;
            }
        }
        for (;;) {
            const uint64_t r = evRead_.load(std::memory_order_relaxed);
            const uint64_t w = evWrite_.load(std::memory_order_acquire);
            if (r == w)
                break;
            any = true;
            const Event e = events_[size_t(r & (kEventCapacity - 1))];
            evRead_.store(r + 1, std::memory_order_release);
            if (ev) {
                uint8_t b[kEventBytes] = {};
                for (int i = 0; i < 8; ++i)
                    b[i] = uint8_t(uint64_t(e.frame) >> (8 * i));
                b[8] = e.status;
                b[9] = e.d1;
                b[10] = e.d2;
                std::fwrite(b, 1, sizeof(b), ev);
            }
        }
        return any;
    };

    for (;;) {
        const bool ended = endedGen_.load(std::memory_order_acquire) == gen;
        drain();
        if (ended) {
            drain();
            break;
        }
        if (stopRequested_.load(std::memory_order_acquire)) {
            // The audio thread acknowledges within one block; if it doesn't
            // (output stopped), finish with what we have.
            if (stopAt == clock::time_point {})
                stopAt = clock::now();
            else if (clock::now() - stopAt > std::chrono::milliseconds(500)) {
                drain();
                break;
            }
        }
        if (clock::now() - lastHeader > std::chrono::seconds(1)) {
            for (auto& w : wav)
                w.updateHeader();
            if (ev)
                std::fflush(ev);
            lastHeader = clock::now();
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(15));
    }

    for (auto& w : wav)
        w.close();
    if (ev)
        std::fclose(ev);
    // Stems that never sounded (no click, no play-along) aren't kept.
    for (int k = 1; k < kNumStems; ++k)
        if (maxPeak[k] < kSilent)
            std::remove((dir + "/" + kStemFiles[k]).c_str());
    if (writeFailed)
        error_ = "Writing the take failed part-way (storage full?). What was written is kept.";
    want_.store(false, std::memory_order_release);
    writerDone_.store(true, std::memory_order_release);
}
