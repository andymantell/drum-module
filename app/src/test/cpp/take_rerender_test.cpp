// Re-render check against a real sfizz build (not in run.sh: needs sfizz f9336e5
// built for the host). Build it with a small CMake project that does
// add_subdirectory(.deps/sfizz-f9336e5), compiles this file plus take/TakeRender.cpp,
// take/TakeFiles.cpp, take/FlacEncoder.cpp, take/TakeRecorder.cpp, SfzGroupRouting.cpp
// KitMixer.cpp and DrumFx.cpp with app/src/main/cpp on the include path, and links
// sfizz::internal sfizz::compile_options sfizz::static (Release, as in the app).
#include "take/TakeRender.h"
#include "take/TakeRecorder.h"
#include "take/WavFile.h"
#include <cmath>
#include <cstdlib>
#include <cstdio>
#include <fstream>
#include <thread>
#include <vector>
#include <sys/stat.h>
static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %d %s\n", __LINE__, #c); ++fails; } } while (0)
static void wav(const std::string& path, float freq) {
    const int rate = 48000, n = 4800;
    std::ofstream f(path, std::ios::binary);
    auto u32 = [&](uint32_t v) { f.write((const char*)&v, 4); };
    auto u16 = [&](uint16_t v) { f.write((const char*)&v, 2); };
    f.write("RIFF", 4); u32(36 + n * 2); f.write("WAVEfmt ", 8); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16);
    f.write("data", 4); u32(n * 2);
    for (int i = 0; i < n; ++i) { int16_t s = int16_t(16000 * std::sin(2 * M_PI * freq * i / rate)); f.write((const char*)&s, 2); }
}
int main() {
    const std::string dir = std::string(getenv("TMPDIR") ? getenv("TMPDIR") : "/tmp") + "/rerender_test";
    system(("rm -rf " + dir + " && mkdir -p " + dir + "/kit " + dir + "/take").c_str());
    wav(dir + "/kit/a.wav", 200);
    { std::ofstream k(dir + "/kit/kit.sfz"); k << "<region> sample=a.wav key=36\n<region> sample=a.wav key=40 pitch_keycenter=36\n"; }
    TakeRecorder rec; std::string err;
    CHECK(rec.start(dir + "/take", 0, err));
    std::vector<float> out(256 * 2, 0.0f);
    // 1 s of 256-frame blocks; kit note 36 at block 10 (frame 2560), 38 at block 100 (frame 25600).
    for (int b = 0; b < 188; ++b) {
        rec.beginBlock(256, 48000);
        if (b == 10) rec.midi(0x90, 36, 100);
        if (b == 100) rec.midi(0x90, 38, 100);
        rec.tap(0, out.data(), 256, 2); rec.tap(1, out.data(), 256, 2); rec.tap(2, out.data(), 256, 2);
    }
    rec.stop();
    unsigned char table[128];
    for (int i = 0; i < 128; ++i) table[i] = i;
    table[38] = 40; // the "new kit" plays the snare hit on its note 40
    const float fx[15] = { 0, -18, 4, 10, 120, 0, 0, 0, 0.4f, 1.2f, 0.18f, 0, 0, 0, 0 };
    std::atomic<float> prog{0}; std::atomic<bool> cancel{false};
    std::string e = rerenderDrums(dir + "/take", dir + "/out.wav", dir + "/kit/kit.sfz", table, fx, &prog, &cancel);
    if (!e.empty()) printf("error: %s\n", e.c_str());
    CHECK(e.empty());
    WavReader r; CHECK(r.open(dir + "/out.wav"));
    CHECK(r.frames() == 188 * 256);
    std::vector<float> a(size_t(r.frames()) * 2);
    r.read(a.data(), int(r.frames()));
    auto firstAbove = [&](int64_t from) { for (int64_t i = from; i < r.frames(); ++i) if (std::fabs(a[2*i]) > 1e-3f) return i; return int64_t(-1); };
    int64_t h1 = firstAbove(0), h2 = firstAbove(2560 + 4800 + 100);
    printf("hit 1 at frame %lld (expect ~2560), hit 2 at %lld (expect ~25600), progress %.2f\n", (long long)h1, (long long)h2, prog.load());
    CHECK(h1 >= 2560 && h1 < 2580);
    CHECK(h2 >= 25600 && h2 < 25620);
    printf(fails ? "FAILED\n" : "rerender ok\n");
    return fails;
}
