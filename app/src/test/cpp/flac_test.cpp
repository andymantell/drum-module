// Encodes test signals with FlacEncoder and checks that ffmpeg decodes them
// bit-exactly (skipped with a message when ffmpeg isn't installed).
#include "take/FlacEncoder.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <string>
#include <vector>

static int failures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); ++failures; } } while (0)

static bool roundTrip(const std::string& name, const std::vector<int32_t>& x, int channels, int bits, int rate)
{
    const std::string dir = std::getenv("TMPDIR") ? std::getenv("TMPDIR") : "/tmp";
    const std::string flac = dir + "/" + name + ".flac", raw = dir + "/" + name + ".raw";
    FlacEncoder e;
    if (!e.open(flac, rate, channels, bits))
        return false;
    // Uneven write sizes to exercise block assembly.
    size_t pos = 0;
    int step = 1;
    const size_t frames = x.size() / size_t(channels);
    while (pos < frames) {
        const size_t n = std::min<size_t>(size_t(step), frames - pos);
        e.write(x.data() + pos * size_t(channels), int(n));
        pos += n;
        step = step * 3 + 7;
        if (step > 9000) step = 13;
    }
    if (!e.finish())
        return false;
    const std::string cmd = "ffmpeg -v error -y -i " + flac + " -f s32le -acodec pcm_s32le " + raw;
    if (std::system(cmd.c_str()) != 0)
        return false;
    FILE* f = std::fopen(raw.c_str(), "rb");
    if (!f)
        return false;
    std::vector<int32_t> y(x.size() + 16);
    const size_t got = std::fread(y.data(), 4, y.size(), f);
    std::fclose(f);
    if (got != x.size()) {
        std::printf("  %s: decoded %zu values, expected %zu\n", name.c_str(), got, x.size());
        return false;
    }
    const int shift = 32 - bits;
    for (size_t i = 0; i < x.size(); ++i)
        if ((y[i] >> shift) != x[i]) {
            std::printf("  %s: mismatch at %zu: %d vs %d\n", name.c_str(), i, y[i] >> shift, x[i]);
            return false;
        }
    // Report size vs raw PCM.
    FILE* g = std::fopen(flac.c_str(), "rb");
    std::fseek(g, 0, SEEK_END);
    const long sz = std::ftell(g);
    std::fclose(g);
    std::printf("  %-14s ok, %5.1f%% of PCM\n", name.c_str(), 100.0 * sz / (double(x.size()) * bits / 8));
    return true;
}

int main()
{
    if (std::system("ffmpeg -version > /dev/null 2>&1") != 0) {
        std::printf("flac_test: ffmpeg not found, skipped\n");
        return 0;
    }
    std::mt19937 rng(1);
    const int rate = 48000;
    for (int bits : { 16, 24 }) {
        const int32_t maxv = (1 << (bits - 1)) - 1;
        const std::string b = std::to_string(bits);
        // Silence, 1 s stereo.
        CHECK(roundTrip("silence" + b, std::vector<int32_t>(size_t(rate) * 2, 0), 2, bits, rate));
        // Full-scale noise (forces verbatim / large params), odd length.
        {
            std::uniform_int_distribution<int32_t> d(-maxv - 1, maxv);
            std::vector<int32_t> x(size_t(12345) * 2);
            for (auto& v : x) v = d(rng);
            CHECK(roundTrip("noise" + b, x, 2, bits, rate));
        }
        // Decaying drum-like hits with different L/R, plus near-identical channels.
        {
            std::normal_distribution<double> n(0, 1);
            std::vector<int32_t> x(size_t(rate) * 3 * 2);
            for (size_t i = 0; i < x.size() / 2; ++i) {
                const double t = double(i % 12000) / rate;
                const double env = std::exp(-t * 18);
                const double s = env * (0.6 * std::sin(2 * M_PI * 180 * t) + 0.3 * n(rng) * std::exp(-t * 40));
                const double c = std::max(-1.0, std::min(1.0, s));
                x[2 * i] = int32_t(std::lrint(c * maxv * 0.9));
                x[2 * i + 1] = int32_t(std::lrint(c * maxv * 0.7));
            }
            CHECK(roundTrip("hits" + b, x, 2, bits, rate));
        }
        // Full-scale square: extreme side values (L = +max, R = -max).
        {
            std::vector<int32_t> x(size_t(5000) * 2);
            for (size_t i = 0; i < x.size() / 2; ++i) {
                const int32_t v = ((i / 50) & 1) ? maxv : -maxv - 1;
                x[2 * i] = v;
                x[2 * i + 1] = -v - 1;
            }
            CHECK(roundTrip("square" + b, x, 2, bits, rate));
        }
        // Mono, tiny file (shorter than one block), 44.1 kHz.
        {
            std::vector<int32_t> x(777);
            for (size_t i = 0; i < x.size(); ++i) x[i] = int32_t(std::lrint(std::sin(i * 0.05) * maxv * 0.5));
            CHECK(roundTrip("mono" + b, x, 1, bits, 44100));
        }
    }
    std::printf(failures ? "flac_test: %d FAILED\n" : "flac_test: all passed\n", failures);
    return failures ? 1 : 0;
}
