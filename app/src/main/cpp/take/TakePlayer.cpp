#include "TakePlayer.h"

#include <algorithm>
#include <chrono>
#include <cmath>

TakePlayer::TakePlayer()
    : ring_(size_t(kRingFrames) * 2 * kMaxStems, 0.0f)
{
    for (auto& g : gain_)
        g.store(1.0f, std::memory_order_relaxed);
}

TakePlayer::~TakePlayer()
{
    close();
}

bool TakePlayer::open(const std::vector<std::string>& stemPaths, std::string& error)
{
    close();
    std::lock_guard<std::mutex> lock(mutex_);
    int rate = 0;
    int64_t length = 0;
    numStems_ = std::min<int>(kMaxStems, int(stemPaths.size()));
    for (int i = 0; i < numStems_; ++i) {
        present_[i] = !stemPaths[size_t(i)].empty() && readers_[i].open(stemPaths[size_t(i)]);
        if (!present_[i])
            continue;
        if (rate == 0)
            rate = readers_[i].sampleRate();
        if (readers_[i].sampleRate() != rate) {
            readers_[i].close();
            present_[i] = false;
            continue;
        }
        length = std::max(length, readers_[i].frames());
    }
    if (rate == 0) {
        error = "No playable audio in this take";
        return false;
    }
    rate_.store(rate, std::memory_order_relaxed);
    length_.store(length, std::memory_order_relaxed);
    flushLocked(0);
    playing_.store(false, std::memory_order_relaxed);
    eof_.store(false, std::memory_order_relaxed);
    loaded_.store(true, std::memory_order_release);
    readerStop_.store(false, std::memory_order_relaxed);
    seekTo_.store(-1, std::memory_order_relaxed);
    reader_ = std::thread(&TakePlayer::readerLoop, this);
    return true;
}

void TakePlayer::stopReader()
{
    readerStop_.store(true, std::memory_order_release);
    if (reader_.joinable())
        reader_.join();
}

void TakePlayer::close()
{
    playing_.store(false, std::memory_order_relaxed);
    stopReader();
    std::lock_guard<std::mutex> lock(mutex_);
    loaded_.store(false, std::memory_order_release);
    for (auto& r : readers_)
        r.close();
    for (bool& p : present_)
        p = false;
    numStems_ = 0;
    position_.store(0, std::memory_order_relaxed);
    length_.store(0, std::memory_order_relaxed);
}

void TakePlayer::play()
{
    if (!loaded_.load(std::memory_order_acquire))
        return;
    if (position_.load(std::memory_order_relaxed) >= length_.load(std::memory_order_relaxed))
        seek(0);
    playing_.store(true, std::memory_order_release);
}

void TakePlayer::pause()
{
    playing_.store(false, std::memory_order_release);
}

void TakePlayer::seek(int64_t frame)
{
    seekTo_.store(std::max<int64_t>(0, frame), std::memory_order_release);
    position_.store(std::max<int64_t>(0, std::min(frame, length_.load(std::memory_order_relaxed))),
                    std::memory_order_relaxed);
}

void TakePlayer::setGain(int stem, float gain)
{
    if (stem >= 0 && stem < kMaxStems)
        gain_[stem].store(std::max(0.0f, std::min(gain, 2.0f)), std::memory_order_relaxed);
}

TakePlayer::Status TakePlayer::status()
{
    Status s;
    s.loaded = loaded_.load(std::memory_order_acquire);
    s.playing = playing_.load(std::memory_order_acquire);
    s.sampleRate = rate_.load(std::memory_order_relaxed);
    s.position = position_.load(std::memory_order_relaxed);
    s.length = length_.load(std::memory_order_relaxed);
    s.peak = peak_.exchange(0.0f, std::memory_order_relaxed);
    return s;
}

// Mutex held. Empties the ring and positions every reader at `frame`.
void TakePlayer::flushLocked(int64_t frame)
{
    const uint64_t w = write_.load(std::memory_order_relaxed);
    read_.store(w, std::memory_order_relaxed);
    readAtFlush_ = w;
    readFrameAtZero_ = frame;
    frac_ = 0.0;
    for (int i = 0; i < numStems_; ++i)
        if (present_[i])
            readers_[i].seek(frame);
    eof_.store(frame >= length_.load(std::memory_order_relaxed), std::memory_order_relaxed);
}

void TakePlayer::readerLoop()
{
    constexpr int kChunk = 2048;
    std::vector<float> buf(size_t(kChunk) * 2), tmp;
    while (!readerStop_.load(std::memory_order_acquire)) {
        const int64_t seekTo = seekTo_.exchange(-1, std::memory_order_acq_rel);
        if (seekTo >= 0) {
            std::lock_guard<std::mutex> lock(mutex_);
            flushLocked(std::min(seekTo, length_.load(std::memory_order_relaxed)));
        }
        const uint64_t w = write_.load(std::memory_order_relaxed);
        const uint64_t r = read_.load(std::memory_order_acquire);
        const uint64_t space = kRingFrames - 1 - (w - r);
        if (space < uint64_t(kChunk) || eof_.load(std::memory_order_relaxed)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
            continue;
        }
        // Read one chunk from every stem (stems shorter than the take pad
        // with silence). Only this thread touches the readers while it runs,
        // so the reads happen without the mutex; a seek that arrives
        // meanwhile flushes this chunk on the next pass.
        const int64_t takeFrame = readFrameAtZero_ + int64_t(w - readAtFlush_);
        const int n = int(std::min<int64_t>(kChunk, length_.load(std::memory_order_relaxed) - takeFrame));
        if (n <= 0) {
            eof_.store(true, std::memory_order_relaxed);
            continue;
        }
        for (int s = 0; s < kMaxStems; ++s) {
            int got = 0;
            if (s < numStems_ && present_[s]) {
                const int ch = readers_[s].channels();
                if (ch == 2) {
                    got = readers_[s].read(buf.data(), n);
                } else {
                    tmp.resize(size_t(n) * size_t(ch));
                    got = readers_[s].read(tmp.data(), n);
                    for (int i = 0; i < got; ++i) {
                        buf[size_t(2 * i)] = tmp[size_t(i * ch)];
                        buf[size_t(2 * i + 1)] = tmp[size_t(i * ch + (ch > 1 ? 1 : 0))];
                    }
                }
            }
            for (int i = 0; i < n; ++i) {
                float* d = &ring_[size_t((w + uint64_t(i)) & (kRingFrames - 1)) * (2 * kMaxStems)];
                d[2 * s] = i < got ? buf[size_t(2 * i)] : 0.0f;
                d[2 * s + 1] = i < got ? buf[size_t(2 * i + 1)] : 0.0f;
            }
        }
        write_.store(w + uint64_t(n), std::memory_order_release);
    }
}

void TakePlayer::mixInto(float* out, int frames, int channels, int outRate)
{
    if (!loaded_.load(std::memory_order_acquire) || !playing_.load(std::memory_order_acquire) || frames <= 0
        || outRate <= 0)
        return;
    std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
    if (!lock.owns_lock() || !loaded_.load(std::memory_order_acquire))
        return;

    const int inRate = rate_.load(std::memory_order_relaxed);
    const double step = double(inRate) / double(outRate);
    const int64_t length = length_.load(std::memory_order_relaxed);
    uint64_t r = read_.load(std::memory_order_relaxed);
    const uint64_t w = write_.load(std::memory_order_acquire);

    float g0[kMaxStems], dg[kMaxStems];
    for (int s = 0; s < kMaxStems; ++s) {
        const float target = gain_[s].load(std::memory_order_relaxed);
        g0[s] = gainNow_[s];
        dg[s] = (target - g0[s]) / float(frames);
        gainNow_[s] = target;
    }

    float peak = 0.0f;
    int i = 0;
    for (; i < frames; ++i) {
        // Linear interpolation needs frames r and r + 1 (r + 1 may be past
        // the end of the take: treat as silence).
        if (r >= w)
            break;
        const float* a = &ring_[size_t(r & (kRingFrames - 1)) * (2 * kMaxStems)];
        const bool haveB = r + 1 < w;
        const float* b = haveB ? &ring_[size_t((r + 1) & (kRingFrames - 1)) * (2 * kMaxStems)] : a;
        const float f = haveB ? float(frac_) : 0.0f;
        float L = 0.0f, R = 0.0f;
        for (int s = 0; s < kMaxStems; ++s) {
            const float g = g0[s] + dg[s] * float(i);
            L += (a[2 * s] + (b[2 * s] - a[2 * s]) * f) * g;
            R += (a[2 * s + 1] + (b[2 * s + 1] - a[2 * s + 1]) * f) * g;
        }
        float* dst = out + size_t(i) * size_t(channels);
        dst[0] += L;
        if (channels > 1)
            dst[1] += R;
        peak = std::max(peak, std::max(std::fabs(L), std::fabs(R)));
        frac_ += step;
        const double whole = std::floor(frac_);
        r += uint64_t(whole);
        frac_ -= whole;
    }
    r = std::min(r, w);
    read_.store(r, std::memory_order_release);
    const int64_t pos = readFrameAtZero_ + int64_t(r - readAtFlush_);
    if (seekTo_.load(std::memory_order_relaxed) < 0)
        position_.store(std::min(pos, length), std::memory_order_relaxed);
    if (peak > peak_.load(std::memory_order_relaxed))
        peak_.store(peak, std::memory_order_relaxed);
    // Finished: everything up to the end has been played.
    if (pos >= length && eof_.load(std::memory_order_relaxed) && seekTo_.load(std::memory_order_acquire) < 0) {
        playing_.store(false, std::memory_order_release);
        position_.store(length, std::memory_order_relaxed);
    }
}
