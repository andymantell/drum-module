#include "FilePlayer.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace {

constexpr double kTwoPi = 6.283185307179586;
constexpr double kHopSeconds = 0.020;    // half the 40 ms window
constexpr double kSearchSeconds = 0.012; // +- how far a segment may shift
constexpr int kMaxHop = int(FilePlayer::kMaxOutputRate * kHopSeconds);
constexpr int kMaxRef = 8192;
constexpr float kScale = 1.0f / 32768.0f;

inline float at(const int16_t* pcm, int64_t frames, int64_t i, int c)
{
    return (i < 0 || i >= frames) ? 0.0f : float(pcm[2 * i + c]) * kScale;
}

inline float mono(const int16_t* pcm, int64_t frames, int64_t i)
{
    return (i < 0 || i >= frames) ? 0.0f : float(int(pcm[2 * i]) + int(pcm[2 * i + 1])) * kScale;
}

} // namespace

FilePlayer::FilePlayer()
    : window_(size_t(2 * kMaxHop), 0.0f)
    , seg_(size_t(4 * kMaxHop), 0.0f)
    , tail_(size_t(2 * kMaxHop), 0.0f)
    , outBuf_(size_t(2 * kMaxHop), 0.0f)
    , ref_(size_t(kMaxRef), 0.0f)
{
}

// ---------------------------------------------------------------------------
// Loading
// ---------------------------------------------------------------------------

void FilePlayer::setTrack(std::unique_ptr<Track> track)
{
    // Waveform first, off the lock.
    std::vector<float> wave;
    if (track && track->frames() > 0) {
        wave.assign(size_t(kWaveBuckets), 0.0f);
        const int64_t n = track->frames();
        const int16_t* pcm = track->pcm.data();
        for (int b = 0; b < kWaveBuckets; ++b) {
            const int64_t from = n * b / kWaveBuckets;
            const int64_t to = std::max(from + 1, n * (b + 1) / kWaveBuckets);
            int peak = 0;
            for (int64_t i = from; i < to && i < n; ++i)
                peak = std::max(peak, std::max(std::abs(int(pcm[2 * i])), std::abs(int(pcm[2 * i + 1]))));
            wave[size_t(b)] = std::min(1.0f, float(peak) * kScale);
        }
    }
    {
        std::lock_guard<std::mutex> g(waveMutex_);
        wave_.swap(wave);
    }

    {
        // The audio thread only try_locks, so while we hold this it is not
        // inside render and its state can be reset from here.
        std::lock_guard<std::mutex> g(trackMutex_);
        track.swap(track_);
        trackFrames_.store(track_ ? track_->frames() : 0, std::memory_order_relaxed);
        trackRate_.store(track_ ? track_->rate : 48000, std::memory_order_relaxed);
        loopOn_.store(false, std::memory_order_relaxed);
        seenCmd_ = cmd_.load(std::memory_order_acquire);
        seenSeek_ = seekSeq_.load(std::memory_order_acquire);
        mode_ = Idle;
        armPending_ = false;
        anaPos_ = prevStart_ = 0.0;
        havePrev_ = freshStart_ = false;
        outLeft_ = outIdx_ = 0;
        std::fill(tail_.begin(), tail_.end(), 0.0f);
        transportOut_.store(Stopped, std::memory_order_relaxed);
        positionOut_.store(0.0, std::memory_order_relaxed);
        trackGen_.fetch_add(1, std::memory_order_release);
    }
    // The old track (now in `track`) is freed here, on this thread.
}

bool FilePlayer::hasTrack() { return trackFrames_.load(std::memory_order_relaxed) > 0; }

double FilePlayer::durationSeconds()
{
    return double(trackFrames_.load(std::memory_order_relaxed)) / trackRate_.load(std::memory_order_relaxed);
}

int FilePlayer::trackRate() { return trackRate_.load(std::memory_order_relaxed); }

std::vector<float> FilePlayer::waveform(int buckets)
{
    std::lock_guard<std::mutex> g(waveMutex_);
    std::vector<float> out;
    if (wave_.empty() || buckets <= 0)
        return out;
    out.assign(size_t(buckets), 0.0f);
    const int n = int(wave_.size());
    for (int b = 0; b < buckets; ++b) {
        const int from = int(int64_t(n) * b / buckets);
        const int to = std::max(from + 1, int(int64_t(n) * (b + 1) / buckets));
        float peak = 0.0f;
        for (int i = from; i < to && i < n; ++i)
            peak = std::max(peak, wave_[size_t(i)]);
        out[size_t(b)] = peak;
    }
    return out;
}

// ---------------------------------------------------------------------------
// Transport (UI thread)
// ---------------------------------------------------------------------------

void FilePlayer::post(Cmd c)
{
    const uint32_t seq = cmdSeq_.fetch_add(1, std::memory_order_relaxed) + 1;
    cmd_.store((seq << 2) | uint32_t(c), std::memory_order_release);
}

void FilePlayer::play() { post(CmdPlay); }
void FilePlayer::playAfterCountIn() { post(CmdArm); }
void FilePlayer::pause() { post(CmdPause); }

void FilePlayer::seek(double seconds)
{
    if (!std::isfinite(seconds))
        return;
    const int64_t f = int64_t(std::llround(std::max(0.0, seconds) * trackRate_.load(std::memory_order_relaxed)));
    seekFrame_.store(f, std::memory_order_relaxed);
    seekSeq_.fetch_add(1, std::memory_order_release);
}

void FilePlayer::setLoop(bool on, double startSeconds, double endSeconds)
{
    const int rate = trackRate_.load(std::memory_order_relaxed);
    if (!std::isfinite(startSeconds) || !std::isfinite(endSeconds))
        on = false;
    const int64_t a = int64_t(std::llround(std::max(0.0, startSeconds) * rate));
    const int64_t b = int64_t(std::llround(std::max(0.0, endSeconds) * rate));
    loopA_.store(a, std::memory_order_relaxed);
    loopB_.store(b, std::memory_order_relaxed);
    loopOn_.store(on && b - a >= rate / 5, std::memory_order_release);
}

void FilePlayer::setSpeed(float speed)
{
    if (std::isfinite(speed))
        speed_.store(std::clamp(speed, kMinSpeed, kMaxSpeed), std::memory_order_relaxed);
}

void FilePlayer::setGain(float gain)
{
    if (std::isfinite(gain))
        gain_.store(std::clamp(gain, 0.0f, 4.0f), std::memory_order_relaxed);
}

FilePlayer::State FilePlayer::state()
{
    State s;
    const int rate = trackRate_.load(std::memory_order_relaxed);
    s.transport = transportOut_.load(std::memory_order_relaxed);
    s.position = positionOut_.load(std::memory_order_relaxed) / rate;
    s.duration = durationSeconds();
    s.speed = speed_.load(std::memory_order_relaxed);
    s.peak = peakOut_.exchange(0.0f, std::memory_order_relaxed);
    s.ended = ended_.load(std::memory_order_relaxed);
    return s;
}

// ---------------------------------------------------------------------------
// Audio thread
// ---------------------------------------------------------------------------

void FilePlayer::setupRate(int outRate)
{
    outRate_ = outRate;
    hop_ = std::clamp(int(std::lround(outRate * kHopSeconds)), 32, kMaxHop);
    const int n = 2 * hop_;
    // Periodic Hann: w[j] + w[j + hop] == 1, so 50 % overlap-add is exact.
    for (int j = 0; j < n; ++j)
        window_[size_t(j)] = float(0.5 - 0.5 * std::cos(kTwoPi * j / n));
    std::fill(tail_.begin(), tail_.end(), 0.0f);
    outLeft_ = outIdx_ = 0;
    havePrev_ = false;
    if (mode_ == Running)
        freshStart_ = true;
    else if (mode_ == FadingOut)
        mode_ = armPending_ ? Waiting : Idle;
}

void FilePlayer::beginFresh(int64_t frames)
{
    if (anaPos_ >= double(frames))
        anaPos_ = loopOn_.load(std::memory_order_acquire) ? double(loopA_.load(std::memory_order_relaxed)) : 0.0;
    mode_ = Running;
    armPending_ = false;
    freshStart_ = true;
    havePrev_ = false;
    std::fill(tail_.begin(), tail_.begin() + 2 * hop_, 0.0f);
    outLeft_ = outIdx_ = 0;
}

double FilePlayer::search(const Track& t, double natural, double nominal)
{
    const int64_t frames = t.frames();
    const int16_t* pcm = t.pcm.data();
    const double ratio = double(t.rate) / outRate_;
    // Compare the first half of a candidate segment with the natural
    // continuation of the previous one (what the overlap will blend with).
    const int len = std::max(16, int(hop_ * ratio));
    const int dec = std::max(1, t.rate / 12000); // every 4th frame at 48 kHz
    int count = 0;
    const int64_t nat = int64_t(std::llround(natural));
    for (int j = 0; j < len && count < kMaxRef; j += dec)
        ref_[size_t(count++)] = mono(pcm, frames, nat + j);

    auto score = [&](int64_t k) {
        double c = 0.0, e = 1e-9;
        int idx = 0;
        for (int j = 0; idx < count; j += dec, ++idx) {
            const float x = mono(pcm, frames, k + j);
            c += double(ref_[size_t(idx)]) * x;
            e += double(x) * x;
        }
        return c / std::sqrt(e);
    };

    const int range = std::max(1, int(t.rate * kSearchSeconds));
    const int64_t center = int64_t(std::llround(nominal));
    int64_t best = center;
    double bestScore = -std::numeric_limits<double>::infinity();
    for (int64_t k = center - range; k <= center + range; k += 2) {
        const double s = score(k);
        if (s > bestScore) {
            bestScore = s;
            best = k;
        }
    }
    const int64_t coarse = best;
    for (int64_t k = coarse - 1; k <= coarse + 1; k += 2) {
        const double s = score(k);
        if (s > bestScore) {
            bestScore = s;
            best = k;
        }
    }
    return double(best);
}

void FilePlayer::readSegment(const Track& t, double start, double ratio)
{
    const int64_t frames = t.frames();
    const int16_t* pcm = t.pcm.data();
    const int n = 2 * hop_;
    for (int j = 0; j < n; ++j) {
        const double p = start + j * ratio;
        const double fl = std::floor(p);
        const int64_t i0 = int64_t(fl);
        const float f = float(p - fl);
        for (int c = 0; c < 2; ++c) {
            float y;
            const float x0 = at(pcm, frames, i0, c);
            if (f == 0.0f) {
                y = x0;
            } else {
                // Cubic Hermite (Catmull-Rom).
                const float xm1 = at(pcm, frames, i0 - 1, c);
                const float x1 = at(pcm, frames, i0 + 1, c);
                const float x2 = at(pcm, frames, i0 + 2, c);
                const float c1 = 0.5f * (x1 - xm1);
                const float c2 = xm1 - 2.5f * x0 + 2.0f * x1 - 0.5f * x2;
                const float c3 = 0.5f * (x2 - xm1) + 1.5f * (x0 - x1);
                y = ((c3 * f + c2) * f + c1) * f + x0;
            }
            seg_[size_t(2 * j + c)] = y;
        }
    }
}

void FilePlayer::makeHop(const Track& t, double ratio)
{
    const int h = hop_;
    outLeft_ = h;
    outIdx_ = 0;

    if (mode_ == FadingOut) {
        // The previous segment's falling half on its own: a 20 ms fade-out.
        std::copy(tail_.begin(), tail_.begin() + 2 * h, outBuf_.begin());
        std::fill(tail_.begin(), tail_.begin() + 2 * h, 0.0f);
        mode_ = armPending_ ? Waiting : Idle;
        armPending_ = false;
        havePrev_ = false;
        return;
    }

    const int64_t frames = t.frames();
    const float speed = std::clamp(speed_.load(std::memory_order_relaxed), kMinSpeed, kMaxSpeed);
    const double start = (havePrev_ && std::fabs(speed - 1.0f) > 1e-4f)
        ? search(t, prevStart_ + h * ratio, anaPos_)
        : anaPos_;
    readSegment(t, start, ratio);

    if (freshStart_) {
        // Starting from silence: the first half plays unwindowed (so the
        // downbeat after a count-in isn't faded) behind a 3 ms ramp.
        const int ramp = std::max(1, outRate_ / 333);
        for (int j = 0; j < h; ++j) {
            const float g = j < ramp ? float(j) / ramp : 1.0f;
            outBuf_[size_t(2 * j)] = seg_[size_t(2 * j)] * g;
            outBuf_[size_t(2 * j + 1)] = seg_[size_t(2 * j + 1)] * g;
        }
    } else {
        for (int j = 0; j < h; ++j) {
            const float w = window_[size_t(j)];
            outBuf_[size_t(2 * j)] = tail_[size_t(2 * j)] + w * seg_[size_t(2 * j)];
            outBuf_[size_t(2 * j + 1)] = tail_[size_t(2 * j + 1)] + w * seg_[size_t(2 * j + 1)];
        }
    }
    for (int j = 0; j < h; ++j) {
        const float w = window_[size_t(j + h)];
        tail_[size_t(2 * j)] = w * seg_[size_t(2 * (j + h))];
        tail_[size_t(2 * j + 1)] = w * seg_[size_t(2 * (j + h) + 1)];
    }
    prevStart_ = start;
    havePrev_ = true;
    freshStart_ = false;
    anaPos_ += h * ratio * speed;

    const bool loop = loopOn_.load(std::memory_order_acquire);
    const int64_t a = loopA_.load(std::memory_order_relaxed);
    const int64_t b = std::min(loopB_.load(std::memory_order_relaxed), frames);
    if (loop && b > a && anaPos_ >= double(b)) {
        anaPos_ = double(a);
        havePrev_ = false; // crossfade into the loop start
    } else if (anaPos_ >= double(frames)) {
        anaPos_ = double(frames);
        mode_ = FadingOut;
        armPending_ = false;
        ended_.fetch_add(1, std::memory_order_relaxed);
    }
}

void FilePlayer::publish(double ratio)
{
    int tr = Stopped;
    if (mode_ == Running)
        tr = Playing;
    else if (mode_ == Waiting || armPending_)
        tr = Armed;
    transportOut_.store(tr, std::memory_order_relaxed);
    double pos = anaPos_;
    if (mode_ == Running && hop_ > 0) {
        // Where the audio leaving now is in the song (roughly: within a hop).
        const double speed = speed_.load(std::memory_order_relaxed);
        pos = anaPos_ - double(outLeft_ + hop_) * ratio * speed;
        if (pos < 0.0)
            pos = 0.0;
    }
    positionOut_.store(pos, std::memory_order_relaxed);
}

void FilePlayer::render(float* out, int numFrames, int channels, int outRate, int countInEndOffset)
{
    const float gTarget = gain_.load(std::memory_order_relaxed);
    if (numFrames <= 0 || channels <= 0 || outRate <= 0 || outRate > kMaxOutputRate) {
        gainNow_ = gTarget;
        return;
    }
    std::unique_lock<std::mutex> lock(trackMutex_, std::try_to_lock);
    if (!lock.owns_lock() || !track_ || track_->frames() == 0) {
        gainNow_ = gTarget;
        return;
    }
    const Track& t = *track_;
    const int64_t frames = t.frames();
    if (outRate != outRate_)
        setupRate(outRate);
    const double ratio = double(t.rate) / outRate_;

    // Commands.
    const uint32_t c = cmd_.load(std::memory_order_acquire);
    if (c != seenCmd_) {
        seenCmd_ = c;
        switch (c & 3u) {
        case CmdPlay:
            if (mode_ == FadingOut) {
                // Changed our mind mid-fade: crossfade back in.
                mode_ = Running;
                armPending_ = false;
            } else if (mode_ != Running) {
                beginFresh(frames);
            }
            break;
        case CmdArm:
            if (mode_ == Running) {
                mode_ = FadingOut;
                armPending_ = true;
            } else if (mode_ == FadingOut) {
                armPending_ = true;
            } else {
                mode_ = Waiting;
            }
            break;
        case CmdPause:
            if (mode_ == Running)
                mode_ = FadingOut;
            else if (mode_ == Waiting)
                mode_ = Idle;
            armPending_ = false;
            break;
        default:
            break;
        }
    }
    const uint32_t s = seekSeq_.load(std::memory_order_acquire);
    if (s != seenSeek_) {
        seenSeek_ = s;
        anaPos_ = double(std::clamp<int64_t>(seekFrame_.load(std::memory_order_relaxed), 0, frames));
        if (mode_ == Running)
            havePrev_ = false; // crossfade to the new place
    }

    const float g0 = gainNow_;
    const float gStep = (gTarget - g0) / float(numFrames);
    float peak = 0.0f;
    int i = 0;
    while (i < numFrames) {
        if (outLeft_ == 0) {
            if (mode_ == Waiting) {
                if (countInEndOffset < i || countInEndOffset >= numFrames)
                    break;
                i = countInEndOffset;
                countInEndOffset = -1;
                beginFresh(frames);
            }
            if (mode_ == Idle)
                break;
            makeHop(t, ratio);
        }
        const int n = std::min(outLeft_, numFrames - i);
        for (int k = 0; k < n; ++k) {
            const float g = g0 + gStep * float(i + k);
            const float l = outBuf_[size_t(2 * (outIdx_ + k))] * g;
            const float r = outBuf_[size_t(2 * (outIdx_ + k) + 1)] * g;
            float* dst = out + size_t(i + k) * size_t(channels);
            dst[0] += l;
            if (channels > 1)
                dst[1] += r;
            peak = std::max(peak, std::max(std::fabs(l), std::fabs(r)));
        }
        i += n;
        outIdx_ += n;
        outLeft_ -= n;
    }
    gainNow_ = gTarget;
    if (peak > peakOut_.load(std::memory_order_relaxed))
        peakOut_.store(peak, std::memory_order_relaxed);
    publish(ratio);
}
