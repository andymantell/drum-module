// Host tests for FilePlayer (song-file play-along). Run via run.sh.

#include "FilePlayer.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <vector>

static int failures = 0;
#define CHECK(cond, ...)                                                   \
    do {                                                                   \
        if (!(cond)) {                                                     \
            std::printf("FAIL %s:%d: %s  ", __FILE__, __LINE__, #cond);    \
            std::printf(__VA_ARGS__);                                      \
            std::printf("\n");                                             \
            ++failures;                                                    \
        }                                                                  \
    } while (0)

static std::unique_ptr<FilePlayer::Track> sineTrack(int rate, double seconds, double hz, double amp = 0.5)
{
    auto t = std::make_unique<FilePlayer::Track>();
    t->rate = rate;
    const int64_t n = int64_t(seconds * rate);
    t->pcm.resize(size_t(n * 2));
    for (int64_t i = 0; i < n; ++i) {
        const double v = amp * std::sin(2 * M_PI * hz * double(i) / rate);
        t->pcm[size_t(2 * i)] = int16_t(std::lround(v * 32767));
        t->pcm[size_t(2 * i + 1)] = int16_t(std::lround(v * 0.5 * 32767));
    }
    return t;
}

static std::unique_ptr<FilePlayer::Track> noiseTrack(int rate, double seconds)
{
    auto t = std::make_unique<FilePlayer::Track>();
    t->rate = rate;
    const int64_t n = int64_t(seconds * rate);
    t->pcm.resize(size_t(n * 2));
    uint32_t s = 1;
    for (auto& v : t->pcm) {
        s = s * 1664525u + 1013904223u;
        v = int16_t(int32_t(s >> 16) - 32768) / 2;
    }
    return t;
}

// Renders `frames` frames in blocks of `block`, stereo; returns interleaved.
static std::vector<float> run(FilePlayer& p, int frames, int block, int rate, int countInAt = -1)
{
    std::vector<float> out(size_t(frames) * 2, 0.0f);
    for (int done = 0; done < frames; done += block) {
        const int n = std::min(block, frames - done);
        int off = -1;
        if (countInAt >= done && countInAt < done + n)
            off = countInAt - done;
        p.render(out.data() + size_t(done) * 2, n, 2, rate, off);
    }
    return out;
}

// Frequency from rising zero crossings of the left channel in [from, to).
static double freqOf(const std::vector<float>& v, int from, int to, int rate)
{
    int first = -1, last = -1, count = 0;
    for (int i = from + 1; i < to; ++i) {
        if (v[size_t(2 * (i - 1))] < 0.0f && v[size_t(2 * i)] >= 0.0f) {
            if (first < 0)
                first = i;
            last = i;
            ++count;
        }
    }
    if (count < 2)
        return 0;
    return double(count - 1) * rate / double(last - first);
}

static double rms(const std::vector<float>& v, int from, int to)
{
    double s = 0;
    for (int i = from; i < to; ++i)
        s += double(v[size_t(2 * i)]) * v[size_t(2 * i)];
    return std::sqrt(s / std::max(1, to - from));
}

static void testUnitySpeedIsExact()
{
    for (int block : { 37, 96, 192, 1024 }) {
        FilePlayer p;
        auto t = noiseTrack(48000, 1.0);
        std::vector<int16_t> src = t->pcm;
        p.setTrack(std::move(t));
        p.play();
        auto out = run(p, 40000, block, 48000);
        double maxErr = 0;
        for (int i = 200; i < 40000; ++i) // skip the 3 ms start ramp
            for (int c = 0; c < 2; ++c)
                maxErr = std::max(maxErr, std::fabs(out[size_t(2 * i + c)] - src[size_t(2 * i + c)] / 32768.0));
        CHECK(maxErr < 1e-5, "block %d max error %g", block, maxErr);
    }
}

static void testCountInStartsOnFrame()
{
    FilePlayer p;
    p.setTrack(sineTrack(48000, 2.0, 200.0));
    p.playAfterCountIn();
    auto out = run(p, 20000, 96, 48000, 12345);
    double before = 0;
    for (int i = 0; i < 12345; ++i)
        before = std::max(before, double(std::fabs(out[size_t(2 * i)])));
    CHECK(before == 0.0, "sound before the count-in ended: %g", before);
    CHECK(p.state().transport == FilePlayer::Playing, "transport %d", p.state().transport);
    // Song sample k lands on output frame 12345 + k (after the 3 ms ramp).
    double maxErr = 0;
    for (int k = 200; k < 5000; ++k) {
        const double want = std::lround(0.5 * std::sin(2 * M_PI * 200.0 * k / 48000) * 32767) / 32768.0;
        maxErr = std::max(maxErr, std::fabs(out[size_t(2 * (12345 + k))] - want));
    }
    CHECK(maxErr < 1e-5, "count-in alignment error %g", maxErr);

    // Armed but no count-in end: stays silent and armed.
    FilePlayer q;
    q.setTrack(sineTrack(48000, 1.0, 200.0));
    q.playAfterCountIn();
    auto o2 = run(q, 9600, 96, 48000);
    CHECK(rms(o2, 0, 9600) == 0.0, "armed player made sound");
    CHECK(q.state().transport == FilePlayer::Armed, "transport %d", q.state().transport);
}

static void testPauseFadesAndResumes()
{
    FilePlayer p;
    p.setTrack(sineTrack(48000, 3.0, 300.0));
    p.play();
    run(p, 24000, 128, 48000);
    p.pause();
    auto out = run(p, 4800, 128, 48000);
    // Within ~2 hops (40 ms) + a block it's silent.
    CHECK(rms(out, 2400, 4800) == 0.0, "still sounding after pause: %g", rms(out, 2400, 4800));
    const double pos = p.state().position;
    CHECK(pos > 0.45 && pos < 0.55, "paused position %f", pos);
    CHECK(p.state().transport == FilePlayer::Stopped, "transport %d", p.state().transport);
    run(p, 4800, 128, 48000);
    CHECK(std::fabs(p.state().position - pos) < 1e-9, "position moved while paused");
    p.play();
    auto o2 = run(p, 9600, 128, 48000);
    CHECK(rms(o2, 480, 9600) > 0.3, "no sound after resume: %g", rms(o2, 480, 9600));
}

static void testSlowDownKeepsPitch()
{
    for (float speed : { 0.5f, 0.75f, 1.25f }) {
        FilePlayer p;
        p.setTrack(sineTrack(48000, 6.0, 440.0));
        p.setSpeed(speed);
        p.play();
        auto out = run(p, 96000, 192, 48000);
        const double f = freqOf(out, 4800, 96000, 48000);
        CHECK(std::fabs(f - 440.0) < 2.0, "speed %.2f: %f Hz", speed, f);
        const double level = rms(out, 4800, 96000);
        CHECK(level > 0.33 && level < 0.38, "speed %.2f: rms %f (want ~0.354)", speed, level);
        const double pos = p.state().position;
        CHECK(std::fabs(pos - 2.0 * speed) < 0.05, "speed %.2f: position %f after 2 s", speed, pos);
    }
}

static void testRateConversion()
{
    FilePlayer p;
    p.setTrack(sineTrack(44100, 3.0, 1000.0));
    p.play();
    auto out = run(p, 48000, 256, 48000);
    const double f = freqOf(out, 2400, 48000, 48000);
    CHECK(std::fabs(f - 1000.0) < 1.0, "44.1k file at 48k out: %f Hz", f);
    CHECK(std::fabs(p.state().position - 1.0) < 0.05, "position %f", p.state().position);
}

static void testLoop()
{
    FilePlayer p;
    p.setTrack(noiseTrack(48000, 10.0));
    p.seek(2.0);
    p.setLoop(true, 2.0, 3.0);
    p.play();
    double lo = 1e9, hi = -1;
    for (int i = 0; i < 400; ++i) {
        run(p, 480, 480, 48000);
        const double pos = p.state().position;
        lo = std::min(lo, pos);
        hi = std::max(hi, pos);
    }
    CHECK(lo >= 1.95 && hi <= 3.05, "loop positions %f..%f", lo, hi);
    CHECK(p.state().transport == FilePlayer::Playing, "stopped while looping");
}

static void testPlaysToEnd()
{
    FilePlayer p;
    p.setTrack(sineTrack(48000, 0.5, 300.0));
    p.play();
    auto out = run(p, 48000, 100, 48000);
    CHECK(p.state().ended == 1, "ended %lld", (long long)p.state().ended);
    CHECK(p.state().transport == FilePlayer::Stopped, "transport %d", p.state().transport);
    CHECK(rms(out, 26000, 48000) == 0.0, "sound after the end");
    // Play again from the end starts over.
    p.play();
    run(p, 4800, 100, 48000);
    CHECK(p.state().transport == FilePlayer::Playing && p.state().position < 0.2, "restart pos %f",
          p.state().position);
}

static void testSeekWhilePlayingAndSwap()
{
    FilePlayer p;
    p.setTrack(sineTrack(48000, 5.0, 300.0));
    p.play();
    run(p, 4800, 64, 48000);
    p.seek(3.0);
    run(p, 4800, 64, 48000);
    CHECK(std::fabs(p.state().position - 3.1) < 0.05, "after seek %f", p.state().position);
    // New track: stopped at 0.
    p.setTrack(sineTrack(48000, 1.0, 300.0));
    auto out = run(p, 4800, 64, 48000);
    CHECK(rms(out, 0, 4800) == 0.0 && p.state().position == 0.0, "new track not reset");
    p.setTrack(nullptr);
    run(p, 4800, 64, 48000);
    CHECK(!p.hasTrack(), "unload");
}

static void testGainAndWaveform()
{
    FilePlayer p;
    p.setTrack(sineTrack(48000, 2.0, 300.0, 0.8));
    auto w = p.waveform(100);
    CHECK(w.size() == 100 && w[50] > 0.79f && w[50] < 0.81f, "waveform %f", w.empty() ? -1.0 : w[50]);
    p.setGain(0.5f);
    p.play();
    run(p, 4800, 64, 48000);
    auto out = run(p, 9600, 64, 48000);
    const double level = rms(out, 0, 9600);
    CHECK(std::fabs(level - 0.8 * 0.5 / std::sqrt(2.0)) < 0.01, "gain rms %f", level);
}

int main()
{
    testUnitySpeedIsExact();
    testCountInStartsOnFrame();
    testPauseFadesAndResumes();
    testSlowDownKeepsPitch();
    testRateConversion();
    testLoop();
    testPlaysToEnd();
    testSeekWhilePlayingAndSwap();
    testGainAndWaveform();
    if (failures) {
        std::printf("file_player_test: %d failure(s)\n", failures);
        return 1;
    }
    std::printf("file_player_test: all passed\n");
    return 0;
}
