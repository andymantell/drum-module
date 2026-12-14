// Host tests for DrumFx (compressor + reverb). Run via run.sh.
#include "DrumFx.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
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

constexpr int kRate = 48000;
constexpr int kBlock = 256;

// Runs `frames` frames through fx. src(group, frame) gives the (mono) input of
// each group; output appended to outL/outR.
template <typename Src>
static void run(DrumFx& fx, int frames, Src src, std::vector<float>& outL, std::vector<float>& outR, int block = kBlock)
{
    std::vector<float> gl(size_t(DrumFx::kNumGroups) * DrumFx::kMaxBlock), gr(gl.size());
    const float* pl[DrumFx::kNumGroups];
    const float* pr[DrumFx::kNumGroups];
    std::vector<float> l(DrumFx::kMaxBlock), r(DrumFx::kMaxBlock);
    int done = 0;
    while (done < frames) {
        const int n = std::min(block, frames - done);
        for (int g = 0; g < DrumFx::kNumGroups; ++g) {
            float* bl = &gl[size_t(g) * DrumFx::kMaxBlock];
            float* br = &gr[size_t(g) * DrumFx::kMaxBlock];
            for (int i = 0; i < n; ++i)
                bl[i] = br[i] = src(g, done + i);
            pl[g] = bl;
            pr[g] = br;
        }
        fx.process(pl, pr, l.data(), r.data(), n, kRate);
        outL.insert(outL.end(), l.begin(), l.begin() + n);
        outR.insert(outR.end(), r.begin(), r.begin() + n);
        done += n;
    }
}

static double energy(const std::vector<float>& v, size_t from = 0, size_t to = SIZE_MAX)
{
    double e = 0;
    for (size_t i = from; i < std::min(to, v.size()); ++i)
        e += double(v[i]) * v[i];
    return e;
}

static bool finite(const std::vector<float>& v)
{
    for (float x : v)
        if (!std::isfinite(x))
            return false;
    return true;
}

static void testGroups()
{
    CHECK(DrumFx::groupForKitNote(36) == DrumFx::Kick, "kick");
    CHECK(DrumFx::groupForKitNote(38) == DrumFx::Snare, "snare");
    CHECK(DrumFx::groupForKitNote(40) == DrumFx::Snare, "snare rim");
    CHECK(DrumFx::groupForKitNote(48) == DrumFx::Toms, "tom1");
    CHECK(DrumFx::groupForKitNote(43) == DrumFx::Toms, "floor");
    CHECK(DrumFx::groupForKitNote(42) == DrumFx::Cymbals, "hh closed");
    CHECK(DrumFx::groupForKitNote(44) == DrumFx::Cymbals, "hh pedal");
    CHECK(DrumFx::groupForKitNote(51) == DrumFx::Cymbals, "ride");
    CHECK(DrumFx::groupForKitNote(56) == DrumFx::Other, "cowbell");
    CHECK(DrumFx::groupForKitNote(26) == DrumFx::Other, "26");
}

// Everything off: output is exactly the sum of the groups.
static void testBypass()
{
    auto fx = std::make_unique<DrumFx>();
    std::vector<float> l, r;
    run(*fx, 4800, [](int g, int i) { return 0.1f * float(g + 1) * std::sin(0.01f * float(i * (g + 1))); }, l, r);
    double maxErr = 0;
    for (int i = 0; i < 4800; ++i) {
        float sum = 0;
        for (int g = 0; g < DrumFx::kNumGroups; ++g)
            sum += 0.1f * float(g + 1) * std::sin(0.01f * float(i * (g + 1)));
        maxErr = std::max(maxErr, double(std::fabs(l[size_t(i)] - sum)));
    }
    CHECK(maxErr < 1e-6, "bypass error %g", maxErr);
    CHECK(fx->takeGainReductionDb() == 0.0f, "no GR reported when off");
}

// Compressor: steady tone 12 dB over threshold at 4:1 -> 9 dB reduction (+ makeup).
static void testCompressorStatic()
{
    auto fx = std::make_unique<DrumFx>();
    fx->setCompressor(true, -18.0f, 4.0f, 1.0f, 50.0f, 3.0f);
    const float amp = std::pow(10.0f, -6.0f / 20.0f); // peak -6 dBFS
    std::vector<float> l, r;
    // Only the kick group plays (DC-free square wave, constant peak).
    run(*fx, kRate, [&](int g, int i) { return g == DrumFx::Kick ? ((i / 50) & 1 ? amp : -amp) : 0.0f; }, l, r);
    const float outPeak = std::fabs(l.back());
    const float gainDb = 20.0f * std::log10(outPeak / amp);
    // over = 12 dB, outside the 6 dB knee: reduction = 12 * (1 - 1/4) = 9 dB, +3 makeup = -6 dB.
    CHECK(std::fabs(gainDb - (-6.0f)) < 0.1f, "static gain %.2f dB, want -6", gainDb);
    const float gr = fx->takeGainReductionDb();
    CHECK(std::fabs(gr - 9.0f) < 0.2f, "GR meter %.2f dB, want 9", gr);
    CHECK(fx->takeGainReductionDb() == 0.0f, "meter resets after read");

    // Below threshold: only makeup.
    auto fx2 = std::make_unique<DrumFx>();
    fx2->setCompressor(true, -18.0f, 4.0f, 1.0f, 50.0f, 3.0f);
    const float quiet = std::pow(10.0f, -30.0f / 20.0f);
    l.clear();
    r.clear();
    run(*fx2, kRate / 2, [&](int g, int i) { return g == DrumFx::Snare ? ((i / 50) & 1 ? quiet : -quiet) : 0.0f; }, l, r);
    const float g2 = 20.0f * std::log10(std::fabs(l.back()) / quiet);
    CHECK(std::fabs(g2 - 3.0f) < 0.05f, "below-threshold gain %.2f dB, want +3", g2);
}

// Parallel mix, sidechain high-pass, limiter and the bus peak tracker.
static void testCompressorExtras()
{
    const float amp = std::pow(10.0f, -6.0f / 20.0f);
    auto square = [&](int period) { return [=](int g, int i) { return g == DrumFx::Kick ? ((i / period) & 1 ? amp : -amp) : 0.0f; }; };
    {
        // Mix 50%: half dry (1.0) plus half wet (-6 dB = 0.501) -> 0.75 = -2.5 dB.
        auto fx = std::make_unique<DrumFx>();
        fx->setCompressor(true, -18.0f, 4.0f, 1.0f, 50.0f, 3.0f);
        fx->setCompressorExtras(0.5f, 0.0f);
        std::vector<float> l, r;
        run(*fx, kRate, square(50), l, r);
        const float gainDb = 20.0f * std::log10(std::fabs(l.back()) / amp);
        CHECK(std::fabs(gainDb - 20.0f * std::log10(0.5f + 0.5f * 0.501f)) < 0.1f, "parallel gain %.2f dB", gainDb);
    }
    {
        // A 40 Hz square (mostly low end): with a 150 Hz sidechain high-pass the
        // detector sees much less, so the reduction drops.
        float gr[2];
        for (int k = 0; k < 2; ++k) {
            auto fx = std::make_unique<DrumFx>();
            fx->setCompressor(true, -18.0f, 4.0f, 5.0f, 100.0f, 0.0f);
            fx->setCompressorExtras(1.0f, k ? 150.0f : 0.0f);
            std::vector<float> l, r;
            run(*fx, kRate, [&](int g, int i) {
                return g == DrumFx::Kick ? amp * std::sin(2.0f * 3.14159265f * 40.0f * float(i) / kRate) : 0.0f;
            }, l, r);
            gr[k] = fx->takeGainReductionDb();
        }
        CHECK(gr[0] > 6.0f && gr[1] < gr[0] - 6.0f, "sidechain HPF: GR %.1f dB without, %.1f dB with", gr[0], gr[1]);
    }
    {
        // Limiter: +6 dBFS peaks never leave above the -1 dB ceiling.
        auto fx = std::make_unique<DrumFx>();
        fx->setLimiter(true, -1.0f);
        const float hot = 2.0f;
        std::vector<float> l, r;
        run(*fx, kRate, [&](int g, int i) { return g == DrumFx::Snare ? ((i % 4800) < 20 ? hot : 0.1f * std::sin(0.01f * i)) : 0.0f; }, l, r);
        float peak = 0;
        for (float v : l)
            peak = std::max(peak, std::fabs(v));
        CHECK(peak <= std::pow(10.0f, -1.0f / 20.0f) + 1e-4f, "limiter let %.3f through", peak);
        CHECK(fx->takeLimiterReductionDb() > 6.0f, "limiter reduction not reported");
        CHECK(std::fabs(fx->busPeakDb() - 20.0f * std::log10(hot)) < 1.0f, "bus peak %.1f dB", fx->busPeakDb());
        // Off: untouched.
        auto off = std::make_unique<DrumFx>();
        l.clear();
        r.clear();
        run(*off, kRate / 4, [&](int g, int i) { return g == DrumFx::Snare && i == 100 ? hot : 0.0f; }, l, r);
        CHECK(std::fabs(l[100] - hot) < 1e-6f, "limiter off changed the signal");
    }
}

// Attack time: after a step up, the reduction reaches ~63% of its final value
// after about one attack time constant.
static void testCompressorAttack()
{
    auto fx = std::make_unique<DrumFx>();
    fx->setCompressor(true, -30.0f, 10.0f, 10.0f, 100.0f, 0.0f);
    std::vector<float> l, r;
    const float amp = 0.5f;
    const int start = kRate / 10; // let the on-fade settle first
    run(*fx, kRate / 2, [&](int g, int i) { return (g == DrumFx::Kick && i >= start) ? ((i & 1) ? amp : -amp) : 0.0f; }, l, r, 64);
    const float finalDb = 20.0f * std::log10(std::fabs(l.back()) / amp);
    const size_t at = size_t(start + 0.010 * kRate);
    const float atDb = 20.0f * std::log10(std::fabs(l[at]) / amp);
    const float ratio = atDb / finalDb;
    CHECK(ratio > 0.55f && ratio < 0.72f, "after 1 attack constant: %.2f of final reduction", ratio);
}

struct ReverbStats {
    double energyRatio; // IR energy / input energy (both channels), at Mix 50%
    double rt60;        // seconds, from the energy decay curve (-5 to -35 dB, extrapolated)
    bool finite;
};

static ReverbStats measureReverb(int type, float size, float decay, int seconds = 8)
{
    auto fx = std::make_unique<DrumFx>();
    fx->setReverb(true, type, size, decay, 0.5f);
    for (int g = DrumFx::Kick; g < DrumFx::kNumGroups; ++g)
        fx->setSend(g, g == DrumFx::Snare ? 1.0f : 0.0f);
    std::vector<float> l, r;
    // Unit impulse on the snare after the first block (sends fade in over one block).
    const int at = kBlock * 2;
    run(*fx, seconds * kRate, [&](int g, int i) { return (g == DrumFx::Snare && i == at) ? 1.0f : 0.0f; }, l, r);
    l[size_t(at)] -= 1.0f; // remove the dry impulse
    r[size_t(at)] -= 1.0f;
    ReverbStats s {};
    s.finite = finite(l) && finite(r);
    // Input energy: impulse of 1 on both channels = 2.
    s.energyRatio = (energy(l) + energy(r)) / 2.0;
    // Schroeder backward integration.
    std::vector<double> edc(l.size());
    double acc = 0;
    for (size_t i = l.size(); i-- > 0;) {
        acc += double(l[i]) * l[i] + double(r[i]) * r[i];
        edc[i] = acc;
    }
    const double total = edc[0];
    size_t t5 = 0, t35 = 0;
    for (size_t i = 0; i < edc.size(); ++i) {
        const double db = 10 * std::log10(edc[i] / total + 1e-30);
        if (!t5 && db <= -5)
            t5 = i;
        if (!t35 && db <= -35) {
            t35 = i;
            break;
        }
    }
    s.rt60 = t35 > t5 ? double(t35 - t5) / kRate * 2.0 : 0.0;
    return s;
}

static void testReverb()
{
    const char* names[] = { "Room", "Studio", "Hall", "Plate" };
    for (int type = 0; type < DrumFx::kNumReverbTypes; ++type) {
        for (float decay : { 0.5f, 1.2f, 3.0f }) {
            for (float size : { 0.0f, 0.4f, 1.0f }) {
                const ReverbStats s = measureReverb(type, size, decay, int(decay * 3) + 2);
                std::printf("  %-6s size %.1f decay %.1f s: RT60 %.2f s, energy %.2f\n", names[type], size, decay, s.rt60,
                            s.energyRatio);
                CHECK(s.finite, "reverb output not finite");
                // Cloud Seed (the built-in reverb at 48 kHz). Damping shortens the
                // decay a little; at very short settings the diffusers' own
                // smearing sets a floor (~0.6 s), so allow 50%..135%.
                CHECK(s.rt60 > decay * 0.5 && s.rt60 < decay * 1.35, "%s RT60 %.2f for decay %.1f", names[type], s.rt60,
                      decay);
                CHECK(s.energyRatio > 0.6 && s.energyRatio < 1.6, "%s energy ratio %.2f", names[type], s.energyRatio);
            }
        }
    }
}

// Sends: a group with send 0 puts nothing into the reverb.
static void testSends()
{
    auto fx = std::make_unique<DrumFx>();
    fx->setReverb(true, DrumFx::Hall, 0.5f, 2.0f, 1.0f);
    fx->setSend(DrumFx::Kick, 0.0f);
    fx->setSend(DrumFx::Snare, 1.0f);
    std::vector<float> l, r;
    run(*fx, kRate, [](int g, int i) { return (g == DrumFx::Kick && i == 0) ? 1.0f : 0.0f; }, l, r);
    l[0] -= 1.0f;
    r[0] -= 1.0f;
    CHECK(energy(l) + energy(r) < 1e-12, "kick with send 0 reached the reverb: %g", energy(l) + energy(r));

    // Other follows the average of the named sends: (0 + 1 + 0 + 0) / 4 = 0.25.
    auto fx2 = std::make_unique<DrumFx>();
    fx2->setReverb(true, DrumFx::Hall, 0.5f, 2.0f, 1.0f);
    fx2->setSend(DrumFx::Snare, 1.0f);
    std::vector<float> l2, r2, l3, r3;
    run(*fx2, kRate, [](int g, int i) { return (g == DrumFx::Other && i == kBlock * 4) ? 1.0f : 0.0f; }, l2, r2);
    auto fx3 = std::make_unique<DrumFx>();
    fx3->setReverb(true, DrumFx::Hall, 0.5f, 2.0f, 1.0f);
    fx3->setSend(DrumFx::Snare, 1.0f);
    run(*fx3, kRate, [](int g, int i) { return (g == DrumFx::Snare && i == kBlock * 4) ? 1.0f : 0.0f; }, l3, r3);
    const double ratio = std::sqrt((energy(l2, kBlock * 4 + 1) + energy(r2, kBlock * 4 + 1))
                                   / (energy(l3, kBlock * 4 + 1) + energy(r3, kBlock * 4 + 1)));
    CHECK(std::fabs(ratio - 0.25) < 0.01, "Other send ratio %.3f, want 0.25", ratio);
}

// Turning the reverb off lets the tail ring out (no click), then it stops.
static void testReverbOff()
{
    auto fx = std::make_unique<DrumFx>();
    fx->setReverb(true, DrumFx::Room, 0.4f, 1.0f, 1.0f);
    fx->setSend(DrumFx::Snare, 1.0f);
    std::vector<float> l, r;
    run(*fx, kBlock * 8, [](int g, int i) { return (g == DrumFx::Snare && i == kBlock * 2) ? 1.0f : 0.0f; }, l, r);
    fx->setReverb(false, DrumFx::Room, 0.4f, 1.0f, 1.0f);
    std::vector<float> l2, r2;
    run(*fx, kRate * 3, [](int, int) { return 0.0f; }, l2, r2);
    CHECK(energy(l2, 0, kBlock) > 0, "tail cut off when reverb turned off");
    CHECK(energy(l2, size_t(kRate * 2.5)) == 0.0, "reverb still running long after off");
    // A hit after "off" gets no reverb.
    std::vector<float> l3, r3;
    run(*fx, kRate, [](int g, int i) { return (g == DrumFx::Snare && i == 0) ? 1.0f : 0.0f; }, l3, r3);
    l3[0] -= 1.0f;
    CHECK(energy(l3) == 0.0, "hit after off reached the reverb");
}

// Parameter changes while sound plays stay finite and bounded (slider drags).
static void testParameterSweep()
{
    auto fx = std::make_unique<DrumFx>();
    fx->setCompressor(true, -20.0f, 4.0f, 5.0f, 100.0f, 6.0f);
    fx->setSend(DrumFx::Snare, 0.8f);
    fx->setSend(DrumFx::Cymbals, 0.5f);
    std::vector<float> l, r;
    uint32_t seed = 1;
    for (int step = 0; step < 200; ++step) {
        fx->setReverb(step % 7 != 0, step % 4, float(step % 11) / 10.0f, 0.2f + float(step % 13) * 0.45f, 0.5f);
        fx->setCompressor(step % 5 != 0, -40.0f + float(step % 40), 1.0f + float(step % 20), 0.1f + float(step % 50),
                          10.0f + float(step % 49) * 10.0f, float(step % 18));
        run(*fx, 1000, [&](int g, int i) {
            seed = seed * 1664525u + 1013904223u;
            return (i % 4000 < 200 && g > 0) ? (float(seed >> 8) / 8388608.0f - 1.0f) * 0.8f : 0.0f;
        }, l, r, 1 + step % 300);
    }
    float peak = 0;
    for (float x : l)
        peak = std::max(peak, std::fabs(x));
    CHECK(finite(l) && finite(r), "sweep produced NaN/inf");
    CHECK(peak < 20.0f, "sweep peak %.2f", peak);
}

// Sample-rate change (e.g. switching to direct USB at 96 kHz) is handled.
static void testSampleRates()
{
    for (int rate : { 44100, 96000, 192000 }) {
        auto fx = std::make_unique<DrumFx>();
        fx->setReverb(true, DrumFx::Hall, 1.0f, 6.0f, 1.0f);
        fx->setSend(DrumFx::Snare, 1.0f);
        std::vector<float> gl(DrumFx::kMaxBlock), zero(DrumFx::kMaxBlock), l(DrumFx::kMaxBlock), r(DrumFx::kMaxBlock);
        const float* pl[DrumFx::kNumGroups] = { zero.data(), zero.data(), gl.data(), zero.data(), zero.data() };
        bool ok = true;
        for (int b = 0; b < 200; ++b) {
            gl[0] = b == 0 ? 1.0f : 0.0f;
            fx->process(pl, pl, l.data(), r.data(), DrumFx::kMaxBlock, rate);
            for (int i = 0; i < DrumFx::kMaxBlock; ++i)
                ok = ok && std::isfinite(l[size_t(i)]) && std::fabs(l[size_t(i)]) < 10.0f;
        }
        CHECK(ok, "rate %d not finite/bounded", rate);
    }
}

int main()
{
    testGroups();
    testBypass();
    testCompressorStatic();
    testCompressorAttack();
    testCompressorExtras();
    testReverb();
    testSends();
    testReverbOff();
    testParameterSweep();
    testSampleRates();
    if (failures) {
        std::printf("drum_fx_test: %d failure(s)\n", failures);
        return 1;
    }
    std::printf("drum_fx_test: all passed\n");
    return 0;
}
