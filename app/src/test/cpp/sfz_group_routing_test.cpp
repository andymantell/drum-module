// Checks SfzGroupRouting against a real sfizz build (not in run.sh: it needs
// sfizz f9336e5 built for the host first, and -DNDEBUG to match a Release
// build of it). Used for the FX PR: kit notes land on the right outputs, kits
// with their own <effect> are left alone, a header/library mismatch is refused.
#include "SfzGroupRouting.h"
#include "DrumFx.h"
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
static std::vector<double> play(sfz::Sfizz& s, int note) {
    s.allSoundOff();
    std::vector<std::vector<float>> ch(10, std::vector<float>(1024));
    float* p[10]; for (int i = 0; i < 10; ++i) p[i] = ch[i].data();
    for (int b = 0; b < 4; ++b) s.renderBlock(p, 1024, 5); // flush
    s.noteOn(0, note, 100);
    std::vector<double> e(5, 0.0);
    for (int b = 0; b < 8; ++b) {
        s.renderBlock(p, 1024, 5);
        for (int o = 0; o < 5; ++o) for (int i = 0; i < 1024; ++i) e[o] += double(ch[2*o][i]) * ch[2*o][i] + double(ch[2*o+1][i]) * ch[2*o+1][i];
    }
    s.noteOff(0, note, 0);
    return e;
}

static bool load(sfz::Sfizz& s, const std::string& path, std::string& routing) {
    const std::string w = groupRoutingWrapper(path);
    const std::string dir = path.substr(0, path.find_last_of('/'));
    if (!s.loadSfzString(dir + "/.drum-module-fx-wrapper.sfz", w)) return false;
    std::string why;
    int r = routeRegionsByGroup(s, why);
    routing = r >= 0 ? std::to_string(r) + " routed" : "not routed: " + why;
    return true;
}

int main() {
    const std::string dir = "/tmp/routetest/kit";
    mkdir(dir.c_str(), 0755); mkdir((dir + "/samples").c_str(), 0755);
    wav(dir + "/samples/a.wav", 220);
    // A typical drum kit layout: control default_path, groups, includes.
    std::ofstream(dir + "/inc.sfz") << "<group> key=42 <region> sample=a.wav\n";
    std::ofstream(dir + "/kit.sfz") << "<control> default_path=samples/\n"
        "<global> volume=0\n"
        "<group> key=36 <region> sample=a.wav lovel=1 hivel=64 <region> sample=a.wav lovel=65 hivel=127\n"
        "<group> key=38 <region> sample=a.wav\n"
        "<group> key=48 <region> sample=a.wav\n"
        "#include \"inc.sfz\"\n"
        "<group> key=56 <region> sample=a.wav\n";
    sfz::Sfizz s; s.setSampleRate(48000); s.setSamplesPerBlock(1024);
    std::string routing;
    CHECK(load(s, dir + "/kit.sfz", routing), "load failed");
    printf("regions %d, %s\n", s.getNumRegions(), routing.c_str());
    CHECK(s.getNumRegions() == 7, "regions %d (6 + placeholder)", s.getNumRegions());
    CHECK(routing == "5 routed", "%s", routing.c_str());
    const int notes[] = { 36, 38, 48, 42, 56 };
    const int want[] = { DrumFx::Kick, DrumFx::Snare, DrumFx::Toms, DrumFx::Cymbals, DrumFx::Other };
    for (int k = 0; k < 5; ++k) {
        auto e = play(s, notes[k]);
        printf("note %d:", notes[k]); for (double x : e) printf(" %.1f", x); printf("\n");
        for (int o = 0; o < 5; ++o) {
            if (o == want[k]) CHECK(e[o] > 1.0, "note %d silent on output %d", notes[k], o);
            else CHECK(e[o] == 0.0, "note %d leaked to output %d", notes[k], o);
        }
    }
    // Note 0 vel 1 (placeholder) is silent.
    { s.allSoundOff(); auto e = play(s, 0); double t = 0; for (double x : e) t += x; CHECK(t == 0.0, "placeholder made sound"); }

    // Kit with its own <effect>: left alone, everything on output 0.
    std::ofstream(dir + "/fxkit.sfz") << "<control> default_path=samples/\n<effect> type=lofi bitred=90\n"
        "<group> key=36 <region> sample=a.wav\n";
    sfz::Sfizz s2; s2.setSampleRate(48000); s2.setSamplesPerBlock(1024);
    CHECK(load(s2, dir + "/fxkit.sfz", routing), "fx kit load failed");
    printf("fx kit: %s\n", routing.c_str());
    CHECK(routing.find("own effects") != std::string::npos, "%s", routing.c_str());
    { auto e = play(s2, 36); CHECK(e[0] > 1.0 && e[1] == 0.0, "fx kit kick not on output 0"); }

    // Missing kit: load fails or has only the placeholder.
    sfz::Sfizz s3;
    bool ok = s3.loadSfzString(dir + "/.w.sfz", groupRoutingWrapper(dir + "/nope.sfz"));
    printf("missing kit: ok=%d regions=%d\n", ok, s3.getNumRegions());
    CHECK(!ok || s3.getNumRegions() <= 1, "missing kit has regions");
    printf(fails ? "route_test: %d failure(s)\n" : "route_test: all passed\n", fails);
    return fails ? 1 : 0;
}
