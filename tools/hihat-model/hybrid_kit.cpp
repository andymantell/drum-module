// Tries a recorded-kind hybrid hi-hat (.hyb version 2) on the build machine, with the
// same code the app runs: records the takes through sfizz (HatRecorder.h), then plays
//   hybrid_kit file.hyb kit.sfz out.raw groove            64 eighths, pedal opens then closes
//   hybrid_kit file.hyb kit.sfz out.raw hit <openness> <velocity> <seconds>
// out.raw: float32 stereo interleaved, 48 kHz. Link with a host build of sfizz (KITS.md).
#include "HatRecorder.h"
#include <sfizz.hpp>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
int main(int c, char** v)
{
    if (c < 5) return 2;
    std::ifstream in(v[1], std::ios::binary);
    std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    std::string e;
    auto m = HybridHatModel::load(d.data(), d.size(), e);
    if (!m) { std::printf("load: %s\n", e.c_str()); return 1; }
    sfz::Sfizz synth;
    synth.setSamplesPerBlock(256);
    synth.setSampleRate(float(m->sampleRate()));
    if (!synth.loadSfzFile(v[2])) { std::printf("kit did not load\n"); return 1; }
    synth.enableFreeWheeling();
    const auto t0 = std::chrono::steady_clock::now();
    const int made = recordHatTakes(synth, *m, 1, 256);
    const double secs = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    double audio = 0; size_t bytes = 0;
    for (int i = 0; i < m->takeCount(); ++i) { audio += double(m->take(i).pcm.size() / 2) / m->sampleRate(); bytes += m->take(i).pcm.size() * 2; }
    std::fprintf(stderr, "%d takes, %.0f s of audio, %.1f MB, recorded in %.1f s; has audio: %d\n", made, audio, bytes / 1e6, secs, int(m->hasAudio()));
    HybridHat h; h.setModel(m.get());
    if (!h.active()) return 1;
    const int sr = 48000; std::vector<float> l, r;
    if (!std::strcmp(v[4], "groove")) {
        const int step = int(0.3 * sr), N = 64; l.assign(size_t(N * step + 2 * sr), 0); r = l; float last = 0;
        for (size_t i = 0; i < l.size(); i += 96) {
            if (i % size_t(step) == 0 && int(i / step) < N) { int k = int(i / step); float ph = float(k) / float(N - 1); float o = 1.0f - std::abs(2 * ph - 1);
                h.hit(o, k % 2 == 0 ? 110 : 70, o < last - 0.02f ? 0.05f : 0.15f); last = o; }
            h.render(l.data() + i, r.data() + i, int(std::min<size_t>(96, l.size() - i)), sr); }
    } else {
        h.setFixedTake(0);
        l.assign(size_t(atof(v[7]) * sr), 0); r = l; h.hit(float(atof(v[5])), atoi(v[6]), 0.04f);
        for (size_t i = 0; i < l.size(); i += 96) h.render(l.data() + i, r.data() + i, int(std::min<size_t>(96, l.size() - i)), sr);
    }
    std::vector<float> o(l.size() * 2);
    for (size_t i = 0; i < l.size(); ++i) { o[2 * i] = l[i]; o[2 * i + 1] = r[i]; }
    FILE* f = std::fopen(v[3], "wb"); std::fwrite(o.data(), 4, o.size(), f); std::fclose(f);
    return 0;
}
