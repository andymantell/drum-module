// Host test for KitMixer (per-pad volume/pan/mute/solo and output routing).
#include "KitMixer.h"

#include <cmath>
#include <cstdio>
#include <vector>

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("  FAIL %s:%d: %s\n", __FILE__, __LINE__, #c); ++fails; } } while (0)

static bool near(float a, float b) { return std::fabs(a - b) < 1e-4f; }

struct Bench {
    static constexpr int N = 64;
    std::vector<float> pads[2 * KitMixer::kNumChannels];
    std::vector<float> groups[2 * DrumFx::kNumGroups];
    std::vector<float> out;
    int channels;
    explicit Bench(int ch) : channels(ch)
    {
        for (auto& p : pads) p.assign(N, 0.0f);
        for (auto& g : groups) g.assign(N, 0.0f);
        out.assign(size_t(N) * ch, 0.0f);
    }
    void feed(int pad, float l, float r)
    {
        for (int i = 0; i < N; ++i) {
            pads[2 * pad][size_t(i)] = l;
            pads[2 * pad + 1][size_t(i)] = r;
        }
    }
    void run(KitMixer& m)
    {
        const float* pl[KitMixer::kNumChannels];
        const float* pr[KitMixer::kNumChannels];
        for (int c = 0; c < KitMixer::kNumChannels; ++c) {
            pl[c] = pads[2 * c].data();
            pr[c] = pads[2 * c + 1].data();
        }
        float* gl[DrumFx::kNumGroups];
        float* gr[DrumFx::kNumGroups];
        for (int g = 0; g < DrumFx::kNumGroups; ++g) {
            gl[g] = groups[2 * g].data();
            gr[g] = groups[2 * g + 1].data();
        }
        std::fill(out.begin(), out.end(), 0.0f);
        m.mixPads(pl, pr, N, gl, gr, out.data(), channels);
    }
    // Last frame's values.
    float gL(int g) const { return groups[2 * g][N - 1]; }
    float gR(int g) const { return groups[2 * g + 1][N - 1]; }
    float o(int c) const { return out[size_t(N - 1) * channels + c]; }
};

static void testNotes()
{
    printf("note to channel\n");
    CHECK(KitMixer::channelForGmNote(36) == KitMixer::Kick);
    CHECK(KitMixer::channelForGmNote(38) == KitMixer::Snare);
    CHECK(KitMixer::channelForGmNote(48) == KitMixer::Tom1);
    CHECK(KitMixer::channelForGmNote(45) == KitMixer::Tom2);
    CHECK(KitMixer::channelForGmNote(43) == KitMixer::Floor);
    CHECK(KitMixer::channelForGmNote(46) == KitMixer::HiHat);
    CHECK(KitMixer::channelForGmNote(44) == KitMixer::Pedal);
    CHECK(KitMixer::channelForGmNote(49) == KitMixer::Crash1);
    CHECK(KitMixer::channelForGmNote(57) == KitMixer::Crash2);
    CHECK(KitMixer::channelForGmNote(51) == KitMixer::Ride);
    CHECK(KitMixer::channelForGmNote(56) == KitMixer::Other);
    // Every channel's FX group matches DrumFx's own grouping of its notes.
    for (int n = 0; n < 128; ++n)
        CHECK(KitMixer::fxGroup(KitMixer::channelForGmNote(n)) == DrumFx::groupForKitNote(n));
}

static void testLevels()
{
    printf("volume, pan, mute, solo\n");
    KitMixer m;
    Bench b(2);
    b.feed(KitMixer::Kick, 0.5f, 0.5f);
    b.feed(KitMixer::Snare, 0.25f, 0.25f);
    b.run(m);
    CHECK(near(b.gL(DrumFx::Kick), 0.5f) && near(b.gR(DrumFx::Kick), 0.5f));
    CHECK(near(b.gL(DrumFx::Snare), 0.25f));
    CHECK(near(b.o(0), 0.0f)); // main mix is DrumFx's job, nothing direct

    m.setChannel(KitMixer::Kick, 0.5f, 1.0f, false, false); // half, hard right
    b.run(m); // ramps
    CHECK(b.groups[2 * DrumFx::Kick][0] > 0.4f); // starts near the old gain: no jump
    b.run(m);
    CHECK(near(b.gL(DrumFx::Kick), 0.0f) && near(b.gR(DrumFx::Kick), 0.25f));
    float peak = m.takePeak(KitMixer::Kick);
    CHECK(near(peak, 0.25f) || peak > 0.25f);
    CHECK(near(m.takePeak(KitMixer::Kick), 0.0f));

    m.setChannel(KitMixer::Snare, 1.0f, 0.0f, true, false); // mute
    b.run(m);
    b.run(m);
    CHECK(near(b.gL(DrumFx::Snare), 0.0f));

    m.setChannel(KitMixer::Snare, 1.0f, 0.0f, false, true); // solo snare
    b.run(m);
    b.run(m);
    CHECK(near(b.gL(DrumFx::Snare), 0.25f));
    CHECK(near(b.gR(DrumFx::Kick), 0.0f));
    m.setChannel(KitMixer::Snare, 1.0f, 0.0f, false, false);
    b.run(m);
    b.run(m);
    CHECK(near(b.gR(DrumFx::Kick), 0.25f));
}

static void testRouting()
{
    printf("routing\n");
    KitMixer m;
    Bench b(10);
    b.feed(KitMixer::Kick, 0.6f, 0.2f);
    b.feed(KitMixer::Tom1, 0.1f, 0.1f);
    CHECK(m.channelsNeeded() == 2);

    m.setRoute(KitMixer::Kick, 4 | KitMixer::kMono, false); // kick alone on output 5
    CHECK(m.channelsNeeded() == 5);
    b.run(m);
    CHECK(near(b.o(4), 0.4f));
    CHECK(near(b.o(5), 0.0f));
    CHECK(near(b.gL(DrumFx::Kick), 0.0f));
    CHECK(near(b.gL(DrumFx::Toms), 0.1f));

    m.setRoute(KitMixer::Kick, 2, true); // outputs 3-4 and the main mix
    b.run(m);
    CHECK(near(b.o(2), 0.6f) && near(b.o(3), 0.2f));
    CHECK(near(b.gL(DrumFx::Kick), 0.6f));

    Bench phone(2); // phone audio: only 2 channels, so it falls back to main
    phone.feed(KitMixer::Kick, 0.6f, 0.2f);
    m.setRoute(KitMixer::Kick, 4 | KitMixer::kMono, false);
    phone.run(m);
    CHECK(near(phone.gL(DrumFx::Kick), 0.6f));
    CHECK(near(phone.o(0), 0.0f) && near(phone.o(1), 0.0f));

    // Main outputs and sources.
    std::vector<float> l(8, 0.3f), r(8, -0.3f), out(8 * 10, 0.0f), st(16, 0.0f);
    m.setMainOutput(2);
    m.addMain(l.data(), r.data(), 8, out.data(), 10);
    CHECK(near(out[2], 0.3f) && near(out[3], -0.3f) && near(out[0], 0.0f));
    std::vector<float> two(16, 0.0f);
    m.addMain(l.data(), r.data(), 8, two.data(), 2);
    CHECK(near(two[0], 0.3f)); // outputs 3-4 don't exist: main falls back to 1-2
    CHECK(m.mainChannel(10) == 2 && m.mainChannel(2) == 0);

    for (int i = 0; i < 8; ++i) { st[size_t(2 * i)] = 0.5f; st[size_t(2 * i + 1)] = 0.5f; }
    std::fill(out.begin(), out.end(), 0.0f);
    m.setSourceRoute(KitMixer::Click, 8, false); // click on outputs 9-10 only
    m.routeSource(KitMixer::Click, st.data(), 8, out.data(), 10);
    CHECK(near(out[8], 0.5f) && near(out[9], 0.5f) && near(out[2], 0.0f));
    std::fill(out.begin(), out.end(), 0.0f);
    m.setSourceRoute(KitMixer::PlayAlong, 8, true); // both
    m.routeSource(KitMixer::PlayAlong, st.data(), 8, out.data(), 10);
    CHECK(near(out[8], 0.5f) && near(out[2], 0.5f));
    CHECK(m.channelsNeeded() == 10);
    std::fill(two.begin(), two.end(), 0.0f);
    m.routeSource(KitMixer::Click, st.data(), 8, two.data(), 2); // no outputs 9-10: main
    CHECK(near(two[0], 0.5f));
}

int main()
{
    testNotes();
    testLevels();
    testRouting();
    if (fails) {
        printf("\n%d CHECK(S) FAILED\n", fails);
        return 1;
    }
    printf("kit mixer: all checks passed\n");
    return 0;
}
