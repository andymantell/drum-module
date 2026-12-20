#include "HybridHat.h"

#include "fftconvolver/AudioFFT.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>

namespace {

struct Reader {
    const uint8_t* p;
    size_t n, at = 0;
    bool ok = true;
    bool need(size_t k)
    {
        if (!ok || k > n - at)
            ok = false;
        return ok;
    }
    uint32_t u32()
    {
        if (!need(4))
            return 0;
        uint32_t v;
        std::memcpy(&v, p + at, 4);
        at += 4;
        return v;
    }
    float f32()
    {
        if (!need(4))
            return 0;
        float v;
        std::memcpy(&v, p + at, 4);
        at += 4;
        return v;
    }
};

uint32_t le32(const uint8_t* p) { return uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16 | uint32_t(p[3]) << 24; }
uint16_t le16(const uint8_t* p) { return uint16_t(p[0] | p[1] << 8); }

int16_t toI16(float v)
{
    return int16_t(std::lround(std::max(-1.0f, std::min(1.0f, v)) * 32767.0f));
}

// Reads a PCM (16/24/32-bit) or 32-bit float WAV as interleaved 16-bit stereo,
// from frame `start`, at most maxFrames. Mono is copied to both sides.
bool readWav(const std::string& path, uint32_t start, size_t maxFrames, int wantRate, std::vector<int16_t>& out,
             std::string& err)
{
    std::ifstream f(path, std::ios::binary);
    if (!f) {
        err = "missing " + path;
        return false;
    }
    uint8_t h[12];
    if (!f.read(reinterpret_cast<char*>(h), 12) || std::memcmp(h, "RIFF", 4) != 0 || std::memcmp(h + 8, "WAVE", 4) != 0) {
        err = "not a WAV: " + path;
        return false;
    }
    int format = 0, channels = 0, rate = 0, bits = 0;
    for (;;) {
        uint8_t ch[8];
        if (!f.read(reinterpret_cast<char*>(ch), 8)) {
            err = "no audio in " + path;
            return false;
        }
        const uint32_t size = le32(ch + 4);
        if (std::memcmp(ch, "fmt ", 4) == 0) {
            uint8_t fm[40] = {0};
            const uint32_t take = std::min<uint32_t>(size, 40);
            if (size < 16 || !f.read(reinterpret_cast<char*>(fm), take)) {
                err = "bad format chunk in " + path;
                return false;
            }
            format = le16(fm);
            channels = le16(fm + 2);
            rate = int(le32(fm + 4));
            bits = le16(fm + 14);
            if (format == 0xFFFE && take >= 26)
                format = le16(fm + 24); // WAVE_FORMAT_EXTENSIBLE: the real format
            f.seekg(std::streamoff(size - take + (size & 1)), std::ios::cur);
        } else if (std::memcmp(ch, "data", 4) == 0) {
            const bool pcm = format == 1 && (bits == 16 || bits == 24 || bits == 32);
            const bool flt = format == 3 && bits == 32;
            if ((!pcm && !flt) || channels < 1 || channels > 2) {
                err = "unsupported WAV format in " + path;
                return false;
            }
            if (rate != wantRate) {
                err = "sample rate of " + path + " is not the model's";
                return false;
            }
            const size_t bytesPer = size_t(bits / 8) * size_t(channels);
            const size_t total = size / bytesPer;
            if (start >= total) {
                out.clear();
                return true;
            }
            const size_t frames = std::min(maxFrames, total - start);
            f.seekg(std::streamoff(size_t(start) * bytesPer), std::ios::cur);
            std::vector<uint8_t> raw(frames * bytesPer);
            if (!f.read(reinterpret_cast<char*>(raw.data()), std::streamsize(raw.size()))) {
                err = "short read in " + path;
                return false;
            }
            out.resize(frames * 2);
            const size_t bs = size_t(bits / 8);
            for (size_t i = 0; i < frames; ++i) {
                int16_t s[2] = {0, 0};
                for (int c = 0; c < channels; ++c) {
                    const uint8_t* q = raw.data() + i * bytesPer + size_t(c) * bs;
                    if (flt) {
                        float v;
                        std::memcpy(&v, q, 4);
                        s[c] = toI16(v);
                    } else if (bits == 16) {
                        s[c] = int16_t(le16(q));
                    } else if (bits == 24) {
                        s[c] = int16_t(uint16_t(q[1] | q[2] << 8)); // top 16 bits
                    } else {
                        s[c] = int16_t(uint16_t(q[2] | q[3] << 8));
                    }
                }
                if (channels == 1)
                    s[1] = s[0];
                out[2 * i] = s[0];
                out[2 * i + 1] = s[1];
            }
            return true;
        } else {
            f.seekg(std::streamoff(size + (size & 1)), std::ios::cur);
        }
    }
}

} // namespace

std::unique_ptr<HybridHatModel> HybridHatModel::load(const uint8_t* data, size_t size, std::string& err)
{
    if (!data || size < 40 || std::memcmp(data, "DMHY", 4) != 0) {
        err = "not a hybrid hi-hat model";
        return nullptr;
    }
    Reader r{data, size, 4};
    const uint32_t version = r.u32();
    auto m = std::unique_ptr<HybridHatModel>(new HybridHatModel());
    m->sr_ = int(r.u32());
    m->hop_ = int(r.u32());
    m->nLevels_ = int(r.u32());
    m->sub_ = int(r.u32());
    m->nBands_ = int(r.u32());
    m->nFrames_ = int(r.u32());
    const uint32_t nTakes = r.u32();
    if (!r.ok || (version != 1 && version != 2) || (version == 2) != (nTakes == 0) || m->sr_ < 8000 || m->sr_ > 192000 || m->hop_ < 16 || m->hop_ > 4096
        || m->nLevels_ < 2 || m->nLevels_ > 256 || m->sub_ < 1 || (m->nLevels_ - 1) % m->sub_ != 0
        || m->nBands_ < 2 || m->nBands_ > 128 || m->nFrames_ < 2 || m->nFrames_ > 100000 || nTakes > 4096) {
        err = "hybrid hi-hat model: bad header";
        return nullptr;
    }
    m->edges_.resize(size_t(m->nBands_) + 1);
    for (float& e : m->edges_)
        e = r.f32();
    m->base_ = r.f32();
    m->step_ = r.f32();
    for (size_t i = 0; r.ok && i + 1 < m->edges_.size(); ++i)
        if (!(m->edges_[i] > 0) || !(m->edges_[i + 1] > m->edges_[i]))
            r.ok = false;
    if (!r.ok || !std::isfinite(m->base_) || !(m->step_ > 0) || m->step_ > 10) {
        err = "hybrid hi-hat model: bad tables";
        return nullptr;
    }
    m->targetOffset_ = r.at;
    const size_t tableBytes = size_t(m->nLevels_) * 2 * size_t(m->nFrames_) * size_t(m->nBands_);
    if (!r.need(tableBytes)) {
        err = "hybrid hi-hat model: cut short";
        return nullptr;
    }
    r.at += tableBytes;
    m->byLevel_.assign(size_t(m->recorded()) * 2, {});
    for (uint32_t i = 0; i < nTakes; ++i) {
        Take t;
        const uint32_t level = r.u32(), dyn = r.u32();
        t.start = r.u32();
        const uint32_t frames = r.u32(), nameLen = r.u32();
        if (!r.ok || level >= uint32_t(m->nLevels_) || level % uint32_t(m->sub_) != 0 || dyn > 1 || frames < 2
            || frames > uint32_t(m->nFrames_) || nameLen < 1 || nameLen > 1024 || !r.need(nameLen)) {
            err = "hybrid hi-hat model: bad take";
            return nullptr;
        }
        t.level = int(level);
        t.dyn = int(dyn);
        t.frames = int(frames);
        t.name.assign(reinterpret_cast<const char*>(data + r.at), nameLen);
        r.at += nameLen;
        // A name stays inside the kit folder.
        if (t.name[0] == '/' || t.name.find("..") != std::string::npos || t.name.find('\0') != std::string::npos
            || t.name.find('\\') != std::string::npos) {
            err = "hybrid hi-hat model: bad take name";
            return nullptr;
        }
        t.envOffset = r.at;
        if (!r.need(size_t(frames) * size_t(m->nBands_))) {
            err = "hybrid hi-hat model: cut short";
            return nullptr;
        }
        r.at += size_t(frames) * size_t(m->nBands_);
        m->byLevel_[size_t(t.level / m->sub_ * 2 + t.dyn)].push_back(int(m->takes_.size()));
        m->takes_.push_back(std::move(t));
    }
    if (version == 2) { // no takes: how to record them from the loaded kit
        const float trimDb = r.f32();
        m->recipe_.maxSeconds = r.f32();
        const uint32_t nOpen = r.u32();
        if (!r.ok || !(trimDb >= -60 && trimDb <= 20) || !(m->recipe_.maxSeconds >= 0.5f && m->recipe_.maxSeconds <= 30)
            || nOpen != uint32_t(m->recorded())) {
            err = "hybrid hi-hat model: bad recording recipe";
            return nullptr;
        }
        m->trim_ = std::pow(10.0f, trimDb / 20.0f);
        for (uint32_t i = 0; i < nOpen; ++i) {
            Recipe::Opening o;
            const uint32_t key = r.u32(), cc = r.u32(), nSoft = r.u32(), nHard = r.u32();
            if (!r.ok || key > 127 || (cc > 127 && cc != 0xFFFFFFFFu) || nSoft < 1 || nSoft > 16 || nHard < 1 || nHard > 16
                || !r.need(nSoft + nHard)) {
                err = "hybrid hi-hat model: bad recording recipe";
                return nullptr;
            }
            o.key = int(key);
            o.cc4 = cc == 0xFFFFFFFFu ? -1 : int(cc);
            o.soft.assign(data + r.at, data + r.at + nSoft);
            o.hard.assign(data + r.at + nSoft, data + r.at + nSoft + nHard);
            r.at += nSoft + nHard;
            for (uint8_t v : o.soft)
                if (v < 1 || v > 127)
                    r.ok = false;
            for (uint8_t v : o.hard)
                if (v < 1 || v > 127)
                    r.ok = false;
            if (!r.ok) {
                err = "hybrid hi-hat model: bad recording recipe";
                return nullptr;
            }
            m->recipe_.openings.push_back(std::move(o));
        }
    } else {
        for (const auto& v : m->byLevel_)
            if (v.empty()) {
                err = "hybrid hi-hat model: an opening has no takes";
                return nullptr;
            }
    }
    m->bytes_.assign(data, data + size);
    return m;
}

bool HybridHatModel::loadAudio(const std::string& kitDir, std::string& err)
{
    for (Take& t : takes_) {
        const size_t maxFrames = size_t(t.frames) * size_t(hop_) + size_t(HybridHat::kN);
        if (!readWav(kitDir + "/" + t.name, t.start, maxFrames, sr_, t.pcm, err))
            return false;
        if (t.pcm.empty()) {
            err = "no audio in " + t.name;
            return false;
        }
    }
    return true;
}

void HybridHatModel::setTakeAudio(int take, const float* x, size_t frames)
{
    Take& t = takes_[size_t(take)];
    t.pcm.clear();
    for (size_t i = t.start; i < frames; ++i) {
        t.pcm.push_back(toI16(x[2 * i]));
        t.pcm.push_back(toI16(x[2 * i + 1]));
    }
}

bool HybridHatModel::hasAudio() const
{
    for (const auto& v : byLevel_)
        if (v.empty())
            return false;
    for (const Take& t : takes_)
        if (t.pcm.empty())
            return false;
    return !takes_.empty();
}

void HybridHatModel::clearRecordedTakes()
{
    if (!needsRecording())
        return;
    takes_.clear();
    for (auto& v : byLevel_)
        v.clear();
}

// Band levels as tools/hihat-model/common.py band_env + hybrid.py take_env give
// them: per frame (hop), a Hann-windowed spectrum centred on the frame time
// (1024 samples for bands up to 3 kHz, 256 above), power summed per band / N;
// exact for the first 8 frames, then a running mean of up to +-8 frames.
void HybridHatModel::addRecordedTake(int rec, int dyn, const float* x, size_t frames, int velocity)
{
    if (rec < 0 || rec >= recorded() || dyn < 0 || dyn > 1 || frames < size_t(hop_) * 4)
        return;
    velocity = std::max(1, std::min(127, velocity));
    const float comp = (127.0f / float(velocity)) * (127.0f / float(velocity));
    std::vector<float> mono(frames);
    float peak = 0;
    for (size_t i = 0; i < frames; ++i) {
        mono[i] = 0.5f * (x[2 * i] + x[2 * i + 1]);
        peak = std::max(peak, std::max(std::fabs(x[2 * i]), std::fabs(x[2 * i + 1])));
    }
    float monoPeak = 0;
    for (float v : mono)
        monoPeak = std::max(monoPeak, std::fabs(v));
    if (!(peak > 1e-7f) || !(monoPeak > 0))
        return; // silence: this opening gets no take from this hit
    size_t onset = 0;
    while (onset < frames && std::fabs(mono[onset]) <= 0.05f * monoPeak)
        ++onset;
    const size_t start = onset > 48 ? onset - 48 : 0;
    const size_t len = std::min(frames - start, size_t(nFrames_) * size_t(hop_));
    Take t;
    t.level = rec * sub_;
    t.dyn = dyn;
    t.start = uint32_t(start);
    t.scale = peak * comp / 0.95f;
    t.pcm.resize(len * 2);
    for (size_t i = 0; i < len * 2; ++i)
        t.pcm[i] = toI16(x[2 * start + i] / peak * 0.95f);
    const int padFrames = 16;
    t.frames = std::min(nFrames_, int(len / size_t(hop_)) + padFrames);
    const size_t B = size_t(nBands_);
    std::vector<double> P(size_t(t.frames) * B, 0.0);
    for (int pass = 0; pass < 2; ++pass) {
        const int N = pass == 0 ? 1024 : 256;
        audiofft::AudioFFT fft;
        fft.init(size_t(N));
        const size_t C = audiofft::AudioFFT::ComplexSize(size_t(N));
        std::vector<float> seg(static_cast<size_t>(N)), re(C), im(C), win(static_cast<size_t>(N));
        for (int i = 0; i < N; ++i)
            win[size_t(i)] = 0.5f - 0.5f * std::cos(2.0f * float(M_PI) * float(i) / float(N - 1));
        std::vector<int> binBand(C, -1);
        bool any = false;
        for (size_t i = 0; i < C; ++i) {
            const float fr = float(i) * float(sr_) / float(N);
            for (size_t b = 0; b < B; ++b)
                if ((edges_[b + 1] <= 3000.0f) == (pass == 0) && fr >= edges_[b] && fr < edges_[b + 1]) {
                    binBand[i] = int(b);
                    any = true;
                }
        }
        if (!any)
            continue;
        for (int f = 0; f < t.frames; ++f) {
            const long first = long(f) * hop_ - N / 2;
            for (int i = 0; i < N; ++i) {
                const long j = first + i;
                seg[size_t(i)] = (j >= 0 && size_t(j) < len) ? mono[start + size_t(j)] * comp * win[size_t(i)] : 0.0f;
            }
            fft.fft(seg.data(), re.data(), im.data());
            for (size_t i = 0; i < C; ++i)
                if (binBand[i] >= 0)
                    P[size_t(f) * B + size_t(binBand[i])] += (double(re[i]) * re[i] + double(im[i]) * im[i]) / double(N);
        }
    }
    t.envDb.resize(size_t(t.frames) * B);
    const int early = 8, k = 8;
    for (size_t b = 0; b < B; ++b)
        for (int i = 0; i < t.frames; ++i) {
            double v = P[size_t(i) * B + b];
            if (i >= early) {
                const int h = std::min(k, i - early + 1);
                const int a0 = std::max(0, i - h), a1 = std::min(t.frames, i + h + 1);
                v = 0;
                for (int j = a0; j < a1; ++j)
                    v += P[size_t(j) * B + b];
                v /= double(a1 - a0);
            }
            t.envDb[size_t(i) * B + b] = float(10.0 * std::log10(v + 1e-12));
        }
    byLevel_[size_t(rec * 2 + dyn)].push_back(int(takes_.size()));
    takes_.push_back(std::move(t));
}

HybridHat::HybridHat() = default;
HybridHat::~HybridHat() = default;

void HybridHat::setModel(const HybridHatModel* m)
{
    model_ = (m && m->hasAudio()) ? m : nullptr;
    for (Voice& v : voices_) {
        v.on = false;
        for (int c = 0; c < 2; ++c) {
            v.out[c].assign(kHop, 0.0f);
            for (Stream& s : v.s)
                s.acc[c].assign(kN, 0.0f);
        }
    }
    if (!model_)
        return;
    if (!fft_) {
        fft_.reset(new audiofft::AudioFFT());
        fft_->init(kN);
    }
    const size_t C = audiofft::AudioFFT::ComplexSize(kN);
    window_.resize(kN);
    for (int i = 0; i < kN; ++i)
        window_[size_t(i)] = 0.5f - 0.5f * std::cos(2.0f * float(M_PI) * float(i) / float(kN));
    in_.assign(kN, 0.0f);
    tmp_.assign(kN, 0.0f);
    re_.assign(C, 0.0f);
    im_.assign(C, 0.0f);
    binGain_[0].assign(C, 0.0f);
    binGain_[1].assign(C, 0.0f);
    // Each bin's place between the band centres (log frequency).
    const int B = model_->bands();
    std::vector<float> centre(static_cast<size_t>(B));
    for (int b = 0; b < B; ++b)
        centre[size_t(b)] = 0.5f * (std::log(model_->edge(b)) + std::log(model_->edge(b + 1)));
    binBand_.assign(C, 0);
    binFrac_.assign(C, 0.0f);
    for (size_t i = 0; i < C; ++i) {
        const float lf = std::log(std::max(1.0f, float(i) * float(model_->sampleRate()) / float(kN)));
        int b = 0;
        while (b < B - 2 && lf >= centre[size_t(b) + 1])
            ++b;
        binBand_[i] = b;
        binFrac_[i] = std::max(0.0f, std::min(1.0f, (lf - centre[size_t(b)]) / (centre[size_t(b) + 1] - centre[size_t(b)])));
    }
}

// Linear band gains for both takes at a model frame.
void HybridHat::frameGains(const Voice& v, int frame, float* lo, float* hi) const
{
    const HybridHatModel& m = *model_;
    const int B = m.bands();
    const int l0 = std::min(int(v.pos), m.levels() - 2);
    const float wl = v.pos - float(l0);
    frame = std::min(frame, m.frames() - 1);
    const float k = 0.11512925f; // ln(10)/20
    for (int b = 0; b < B; ++b) {
        const float soft = (1 - wl) * m.targetDb(l0, 0, frame, b) + wl * m.targetDb(l0 + 1, 0, frame, b);
        const float hard = (1 - wl) * m.targetDb(l0, 1, frame, b) + wl * m.targetDb(l0 + 1, 1, frame, b);
        const float target = (1 - v.wDyn) * soft + v.wDyn * hard;
        float reach = 0; // share of its target power the more closed take reaches
        if (v.s[0].take) {
            const float want = target - m.takeDb(*v.s[0].take, frame, b);
            const float got = std::max(kMaxCutDb, std::min(kMaxBoostDb, want));
            reach = std::min(1.0f, std::exp(2 * k * (got - want)));
            lo[b] = std::sqrt(1 - v.w) * std::exp(k * got);
        } else {
            lo[b] = 0;
        }
        const float wantU = target - m.takeDb(*v.s[1].take, frame, b);
        const float gotU = std::max(kMaxCutDb, std::min(kMaxBoostDb, wantU));
        hi[b] = std::exp(k * gotU) * std::sqrt(std::max(0.0f, 1 - (1 - v.w) * reach));
    }
}

// Adds window k (centred on sample k*kHop of the takes) to both streams.
void HybridHat::addWindow(Voice& v, int k)
{
    const HybridHatModel& m = *model_;
    const int B = m.bands();
    const int centre = k * kHop;
    const float t = float(std::max(centre, 0)) / float(m.hop());
    const int f0 = std::min(int(t), std::max(0, v.endBlock * kHop / m.hop() - 2));
    const float a = std::min(1.0f, t - float(f0));
    float g0[2][128], g1[2][128];
    frameGains(v, f0, g0[0], g0[1]);
    frameGains(v, f0 + 1, g1[0], g1[1]);
    const size_t C = re_.size();
    for (int s = 0; s < 2; ++s) {
        if (!v.s[s].take)
            continue;
        float lg[128];
        for (int b = 0; b < B; ++b)
            lg[b] = std::log(std::max(1e-6f, (1 - a) * g0[s][b] + a * g1[s][b]));
        for (size_t i = 0; i < C; ++i)
            binGain_[size_t(s)][i] = std::exp((1 - binFrac_[i]) * lg[binBand_[i]] + binFrac_[i] * lg[binBand_[i] + 1]);
    }
    for (int s = 0; s < 2; ++s) {
        const HybridHatModel::Take* take = v.s[s].take;
        if (!take)
            continue;
        const int len = int(take->pcm.size() / 2);
        const int first = centre - kN / 2;
        if (first >= len)
            continue; // past the end of this take
        const float scale = take->scale / 32768.0f;
        for (int c = 0; c < 2; ++c) {
            for (int i = 0; i < kN; ++i) {
                const int j = first + i;
                in_[size_t(i)] = (j >= 0 && j < len) ? float(take->pcm[size_t(2 * j + c)]) * (window_[size_t(i)] * scale) : 0.0f;
            }
            fft_->fft(in_.data(), re_.data(), im_.data());
            const float* g = binGain_[size_t(s)].data();
            for (size_t i = 0; i < C; ++i) {
                re_[i] *= g[i];
                im_[i] *= g[i];
            }
            fft_->ifft(tmp_.data(), re_.data(), im_.data());
            // The accumulator starts at this block's first sample; window k
            // starts (k - block - 2) hops from there (never after it).
            float* acc = v.s[s].acc[c].data();
            const int off = (k - v.block - 2) * kHop;
            for (int i = std::max(0, -off); i < kN; ++i)
                acc[off + i] += tmp_[size_t(i)] * window_[size_t(i)];
        }
    }
}

// Makes the next kHop samples of the voice (at the model's rate).
void HybridHat::makeBlock(Voice& v)
{
    // Block b needs windows b-1 .. b+2. All but b+2 came with earlier blocks,
    // except at the start.
    if (v.block == 0)
        for (int k = -1; k <= 1; ++k)
            addWindow(v, k);
    addWindow(v, v.block + 2);
    for (int c = 0; c < 2; ++c) {
        float* o = v.out[c].data();
        std::fill(o, o + kHop, 0.0f);
        for (Stream& s : v.s) {
            if (!s.take)
                continue;
            float* acc = s.acc[c].data();
            for (int i = 0; i < kHop; ++i)
                o[i] += acc[i] * (1.0f / 1.5f); // the squared windows sum to 1.5
            std::memmove(acc, acc + kHop, sizeof(float) * size_t(kN - kHop));
            std::fill(acc + kN - kHop, acc + kN, 0.0f);
        }
    }
    v.block++;
    v.outPos = 0;
}

bool HybridHat::pull(Voice& v, float& l, float& r)
{
    if (v.outPos >= kHop) {
        if (v.block >= v.endBlock)
            return false;
        makeBlock(v);
    }
    l = v.out[0][size_t(v.outPos)];
    r = v.out[1][size_t(v.outPos)];
    v.outPos++;
    return true;
}

// Ramps the voice down to `keep` of its present level (0 = to silence, and off).
void HybridHat::startRelease(Voice& v, float seconds, int sampleRate, float keep)
{
    if (!v.on)
        return;
    const float n = std::max(1.0f, seconds * float(sampleRate));
    const float floor = v.release * std::max(0.0f, std::min(1.0f, keep));
    if (v.releaseStep > 0 && v.releaseFloor <= floor)
        return; // already going at least as far
    v.releaseFloor = floor;
    v.releaseStep = std::max(v.releaseStep, (v.release - floor) / n);
}

// The voice's power at a model frame: the model's target (all bands), its level and release.
float HybridHat::voicePower(const Voice& v, int frame) const
{
    const HybridHatModel& m = *model_;
    const int l0 = std::min(int(v.pos), m.levels() - 2);
    const float wl = v.pos - float(l0);
    frame = std::max(0, std::min(frame, m.frames() - 1));
    float tot = 0;
    for (int b = 0; b < m.bands(); ++b) {
        const float soft = (1 - wl) * m.targetDb(l0, 0, frame, b) + wl * m.targetDb(l0 + 1, 0, frame, b);
        const float hard = (1 - wl) * m.targetDb(l0, 1, frame, b) + wl * m.targetDb(l0 + 1, 1, frame, b);
        tot += std::exp(0.23025851f * ((1 - v.wDyn) * soft + v.wDyn * hard));
    }
    return tot * v.gain * v.gain * v.release * v.release;
}

void HybridHat::hit(float openness, int velocity, float handOverSeconds, bool ringOn)
{
    if (!model_)
        return;
    const HybridHatModel& m = *model_;
    // What each ringing voice sounds at now; the new hit takes a free voice, else the quietest.
    float ringing[kVoices];
    int pick0 = -1, quietest = 0;
    for (int i = 0; i < kVoices; ++i) {
        const Voice& o = voices_[i];
        ringing[i] = o.on ? voicePower(o, (o.block * kHop - kHop + o.outPos) / m.hop()) : 0.0f;
        if (!o.on && pick0 < 0)
            pick0 = i;
        if (ringing[i] < ringing[quietest])
            quietest = i;
    }
    Voice& v = voices_[pick0 >= 0 ? pick0 : quietest];
    openness = std::max(0.0f, std::min(1.0f, openness));
    velocity = std::max(1, std::min(127, velocity));
    const int R = m.recorded();
    const float p = openness * float(R - 1);
    int j = std::min(int(p), R - 2);
    v.w = p - float(j);
    v.pos = openness * float(m.levels() - 1);
    v.wDyn = std::max(0.0f, std::min(1.0f, float(velocity - 33) / 64.0f));
    const int dyn = velocity >= 66 ? 1 : 0;
    const float vel = float(velocity) / 127.0f;
    v.gain = m.trim() * vel * vel;
    for (int s = 0; s < 2; ++s) {
        const std::vector<int>& list = m.takesOf(j + s, dyn);
        seed_ ^= seed_ << 13;
        seed_ ^= seed_ >> 17;
        seed_ ^= seed_ << 5;
        int pick = list[size_t(seed_ % uint32_t(list.size()))];
        if (pick == lastTake_[s] && list.size() > 1) // not the same take twice running
            pick = list[size_t((seed_ + 1) % uint32_t(list.size()))];
        if (fixedTake_ >= 0)
            pick = list[size_t(fixedTake_) % list.size()];
        lastTake_[s] = pick;
        v.s[s].take = &m.take(pick);
        for (int c = 0; c < 2; ++c)
            std::fill(v.s[s].acc[c].begin(), v.s[s].acc[c].end(), 0.0f);
    }
    if (v.w >= 0.9999f)
        v.s[0].take = nullptr; // exactly on the more open recording
    const int frames = std::min(m.frames(), int(v.s[1].take->pcm.size() / 2) / m.hop());
    v.endBlock = std::max(1, frames * m.hop() / kHop);
    v.block = 0;
    v.outPos = kHop;
    v.release = 1;
    v.releaseStep = 0;
    v.releaseFloor = 0;
    v.frac = 0;
    v.primed = false;
    v.on = true;
    // The hat that was ringing: damped (pedal closed), or it rings on and the hit adds to it.
    float fresh = 0;
    for (int f = 0; f < 4; ++f)
        fresh = std::max(fresh, voicePower(v, f));
    for (int i = 0; i < kVoices; ++i) {
        Voice& o = voices_[i];
        if (&o == &v || !o.on)
            continue;
        if (!ringOn)
            startRelease(o, handOverSeconds, lastRate_);
        else
            startRelease(o, handOverSeconds, lastRate_, std::sqrt(ringing[i] / (ringing[i] + fresh + 1e-30f)));
    }
}

void HybridHat::choke(float seconds)
{
    for (Voice& v : voices_)
        startRelease(v, seconds, lastRate_);
}

int HybridHat::activeVoices() const
{
    int n = 0;
    for (const Voice& v : voices_)
        n += v.on ? 1 : 0;
    return n;
}

void HybridHat::render(float* l, float* r, int n, int sampleRate)
{
    if (!model_)
        return;
    lastRate_ = sampleRate;
    const bool same = sampleRate == model_->sampleRate();
    const double ratio = double(model_->sampleRate()) / double(sampleRate);
    for (Voice& v : voices_) {
        if (!v.on)
            continue;
        for (int i = 0; i < n; ++i) {
            float a = 0, b = 0;
            if (same) {
                if (!pull(v, a, b)) {
                    v.on = false;
                    break;
                }
            } else {
                // 4-point Hermite between hist[1] and hist[2]
                if (!v.primed) {
                    for (int k = 1; k < 4; ++k)
                        if (!pull(v, v.hist[0][k], v.hist[1][k]))
                            v.hist[0][k] = v.hist[1][k] = 0;
                    v.hist[0][0] = v.hist[1][0] = 0;
                    v.primed = true;
                }
                bool ended = false;
                while (v.frac >= 1.0) {
                    float x = 0, y = 0;
                    if (!pull(v, x, y))
                        ended = true;
                    for (int c = 0; c < 2; ++c) {
                        v.hist[c][0] = v.hist[c][1];
                        v.hist[c][1] = v.hist[c][2];
                        v.hist[c][2] = v.hist[c][3];
                    }
                    v.hist[0][3] = x;
                    v.hist[1][3] = y;
                    v.frac -= 1.0;
                }
                if (ended) {
                    v.on = false;
                    break;
                }
                const float t = float(v.frac);
                float o[2];
                for (int c = 0; c < 2; ++c) {
                    const float* h = v.hist[c];
                    const float c1 = 0.5f * (h[2] - h[0]);
                    const float c2 = h[0] - 2.5f * h[1] + 2.0f * h[2] - 0.5f * h[3];
                    const float c3 = 0.5f * (h[3] - h[0]) + 1.5f * (h[1] - h[2]);
                    o[c] = ((c3 * t + c2) * t + c1) * t + h[1];
                }
                a = o[0];
                b = o[1];
                v.frac += ratio;
            }
            const float g = v.gain * v.release;
            l[i] += a * g;
            r[i] += b * g;
            if (v.releaseStep > 0) {
                v.release -= v.releaseStep;
                if (v.release <= v.releaseFloor) {
                    v.release = v.releaseFloor;
                    v.releaseStep = 0;
                    if (v.releaseFloor <= 0) {
                        v.on = false;
                        break;
                    }
                }
            }
        }
    }
}
