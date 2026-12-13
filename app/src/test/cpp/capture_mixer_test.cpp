// Host tests for CaptureMixer: clock drift, rate conversion, underrun recovery.
#include "CaptureMixer.h"

#include <cassert>
#include <cmath>
#include <cstdio>
#include <vector>

static int failures = 0;
#define CHECK(cond, ...)                                  \
    do {                                                  \
        if (!(cond)) {                                    \
            ++failures;                                   \
            printf("FAIL %s:%d: ", __FILE__, __LINE__);   \
            printf(__VA_ARGS__);                          \
            printf("\n");                                 \
        }                                                 \
    } while (0)

// Runs `seconds` of simulated time. The capture side delivers chunks of
// `chunkMs` at inRate * (1 + driftPpm); the output pulls blocks of
// `blockFrames` at outRate. Returns the mixer stats; fills `out` (left only).
static CaptureMixer::Stats simulate(CaptureMixer& m, int inRate, double driftPpm, int chunkMs,
                                    int outRate, int blockFrames, double seconds,
                                    std::vector<float>* out, double freq = 441.0)
{
    m.setInputRate(inRate);
    m.setActive(true);
    const double inActual = inRate * (1.0 + driftPpm * 1e-6);
    const int chunk = inRate * chunkMs / 1000;
    std::vector<float> buf(size_t(chunk) * 2);
    std::vector<float> block(size_t(blockFrames) * 2);
    int64_t produced = 0;
    double tIn = 0, tOut = 0;
    const double dtIn = chunk / inActual, dtOut = double(blockFrames) / outRate;
    while (tOut < seconds) {
        if (tIn <= tOut) {
            for (int i = 0; i < chunk; ++i) {
                const float v = 0.5f * float(std::sin(2 * M_PI * freq * double(produced + i) / inRate));
                buf[size_t(2 * i)] = v;
                buf[size_t(2 * i + 1)] = -v;
            }
            m.push(buf.data(), chunk);
            produced += chunk;
            tIn += dtIn;
        } else {
            std::fill(block.begin(), block.end(), 0.0f);
            m.mixInto(block.data(), blockFrames, 2, outRate);
            if (out)
                for (int i = 0; i < blockFrames; ++i)
                    out->push_back(block[size_t(2 * i)]);
            tOut += dtOut;
        }
    }
    return m.takeStats();
}

static void testDriftSettles(double ppm, int outRate)
{
    CaptureMixer m;
    m.setTargetMs(40);
    // Warm up, then count underruns over a long stretch.
    auto warm = simulate(m, 48000, ppm, 20, outRate, 48, 10.0, nullptr);
    auto s = simulate(m, 48000, ppm, 20, outRate, 48, 120.0, nullptr);
    const double fillMs = s.fillFrames * 1000.0 / 48000;
    printf("drift %+.0f ppm -> %d Hz: underruns %lld (warm-up %lld), skips %lld, fill %.1f ms, correction %d ppm\n",
           ppm, outRate, (long long)(s.underruns - warm.underruns), (long long)warm.underruns,
           (long long)s.skips, fillMs, s.ratioPpm);
    CHECK(s.underruns == warm.underruns, "underruns after settling at %+.0f ppm", ppm);
    CHECK(s.skips == warm.skips, "skips after settling");
    CHECK(fillMs > 10 && fillMs < 80, "fill %.1f ms out of range", fillMs);
    CHECK(std::abs(s.ratioPpm - ppm) < 200, "correction %d ppm doesn't track drift %+.0f", s.ratioPpm, ppm);
}

static void testSineIsClean()
{
    // 48k -> 44.1k conversion of a 441 Hz sine should stay a 441 Hz sine:
    // compare against an ideal sine fitted by zero crossings.
    CaptureMixer m;
    m.setTargetMs(40);
    std::vector<float> out;
    simulate(m, 48000, 0, 10, 44100, 64, 3.0, &out);
    // Skip the first second (priming, controller settling).
    int crossings = 0;
    for (size_t i = 44100 + 1; i < out.size(); ++i)
        if (out[i - 1] < 0 && out[i] >= 0)
            ++crossings;
    const double seconds = double(out.size() - 44101) / 44100;
    const double freq = crossings / seconds;
    printf("sine 441 Hz at 48k -> 44.1k: measured %.2f Hz\n", freq);
    CHECK(std::abs(freq - 441.0) < 1.0, "frequency %.2f", freq);
    // No discontinuities: max sample-to-sample step of a 0.5 amplitude 441 Hz
    // sine at 44.1 kHz is 0.5 * 2 pi * 441 / 44100 = 0.0314.
    float maxStep = 0;
    for (size_t i = 44100 + 1; i < out.size(); ++i)
        maxStep = std::max(maxStep, std::fabs(out[i] - out[i - 1]));
    printf("max step %.4f\n", maxStep);
    CHECK(maxStep < 0.035f, "discontinuity, max step %.4f", maxStep);
}

static void testStopAndRestart()
{
    CaptureMixer m;
    simulate(m, 48000, 0, 10, 48000, 48, 1.0, nullptr);
    m.setActive(false);
    std::vector<float> block(96, 0.0f);
    m.mixInto(block.data(), 48, 2, 48000);
    float sum = 0;
    for (float v : block) sum += std::fabs(v);
    CHECK(sum == 0.0f, "audio after stop");
    // Restart works again.
    auto s = simulate(m, 48000, 0, 10, 48000, 48, 2.0, nullptr);
    CHECK(s.outPeak > 0.4f, "no audio after restart (peak %.2f)", s.outPeak);
}

static void testOutputNotRunning()
{
    // Capture runs while no output pulls: the ring fills and drops, and the
    // first pull afterwards jumps to the target instead of playing old audio.
    CaptureMixer m;
    m.setActive(true);
    std::vector<float> buf(960 * 2, 0.1f);
    for (int i = 0; i < 100; ++i) m.push(buf.data(), 960);
    auto s1 = m.takeStats();
    CHECK(s1.overflowFrames > 0, "expected overflow");
    std::vector<float> block(96, 0.0f);
    m.mixInto(block.data(), 48, 2, 48000);
    auto s2 = m.takeStats();
    CHECK(s2.skips == 1, "expected one skip, got %lld", (long long)s2.skips);
    CHECK(std::abs(s2.fillFrames - 1920) < 100, "fill %d after skip", s2.fillFrames);
}

int main()
{
    testDriftSettles(0, 48000);
    testDriftSettles(+500, 48000);
    testDriftSettles(-500, 48000);
    testDriftSettles(+300, 44100);
    testDriftSettles(-2000, 96000);
    testSineIsClean();
    testStopAndRestart();
    testOutputNotRunning();
    if (failures) {
        printf("%d capture mixer check(s) FAILED\n", failures);
        return 1;
    }
    printf("capture mixer tests passed\n");
    return 0;
}
