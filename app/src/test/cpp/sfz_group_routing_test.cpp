// Checks SfzGroupRouting against a real sfizz build (not in run.sh: it needs
// sfizz f9336e5 built for the host first, and -DNDEBUG to match a Release
// build of it). Kit notes land on their mixer channel's output, a kit note
// map moves them, per-channel tuning changes the pitch, kits with their own
// <effect> are left on output 0 (but can be retuned).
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

static KitRegions regions;
static uint8_t table[128];
static float tune[NO];

static bool load(sfz::Sfizz& s, const std::string& path, std::string& routing) {
    const std::string w = groupRoutingWrapper(path);
    const std::string dir = path.substr(0, path.find_last_of('/'));
    if (!s.loadSfzString(dir + "/.drum-module-fx-wrapper.sfz", w)) return false;
    regions = collectKitRegions(s);
    for (int n = 0; n < 128; ++n) table[n] = uint8_t(KitMixer::channelForGmNote(n));
    for (float& t : tune) t = 0.0f;
    int r = applyRegionSettings(regions, table, tune, NO);
    routing = regions.routable ? std::to_string(r) + " routed" : "not routed: " + regions.why;
    return true;
}

static int loudest(const std::vector<double>& e) {
    int best = 0; for (int o = 1; o < NO; ++o) if (e[size_t(o)] > e[size_t(best)]) best = o;
    return best;
}

int main() {
    const std::string dir = "/tmp/routetest/kit";
    mkdir("/tmp/routetest", 0755); mkdir(dir.c_str(), 0755); mkdir((dir + "/samples").c_str(), 0755);
    wav(dir + "/samples/a.wav", 220);
    // A typical drum kit layout: control default_path, groups, includes.
    std::ofstream(dir + "/inc.sfz") << "<group> key=42 <region> sample=a.wav\n";
    std::ofstream(dir + "/kit.sfz") << "<control> default_path=samples/\n"
        "<global> volume=0\n"
        "<group> key=36 <region> sample=a.wav lovel=1 hivel=64 <region> sample=a.wav lovel=65 hivel=127\n"
        "<group> key=38 <region> sample=a.wav\n"
        "<group> key=48 <region> sample=a.wav\n"
        "<group> key=45 <region> sample=a.wav tune=100\n"
        "#include \"inc.sfz\"\n"
        "<group> key=56 <region> sample=a.wav\n";
    sfz::Sfizz s; s.setSampleRate(48000); s.setSamplesPerBlock(1024);
    std::string routing;
    CHECK(load(s, dir + "/kit.sfz", routing), "load failed");
    printf("regions %d, %s\n", s.getNumRegions(), routing.c_str());
    CHECK(s.getNumRegions() == 8, "regions %d (7 + placeholder)", s.getNumRegions());
    CHECK(routing == "6 routed", "%s", routing.c_str());
    const int notes[] = { 36, 38, 48, 45, 42, 56 };
    const int want[] = { KitMixer::Kick, KitMixer::Snare, KitMixer::Tom1, KitMixer::Tom2, KitMixer::HiHat, KitMixer::Other };
    for (int k = 0; k < 6; ++k) {
        auto e = play(s, notes[k]);
        printf("note %d -> output %d\n", notes[k], loudest(e));
        for (int o = 0; o < NO; ++o) {
            if (o == want[k]) CHECK(e[size_t(o)] > 1.0, "note %d silent on output %d", notes[k], o);
            else CHECK(e[size_t(o)] == 0.0, "note %d leaked to output %d", notes[k], o);
        }
    }
    // Note 0 vel 1 (placeholder) is silent.
    { s.allSoundOff(); auto e = play(s, 0); double t = 0; for (double x : e) t += x; CHECK(t == 0.0, "placeholder made sound"); }

    // Tuning: kick up an octave; tom 2 keeps its own tune=100 on top.
    double hz0 = 0, hz1 = 0, hzTom = 0, hzTom2 = 0;
    play(s, 36, &hz0);
    play(s, 45, &hzTom);
    tune[KitMixer::Kick] = 1200.0f;
    tune[KitMixer::Tom2] = -100.0f;
    applyRegionSettings(regions, table, tune, NO);
    play(s, 36, &hz1);
    play(s, 45, &hzTom2);
    printf("kick %.1f Hz -> %.1f Hz; tom 2 %.1f Hz -> %.1f Hz\n", hz0, hz1, hzTom, hzTom2);
    CHECK(std::abs(hz0 - 220) < 5 && std::abs(hz1 - 440) < 8, "kick tune %.1f -> %.1f", hz0, hz1);
    CHECK(std::abs(hzTom - 233.1) < 5 && std::abs(hzTom2 - 220) < 5, "tom tune %.1f -> %.1f", hzTom, hzTom2);
    tune[KitMixer::Kick] = 0.0f;
    tune[KitMixer::Tom2] = 0.0f;

    // A kit note map: this kit's note 56 is really the ride.
    table[56] = KitMixer::Ride;
    applyRegionSettings(regions, table, tune, NO);
    { auto e = play(s, 56); CHECK(loudest(e) == KitMixer::Ride && e[0] == 0.0, "remapped note not on Ride"); }

    // Kit with its own <effect>: left on output 0, but tuning still works.
    std::ofstream(dir + "/fxkit.sfz") << "<control> default_path=samples/\n<effect> type=lofi bitred=90\n"
        "<group> key=36 <region> sample=a.wav\n";
    sfz::Sfizz s2; s2.setSampleRate(48000); s2.setSamplesPerBlock(1024);
    CHECK(load(s2, dir + "/fxkit.sfz", routing), "fx kit load failed");
    printf("fx kit: %s\n", routing.c_str());
    CHECK(routing.find("own effects") != std::string::npos, "%s", routing.c_str());
    CHECK(regions.layoutOk, "fx kit layout not ok");
    { auto e = play(s2, 36); CHECK(e[0] > 1.0 && e[1] == 0.0, "fx kit kick not on output 0"); }
    tune[KitMixer::Kick] = 1200.0f;
    applyRegionSettings(regions, table, tune, NO);
    { double hz = 0; auto e = play(s2, 36, &hz); printf("fx kit kick tuned: %.1f Hz\n", hz); CHECK(e[0] > 1.0, "fx kit silent after tune"); }

    // Missing kit: load fails or has only the placeholder.
    sfz::Sfizz s3;
    bool ok = s3.loadSfzString(dir + "/.w.sfz", groupRoutingWrapper(dir + "/nope.sfz"));
    printf("missing kit: ok=%d regions=%d\n", ok, s3.getNumRegions());
    CHECK(!ok || s3.getNumRegions() <= 1, "missing kit has regions");
    printf(fails ? "route_test: %d failure(s)\n" : "route_test: all passed\n", fails);
    return fails ? 1 : 0;
}
