// Round robins and random alternates through the app's sfizz set-up (not in
// run.sh: it needs sfizz f9336e5 built for the host first; see run_sfizz.sh).
// The kit is loaded the way DrumEngine loads one (group-routing wrapper, then
// per-pad output and tuning written into the regions) and a key is hit again
// and again: seq_length/seq_position must step through its samples in turn,
// lorand/hirand must pick each alternate, and re-applying mixer settings mid
// sequence (as moving a mixer slider does) must not break either.
#include "SfzGroupRouting.h"
#include "KitMixer.h"
#include <sfizz.hpp>
#include <cmath>
#include <cstdio>
#include <cstdint>
#include <fstream>
#include <string>
#include <vector>
#include <sys/stat.h>

static int fails = 0;
#define CHECK(c, ...) do { if (!(c)) { printf("FAIL %d: ", __LINE__); printf(__VA_ARGS__); printf("\n"); ++fails; } } while (0)

static void wav(const std::string& path, float freq) {
    const int rate = 48000, n = 24000;
    std::ofstream f(path, std::ios::binary);
    auto u32 = [&](uint32_t v) { f.write((const char*)&v, 4); };
    auto u16 = [&](uint16_t v) { f.write((const char*)&v, 2); };
    f.write("RIFF", 4); u32(36 + n * 2); f.write("WAVEfmt ", 8); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16);
    f.write("data", 4); u32(n * 2);
    for (int i = 0; i < n; ++i) { int16_t s = int16_t(16000 * std::sin(2 * M_PI * freq * i / rate)); f.write((const char*)&s, 2); }
}

// Plays `note` and returns the energy per output (5 stereo pairs).

static constexpr int NO = KitMixer::kNumChannels;

// Plays `note` and returns the energy per output, plus the zero crossings per
// second of the loudest output (pitch).
static std::vector<double> play(sfz::Sfizz& s, int note, double* hz = nullptr) {
    s.allSoundOff();
    std::vector<std::vector<float>> ch(2 * NO, std::vector<float>(1024));
    float* p[2 * NO]; for (int i = 0; i < 2 * NO; ++i) p[i] = ch[size_t(i)].data();
    for (int b = 0; b < 4; ++b) s.renderBlock(p, 1024, NO); // flush
    s.noteOn(0, note, 100);
    std::vector<double> e(NO, 0.0);
    std::vector<int> zc(NO, 0);
    std::vector<float> last(NO, 0.0f);
    for (int b = 0; b < 8; ++b) {
        s.renderBlock(p, 1024, NO);
        for (int o = 0; o < NO; ++o) for (int i = 0; i < 1024; ++i) {
            const float l = ch[size_t(2*o)][size_t(i)], r = ch[size_t(2*o+1)][size_t(i)];
            e[size_t(o)] += double(l) * l + double(r) * r;
            if ((l >= 0) != (last[size_t(o)] >= 0) && b >= 1) zc[size_t(o)]++;
            last[size_t(o)] = l;
        }
    }
    s.noteOff(0, note, 0);
    if (hz) {
        int best = 0; for (int o = 1; o < NO; ++o) if (e[size_t(o)] > e[size_t(best)]) best = o;
        *hz = zc[size_t(best)] / 2.0 / (7 * 1024 / 48000.0);
    }
    return e;
}


static int nearest(double hz) {
    const double f[] = { 220, 330, 440, 550 };
    int best = 0;
    for (int i = 1; i < 4; ++i) if (std::abs(hz - f[i]) < std::abs(hz - f[best])) best = i;
    return std::abs(hz - f[best]) < 10 ? best : -1;
}

static int hit(sfz::Sfizz& s, int note) {
    double hz = 0;
    play(s, note, &hz);
    return nearest(hz);
}

int main() {
    const std::string dir = "/tmp/rrtest/kit";
    mkdir("/tmp/rrtest", 0755); mkdir(dir.c_str(), 0755); mkdir((dir + "/samples").c_str(), 0755);
    wav(dir + "/samples/a.wav", 220);
    wav(dir + "/samples/b.wav", 330);
    wav(dir + "/samples/c.wav", 440);
    wav(dir + "/samples/d.wav", 550);
    // Snare: three round robins in a group, two velocity layers (like SM Drums'
    // snares: seq_length on the group, seq_position per region). Hi-hat: two
    // random alternates. Kick: one sample.
    std::ofstream(dir + "/kit.sfz") << "<control> default_path=samples/\n"
        "<group> key=38 seq_length=3 lovel=1 hivel=127\n"
        "<region> sample=a.wav seq_position=1 <region> sample=b.wav seq_position=2 <region> sample=c.wav seq_position=3\n"
        "<group> key=42\n"
        "<region> sample=a.wav lorand=0 hirand=0.5 <region> sample=d.wav lorand=0.5 hirand=1\n"
        "<group> key=36 <region> sample=b.wav\n";
    sfz::Sfizz s; s.setSampleRate(48000); s.setSamplesPerBlock(1024);
    const std::string w = groupRoutingWrapper(dir + "/kit.sfz");
    CHECK(s.loadSfzString(dir + "/.drum-module-fx-wrapper.sfz", w), "load failed");
    KitRegions regions = collectKitRegions(s);
    uint8_t table[128];
    float tune[NO] = {};
    for (int n = 0; n < 128; ++n) table[n] = uint8_t(KitMixer::channelForGmNote(n));
    int routed = applyRegionSettings(regions, table, tune, NO);
    printf("regions %d, %d routed\n", s.getNumRegions(), routed);
    CHECK(regions.routable, "kit not routable: %s", regions.why.c_str());

    // Round robins: six snare hits play a, b, c, a, b, c.
    std::string got;
    for (int i = 0; i < 6; ++i) got += char('a' + hit(s, 38));
    printf("snare round robin: %s\n", got.c_str());
    CHECK(got == "abcabc", "snare round robin played %s", got.c_str());

    // Moving a mixer slider re-writes the regions (here: snare up 0 cents but
    // routed to another output). The sequence carries on stepping.
    table[38] = KitMixer::Tom1;
    applyRegionSettings(regions, table, tune, NO);
    got.clear();
    for (int i = 0; i < 3; ++i) got += char('a' + hit(s, 38));
    printf("after mixer change: %s\n", got.c_str());
    CHECK(got == "abc" || got == "bca" || got == "cab", "round robin broke after mixer change: %s", got.c_str());

    // Random alternates: both hi-hat samples come up over 60 hits.
    int count[4] = {};
    for (int i = 0; i < 60; ++i) { int k = hit(s, 42); if (k >= 0) count[k]++; else CHECK(false, "hi-hat hit %d: no pitch", i); }
    printf("hi-hat random: a %d, d %d\n", count[0], count[3]);
    CHECK(count[0] >= 10 && count[3] >= 10 && count[0] + count[3] == 60, "random alternates a %d d %d", count[0], count[3]);

    // A single-sample key always plays it.
    for (int i = 0; i < 3; ++i) CHECK(hit(s, 36) == 1, "kick hit %d wrong sample", i);

    printf(fails ? "round_robin_test: %d failure(s)\n" : "round_robin_test: all passed\n", fails);
    return fails ? 1 : 0;
}
