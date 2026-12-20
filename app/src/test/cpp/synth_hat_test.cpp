// Host tests for the synthesised hi-hat (SynthHat): loads the shipped
// Salamander model, checks openness, velocity, choke, hand-over, rates.
// Writes WAVs to $TMPDIR (synth_hat_*.wav) for listening.
// Run with: sh app/src/test/cpp/run.sh

#include "SynthHat.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

static int failures = 0;
#define CHECK(cond)                                                                    \
    do {                                                                               \
        if (!(cond)) {                                                                 \
            std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);               \
            ++failures;                                                                \
        }                                                                              \
    } while (0)

static std::vector<float> renderHit(SynthHat& h, float open, int vel, int sr, int frames, int block = 192)
{
    std::vector<float> l(size_t(frames), 0.0f), r(size_t(frames), 0.0f);
    h.hit(open, vel, 0.04f);
    for (int done = 0; done < frames; done += block) {
        const int n = std::min(block, frames - done);
        h.render(l.data() + done, r.data() + done, n, sr);
    }
    return l;
}

static double energy(const std::vector<float>& x, double t0, double t1, int sr)
{
    double s = 0;
    for (size_t i = size_t(t0 * sr); i < size_t(t1 * sr) && i < x.size(); ++i)
        s += double(x[i]) * x[i];
    return s;
}

// Tail-to-attack energy, averaged over several hits (each hit varies a little, like real takes).
static double tailRatio(SynthHat& h, float open, int vel, int sr, double t0, double t1, int hits = 8)
{
    double sum = 0;
    for (int i = 0; i < hits; ++i) {
        auto x = renderHit(h, open, vel, sr, int(t1 * sr) + 1);
        sum += std::log(energy(x, t0, t1, sr) / energy(x, 0, 0.05, sr) + 1e-30);
    }
    return std::exp(sum / hits);
}

static void writeWav(const std::string& path, const std::vector<float>& x, int sr)
{
    std::ofstream f(path, std::ios::binary);
    auto u32 = [&](uint32_t v) { f.write(reinterpret_cast<const char*>(&v), 4); };
    auto u16 = [&](uint16_t v) { f.write(reinterpret_cast<const char*>(&v), 2); };
    f.write("RIFF", 4);
    u32(uint32_t(36 + x.size() * 2));
    f.write("WAVEfmt ", 8);
    u32(16); u16(1); u16(1); u32(uint32_t(sr)); u32(uint32_t(sr * 2)); u16(2); u16(16);
    f.write("data", 4);
    u32(uint32_t(x.size() * 2));
    for (float v : x) {
        const int s = int(std::lround(std::max(-1.0f, std::min(1.0f, v)) * 32767.0f));
        u16(uint16_t(int16_t(s)));
    }
}

int main()
{
    std::ifstream in("../../main/assets/hats/salamander.hat", std::ios::binary);
    std::vector<uint8_t> data((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    CHECK(data.size() > 1000);
    std::string err;
    auto model = SynthHatModel::load(data.data(), data.size(), err);
    CHECK(model != nullptr);
    if (!model) {
        std::printf("load failed: %s\n", err.c_str());
        return 1;
    }
    CHECK(model->levels() == 33); // 9 recorded openings, 3 time-blended ones between each pair
    CHECK(model->bands() == 32);

    // Damaged data is refused, not read past.
    {
        std::string e2;
        CHECK(!SynthHatModel::load(data.data(), data.size() - 1, e2));
        CHECK(!SynthHatModel::load(data.data(), 20, e2));
        std::vector<uint8_t> bad(data);
        bad[0] = 'X';
        CHECK(!SynthHatModel::load(bad.data(), bad.size(), e2));
    }

    SynthHat h;
    h.setModel(model.get());
    const int sr = 48000;

    // Open rings much longer than closed; halfway is in between.
    auto closed = renderHit(h, 0.0f, 110, sr, sr * 3);
    auto half = renderHit(h, 0.5f, 110, sr, sr * 3);
    auto open = renderHit(h, 1.0f, 110, sr, sr * 3);
    for (float v : open)
        CHECK(std::isfinite(v));
    const double ce = tailRatio(h, 0.0f, 110, sr, 0.3, 1.0);
    const double he = tailRatio(h, 0.5f, 110, sr, 0.3, 1.0);
    const double oe = tailRatio(h, 1.0f, 110, sr, 0.3, 1.0);
    std::printf("tail/attack energy: closed %.3g half %.3g open %.3g\n", ce, he, oe);
    CHECK(ce < he && he < oe);
    CHECK(ce < 1e-3);
    CHECK(oe > 0.3);

    // Every opening in between is its own hat: the tail grows steadily with the
    // pedal up to semi-open 6. (Salamander's last openings ring about as long,
    // and its open hit has the strongest attack, so tail/attack dips there.)
    double last = -1;
    for (int i = 0; i <= 16; ++i) {
        const double t = tailRatio(h, float(i) / 16.0f, 110, sr, 0.15, 0.5, 6);
        if (i <= 12)
            CHECK(t > last * 0.7); // allow take-to-take wobble, no jumps back
        else
            CHECK(t > 0.5);
        last = std::max(last, t);
    }

    // Peak level sensible (Salamander's own hat at -15 dB peaks around -16 dBFS when hit hard).
    float pk = 0;
    for (float v : open)
        pk = std::max(pk, std::fabs(v));
    std::printf("open hard peak %.3f\n", pk);
    CHECK(pk > 0.02f && pk < 1.0f);

    // Hits differ from each other (not one recording replayed), by a few dB at most.
    {
        auto a = renderHit(h, 0.6f, 100, sr, sr / 2);
        auto b = renderHit(h, 0.6f, 100, sr, sr / 2);
        double diff = 0, ref = 0;
        for (size_t i = 0; i < a.size(); ++i) {
            diff += double(a[i] - b[i]) * (a[i] - b[i]);
            ref += double(a[i]) * a[i];
        }
        CHECK(diff > 0.1 * ref);
        const double la = 10 * std::log10(energy(a, 0, 0.5, sr)), lb = 10 * std::log10(energy(b, 0, 0.5, sr));
        CHECK(std::fabs(la - lb) < 6.0);
    }

    // Softer hits are quieter.
    auto soft = renderHit(h, 1.0f, 40, sr, sr / 2);
    CHECK(energy(soft, 0, 0.5, sr) < 0.3 * energy(open, 0, 0.5, sr));

    // The foot closing the hat stops the ring.
    {
        std::vector<float> l(size_t(sr), 0.0f), r(size_t(sr), 0.0f);
        h.hit(1.0f, 110, 0.04f);
        h.render(l.data(), r.data(), sr / 4, sr);
        h.choke(0.05f);
        h.render(l.data() + sr / 4, r.data() + sr / 4, sr / 4, sr);
        CHECK(h.activeVoices() == 0);
        CHECK(energy(l, 0.32, 0.5, sr) == 0.0);
    }

    // A new hit with the pedal closing hands over from the last; the voices stay bounded.
    for (int i = 0; i < 10; ++i) {
        std::vector<float> l(256), r(256);
        h.hit(0.8f, 100, 0.04f);
        h.render(l.data(), r.data(), 256, sr);
        CHECK(h.activeVoices() <= 4);
    }
    h.choke(0.01f);
    renderHit(h, 0.0f, 1, sr, sr / 10);

    // A gentle hit on an open hat that is ringing adds to it: the ring does not drop.
    // (Averaged over hits, as each one varies.)
    {
        double alone = 0, added = 0, damped = 0;
        for (int n = 0; n < 6; ++n) {
            for (int mode = 0; mode < 3; ++mode) {
                h.choke(0.005f);
                std::vector<float> l(size_t(sr), 0.0f), r(size_t(sr), 0.0f);
                h.render(l.data(), r.data(), sr / 10, sr);
                h.hit(1.0f, 115, 0.04f, true);
                h.render(l.data(), r.data(), sr * 3 / 10, sr);
                if (mode > 0)
                    h.hit(1.0f, 25, 0.04f, mode == 1);
                h.render(l.data() + sr * 3 / 10, r.data() + sr * 3 / 10, sr * 3 / 10, sr);
                (mode == 0 ? alone : mode == 1 ? added : damped) += energy(l, 0.4, 0.6, sr);
            }
        }
        std::printf("soft hit on a ringing open hat: %+.2f dB (was %+.2f dB)\n",
            10 * std::log10(added / alone), 10 * std::log10(damped / alone));
        CHECK(added > alone * 0.9);
        CHECK(damped < alone * 0.5);
    }
    // Hard hits in a row on a ringing hat don't pile up.
    {
        h.choke(0.005f);
        renderHit(h, 0.0f, 1, sr, sr / 10);
        float one = 0, many = 0;
        std::vector<float> l(size_t(sr / 8)), r(size_t(sr / 8));
        for (int i = 0; i < 24; ++i) {
            std::fill(l.begin(), l.end(), 0.0f);
            std::fill(r.begin(), r.end(), 0.0f);
            h.hit(1.0f, 120, 0.04f, true);
            h.render(l.data(), r.data(), sr / 8, sr);
            CHECK(h.activeVoices() <= 4);
            double e = 0;
            for (float v : l)
                e += double(v) * v;
            (i == 0 ? one : many) = float(e);
        }
        std::printf("24 hard hits in a row: last %+.2f dB against the first\n", 10 * std::log10(many / one));
        CHECK(many < one * 2.5f);
        h.choke(0.005f);
        renderHit(h, 0.0f, 1, sr, sr / 10);
    }

    // Other output rates play the same hat (time scale kept).
    const double r44 = tailRatio(h, 1.0f, 110, 44100, 0.3, 1.0);
    std::printf("open at 44.1 kHz: %.3g (48 kHz %.3g)\n", r44, oe);
    CHECK(r44 > oe * 0.5 && r44 < oe * 2.0);

    // Off: nothing.
    h.setModel(nullptr);
    {
        std::vector<float> l(512, 0.0f), r(512, 0.0f);
        h.hit(1.0f, 127, 0.04f);
        h.render(l.data(), r.data(), 512, sr);
        CHECK(energy(l, 0, 1, sr) == 0.0);
    }

    // A groove to listen to: 8ths at 100 bpm, pedal opening over 8 bars and closing over 8.
    {
        h.setModel(model.get());
        const int step = sr * 60 / 100 / 2, hits = 128;
        std::vector<float> l(size_t(step * hits + sr), 0.0f), r(l.size(), 0.0f);
        for (int i = 0; i < hits; ++i) {
            const float ph = float(i) / float(hits - 1);
            h.hit(1.0f - std::fabs(2 * ph - 1), i % 2 ? 70 : 110, 0.15f);
            h.render(l.data() + size_t(i) * step, r.data() + size_t(i) * step, step, sr);
        }
        const char* tmp = std::getenv("TMPDIR");
        const std::string dir = tmp ? tmp : "/tmp";
        writeWav(dir + "/synth_hat_groove.wav", l, sr);
        writeWav(dir + "/synth_hat_open.wav", open, sr);
    }

    // Every shipped model loads, and its open hat rings longer than its closed one.
    for (const char* name : { "big-rusty", "unruly", "swirly", "virtuosity", "naked", "sams-sonor", "sm-drums" }) {
        std::ifstream f2(std::string("../../main/assets/hats/") + name + ".hat", std::ios::binary);
        std::vector<uint8_t> d2((std::istreambuf_iterator<char>(f2)), std::istreambuf_iterator<char>());
        std::string e2;
        auto m2 = SynthHatModel::load(d2.data(), d2.size(), e2);
        CHECK(m2 != nullptr);
        if (!m2) {
            std::printf("%s: %s\n", name, e2.c_str());
            continue;
        }
        double tail[2] = { 0, 0 }, peak[2] = { 0, 0 };
        for (int o = 0; o < 2; ++o) {
            SynthHat h2;
            h2.setModel(m2.get());
            h2.hit(float(o), 110, 0.04f);
            const size_t ns = size_t(sr);
            std::vector<float> l2(ns), r2(ns);
            for (int i = 0; i < sr; i += 192)
                h2.render(l2.data() + i, r2.data() + i, std::min(192, sr - i), sr);
            for (int i = 0; i < sr; ++i) {
                CHECK(std::isfinite(l2[size_t(i)]));
                peak[o] = std::max(peak[o], double(std::fabs(l2[size_t(i)])));
                if (i >= sr / 4)
                    tail[o] += double(l2[size_t(i)]) * l2[size_t(i)];
            }
        }
        std::printf("%s: peak closed %.3f open %.3f, energy after 0.25 s closed %.2e open %.2e\n", name, peak[0],
                    peak[1], tail[0], tail[1]);
        CHECK(peak[0] > 0.01 && peak[0] < 1.0 && peak[1] > 0.01 && peak[1] < 1.0);
        CHECK(tail[1] > 10 * tail[0]);
    }

    if (failures)
        std::printf("synth_hat_test: %d failure(s)\n", failures);
    else
        std::printf("synth_hat_test: all passed\n");
    return failures ? 1 : 0;
}
