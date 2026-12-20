// Host test for the hybrid hi-hat (HybridHat.cpp): a small synthetic model whose
// takes are steady noise, so the output's decay is the model's curve alone.
#include "HatRecorder.h"
#include "HybridHat.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

static int failures = 0;
#define CHECK(c) \
    do { \
        if (!(c)) { \
            std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #c); \
            failures++; \
        } \
    } while (0)

namespace {

const int kSr = 48000, kHopM = 240, kBands = 8, kFrames = 200, kSub = 2, kLevels = 3;
const float kBase = -127.5f, kStep = 0.5f;
// Target decay (dB per second) of the closed and the open hat; the stored
// in-between level is their mean.
const float kClosedRate = 200.0f, kOpenRate = 20.0f, kTop = -20.0f;

void put32(std::vector<uint8_t>& b, uint32_t v) { for (int i = 0; i < 4; ++i) b.push_back(uint8_t(v >> (8 * i))); }
void putF(std::vector<uint8_t>& b, float f) { uint32_t v; std::memcpy(&v, &f, 4); put32(b, v); }
uint8_t q(float db) { return uint8_t(std::max(0.0f, std::min(255.0f, std::round((db - kBase) / kStep)))); }

// flat = true: every target equals the takes' own level (no reshaping at all).
std::vector<uint8_t> makeModel(bool flat, const char* prefix = "")
{
    std::vector<uint8_t> b = {'D', 'M', 'H', 'Y'};
    for (uint32_t v : {1u, uint32_t(kSr), uint32_t(kHopM), uint32_t(kLevels), uint32_t(kSub), uint32_t(kBands), uint32_t(kFrames), 4u})
        put32(b, v);
    for (int i = 0; i <= kBands; ++i)
        putF(b, 200.0f * std::pow(100.0f, float(i) / float(kBands)));
    putF(b, kBase);
    putF(b, kStep);
    for (int l = 0; l < kLevels; ++l) {
        const float rate = flat ? 0.0f : kClosedRate + (kOpenRate - kClosedRate) * float(l) / float(kLevels - 1);
        for (int d = 0; d < 2; ++d)
            for (int f = 0; f < kFrames; ++f)
                for (int k = 0; k < kBands; ++k)
                    b.push_back(q(kTop - rate * float(f) * float(kHopM) / float(kSr)));
    }
    for (int rec = 0; rec < 2; ++rec)
        for (int d = 0; d < 2; ++d) {
            const std::string name = std::string(prefix) + "take" + std::to_string(rec) + (d ? "F" : "P") + ".wav";
            for (uint32_t v : {uint32_t(rec * kSub), uint32_t(d), 0u, uint32_t(kFrames), uint32_t(name.size())})
                put32(b, v);
            b.insert(b.end(), name.begin(), name.end());
            b.insert(b.end(), size_t(kFrames) * kBands, q(kTop)); // the take's own level: steady
        }
    return b;
}

std::vector<float> noise(size_t frames, uint32_t seed)
{
    std::vector<float> x(frames * 2);
    for (float& v : x) {
        seed = seed * 1664525u + 1013904223u;
        v = (float(seed >> 8) / 8388608.0f - 1.0f) * 0.25f;
    }
    return x;
}

double energy(const std::vector<float>& x, double from, double to, int sr)
{
    double e = 0;
    for (int i = int(from * sr); i < int(to * sr); ++i)
        e += double(x[size_t(i)]) * x[size_t(i)];
    return e;
}

std::vector<float> play(HybridHat& h, float openness, int vel, double seconds, int sr, std::vector<float>* right = nullptr)
{
    const int n = int(seconds * sr);
    std::vector<float> l(static_cast<size_t>(n), 0.0f), r(static_cast<size_t>(n), 0.0f);
    h.hit(openness, vel, 0.04f);
    for (int i = 0; i < n; i += 192)
        h.render(l.data() + i, r.data() + i, std::min(192, n - i), sr);
    if (right)
        *right = r;
    return l;
}

void writeWav(const std::string& path, const std::vector<float>& x, int channels, int bits)
{
    std::ofstream f(path, std::ios::binary);
    auto u32 = [&](uint32_t v) { f.write(reinterpret_cast<const char*>(&v), 4); };
    auto u16 = [&](uint16_t v) { f.write(reinterpret_cast<const char*>(&v), 2); };
    const size_t frames = x.size() / 2;
    const uint32_t bytes = uint32_t(frames * size_t(channels) * size_t(bits / 8));
    f.write("RIFF", 4); u32(36 + bytes); f.write("WAVEfmt ", 8);
    u32(16); u16(1); u16(uint16_t(channels)); u32(uint32_t(kSr)); u32(uint32_t(kSr * channels * bits / 8));
    u16(uint16_t(channels * bits / 8)); u16(uint16_t(bits));
    f.write("data", 4); u32(bytes);
    for (size_t i = 0; i < frames; ++i)
        for (int c = 0; c < channels; ++c) {
            const int32_t s = int32_t(std::lround(double(x[2 * i + size_t(c)]) * 8388607.0));
            if (bits == 16) u16(uint16_t(int16_t(s >> 8)));
            else { const uint8_t t[3] = {uint8_t(s), uint8_t(s >> 8), uint8_t(s >> 16)}; f.write(reinterpret_cast<const char*>(t), 3); }
        }
}

} // namespace

int main()
{
    const size_t len = size_t(kFrames) * kHopM + 2048;
    std::string err;

    // --- Loading: damaged data is refused, not read past.
    std::vector<uint8_t> data = makeModel(false);
    auto model = HybridHatModel::load(data.data(), data.size(), err);
    CHECK(model != nullptr);
    if (!model) {
        std::printf("load failed: %s\n", err.c_str());
        return 1;
    }
    CHECK(model->levels() == 3 && model->recorded() == 2 && model->takeCount() == 4);
    {
        std::string e;
        CHECK(!HybridHatModel::load(data.data(), data.size() - 1, e));
        CHECK(!HybridHatModel::load(data.data(), 30, e));
        std::vector<uint8_t> bad(data);
        bad[0] = 'X';
        CHECK(!HybridHatModel::load(bad.data(), bad.size(), e));
        std::vector<uint8_t> up = makeModel(false, "../"); // a take outside the kit folder
        CHECK(!HybridHatModel::load(up.data(), up.size(), e));
        std::vector<uint8_t> abs = makeModel(false, "/etc/");
        CHECK(!HybridHatModel::load(abs.data(), abs.size(), e));
    }
    // Without audio the hat stays off.
    {
        HybridHat h;
        h.setModel(model.get());
        CHECK(!h.active());
    }
    for (int i = 0; i < 4; ++i) {
        std::vector<float> x = noise(len, 77u + uint32_t(i));
        model->setTakeAudio(i, x.data(), len);
    }
    CHECK(model->hasAudio());

    // --- No reshaping asked: the take comes out as it went in (level -15 dB, velocity 127).
    {
        std::vector<uint8_t> fd = makeModel(true);
        auto flat = HybridHatModel::load(fd.data(), fd.size(), err);
        CHECK(flat != nullptr);
        std::vector<float> x = noise(len, 5u);
        for (int i = 0; i < 4; ++i)
            flat->setTakeAudio(i, x.data(), len);
        HybridHat h;
        h.setModel(flat.get());
        CHECK(h.active());
        std::vector<float> r;
        std::vector<float> l = play(h, 1.0f, 127, 0.5, kSr, &r);
        double num = 0, den = 0;
        for (int i = 0; i < kSr / 2; ++i) {
            const double wl = double(x[size_t(2 * i)]) * 0.1778, wr = double(x[size_t(2 * i + 1)]) * 0.1778;
            num += (l[size_t(i)] - wl) * (l[size_t(i)] - wl) + (r[size_t(i)] - wr) * (r[size_t(i)] - wr);
            den += wl * wl + wr * wr;
        }
        std::printf("pass-through error %.1f dB\n", 10 * std::log10(num / den + 1e-30));
        CHECK(num / den < 1e-6); // 16-bit storage limits it
    }

    HybridHat h;
    h.setModel(model.get());
    CHECK(h.active());

    // --- The decay follows the model's curve for the pedal position.
    const float expect[3] = {kClosedRate, 0.5f * (kClosedRate + kOpenRate), kOpenRate};
    double drop[3];
    for (int k = 0; k < 3; ++k) {
        std::vector<float> l = play(h, 0.5f * float(k), 110, 0.5, kSr);
        for (float v : l)
            CHECK(std::isfinite(v));
        drop[k] = 10 * std::log10(energy(l, 0.04, 0.06, kSr) / energy(l, 0.14, 0.16, kSr));
        std::printf("openness %.1f: falls %.1f dB in 0.1 s (model %.1f)\n", 0.5 * k, drop[k], expect[k] * 0.1);
        CHECK(std::fabs(drop[k] - expect[k] * 0.1) < 2.0);
    }
    CHECK(drop[0] > drop[1] && drop[1] > drop[2]);

    // --- Harder hits are louder.
    {
        const double soft = energy(play(h, 1.0f, 40, 0.3, kSr), 0.0, 0.3, kSr);
        const double hard = energy(play(h, 1.0f, 120, 0.3, kSr), 0.0, 0.3, kSr);
        CHECK(hard > 10 * soft);
    }

    // --- A choke stops the ring; a finished voice frees itself.
    {
        std::vector<float> l(static_cast<size_t>(kSr), 0.0f), r(static_cast<size_t>(kSr), 0.0f);
        h.hit(1.0f, 110, 0.04f);
        h.render(l.data(), r.data(), 4800, kSr);
        h.choke(0.05f);
        h.render(l.data() + 4800, r.data() + 4800, kSr - 4800, kSr);
        CHECK(energy(l, 0.0, 0.1, kSr) > 0);
        CHECK(energy(l, 0.2, 1.0, kSr) == 0);
        CHECK(h.activeVoices() == 0);
        play(h, 1.0f, 110, 1.5, kSr); // longer than the takes
        CHECK(h.activeVoices() == 0);
    }

    // --- A gentle hit on an open hat that is ringing adds to it: the ring does not drop.
    {
        double e[3];
        for (int mode = 0; mode < 3; ++mode) {
            h.choke(0.005f);
            std::vector<float> l(static_cast<size_t>(kSr), 0.0f), r(static_cast<size_t>(kSr), 0.0f);
            h.render(l.data(), r.data(), 4800, kSr);
            h.hit(1.0f, 115, 0.04f, true);
            h.render(l.data(), r.data(), 9600, kSr);
            if (mode > 0)
                h.hit(1.0f, 25, 0.04f, mode == 1);
            h.render(l.data() + 9600, r.data() + 9600, 9600, kSr);
            e[mode] = energy(l, 0.27, 0.4, kSr);
        }
        std::printf("soft hit on a ringing open hat: %+.2f dB (was %+.2f dB)\n",
            10 * std::log10(e[1] / e[0]), 10 * std::log10(e[2] / e[0]));
        CHECK(e[1] > e[0] * 0.9);
        CHECK(e[2] < e[0] * 0.5);
        // Hard hits in a row don't pile up.
        h.choke(0.005f);
        play(h, 0.0f, 1, 0.1, kSr);
        h.choke(0.005f);
        std::vector<float> l(4800), r(4800);
        double one = 0, many = 0;
        for (int i = 0; i < 24; ++i) {
            std::fill(l.begin(), l.end(), 0.0f);
            std::fill(r.begin(), r.end(), 0.0f);
            h.hit(1.0f, 120, 0.04f, true);
            h.render(l.data(), r.data(), 4800, kSr);
            CHECK(h.activeVoices() <= 4);
            (i == 0 ? one : many) = energy(l, 0.0, 0.1, kSr);
        }
        std::printf("24 hard hits in a row: last %+.2f dB against the first\n", 10 * std::log10(many / one));
        CHECK(many < one * 2.5);
        h.choke(0.005f);
        h.render(l.data(), r.data(), 4800, kSr);
    }

    // --- Another device rate gives the same hat.
    {
        const double a = energy(play(h, 1.0f, 110, 0.4, 48000), 0.05, 0.35, 48000) / 48000.0;
        const double b = energy(play(h, 1.0f, 110, 0.4, 44100), 0.05, 0.35, 44100) / 44100.0;
        std::printf("open at 44.1 kHz vs 48 kHz: %.2f dB\n", 10 * std::log10(b / a));
        CHECK(std::fabs(10 * std::log10(b / a)) < 1.0);
    }

    // --- Takes read from WAV files in the kit folder (16-bit stereo, 24-bit mono).
    {
        const char* tmp = std::getenv("TMPDIR");
        const std::string dir = tmp ? tmp : "/tmp";
        std::vector<uint8_t> d2 = makeModel(false, "hyb_test_");
        auto m2 = HybridHatModel::load(d2.data(), d2.size(), err);
        std::string e;
        CHECK(!m2->loadAudio(dir + "/hyb_test_no_such_folder", e));
        e.clear();
        std::vector<float> x = noise(len, 9u);
        writeWav(dir + "/hyb_test_take0P.wav", x, 2, 16);
        writeWav(dir + "/hyb_test_take0F.wav", x, 2, 24);
        writeWav(dir + "/hyb_test_take1P.wav", x, 1, 24);
        writeWav(dir + "/hyb_test_take1F.wav", x, 2, 16);
        CHECK(m2->loadAudio(dir, e));
        if (!e.empty())
            std::printf("loadAudio: %s\n", e.c_str());
        CHECK(m2->hasAudio());
        CHECK(m2->take(0).pcm.size() == m2->take(1).pcm.size());
        bool same = !m2->take(0).pcm.empty();
        for (size_t i = 0; same && i < m2->take(0).pcm.size(); ++i)
            same = std::abs(int(m2->take(0).pcm[i]) - int(m2->take(1).pcm[i])) <= 1;
        CHECK(same); // 16-bit and 24-bit files of the same audio
        CHECK(m2->take(2).pcm.size() > 1 && m2->take(2).pcm[0] == m2->take(2).pcm[1]); // mono on both sides
    }

    // --- A model that records its takes from the kit (HatRecorder.h), with a stand-in synth:
    // steady noise while a note is held, at the velocity's level.
    {
        std::vector<uint8_t> b = makeModel(false);
        b[4] = 2;                                  // version 2
        const size_t takesAt = 36 + 4 * (kBands + 1) + 8 + size_t(kLevels) * 2 * kFrames * kBands;
        b.resize(takesAt);
        b[32] = 0;                                 // no takes in the file
        putF(b, 0.0f);                             // trim dB
        putF(b, 1.0f);                             // seconds per take at most
        put32(b, 2);
        for (int o = 0; o < 2; ++o) {
            put32(b, uint32_t(42 + 4 * o));
            put32(b, o == 0 ? 0xFFFFFFFFu : 20u);
            put32(b, 2);
            put32(b, 2);
            for (uint8_t v : {uint8_t(30), uint8_t(40), uint8_t(100), uint8_t(110)})
                b.push_back(v);
        }
        auto rec = HybridHatModel::load(b.data(), b.size(), err);
        CHECK(rec != nullptr);
        if (rec) {
            CHECK(rec->needsRecording() && !rec->hasAudio());
            struct Fake {
                int note = -1, vel = 0, lastCc = -1, hits = 0;
                uint32_t seed = 1;
                void allSoundOff() { note = -1; }
                void cc(int, int n, int v) { if (n == 4) lastCc = v; }
                void noteOn(int, int n, int v) { note = n; vel = v; hits++; }
                void noteOff(int, int, int) {}
                void renderBlock(float** bufs, size_t n, int) {
                    for (size_t i = 0; i < n; ++i)
                        for (int c = 0; c < 2; ++c) {
                            seed = seed * 1664525u + 1013904223u;
                            // the level a steady band reads as kTop, times the kit's velocity curve
                            bufs[c][i] = note < 0 ? 0.0f : (float(seed >> 8) / 8388608.0f - 1.0f) * 0.09f * float(vel * vel) / (127.0f * 127.0f);
                        }
                }
            } fake;
            const int made = recordHatTakes(fake, *rec, 1, 256);
            CHECK(made == 8 && fake.hits == 8 && fake.lastCc == 20);
            CHECK(rec->hasAudio() && rec->takeCount() == 8);
            CHECK(rec->takesOf(0, 0).size() == 2 && rec->takesOf(1, 1).size() == 2);
            // Soft and hard takes measure the same once the velocity is divided out.
            const float a = rec->takeDb(rec->take(rec->takesOf(0, 0)[0]), 40, 3), c = rec->takeDb(rec->take(rec->takesOf(0, 1)[0]), 40, 3);
            std::printf("recorded take level: soft %.1f dB, hard %.1f dB\n", a, c);
            CHECK(std::fabs(a - c) < 1.5f);
            HybridHat h2;
            h2.setModel(rec.get());
            CHECK(h2.active());
            // Whatever level the kit played at, the hat comes out at the model's level and decay.
            std::vector<float> l = play(h2, 1.0f, 127, 0.5, kSr);
            const double d2 = 10 * std::log10(energy(l, 0.04, 0.06, kSr) / energy(l, 0.14, 0.16, kSr));
            std::printf("recorded hybrid, open: falls %.1f dB in 0.1 s (model %.1f)\n", d2, kOpenRate * 0.1);
            CHECK(std::fabs(d2 - kOpenRate * 0.1) < 2.0);
        }
        // A recipe for a kit that stays silent leaves the hat off.
        auto quiet = HybridHatModel::load(b.data(), b.size(), err);
        struct Silent {
            void allSoundOff() {}
            void cc(int, int, int) {}
            void noteOn(int, int, int) {}
            void noteOff(int, int, int) {}
            void renderBlock(float** bufs, size_t n, int) { for (int c = 0; c < 2; ++c) std::fill(bufs[c], bufs[c] + n, 0.0f); }
        } silent;
        CHECK(recordHatTakes(silent, *quiet, 1, 256) == 0);
        CHECK(!quiet->hasAudio());
    }

    if (failures)
        std::printf("hybrid_hat_test: %d failure(s)\n", failures);
    else
        std::printf("hybrid_hat_test: all passed\n");
    return failures ? 1 : 0;
}
