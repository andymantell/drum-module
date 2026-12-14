// Host tests for the metronome: beat placement to the frame, independence
// from buffer size, tempo and signature changes, count-in, tap tempo.
// Run with: sh app/src/test/cpp/run.sh

#include "Metronome.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>

static int failures = 0;
#define CHECK(cond)                                                                    \
    do {                                                                               \
        if (!(cond)) {                                                                 \
            std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);               \
            ++failures;                                                                \
        }                                                                              \
    } while (0)

// Renders `total` frames in buffers of `block` frames (or varying sizes when
// block <= 0) and returns the mono output.
static std::vector<float> run(Metronome& m, int sr, int total, int block, int channels = 2)
{
    std::vector<float> out(size_t(total) * size_t(channels), 0.0f);
    int done = 0;
    unsigned seed = 1;
    while (done < total) {
        int n = block;
        if (block <= 0) {
            seed = seed * 1103515245u + 12345u;
            n = 1 + int((seed >> 16) % 700); // irregular, like a USB thread
        }
        n = std::min(n, total - done);
        m.render(out.data() + size_t(done) * size_t(channels), n, channels, sr);
        done += n;
    }
    std::vector<float> mono(static_cast<size_t>(total));
    for (int i = 0; i < total; ++i)
        mono[size_t(i)] = out[size_t(i) * size_t(channels)];
    return mono;
}

// Onset = first frame of a click, detected as a sample that is non-zero after
// a run of exact zeros. Uses the Beep sound, which ends cleanly.
static std::vector<int> beepOnsets(const std::vector<float>& x)
{
    std::vector<int> on;
    int zeros = 1000000;
    for (int i = 0; i < int(x.size()); ++i) {
        // The attack ramp makes frame 0 of a click exactly 0, so the onset is
        // the frame before the first non-zero sample.
        if (x[size_t(i)] != 0.0f) {
            if (zeros >= 200)
                on.push_back(i - 1);
            zeros = 0;
        } else {
            ++zeros;
        }
    }
    return on;
}

static void testExactPlacement()
{
    for (int block : { 64, 96, 192, 480, 1000, 0 }) {
        for (int sr : { 44100, 48000, 96000 }) {
            Metronome m;
            m.setSound(Metronome::Beep);
            m.setLevel(1.0f);
            m.setBpm(137.0f);
            m.start();
            const int total = sr * 10;
            auto on = beepOnsets(run(m, sr, total, block));
            const double fpb = sr * 60.0 / 137.0;
            const int expected = int(std::floor((total - 1) / fpb)) + 1;
            CHECK(int(on.size()) == expected);
            for (size_t k = 0; k < on.size(); ++k) {
                const int want = int(k * fpb); // floor, no drift
                if (on[k] != want) {
                    std::printf("  sr %d block %d beat %zu at %d, want %d\n", sr, block, k, on[k], want);
                    ++failures;
                    break;
                }
            }
        }
    }
}

static void testAccentAndState()
{
    Metronome m;
    m.setSound(Metronome::Woodblock);
    m.setLevel(1.0f);
    m.setBpm(120.0f);
    m.setTimeSignature(3, 0);
    CHECK(!m.state().running);
    m.start();
    run(m, 48000, 48000 * 2 + 10, 256); // 4 beats + a bit
    auto s = m.state();
    CHECK(s.running);
    CHECK(s.beats == 5);
    CHECK(s.beat == 1); // 0 1 2 0 1
    m.stop();
    auto x = run(m, 48000, 48000 * 3, 256);
    s = m.state();
    CHECK(!s.running);
    CHECK(s.beat == -1);
    CHECK(s.beats == 5);
    // The tail of the last click rings out, then silence.
    CHECK(std::fabs(x.back()) == 0.0f);
}

static void testCountIn()
{
    const int sr = 48000;
    Metronome m;
    m.setSound(Metronome::Beep);
    m.setLevel(1.0f);
    m.setBpm(120.0f);         // 24000 frames per beat
    m.setTimeSignature(4, 0);
    m.countIn(1, false);
    // Render up to just before the bar end: 4 clicks, not done yet.
    auto x = run(m, sr, 4 * 24000, 333);
    CHECK(beepOnsets(x).size() == 4);
    CHECK(m.state().countInsDone == 0);
    CHECK(m.state().running);
    // The next frame is the bar end: done, and the click stops.
    run(m, sr, 1, 1);
    CHECK(m.state().countInsDone == 1);
    CHECK(!m.state().running);
    auto y = run(m, sr, sr * 3, 333);
    CHECK(beepOnsets(y).empty());

    // keepRunning: the click carries on through the bar end.
    Metronome k;
    k.setSound(Metronome::Beep);
    k.setBpm(120.0f);
    k.countIn(2, true);
    CHECK(k.state().countInLeft == 0); // not applied until the next buffer
    run(k, sr, 10, 10);
    CHECK(k.state().countInLeft == 7);
    auto z = run(k, sr, sr * 6, 512);
    CHECK(k.state().countInsDone == 1);
    CHECK(k.state().running);
    int later = 0; // beats 1..12 (beat 0's tail starts this render)
    for (int o : beepOnsets(z))
        later += o >= 0;
    CHECK(later == 12);
}

static void testTempoChange()
{
    const int sr = 48000;
    Metronome m;
    m.setSound(Metronome::Beep);
    m.setBpm(60.0f);  // 48000 frames per beat
    m.start();
    run(m, sr, 24000, 24000); // halfway to beat 2
    m.setBpm(120.0f);         // 24000 per beat: half a beat to go = 12000 frames
    auto x = run(m, sr, 48000, 100);
    auto on = beepOnsets(x);
    CHECK(on.size() == 2);
    if (on.size() == 2) {
        CHECK(on[0] == 12000);
        CHECK(on[1] == 36000);
    }
}

static void testTap()
{
    Metronome m;
    const int64_t ms = 1000000;
    CHECK(m.tap(0) == 0.0f);
    CHECK(m.tap(500 * ms) == 120.0f);
    CHECK(m.tap(1000 * ms) == 120.0f);
    CHECK(m.tap(1010 * ms) == 0.0f); // double touch ignored
    CHECK(m.tap(1700 * ms) == 106.0f); // intervals 500, 500, 700 -> 567 ms
    CHECK(m.bpm() == 106.0f);
    // A long pause starts over.
    CHECK(m.tap(5000 * ms) == 0.0f);
    CHECK(m.tap(5750 * ms) == 80.0f);
    // Clamped.
    m.setBpm(1000.0f);
    CHECK(m.bpm() == Metronome::kMaxBpm);
}

static void testLevels()
{
    Metronome m;
    m.setSound(Metronome::Cowbell);
    m.setLevel(0.0f);
    m.start();
    auto x = run(m, 48000, 48000, 256);
    float peak = 0;
    for (float v : x)
        peak = std::max(peak, std::fabs(v));
    CHECK(peak == 0.0f);

    for (int s = 0; s < Metronome::kNumSounds; ++s) {
        Metronome n;
        n.setSound(s);
        n.setLevel(1.0f);
        n.start();
        auto y = run(n, 48000, 48000 * 2, 256);
        float p = 0;
        for (float v : y)
            p = std::max(p, std::fabs(v));
        std::printf("  sound %d peak %.3f\n", s, p);
        CHECK(p > 0.2f && p < 1.0f);
    }
}

int main()
{
    testExactPlacement();
    testAccentAndState();
    testCountIn();
    testTempoChange();
    testTap();
    testLevels();
    if (failures) {
        std::printf("metronome: %d failure(s)\n", failures);
        return 1;
    }
    std::printf("metronome: all tests passed\n");
    return 0;
}
