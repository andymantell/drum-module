// Host tests for ConvReverb (impulse-response reverb) and its use in DrumFx.
// Run via run.sh.
#include "ConvReverb.h"
#include "DrumFx.h"

#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <random>
#include <string>
#include <thread>
#include <vector>

static int failures = 0;
#define CHECK(cond, ...)                                     \
    do {                                                     \
        if (!(cond)) {                                       \
            std::printf("FAIL %s:%d: ", __FILE__, __LINE__); \
            std::printf(__VA_ARGS__);                        \
            std::printf("\n");                               \
            ++failures;                                      \
        }                                                    \
    } while (0)

static std::string tmpPath(const char* name)
{
    const char* d = std::getenv("TMPDIR");
    return std::string(d ? d : "/tmp") + "/" + name;
}

// Writes a .wav: bits 16/24 PCM, or 32 = float. extensible = WAVE_FORMAT_EXTENSIBLE header.
static void writeWav(const std::string& path, const std::vector<float>& l, const std::vector<float>* r, int rate,
                     int bits, bool extensible = false)
{
    const int ch = r ? 2 : 1;
    const int bytes = bits / 8;
    const uint32_t dataSize = uint32_t(l.size() * size_t(ch * bytes));
    const uint32_t fmtSize = extensible ? 40 : 16;
    FILE* f = std::fopen(path.c_str(), "wb");
    auto u32 = [&](uint32_t v) { std::fwrite(&v, 4, 1, f); };
    auto u16 = [&](uint16_t v) { std::fwrite(&v, 2, 1, f); };
    std::fwrite("RIFF", 1, 4, f);
    u32(4 + 8 + fmtSize + 8 + 10 + 8 + dataSize);
    std::fwrite("WAVE", 1, 4, f);
    std::fwrite("fmt ", 1, 4, f);
    u32(fmtSize);
    const uint16_t fmt = bits == 32 ? 3 : 1;
    u16(extensible ? 0xFFFE : fmt);
    u16(uint16_t(ch));
    u32(uint32_t(rate));
    u32(uint32_t(rate * ch * bytes));
    u16(uint16_t(ch * bytes));
    u16(uint16_t(bits));
    if (extensible) {
        u16(22);
        u16(uint16_t(bits));
        u32(3);
        u16(fmt);
        const unsigned char guid[14] = { 0, 0, 0, 0, 0x10, 0, 0x80, 0, 0, 0xAA, 0, 0x38, 0x9B, 0x71 };
        std::fwrite(guid, 1, 14, f);
    }
    // An odd-sized chunk the reader must skip (with its pad byte).
    std::fwrite("junk", 1, 4, f);
    u32(9);
    const char junk[10] = "abcdefghi";
    std::fwrite(junk, 1, 10, f);
    std::fwrite("data", 1, 4, f);
    u32(dataSize);
    for (size_t i = 0; i < l.size(); ++i) {
        for (int c = 0; c < ch; ++c) {
            const float v = c == 0 ? l[i] : (*r)[i];
            if (bits == 32) {
                std::fwrite(&v, 4, 1, f);
            } else if (bits == 16) {
                const int16_t s = int16_t(std::lround(std::max(-1.0f, std::min(v, 0.99997f)) * 32767.0f));
                std::fwrite(&s, 2, 1, f);
            } else {
                const int32_t s = int32_t(std::lround(std::max(-1.0f, std::min(v, 0.9999999f)) * 8388607.0f));
                const unsigned char b[3] = { uint8_t(s), uint8_t(s >> 8), uint8_t(s >> 16) };
                std::fwrite(b, 1, 3, f);
            }
        }
    }
    std::fclose(f);
}

// Decaying noise "room": a direct sound then a tail with RT60 `rt` seconds.
static void makeIr(int rate, double rt, int frames, std::vector<float>& l, std::vector<float>& r, unsigned seed)
{
    std::mt19937 g(seed);
    std::normal_distribution<float> n(0.0f, 0.2f);
    l.assign(size_t(frames), 0.0f);
    r.assign(size_t(frames), 0.0f);
    const int pre = rate / 200; // 5 ms of measurement delay to be trimmed
    l[size_t(pre)] = 0.9f;
    r[size_t(pre)] = 0.8f;
    for (int i = pre + rate / 1000; i < frames; ++i) {
        const float env = float(std::pow(10.0, -3.0 * double(i - pre) / (rt * rate)));
        l[size_t(i)] = n(g) * env;
        r[size_t(i)] = n(g) * env;
    }
}

static void testReadWav()
{
    std::vector<float> l(1000), r(1000);
    for (int i = 0; i < 1000; ++i) {
        l[size_t(i)] = 0.5f * std::sin(0.01f * float(i));
        r[size_t(i)] = -0.25f * std::cos(0.02f * float(i));
    }
    struct Case { int bits; bool stereo, ext; float tol; };
    for (Case c : { Case { 16, false, false, 1e-4f }, Case { 24, true, false, 1e-6f }, Case { 32, true, false, 0.0f },
                    Case { 24, true, true, 1e-6f } }) {
        const std::string p = tmpPath("conv_test_read.wav");
        writeWav(p, l, c.stereo ? &r : nullptr, 44100, c.bits, c.ext);
        ConvReverb::Wav w;
        std::string err;
        const bool ok = ConvReverb::readWav(p, w, err);
        CHECK(ok, "readWav %d-bit failed: %s", c.bits, err.c_str());
        if (!ok)
            continue;
        CHECK(w.sampleRate == 44100 && w.left.size() == 1000 && w.right.size() == 1000, "readWav %d-bit shape", c.bits);
        float e = 0;
        for (size_t i = 0; i < 1000; ++i) {
            e = std::max(e, std::fabs(w.left[i] - l[i]));
            e = std::max(e, std::fabs(w.right[i] - (c.stereo ? r[i] : l[i])));
        }
        CHECK(e <= c.tol, "readWav %d-bit error %g", c.bits, double(e));
    }
    ConvReverb::Wav w;
    std::string err;
    CHECK(!ConvReverb::readWav(tmpPath("does-not-exist.wav"), w, err), "missing file accepted");
}

static void testResample()
{
    // 1 kHz sine at 44.1 kHz -> 48 kHz and -> 96 kHz: same frequency and level.
    for (int to : { 48000, 96000, 22050 }) {
        std::vector<float> x(44100);
        for (size_t i = 0; i < x.size(); ++i)
            x[i] = std::sin(2.0f * 3.14159265f * 1000.0f * float(i) / 44100.0f);
        const std::vector<float> y = ConvReverb::resample(x, 44100, to);
        CHECK(std::abs(long(y.size()) - long(to)) <= 1, "resample length %zu for %d", y.size(), to);
        double err = 0;
        for (size_t j = size_t(to) / 10; j < y.size() - size_t(to) / 10; ++j) {
            const double want = std::sin(2.0 * 3.14159265358979 * 1000.0 * double(j) / to);
            err = std::max(err, std::fabs(double(y[j]) - want));
        }
        CHECK(err < 0.01, "resample to %d: max error %g", to, err);
    }
}

// Direct (slow) convolution, reference for the FFT convolver.
static std::vector<float> convolve(const std::vector<float>& x, const std::vector<float>& h, size_t len)
{
    std::vector<float> y(len, 0.0f);
    for (size_t i = 0; i < len && i < x.size(); ++i) {
        if (x[i] == 0.0f)
            continue;
        for (size_t k = 0; k < h.size() && i + k < len; ++k)
            y[i + k] += x[i] * h[k];
    }
    return y;
}

static void testOfflineMatchesDirect()
{
    std::vector<float> il, ir;
    makeIr(48000, 0.4, 24000, il, ir, 1);
    const std::string p = tmpPath("conv_test_ir.wav");
    writeWav(p, il, &ir, 48000, 32);
    ConvReverb::Wav w;
    std::string err;
    ConvReverb::readWav(p, w, err);
    std::vector<float> hl, hr;
    ConvReverb::prepare(w, 48000, hl, hr);
    CHECK(hl.size() < il.size() && hl.size() > il.size() - 48000 / 100, "leading silence trimmed (%zu)", hl.size());
    double e = 0;
    for (size_t i = 0; i < hl.size(); ++i)
        e += double(hl[i]) * hl[i] + double(hr[i]) * hr[i];
    CHECK(std::fabs(e / 2.0 - 1.0) < 1e-3, "IR normalised to unit energy: %g", e / 2.0);

    ConvReverb c;
    CHECK(c.loadNow(p, 48000, err), "loadNow: %s", err.c_str());
    CHECK(c.tailFrames() == int(hl.size()), "tailFrames %d vs %zu", c.tailFrames(), hl.size());
    // Sparse input in odd block sizes.
    const size_t len = 60000;
    std::vector<float> xl(len, 0.0f), xr(len, 0.0f);
    std::mt19937 g(7);
    std::uniform_real_distribution<float> u(-1.0f, 1.0f);
    for (size_t i = 0; i < len; i += 97) {
        xl[i] = u(g);
        xr[i] = u(g);
    }
    std::vector<float> yl, yr;
    const int blocks[] = { 48, 37, 1024, 300, 1, 512, 128 };
    size_t pos = 0;
    int b = 0;
    std::vector<float> ol(ConvReverb::kMaxBlock), orr(ConvReverb::kMaxBlock);
    while (pos < len) {
        const int n = int(std::min<size_t>(size_t(blocks[b++ % 7]), len - pos));
        c.process(&xl[pos], &xr[pos], ol.data(), orr.data(), n, 48000);
        yl.insert(yl.end(), ol.begin(), ol.begin() + n);
        yr.insert(yr.end(), orr.begin(), orr.begin() + n);
        pos += size_t(n);
    }
    const std::vector<float> rl = convolve(xl, hl, len), rr = convolve(xr, hr, len);
    double maxErr = 0, peak = 0;
    for (size_t i = 0; i < len; ++i) {
        maxErr = std::max(maxErr, double(std::fabs(yl[i] - rl[i])));
        maxErr = std::max(maxErr, double(std::fabs(yr[i] - rr[i])));
        peak = std::max(peak, double(std::fabs(rl[i])));
    }
    CHECK(maxErr < 1e-4 * std::max(1.0, peak), "FFT convolution error %g (peak %g)", maxErr, peak);
}

// Waits (running silent audio blocks) until the background load is active.
static bool waitReady(ConvReverb& c, int rate, int block, int timeoutMs = 10000)
{
    std::vector<float> z(size_t(block), 0.0f), l(static_cast<size_t>(block)), r(static_cast<size_t>(block));
    const auto t0 = std::chrono::steady_clock::now();
    while (std::chrono::steady_clock::now() - t0 < std::chrono::milliseconds(timeoutMs)) {
        if (c.process(z.data(), z.data(), l.data(), r.data(), block, rate) && c.status() == "ready")
            return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    return false;
}

static void testBackgroundLoadAndRates()
{
    std::vector<float> il, ir;
    makeIr(44100, 1.0, 44100 * 2, il, ir, 2);
    const std::string p = tmpPath("conv_test_ir44.wav");
    writeWav(p, il, &ir, 44100, 24);
    ConvReverb::Wav w;
    std::string err;
    ConvReverb::readWav(p, w, err);

    ConvReverb c;
    c.setImpulseFile(p);
    // 48-frame blocks, like the direct USB driver: the tail runs on the helper thread.
    CHECK(waitReady(c, 48000, 48), "background load never became ready (status '%s')", c.status().c_str());
    {
        std::vector<float> hl, hr;
        ConvReverb::prepare(w, 48000, hl, hr);
        CHECK(c.tailFrames() == int(hl.size()), "tailFrames %d vs %zu at 48k", c.tailFrames(), hl.size());
        // Let the switch-over crossfade finish, then send an impulse.
        std::vector<float> z(48, 0.0f), ol(48), orr(48), yl, yr;
        for (int i = 0; i < 100; ++i)
            c.process(z.data(), z.data(), ol.data(), orr.data(), 48, 48000);
        std::vector<float> x(48, 0.0f);
        x[0] = 1.0f;
        const size_t want = hl.size();
        while (yl.size() < want) {
            c.process(yl.empty() ? x.data() : z.data(), yl.empty() ? x.data() : z.data(), ol.data(), orr.data(), 48, 48000);
            yl.insert(yl.end(), ol.begin(), ol.end());
            yr.insert(yr.end(), orr.begin(), orr.end());
            if ((yl.size() / 48) % 64 == 0)
                std::this_thread::sleep_for(std::chrono::microseconds(500)); // let the helper run
        }
        double err2 = 0;
        for (size_t i = 0; i < want; ++i)
            err2 = std::max(err2, double(std::fabs(yl[i] - hl[i])) + std::fabs(yr[i] - hr[i]));
        CHECK(err2 < 1e-4, "impulse response through the background convolver differs by %g", err2);
    }

    // Sample-rate change: the loader rebuilds for 96 kHz.
    {
        std::vector<float> z(256, 0.0f), l(256), r(256);
        c.process(z.data(), z.data(), l.data(), r.data(), 256, 96000);
        bool rebuilt = false;
        for (int i = 0; i < 2000 && !rebuilt; ++i) {
            c.process(z.data(), z.data(), l.data(), r.data(), 256, 96000);
            std::vector<float> hl, hr;
            rebuilt = c.tailFrames() > 96000 * 3 / 2;
            std::this_thread::sleep_for(std::chrono::milliseconds(2));
        }
        CHECK(rebuilt, "IR not rebuilt after the rate changed to 96 kHz (tail %d)", c.tailFrames());
    }

    // Clearing and bad files.
    c.setImpulseFile("");
    for (int i = 0; i < 300 && c.tailFrames() != 0; ++i) {
        std::vector<float> z(256, 0.0f), l(256), r(256);
        c.process(z.data(), z.data(), l.data(), r.data(), 256, 96000);
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    CHECK(c.tailFrames() == 0, "IR not cleared");
    c.setImpulseFile(tmpPath("does-not-exist.wav"));
    for (int i = 0; i < 300 && c.status().rfind("error", 0) != 0; ++i)
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    CHECK(c.status().rfind("error", 0) == 0, "missing file status '%s'", c.status().c_str());
}

// Swapping IRs quickly while audio runs: no crash, leak (ASan) or non-finite output.
static void testRapidSwaps()
{
    std::vector<std::string> paths;
    for (int k = 0; k < 3; ++k) {
        std::vector<float> il, ir;
        makeIr(48000, 0.3 + 0.4 * k, 48000 * (k + 1) / 2, il, ir, unsigned(10 + k));
        paths.push_back(tmpPath(("conv_test_swap" + std::to_string(k) + ".wav").c_str()));
        writeWav(paths.back(), il, &ir, 48000, 16);
    }
    ConvReverb c;
    std::mt19937 g(3);
    std::uniform_real_distribution<float> u(-0.5f, 0.5f);
    std::vector<float> xl(64), xr(64), l(64), r(64);
    bool finiteOut = true;
    for (int b = 0; b < 6000; ++b) {
        if (b % 150 == 0)
            c.setImpulseFile(paths[size_t(b / 150) % 3]);
        for (int i = 0; i < 64; ++i) {
            xl[size_t(i)] = u(g);
            xr[size_t(i)] = u(g);
        }
        c.process(xl.data(), xr.data(), l.data(), r.data(), 64, 48000);
        for (int i = 0; i < 64; ++i)
            finiteOut = finiteOut && std::isfinite(l[size_t(i)]) && std::fabs(l[size_t(i)]) < 100.0f;
        if (b % 8 == 0)
            std::this_thread::sleep_for(std::chrono::microseconds(300));
    }
    CHECK(finiteOut, "non-finite or huge output during IR swaps");
}

// DrumFx with the IR as reverb source: level matches the algorithmic reverb's
// convention (Mix 50% ~ input energy) and switching sources is smooth.
static void testDrumFxImpulse()
{
    std::vector<float> il, ir;
    makeIr(48000, 1.2, 48000 * 2, il, ir, 4);
    const std::string p = tmpPath("conv_test_fx.wav");
    writeWav(p, il, &ir, 48000, 24);

    auto fx = std::make_unique<DrumFx>();
    std::string err;
    CHECK(fx->loadImpulseNow(p, 48000, err), "loadImpulseNow: %s", err.c_str());
    fx->setReverb(true, DrumFx::Room, 0.4f, 1.2f, 0.5f);
    fx->setReverbImpulse(true);
    for (int g = DrumFx::Kick; g < DrumFx::kNumGroups; ++g)
        fx->setSend(g, g == DrumFx::Snare ? 1.0f : 0.0f);
    const int n = 256, frames = 48000 * 4, at = n * 8;
    std::vector<float> zero(DrumFx::kMaxBlock, 0.0f), sn(DrumFx::kMaxBlock), l(DrumFx::kMaxBlock), r(DrumFx::kMaxBlock);
    std::vector<float> yl, yr;
    for (int done = 0; done < frames; done += n) {
        std::fill(sn.begin(), sn.end(), 0.0f);
        if (at >= done && at < done + n)
            sn[size_t(at - done)] = 1.0f;
        const float* g[DrumFx::kNumGroups] = { zero.data(), zero.data(), sn.data(), zero.data(), zero.data() };
        fx->process(g, g, l.data(), r.data(), n, 48000);
        yl.insert(yl.end(), l.begin(), l.begin() + n);
        yr.insert(yr.end(), r.begin(), r.begin() + n);
    }
    yl[size_t(at)] -= 1.0f;
    yr[size_t(at)] -= 1.0f;
    double e = 0;
    bool fin = true;
    for (size_t i = 0; i < yl.size(); ++i) {
        e += double(yl[i]) * yl[i] + double(yr[i]) * yr[i];
        fin = fin && std::isfinite(yl[i]) && std::isfinite(yr[i]);
    }
    CHECK(fin, "IR reverb output not finite");
    // The 120 Hz input high-pass takes a little energy; the algorithmic reverb is held to 0.6..1.6 too.
    CHECK(e / 2.0 > 0.6 && e / 2.0 < 1.6, "IR reverb energy ratio at Mix 50%%: %.2f", e / 2.0);

    // Toggle between sources with noise playing: no jumps bigger than the signal allows.
    std::mt19937 gen(5);
    std::uniform_real_distribution<float> u(-0.3f, 0.3f);
    float prevL = 0.0f, maxJump = 0.0f;
    for (int b = 0; b < 2000; ++b) {
        if (b % 100 == 0)
            fx->setReverbImpulse((b / 100) % 2 == 0);
        for (int i = 0; i < n; ++i)
            sn[size_t(i)] = 0.0f;
        sn[0] = b % 10 == 0 ? u(gen) : 0.0f;
        const float* g[DrumFx::kNumGroups] = { zero.data(), zero.data(), sn.data(), zero.data(), zero.data() };
        fx->process(g, g, l.data(), r.data(), n, 48000);
        for (int i = 0; i < n; ++i) {
            if (!std::isfinite(l[size_t(i)]))
                fin = false;
            if (i > 0 || b % 10 != 0)
                maxJump = std::max(maxJump, std::fabs(l[size_t(i)] - prevL));
            prevL = l[size_t(i)];
        }
    }
    CHECK(fin, "non-finite output while switching sources");
    CHECK(maxJump < 0.5f, "click when switching reverb source: jump %.3f", double(maxJump));
}

int main()
{
    testReadWav();
    testResample();
    testOfflineMatchesDirect();
    testBackgroundLoadAndRates();
    testRapidSwaps();
    testDrumFxImpulse();
    if (failures) {
        std::printf("conv_reverb_test: %d failure(s)\n", failures);
        return 1;
    }
    std::printf("conv_reverb_test: all passed\n");
    return 0;
}
