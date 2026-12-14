#include "ConvReverb.h"

#include "fftconvolver/TwoStageFFTConvolver.h"

#include <semaphore.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>

namespace {

constexpr size_t kHeadBlock = 128;
constexpr size_t kTailBlock = 4096;
constexpr double kPi = 3.14159265358979323846;

} // namespace

// One channel's convolver whose tail work can run on the instance's helper thread.
class BgConvolver : public fftconvolver::TwoStageFFTConvolver {
public:
    ConvReverb::Instance* owner = nullptr;
    unsigned bit = 0;
    void runBackground() { doBackgroundProcessing(); }

protected:
    void startBackgroundProcessing() override;
    void waitForBackgroundProcessing() override;
};

struct ConvReverb::Instance {
    int rate = 0;
    int frames = 0; // 0 = "no IR"
    bool background = false;
    BgConvolver conv[2];
    // Helper thread for the tail blocks.
    std::thread worker;
    sem_t sem {};
    std::atomic<unsigned> busy { 0 }; // bit per channel: tail work requested, not yet done
    std::atomic<bool> quit { false };

    void startWorker()
    {
        background = true;
        sem_init(&sem, 0, 0);
        worker = std::thread([this] {
            for (;;) {
                while (sem_wait(&sem) != 0) { } // EINTR
                if (quit.load(std::memory_order_acquire))
                    return;
                const unsigned b = busy.load(std::memory_order_acquire);
                for (unsigned ch = 0; ch < 2; ++ch) {
                    if (b & (1u << ch)) {
                        conv[ch].runBackground();
                        busy.fetch_and(~(1u << ch), std::memory_order_release);
                    }
                }
            }
        });
    }

    ~Instance()
    {
        if (background) {
            quit.store(true, std::memory_order_release);
            sem_post(&sem);
            worker.join();
            sem_destroy(&sem);
        }
    }
};

void BgConvolver::startBackgroundProcessing()
{
    if (!owner || !owner->background) {
        doBackgroundProcessing();
        return;
    }
    owner->busy.fetch_or(bit, std::memory_order_acq_rel);
    sem_post(&owner->sem); // async-signal-safe; fine on the audio thread
}

void BgConvolver::waitForBackgroundProcessing()
{
    if (!owner || !owner->background)
        return;
    // The helper had a whole tail block of time; normally it is long done.
    for (int spins = 0; owner->busy.load(std::memory_order_acquire) & bit; ++spins) {
        if (spins > 64)
            std::this_thread::yield();
    }
}

// ---------------------------------------------------------------- loading

ConvReverb::~ConvReverb()
{
    {
        std::lock_guard<std::mutex> lk(mutex_);
        quit_ = true;
    }
    cv_.notify_all();
    if (loader_.joinable())
        loader_.join();
    delete pending_.exchange(nullptr);
    delete retired_.exchange(nullptr);
    delete fading_;
    delete active_;
}

void ConvReverb::ensureLoader()
{
    // mutex_ held by the caller.
    if (!loader_.joinable())
        loader_ = std::thread([this] { loaderLoop(); });
}

void ConvReverb::setImpulseFile(const std::string& path)
{
    {
        std::lock_guard<std::mutex> lk(mutex_);
        wantPath_ = path;
        ++wantGen_;
        status_ = path.empty() ? "" : "loading";
        ensureLoader();
    }
    cv_.notify_all();
}

std::string ConvReverb::status() const
{
    std::lock_guard<std::mutex> lk(mutex_);
    return status_;
}

void ConvReverb::loaderLoop()
{
    std::unique_lock<std::mutex> lk(mutex_);
    unsigned doneGen = 0;
    int builtRate = 0;
    Wav src;
    bool haveSrc = false;
    while (!quit_) {
        cv_.wait_for(lk, std::chrono::milliseconds(50));
        if (quit_)
            break;
        Instance* dead = retired_.exchange(nullptr, std::memory_order_acq_rel);
        int rate = seenRate_.load(std::memory_order_relaxed);
        if (rate <= 0)
            rate = builtRate > 0 ? builtRate : 48000;
        const bool newRequest = wantGen_ != doneGen;
        if (!newRequest && !(haveSrc && rate != builtRate)) {
            if (dead) {
                lk.unlock();
                delete dead;
                lk.lock();
            }
            continue;
        }
        const std::string path = wantPath_;
        const unsigned gen = wantGen_;
        lk.unlock();
        delete dead;

        Instance* inst = nullptr;
        std::string err;
        if (path.empty()) {
            haveSrc = false;
            inst = new Instance();
            inst->rate = rate;
        } else {
            if (newRequest)
                haveSrc = readWav(path, src, err);
            if (haveSrc)
                inst = build(src, rate, true);
        }

        lk.lock();
        doneGen = gen;
        builtRate = rate;
        if (gen != wantGen_) {
            // A newer request arrived while building: drop this one.
            lk.unlock();
            delete inst;
            lk.lock();
            continue;
        }
        if (inst) {
            Instance* old = pending_.exchange(inst, std::memory_order_acq_rel);
            status_ = path.empty() ? "" : "ready";
            lk.unlock();
            delete old; // never reached the audio thread
            lk.lock();
        } else {
            status_ = "error: " + err;
        }
    }
}

ConvReverb::Instance* ConvReverb::build(const Wav& src, int rate, bool background)
{
    std::vector<float> l, r;
    prepare(src, rate, l, r);
    auto* inst = new Instance();
    inst->rate = rate;
    inst->frames = int(l.size());
    for (unsigned ch = 0; ch < 2; ++ch) {
        inst->conv[ch].owner = inst;
        inst->conv[ch].bit = 1u << ch;
        const std::vector<float>& ir = ch == 0 ? l : r;
        inst->conv[ch].init(kHeadBlock, kTailBlock, ir.data(), ir.size());
    }
    if (background)
        inst->startWorker();
    return inst;
}

bool ConvReverb::loadNow(const std::string& path, int sampleRate, std::string& err)
{
    Wav src;
    if (!readWav(path, src, err))
        return false;
    Instance* inst = build(src, sampleRate, false);
    delete active_;
    delete fading_;
    fading_ = nullptr;
    active_ = inst;
    tailFrames_.store(inst->frames, std::memory_order_relaxed);
    return true;
}

// ---------------------------------------------------------------- audio

bool ConvReverb::process(const float* inL, const float* inR, float* outL, float* outR, int n, int sampleRate)
{
    n = std::min(n, kMaxBlock);
    seenRate_.store(sampleRate, std::memory_order_relaxed);
    if (!fading_) {
        Instance* p = pending_.exchange(nullptr, std::memory_order_acq_rel);
        if (p) {
            fading_ = active_;
            active_ = p;
            fadePos_ = 0;
            tailFrames_.store(p->frames, std::memory_order_relaxed);
        }
    }

    bool sounding = false;
    if (active_ && active_->frames > 0 && active_->rate == sampleRate) {
        active_->conv[0].process(inL, outL, size_t(n));
        active_->conv[1].process(inR, outR, size_t(n));
        sounding = true;
    } else {
        std::fill(outL, outL + n, 0.0f);
        std::fill(outR, outR + n, 0.0f);
    }

    if (fading_) {
        const int fadeLen = std::max(1, sampleRate * 30 / 1000);
        if (fadePos_ < fadeLen && fading_->frames > 0 && fading_->rate == sampleRate) {
            fading_->conv[0].process(inL, tmpL_, size_t(n));
            fading_->conv[1].process(inR, tmpR_, size_t(n));
            for (int i = 0; i < n; ++i) {
                const float g = std::max(0.0f, 1.0f - float(fadePos_ + i) / float(fadeLen));
                outL[i] += tmpL_[i] * g;
                outR[i] += tmpR_[i] * g;
            }
            sounding = true;
        }
        fadePos_ += n;
        if (fadePos_ >= fadeLen) {
            Instance* expected = nullptr;
            // Hand it to the loader to delete; if the slot is still full, try next block.
            if (retired_.compare_exchange_strong(expected, fading_, std::memory_order_acq_rel))
                fading_ = nullptr;
        }
    }
    return sounding;
}

// ---------------------------------------------------------------- helpers

namespace {

uint32_t le32(const unsigned char* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | (uint32_t(p[3]) << 24); }
uint16_t le16(const unsigned char* p) { return uint16_t(p[0] | (p[1] << 8)); }

} // namespace

bool ConvReverb::readWav(const std::string& path, Wav& out, std::string& err)
{
    out = Wav();
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) {
        err = "can't open " + path;
        return false;
    }
    std::vector<unsigned char> data;
    unsigned char hdr[12];
    bool ok = std::fread(hdr, 1, 12, f) == 12 && std::memcmp(hdr, "RIFF", 4) == 0 && std::memcmp(hdr + 8, "WAVE", 4) == 0;
    int format = 0, channels = 0, bits = 0, rate = 0;
    bool haveFmt = false, haveData = false;
    while (ok && !haveData) {
        unsigned char ch[8];
        if (std::fread(ch, 1, 8, f) != 8)
            break;
        const uint32_t size = le32(ch + 4);
        if (std::memcmp(ch, "fmt ", 4) == 0) {
            std::vector<unsigned char> fmt(std::max<uint32_t>(size, 16));
            if (std::fread(fmt.data(), 1, size, f) != size) {
                ok = false;
                break;
            }
            format = le16(&fmt[0]);
            channels = le16(&fmt[2]);
            rate = int(le32(&fmt[4]));
            bits = le16(&fmt[14]);
            if (format == 0xFFFE && size >= 26)
                format = le16(&fmt[24]); // WAVE_FORMAT_EXTENSIBLE: sub-format
            haveFmt = true;
            if (size & 1)
                std::fseek(f, 1, SEEK_CUR);
        } else if (std::memcmp(ch, "data", 4) == 0) {
            if (size > 512u * 1024u * 1024u) {
                ok = false;
                break;
            }
            data.resize(size);
            data.resize(std::fread(data.data(), 1, size, f));
            haveData = true;
            break;
        } else if (std::fseek(f, long(size + (size & 1)), SEEK_CUR) != 0) {
            break;
        }
    }
    std::fclose(f);
    if (!ok || !haveFmt || !haveData) {
        err = "not a readable .wav file";
        return false;
    }
    const bool isFloat = format == 3 && bits == 32;
    const bool isPcm = format == 1 && (bits == 16 || bits == 24 || bits == 32);
    if ((!isFloat && !isPcm) || channels < 1 || rate < 8000 || rate > 384000) {
        err = "unsupported .wav format (" + std::to_string(bits) + "-bit, format " + std::to_string(format) + ")";
        return false;
    }
    const int bytes = bits / 8;
    const size_t frames = data.size() / size_t(bytes * channels);
    if (frames == 0) {
        err = "the .wav file is empty";
        return false;
    }
    out.sampleRate = rate;
    out.left.resize(frames);
    out.right.resize(frames);
    for (size_t i = 0; i < frames; ++i) {
        for (int c = 0; c < std::min(channels, 2); ++c) {
            const unsigned char* p = &data[(i * size_t(channels) + size_t(c)) * size_t(bytes)];
            float v;
            if (isFloat) {
                std::memcpy(&v, p, 4);
            } else if (bits == 16) {
                v = float(int16_t(le16(p))) / 32768.0f;
            } else if (bits == 24) {
                const int32_t s = int32_t((uint32_t(p[0]) << 8) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 24));
                v = float(s) / 2147483648.0f;
            } else {
                v = float(int32_t(le32(p))) / 2147483648.0f;
            }
            if (!std::isfinite(v))
                v = 0.0f;
            (c == 0 ? out.left : out.right)[i] = v;
        }
    }
    if (channels == 1)
        out.right = out.left;
    return true;
}

std::vector<float> ConvReverb::resample(const std::vector<float>& x, int fromRate, int toRate)
{
    if (fromRate == toRate || x.empty())
        return x;
    const double ratio = double(toRate) / double(fromRate);
    const double fc = 0.95 * std::min(1.0, ratio);   // cut-off, relative to the input Nyquist
    const double radius = 24.0 / std::min(1.0, ratio); // kernel half-width in input samples
    const size_t outLen = size_t(std::ceil(double(x.size()) * ratio));
    std::vector<float> y(outLen);
    const long last = long(x.size()) - 1;
    for (size_t j = 0; j < outLen; ++j) {
        const double t = double(j) / ratio;
        const long k0 = std::max(0L, long(std::ceil(t - radius)));
        const long k1 = std::min(last, long(std::floor(t + radius)));
        double acc = 0.0;
        for (long k = k0; k <= k1; ++k) {
            const double d = t - double(k);
            const double a = kPi * fc * d;
            const double sinc = std::fabs(a) < 1e-9 ? 1.0 : std::sin(a) / a;
            const double w = 0.42 + 0.5 * std::cos(kPi * d / radius) + 0.08 * std::cos(2.0 * kPi * d / radius); // Blackman
            acc += double(x[size_t(k)]) * fc * sinc * w;
        }
        y[j] = float(acc);
    }
    return y;
}

void ConvReverb::prepare(const Wav& src, int toRate, std::vector<float>& l, std::vector<float>& r)
{
    l = resample(src.left, src.sampleRate, toRate);
    r = resample(src.right, src.sampleRate, toRate);
    const size_t len = std::min(l.size(), r.size());
    float peak = 0.0f;
    for (size_t i = 0; i < len; ++i)
        peak = std::max(peak, std::max(std::fabs(l[i]), std::fabs(r[i])));
    if (peak <= 0.0f) {
        l.assign(1, 0.0f);
        r.assign(1, 0.0f);
        return;
    }
    // Start 1 ms before the first arrival (first sample within 20 dB of the peak),
    // so measurement delay doesn't add to the pre-delay.
    size_t start = 0;
    while (start < len && std::max(std::fabs(l[start]), std::fabs(r[start])) < 0.1f * peak)
        ++start;
    start -= std::min(start, size_t(toRate / 1000));
    size_t end = std::min(len, start + size_t(kMaxSeconds) * size_t(toRate));
    l.assign(l.begin() + long(start), l.begin() + long(end));
    r.assign(r.begin() + long(start), r.begin() + long(end));
    // Fade the last 10 ms so a cut tail doesn't click.
    const size_t n = l.size();
    const size_t fade = std::min(n / 4, size_t(toRate / 100));
    for (size_t i = 0; i < fade; ++i) {
        const float g = float(0.5 * (1.0 + std::cos(kPi * double(i + 1) / double(fade))));
        l[n - fade + i] *= g;
        r[n - fade + i] *= g;
    }
    double e = 0.0;
    for (size_t i = 0; i < n; ++i)
        e += double(l[i]) * l[i] + double(r[i]) * r[i];
    e *= 0.5;
    const float s = e > 0.0 ? float(1.0 / std::sqrt(e)) : 0.0f;
    for (size_t i = 0; i < n; ++i) {
        l[i] *= s;
        r[i] *= s;
    }
}
