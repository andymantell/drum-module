#include "SynthHat.h"

#include "fftconvolver/AudioFFT.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace {

struct Reader {
    const uint8_t* p;
    const uint8_t* end;
    bool ok = true;
    template <typename T>
    T get()
    {
        T v {};
        if (size_t(end - p) < sizeof(T)) {
            ok = false;
            return v;
        }
        std::memcpy(&v, p, sizeof(T)); // the file is little-endian, like every Android ABI
        p += sizeof(T);
        return v;
    }
    template <typename T>
    void get(T* out, size_t n)
    {
        if (size_t(end - p) < n * sizeof(T)) {
            ok = false;
            return;
        }
        std::memcpy(out, p, n * sizeof(T));
        p += n * sizeof(T);
    }
};

struct Rng {
    uint32_t s;
    explicit Rng(uint32_t seed) : s(seed ? seed : 1) {}
    uint32_t next()
    {
        s ^= s << 13;
        s ^= s >> 17;
        s ^= s << 5;
        return s;
    }
    float uni() { return float(next() >> 8) * (1.0f / 16777216.0f); }
    float gauss()
    {
        const float u = std::max(uni(), 1e-7f), v = uni();
        return std::sqrt(-2.0f * std::log(u)) * std::cos(6.2831853f * v);
    }
};

void normalise(float* x, size_t n)
{
    double s = 0;
    for (size_t i = 0; i < n; ++i)
        s += double(x[i]) * x[i];
    const double rms = std::sqrt(s / double(n));
    if (rms > 0)
        for (size_t i = 0; i < n; ++i)
            x[i] = float(x[i] / rms);
}

} // namespace

std::unique_ptr<SynthHatModel> SynthHatModel::load(const uint8_t* data, size_t size, std::string& err)
{
    Reader r { data, data + size };
    char magic[4];
    r.get(magic, 4);
    if (!r.ok || std::memcmp(magic, "DMHH", 4) != 0) {
        err = "not a hi-hat model";
        return nullptr;
    }
    if (r.get<uint32_t>() != 1) {
        err = "unknown hi-hat model version";
        return nullptr;
    }
    auto m = std::unique_ptr<SynthHatModel>(new SynthHatModel());
    m->sr_ = int(r.get<uint32_t>());
    m->hop_ = int(r.get<uint32_t>());
    m->nLevels_ = int(r.get<uint32_t>());
    const int nDyn = int(r.get<uint32_t>());
    m->nBands_ = int(r.get<uint32_t>());
    m->nFrames_ = int(r.get<uint32_t>());
    const int nModes = int(r.get<uint32_t>());
    if (!r.ok || m->sr_ < 8000 || m->sr_ > 192000 || m->hop_ < 1 || m->nLevels_ < 2 || m->nLevels_ > 64 || nDyn != 2
        || m->nBands_ < 1 || m->nBands_ > 256 || m->nFrames_ < 2 || m->nFrames_ > 100000 || nModes < 0 || nModes > 100000) {
        err = "hi-hat model header out of range";
        return nullptr;
    }
    const size_t nm = size_t(nModes);
    std::vector<float> edges(size_t(m->nBands_) + 1), freq(nm), amp(nm);
    std::vector<uint16_t> band(nm);
    r.get(edges.data(), edges.size());
    r.get(freq.data(), freq.size());
    r.get(amp.data(), amp.size());
    r.get(band.data(), band.size());
    m->noise_.resize(size_t(m->nLevels_) * 2 * size_t(m->nBands_));
    r.get(m->noise_.data(), m->noise_.size());
    m->base_ = r.get<float>();
    m->step_ = r.get<float>();
    m->env_.resize(size_t(m->nLevels_) * 2 * size_t(m->nFrames_) * size_t(m->nBands_));
    r.get(m->env_.data(), m->env_.size());
    if (!r.ok || r.p != r.end) {
        err = "hi-hat model has the wrong size";
        return nullptr;
    }
    for (float& q : m->noise_)
        q = std::clamp(std::isfinite(q) ? q : 0.0f, 0.0f, 1.0f);

    // One exactly periodic loop per band for its overtones and one for its
    // noise, made in the frequency domain (overtones land on the nearest of
    // the loop's bins, 0.37 Hz apart at 48 kHz).
    const size_t N = kLoopLen;
    const size_t C = audiofft::AudioFFT::ComplexSize(N);
    audiofft::AudioFFT fft;
    fft.init(N);
    std::vector<float> re(C), im(C);
    m->tone_.assign(size_t(m->nBands_) * N, 0.0f);
    m->noiseL_.assign(size_t(m->nBands_) * N, 0.0f);
    Rng rng(0x5eed);
    const double binHz = double(m->sr_) / double(N);
    for (int b = 0; b < m->nBands_; ++b) {
        std::fill(re.begin(), re.end(), 0.0f);
        std::fill(im.begin(), im.end(), 0.0f);
        bool any = false;
        for (int k = 0; k < nModes; ++k) {
            if (band[size_t(k)] != b || !std::isfinite(freq[size_t(k)]) || !std::isfinite(amp[size_t(k)]))
                continue;
            const long bin = std::lround(freq[size_t(k)] / binHz);
            if (bin < 1 || size_t(bin) >= C - 1)
                continue;
            const float ph = 6.2831853f * rng.uni();
            re[size_t(bin)] += amp[size_t(k)] * std::cos(ph);
            im[size_t(bin)] += amp[size_t(k)] * std::sin(ph);
            any = true;
        }
        float* tone = m->tone_.data() + size_t(b) * N;
        if (any) {
            fft.ifft(tone, re.data(), im.data());
            normalise(tone, N);
        }
        std::fill(re.begin(), re.end(), 0.0f);
        std::fill(im.begin(), im.end(), 0.0f);
        any = false;
        for (size_t i = 1; i + 1 < C; ++i) {
            const double f = double(i) * binHz;
            if (f >= edges[size_t(b)] && f < edges[size_t(b) + 1]) {
                re[i] = rng.gauss();
                im[i] = rng.gauss();
                any = true;
            }
        }
        float* noise = m->noiseL_.data() + size_t(b) * N;
        if (any) {
            fft.ifft(noise, re.data(), im.data());
            normalise(noise, N);
        }
        if (!std::all_of(tone, tone + N, [](float v) { return std::isfinite(v); })
            || !std::all_of(noise, noise + N, [](float v) { return std::isfinite(v); })) {
            err = "hi-hat model loops are not finite";
            return nullptr;
        }
    }
    return m;
}

void SynthHat::setModel(const SynthHatModel* m)
{
    model_ = m;
    for (Voice& v : voices_)
        v.on = false;
    if (m) {
        for (Voice& v : voices_) {
            v.g0.assign(size_t(m->bands()), 0.0f);
            v.g1.assign(size_t(m->bands()), 0.0f);
            v.tone.assign(size_t(m->bands()), 0.0f);
            v.noise.assign(size_t(m->bands()), 0.0f);
            v.click.assign(size_t(m->bands()), 0.0f);
        }
    }
}

int SynthHat::activeVoices() const
{
    return int(voices_[0].on) + int(voices_[1].on);
}

void SynthHat::startRelease(Voice& v, float seconds, int sampleRate)
{
    const float n = std::max(1.0f, seconds * float(sampleRate));
    v.releaseStep = std::max(v.releaseStep, v.release / n);
}

void SynthHat::choke(float seconds)
{
    for (Voice& v : voices_)
        if (v.on)
            startRelease(v, seconds, lastRate_);
}

// Band amplitudes (linear, with the voice's gain) at a frame.
void SynthHat::frameGains(const Voice& v, int frame, float* out) const
{
    const SynthHatModel& m = *model_;
    const int f = std::clamp(frame, 0, m.frames() - 1);
    const float a = (1 - v.wLevel) * (1 - v.wDyn), b = (1 - v.wLevel) * v.wDyn;
    const float c = v.wLevel * (1 - v.wDyn), d = v.wLevel * v.wDyn;
    for (int k = 0; k < m.bands(); ++k) {
        const float db = a * m.envDb(v.level, 0, f, k) + b * m.envDb(v.level, 1, f, k)
            + c * m.envDb(v.level + 1, 0, f, k) + d * m.envDb(v.level + 1, 1, f, k);
        out[k] = v.gain * std::pow(10.0f, db * 0.05f);
    }
}

void SynthHat::hit(float openness, int velocity, float handOverSeconds)
{
    if (!model_)
        return;
    const SynthHatModel& m = *model_;
    for (Voice& v : voices_)
        if (v.on)
            startRelease(v, handOverSeconds, lastRate_);
    // A free voice, else the quieter-going one.
    Voice* v = &voices_[next_];
    if (v->on && !voices_[1 - next_].on)
        v = &voices_[1 - next_];
    next_ = 1 - int(v - voices_);

    const float o = std::clamp(openness, 0.0f, 1.0f) * float(m.levels() - 1);
    v->level = std::min(int(o), m.levels() - 2);
    v->wLevel = o - float(v->level);
    const int vel = std::clamp(velocity, 1, 127);
    // The soft recordings were played around velocity 33, the hard ones around 97.
    v->wDyn = std::clamp((float(vel) - 33.0f) / 64.0f, 0.0f, 1.0f);
    const float vv = float(vel) / 127.0f;
    v->gain = trim_ * vv * vv; // amp_veltrack 100, as the kit's own samples
    for (int k = 0; k < m.bands(); ++k) {
        const float a = (1 - v->wLevel) * (1 - v->wDyn), b = (1 - v->wLevel) * v->wDyn;
        const float c = v->wLevel * (1 - v->wDyn), d = v->wLevel * v->wDyn;
        const float q = std::clamp(a * m.noiseShare(v->level, 0, k) + b * m.noiseShare(v->level, 1, k)
                                       + c * m.noiseShare(v->level + 1, 0, k) + d * m.noiseShare(v->level + 1, 1, k),
                                   0.0f, 1.0f);
        v->tone[size_t(k)] = std::sqrt(1 - q);
        v->noise[size_t(k)] = std::sqrt(q);
    }
    frameGains(*v, 0, v->click.data());
    Rng rng(seed_ = seed_ * 1664525u + 1013904223u);
    v->loopPos[0] = double(rng.next() & (SynthHatModel::kLoopLen - 1));
    v->loopPos[1] = double(rng.next() & (SynthHatModel::kLoopLen - 1));
    v->pos = 0;
    v->frame = -1;
    v->release = 1;
    v->releaseStep = 0;
    v->peakDb = -1e9f;
    v->on = true;
}

void SynthHat::render(float* l, float* r, int n, int sampleRate)
{
    if (!model_ || sampleRate <= 0)
        return;
    lastRate_ = sampleRate;
    const SynthHatModel& m = *model_;
    const int nb = m.bands();
    const double step = double(m.sampleRate()) / double(sampleRate);
    const bool exact = step == 1.0;
    const double hop = m.hop();
    const double clickLen = 8 * 0.00025 * m.sampleRate(), clickA = 0.00025 * m.sampleRate();
    const double fadeIn = 0.0003 * m.sampleRate();
    constexpr float kClickGain = 1.995f; // +6 dB over the first frame's level
    constexpr uint32_t mask = SynthHatModel::kLoopLen - 1;
    for (Voice& v : voices_) {
        for (int i = 0; i < n && v.on; ++i) {
            const double fpos = v.pos / hop;
            const int frame = int(fpos);
            if (frame != v.frame) {
                if (frame + 1 >= m.frames()) {
                    v.on = false;
                    break;
                }
                frameGains(v, frame, v.g0.data());
                frameGains(v, frame + 1, v.g1.data());
                v.frame = frame;
                float tot = 0;
                for (int k = 0; k < nb; ++k)
                    tot += v.g0[size_t(k)] * v.g0[size_t(k)];
                const float db = 10.0f * std::log10(tot + 1e-30f);
                v.peakDb = std::max(v.peakDb, db);
                if (db < v.peakDb - 70.0f) { // rung out
                    v.on = false;
                    break;
                }
            }
            const float fr = float(fpos - double(frame));
            float s = 0;
            if (exact) {
                const uint32_t it = uint32_t(v.loopPos[0]) & mask, in = uint32_t(v.loopPos[1]) & mask;
                for (int k = 0; k < nb; ++k) {
                    const float g = v.g0[size_t(k)] + (v.g1[size_t(k)] - v.g0[size_t(k)]) * fr;
                    s += g * (v.tone[size_t(k)] * m.toneLoop(k)[it] + v.noise[size_t(k)] * m.noiseLoop(k)[in]);
                }
            } else {
                const uint32_t it = uint32_t(v.loopPos[0]) & mask, in = uint32_t(v.loopPos[1]) & mask;
                const float ft = float(v.loopPos[0] - std::floor(v.loopPos[0]));
                const float fn = float(v.loopPos[1] - std::floor(v.loopPos[1]));
                for (int k = 0; k < nb; ++k) {
                    const float g = v.g0[size_t(k)] + (v.g1[size_t(k)] - v.g0[size_t(k)]) * fr;
                    const float* t = m.toneLoop(k);
                    const float* z = m.noiseLoop(k);
                    const float tv = t[it] + (t[(it + 1) & mask] - t[it]) * ft;
                    const float nv = z[in] + (z[(in + 1) & mask] - z[in]) * fn;
                    s += g * (v.tone[size_t(k)] * tv + v.noise[size_t(k)] * nv);
                }
            }
            if (v.pos < fadeIn)
                s *= float(v.pos / fadeIn);
            if (v.pos < clickLen) { // stick impact: ~1 ms broadband pulse
                const double x = v.pos / clickA;
                const float env = float(x * std::exp(1.0 - x)) * kClickGain;
                const uint32_t ic = (uint32_t(v.loopPos[1]) + (SynthHatModel::kLoopLen / 2)) & mask;
                float c = 0;
                for (int k = 0; k < nb; ++k)
                    c += v.click[size_t(k)] * m.noiseLoop(k)[ic];
                s += env * c;
            }
            if (v.releaseStep > 0) {
                s *= v.release;
                v.release -= v.releaseStep;
                if (v.release <= 0) {
                    v.on = false;
                }
            }
            l[i] += s;
            r[i] += s;
            v.pos += step;
            v.loopPos[0] += step;
            v.loopPos[1] += step;
            if (v.loopPos[0] >= SynthHatModel::kLoopLen)
                v.loopPos[0] -= SynthHatModel::kLoopLen;
            if (v.loopPos[1] >= SynthHatModel::kLoopLen)
                v.loopPos[1] -= SynthHatModel::kLoopLen;
        }
    }
}
