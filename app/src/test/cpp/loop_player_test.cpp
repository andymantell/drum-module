// Host tests for the drum loop player: notes on their exact frame whatever
// the buffer size, in step with the metronome's clicks, looping, note map,
// bar-line switching, one-shot sequences and click start/stop.
// Run with: sh app/src/test/cpp/run.sh

#include "LoopPlayer.h"
#include "Metronome.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <vector>

static int failures = 0;
#define CHECK(cond)                                                                    \
    do {                                                                               \
        if (!(cond)) {                                                                 \
            std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);               \
            ++failures;                                                                \
        }                                                                              \
    } while (0)

struct Hit {
    long frame;
    int note;
    int vel;
};

static std::unique_ptr<LoopPlayer::Sequence> seq(std::vector<LoopPlayer::Event> ev, double len, int bpb,
                                                 bool repeat, int id)
{
    auto s = std::make_unique<LoopPlayer::Sequence>();
    s->events = std::move(ev);
    s->lengthBeats = len;
    s->beatsPerBar = bpb;
    s->repeat = repeat;
    s->id = id;
    return s;
}

// Runs the player for `total` frames in blocks (irregular when block <= 0),
// like DrumEngine does: beginBuffer then render, optionally split into
// sub-blocks of at most `chunk` frames.
static std::vector<Hit> run(LoopPlayer& p, int sr, float bpm, long total, int block, int chunk = 1024,
                            std::vector<LoopPlayer::BufferInfo>* infos = nullptr, long startFrame = 0)
{
    std::vector<Hit> hits;
    long done = 0;
    unsigned seed = 7;
    while (done < total) {
        int n = block;
        if (block <= 0) {
            seed = seed * 1103515245u + 12345u;
            n = 1 + int((seed >> 16) % 900);
        }
        n = int(std::min<long>(n, total - done));
        LoopPlayer::BufferInfo info = p.beginBuffer(false);
        if (infos)
            infos->push_back(info);
        for (int c = 0; c < n;) {
            const int m = std::min(chunk, n - c);
            const long base = startFrame + done + c;
            p.render(m, sr, bpm, [&](int off, int note, int vel) {
                CHECK(off >= 0 && off < m);
                hits.push_back({ base + off, note, vel });
            });
            c += m;
        }
        done += n;
    }
    return hits;
}

static void testExactFrames()
{
    // Quarter-note kicks and eighth-note hats over one 4/4 bar at 120 BPM,
    // 48 kHz: a beat is 24000 frames.
    std::vector<LoopPlayer::Event> ev;
    for (int i = 0; i < 4; ++i)
        ev.push_back({ double(i), 36, 100 });
    for (int i = 0; i < 8; ++i)
        ev.push_back({ i * 0.5, 42, 80 });
    for (int block : { 64, 192, 256, 480, 1000, 4096, 0 }) {
        LoopPlayer p;
        p.setSequence(seq(ev, 4.0, 4, true, 1), LoopPlayer::NextBarFromStart);
        p.start();
        auto hits = run(p, 48000, 120.0f, 48000L * 4 + 10, block, 1024);
        // 2 bars played (4 s at 120 BPM = 8 beats), plus the first notes of bar 3.
        int kicks = 0, hats = 0;
        for (const Hit& h : hits) {
            if (h.note == 36) {
                CHECK(h.frame == long(kicks) * 24000);
                ++kicks;
            } else {
                CHECK(h.frame == long(hats) * 12000);
                ++hats;
            }
        }
        CHECK(kicks == 9);
        CHECK(hats == 17);
    }
}

static void testInStepWithMetronome()
{
    // Odd tempo and rate: the loop's beat notes must land on the same frames
    // as the metronome's clicks (both count fractional frames the same way).
    const int sr = 44100;
    const float bpm = 97.0f;
    std::vector<LoopPlayer::Event> ev;
    for (int i = 0; i < 4; ++i)
        ev.push_back({ double(i), 36, 100 });
    LoopPlayer p;
    p.setSequence(seq(ev, 4.0, 4, true, 1), LoopPlayer::NextBarFromStart);
    p.start();
    auto hits = run(p, sr, bpm, long(sr) * 20, 0, 1024);
    const double fpb = double(sr) * 60.0 / double(bpm);
    int i = 0;
    for (const Hit& h : hits) {
        // Metronome places beat k at int(k * fpb) (accumulated); allow 1 frame
        // for accumulated rounding over 32 beats.
        CHECK(std::labs(h.frame - long(i * fpb)) <= 1);
        ++i;
    }
    CHECK(i >= 32);
}

static void testNoteMapAndDynamics()
{
    LoopPlayer p;
    uint8_t map[128];
    for (int n = 0; n < 128; ++n)
        map[n] = uint8_t(n);
    map[42] = 22;  // this kit's closed hat
    map[46] = 255; // no open hat: silent
    p.setNoteMap(map);
    p.setDynamics(0.5f);
    p.setSequence(seq({ { 0.0, 42, 100 }, { 1.0, 46, 100 }, { 2.0, 38, 2 } }, 4.0, 4, true, 3),
                  LoopPlayer::NextBarFromStart);
    p.start();
    auto hits = run(p, 48000, 120.0f, 24000 * 3, 256);
    CHECK(hits.size() == 2);
    CHECK(hits.size() > 0 && hits[0].note == 22 && hits[0].vel == 50);
    CHECK(hits.size() > 1 && hits[1].note == 38 && hits[1].vel == 1);
    std::vector<uint8_t> flashed;
    CHECK(p.hitsSince(0, flashed) == 2);
    CHECK(flashed.size() == 2 && flashed[0] == 42 && flashed[1] == 38);
    CHECK(p.state().seqId == 3);
}

static void testSwitchAtBarLine()
{
    // Playing a 2-bar sequence; a new one set during beat 2 takes over at the
    // next bar line (beat 4), from its start.
    LoopPlayer p;
    std::vector<LoopPlayer::Event> a, b;
    for (int i = 0; i < 8; ++i)
        a.push_back({ double(i), 36, 100 });
    for (int i = 0; i < 4; ++i)
        b.push_back({ double(i) + 0.5, 38, 100 });
    p.setSequence(seq(a, 8.0, 4, true, 1), LoopPlayer::NextBarFromStart);
    p.start();
    auto h1 = run(p, 48000, 120.0f, 24000 * 2 + 100, 256); // into beat 2
    p.setSequence(seq(b, 4.0, 4, true, 2), LoopPlayer::NextBarFromStart);
    auto h2 = run(p, 48000, 120.0f, 24000 * 4, 256, 1024, nullptr, 24000 * 2 + 100);
    std::vector<Hit> all = h1;
    all.insert(all.end(), h2.begin(), h2.end());
    // Kicks on beats 0..3, then snares on 4.5, 5.5 ...
    int kicks = 0, snares = 0;
    for (const Hit& h : all) {
        if (h.note == 36) {
            CHECK(h.frame < 4 * 24000);
            ++kicks;
        } else {
            CHECK(h.frame == long((4.5 + snares) * 24000));
            ++snares;
        }
    }
    CHECK(kicks == 4);
    CHECK(snares == 2);
    CHECK(p.state().seqId == 2);

    // Keep place: a 4-bar song edited in bar 3 continues in bar 3 of the new one.
    LoopPlayer q;
    std::vector<LoopPlayer::Event> s1, s2;
    for (int bar = 0; bar < 4; ++bar) {
        s1.push_back({ bar * 4.0, uint8_t(60 + bar), 100 });
        s2.push_back({ bar * 4.0, uint8_t(70 + bar), 100 });
    }
    q.setSequence(seq(s1, 16.0, 4, true, 1), LoopPlayer::NextBarFromStart);
    q.start();
    run(q, 48000, 120.0f, 24000 * 9, 512); // in bar 3 (beat 9)
    q.setSequence(seq(s2, 16.0, 4, true, 2), LoopPlayer::NextBarKeepPlace);
    auto h3 = run(q, 48000, 120.0f, 24000 * 4, 512);
    CHECK(h3.size() == 1 && h3[0].note == 73);
}

static void testOneShotEnds()
{
    LoopPlayer p;
    p.setClickAlong(true);
    p.setSequence(seq({ { 0.0, 36, 100 }, { 3.0, 49, 120 } }, 4.0, 4, false, 9), LoopPlayer::NextBarFromStart);
    p.start();
    std::vector<LoopPlayer::BufferInfo> infos;
    auto hits = run(p, 48000, 120.0f, 24000 * 10, 480, 1024, &infos);
    CHECK(hits.size() == 2);
    CHECK(!infos.empty() && infos[0].started && infos[0].startClick);
    int stops = 0;
    for (const auto& i : infos)
        if (i.stopped) {
            ++stops;
            CHECK(i.stopClick);
        }
    CHECK(stops == 1);
    CHECK(!p.state().running);
    CHECK(p.state().endedCount == 1);

    // Without click-along, a running click is restarted but never stopped.
    LoopPlayer q;
    q.setSequence(seq({ { 0.0, 36, 100 } }, 4.0, 4, true, 1), LoopPlayer::NextBarFromStart);
    q.start();
    auto i1 = q.beginBuffer(true);
    CHECK(i1.started && i1.startClick);
    q.stop();
    auto i2 = q.beginBuffer(true);
    CHECK(i2.stopped && !i2.stopClick);
}

static void testTempoChangeKeepsBeat()
{
    // Tempo changes between buffers: positions stay continuous in beats.
    LoopPlayer p;
    std::vector<LoopPlayer::Event> ev;
    for (int i = 0; i < 16; ++i)
        ev.push_back({ i * 0.25, 42, 90 });
    p.setSequence(seq(ev, 4.0, 4, true, 1), LoopPlayer::NextBarFromStart);
    p.start();
    long frame = 0;
    float bpm = 90.0f;
    double expectBeat = 0.0;
    int count = 0;
    for (int b = 0; b < 400; ++b) {
        p.beginBuffer(false);
        const double before = p.state().beat;
        CHECK(std::fabs(before - std::fmod(expectBeat, 4.0)) < 1e-6 || std::fabs(before - 4.0) < 1e-6
              || before < 1e-6);
        p.render(256, 48000, bpm, [&](int, int, int) { ++count; });
        expectBeat += 256.0 * bpm / 60.0 / 48000.0;
        frame += 256;
        if (b % 50 == 49)
            bpm += 13.0f;
    }
    const int expected = int(std::floor(expectBeat / 0.25)) + 1;
    CHECK(std::abs(count - expected) <= 1);
}

static void testNoAllocAfterSetup()
{
    // Sanity: many sequence swaps do not leak (ASan reports leaks at exit).
    LoopPlayer p;
    p.start();
    for (int i = 0; i < 100; ++i) {
        p.setSequence(seq({ { 0.0, 36, 100 } }, 4.0, 4, true, i), LoopPlayer::Switch(i % 3));
        if (i == 0)
            p.start();
        run(p, 48000, 200.0f, 30000, 300);
    }
}

int main()
{
    testExactFrames();
    testInStepWithMetronome();
    testNoteMapAndDynamics();
    testSwitchAtBarLine();
    testOneShotEnds();
    testTempoChangeKeepsBeat();
    testNoAllocAfterSetup();
    // Cross-check against the real metronome: render clicks and loop beats
    // together like DrumEngine and compare frames.
    {
        Metronome m;
        m.setBpm(133.0f);
        m.setSound(Metronome::Beep);
        LoopPlayer p;
        p.setClickAlong(true);
        std::vector<LoopPlayer::Event> ev;
        for (int i = 0; i < 4; ++i)
            ev.push_back({ double(i), 36, 100 });
        p.setSequence(seq(ev, 4.0, 4, true, 1), LoopPlayer::NextBarFromStart);
        const int sr = 48000;
        const long total = sr * 8L;
        std::vector<float> out(size_t(total) * 2, 0.0f);
        std::vector<long> loopFrames;
        long done = 0;
        bool started = false;
        while (done < total) {
            const int n = int(std::min<long>(333, total - done));
            if (done == 333 * 3 && !started) {
                p.start();
                started = true;
            }
            auto info = p.beginBuffer(m.state().running);
            if (info.startClick)
                m.start();
            p.render(n, sr, m.bpm(), [&](int off, int, int) { loopFrames.push_back(done + off); });
            m.render(out.data() + done * 2, n, 2, sr);
            done += n;
        }
        // Click onsets: the Beep attack makes frame 0 exactly 0, so onset =
        // frame before the first non-zero sample after silence.
        std::vector<long> clicks;
        int zeros = 1 << 30;
        for (long i = 0; i < total; ++i) {
            if (out[size_t(i) * 2] != 0.0f) {
                if (zeros >= 200)
                    clicks.push_back(i - 1);
                zeros = 0;
            } else {
                ++zeros;
            }
        }
        CHECK(!clicks.empty() && clicks.size() == loopFrames.size());
        for (size_t i = 0; i < std::min(clicks.size(), loopFrames.size()); ++i)
            CHECK(clicks[i] == loopFrames[i]);
    }
    if (failures == 0)
        std::printf("loop_player_test: all passed\n");
    return failures == 0 ? 0 : 1;
}
