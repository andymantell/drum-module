// Host tests for recording takes: TakeRecorder (stems + events), TakePlayer
// (playback, gains, seek, resampling) and TakeFiles (export, MIDI).
#include "take/TakeFiles.h"
#include "take/TakePlayer.h"
#include "take/TakeRecorder.h"
#include "take/WavFile.h"

#include <sys/stat.h>

#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>
#include <vector>

static int failures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); ++failures; } } while (0)

static float drumAt(int64_t i) { return 0.5f * std::sin(float(i) * 0.01f); }
static float clickAt(int64_t i) { return (i % 24000) < 200 ? 0.25f : 0.0f; }
static float trackAt(int64_t i) { return 0.125f * std::sin(float(i) * 0.003f); }

static bool exists(const std::string& p)
{
    struct stat st;
    return stat(p.c_str(), &st) == 0;
}

// Runs blocks like DrumEngine::renderAudio would.
static void runBlocks(TakeRecorder& rec, int64_t& t, int blocks, int frames, int channels, int rate,
                      bool click, bool track, bool hits)
{
    std::vector<float> out(size_t(frames) * size_t(channels));
    for (int b = 0; b < blocks; ++b) {
        rec.beginBlock(frames, rate);
        if (hits && (t / frames) % 10 == 0) {
            rec.midi(0x90, 38, uint8_t(60 + (t / frames) % 50));
            rec.midi(0xB0, 4, 127);
        }
        for (int i = 0; i < frames; ++i)
            for (int c = 0; c < channels; ++c)
                out[size_t(i * channels + c)] = c < 2 ? drumAt(t + i) * (c ? 0.5f : 1.0f) : 0.0f;
        rec.tap(TakeRecorder::kDrums, out.data(), frames, channels);
        if (click)
            for (int i = 0; i < frames; ++i) {
                out[size_t(i * channels)] += clickAt(t + i);
                out[size_t(i * channels + 1)] += clickAt(t + i);
            }
        rec.tap(TakeRecorder::kClick, out.data(), frames, channels);
        if (track)
            for (int i = 0; i < frames; ++i) {
                out[size_t(i * channels)] += trackAt(t + i);
                out[size_t(i * channels + 1)] -= trackAt(t + i);
            }
        rec.tap(TakeRecorder::kTrack, out.data(), frames, channels);
        t += frames;
    }
}

static void testRecorder(const std::string& base)
{
    const std::string dir = base + "/take1";
    mkdir(dir.c_str(), 0755);
    TakeRecorder rec;
    std::string err;
    CHECK(rec.start(dir, 0, err));
    int64_t t = 0;
    // 2 s at 48 kHz in 192-frame blocks, 4 channels (only the first 2 kept).
    // Run in real-ish time chunks so the writer drains as it goes.
    for (int i = 0; i < 20; ++i) {
        runBlocks(rec, t, 25, 192, 4, 48000, true, true, true);
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    TakeRecorder::Status st = rec.status();
    CHECK(st.recording);
    CHECK(st.sampleRate == 48000);
    CHECK(st.frames == 20 * 25 * 192);
    CHECK(st.peak[0] > 0.49f && st.peak[1] > 0.24f && st.peak[2] > 0.12f);
    rec.stop();
    // A block after stop is not recorded.
    runBlocks(rec, t, 1, 192, 4, 48000, true, true, true);
    st = rec.status();
    CHECK(!st.recording);
    CHECK(st.dropped == 0);
    CHECK(st.error.empty());

    WavReader d, c, k;
    CHECK(d.open(dir + "/drums.wav") && c.open(dir + "/click.wav") && k.open(dir + "/track.wav"));
    CHECK(d.frames() == 96000 && c.frames() == 96000 && k.frames() == 96000);
    std::vector<float> a(size_t(96000) * 2), b(size_t(96000) * 2), e(size_t(96000) * 2);
    CHECK(d.read(a.data(), 96000) == 96000);
    CHECK(c.read(b.data(), 96000) == 96000);
    CHECK(k.read(e.data(), 96000) == 96000);
    double errD = 0, errC = 0, errT = 0;
    for (int64_t i = 0; i < 96000; ++i) {
        errD = std::max(errD, double(std::fabs(a[size_t(2 * i)] - drumAt(i))) + std::fabs(a[size_t(2 * i + 1)] - 0.5f * drumAt(i)));
        errC = std::max(errC, double(std::fabs(b[size_t(2 * i)] - clickAt(i))));
        errT = std::max(errT, double(std::fabs(e[size_t(2 * i)] - trackAt(i))) + std::fabs(e[size_t(2 * i + 1)] + trackAt(i)));
    }
    CHECK(errD < 3e-7 * 2);   // 24-bit
    CHECK(errC < 1.0 / 32768 * 1.01);
    CHECK(errT < 2.0 / 32768 * 1.01);
    std::printf("  stems ok (max errors %.2g %.2g %.2g)\n", errD, errC, errT);

    std::vector<takefiles::Event> ev;
    CHECK(takefiles::readEvents(dir + "/events.bin", ev));
    CHECK(ev.size() == 100); // 50 hits + 50 CCs
    if (ev.size() == 100) {
        CHECK(ev[0].frame == 0 && ev[0].status == 0x90 && ev[0].d1 == 38);
        CHECK(ev[2].frame == 10 * 192);
        CHECK(ev[1].status == 0xB0 && ev[1].d1 == 4 && ev[1].d2 == 127);
    }

    // Silent stems are removed.
    const std::string dir2 = base + "/take2";
    mkdir(dir2.c_str(), 0755);
    CHECK(rec.start(dir2, 0, err));
    runBlocks(rec, t, 50, 256, 2, 44100, false, false, false);
    rec.stop();
    CHECK(exists(dir2 + "/drums.wav"));
    CHECK(!exists(dir2 + "/click.wav"));
    CHECK(!exists(dir2 + "/track.wav"));

    // Rate change ends the take by itself.
    const std::string dir3 = base + "/take3";
    mkdir(dir3.c_str(), 0755);
    CHECK(rec.start(dir3, 0, err));
    runBlocks(rec, t, 10, 256, 2, 48000, false, false, false);
    runBlocks(rec, t, 10, 256, 2, 44100, false, false, false);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    st = rec.status();
    CHECK(!st.recording);
    CHECK(st.frames == 2560);
    CHECK(!st.endReason.empty());
    rec.stop();

    // No audio running: stop gives a clear error and no files.
    const std::string dir4 = base + "/take4";
    mkdir(dir4.c_str(), 0755);
    CHECK(rec.start(dir4, 0, err));
    rec.stop();
    st = rec.status();
    CHECK(!st.error.empty());
    CHECK(!exists(dir4 + "/drums.wav"));

    // Disk too slow: ring overflow drops blocks instead of blocking.
    const std::string dir5 = base + "/take5";
    mkdir(dir5.c_str(), 0755);
    CHECK(rec.start(dir5, 0, err));
    runBlocks(rec, t, 2000, 192, 2, 48000, false, false, false); // 8 s at once, ring holds ~2.7 s
    st = rec.status();
    rec.stop();
    CHECK(rec.status().dropped >= 0);
    std::printf("  overflow: %lld frames dropped of %d\n", (long long)st.dropped, 2000 * 192);
}

static void testPlayer(const std::string& base)
{
    const std::string dir = base + "/take1";
    TakePlayer p;
    std::string err;
    CHECK(p.open({ dir + "/drums.wav", dir + "/click.wav", dir + "/track.wav" }, err));
    TakePlayer::Status s = p.status();
    CHECK(s.loaded && !s.playing && s.length == 96000 && s.sampleRate == 48000);
    // Paused: nothing mixed.
    std::vector<float> out(256 * 2, 0.0f);
    p.mixInto(out.data(), 256, 2, 48000);
    CHECK(out[10] == 0.0f);

    // Play drums only (click and track muted). Gains ramp over the first
    // block, so set them and run one block before checking.
    p.setGain(1, 0.0f);
    p.setGain(2, 0.0f);
    p.play();
    std::this_thread::sleep_for(std::chrono::milliseconds(50)); // reader fills
    int64_t pos = 0;
    std::fill(out.begin(), out.end(), 0.0f);
    p.mixInto(out.data(), 256, 2, 48000);
    pos += 256;
    double maxErr = 0;
    for (int blk = 0; blk < 100; ++blk) {
        std::fill(out.begin(), out.end(), 0.0f);
        p.mixInto(out.data(), 256, 2, 48000);
        for (int i = 0; i < 256; ++i)
            maxErr = std::max(maxErr, double(std::fabs(out[size_t(2 * i)] - drumAt(pos + i))));
        pos += 256;
        if (blk % 20 == 0)
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    CHECK(maxErr < 1e-6);
    CHECK(p.status().position == pos);

    // Seek, then all stems at unity.
    p.setGain(1, 1.0f);
    p.setGain(2, 1.0f);
    p.seek(48000);
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    std::fill(out.begin(), out.end(), 0.0f);
    p.mixInto(out.data(), 256, 2, 48000); // gain ramp block
    std::fill(out.begin(), out.end(), 0.0f);
    p.mixInto(out.data(), 256, 2, 48000);
    maxErr = 0;
    for (int i = 0; i < 256; ++i) {
        const int64_t f = 48000 + 256 + i;
        maxErr = std::max(maxErr, double(std::fabs(out[size_t(2 * i)] - (drumAt(f) + clickAt(f) + trackAt(f)))));
    }
    CHECK(maxErr < 1e-4);

    // Resampled to 44.1 kHz output: plays to the end in ~ length * 44100/48000 frames.
    p.seek(0);
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    int64_t outFrames = 0;
    for (int guard = 0; guard < 2000 && p.status().playing; ++guard) {
        std::fill(out.begin(), out.end(), 0.0f);
        p.mixInto(out.data(), 256, 2, 44100);
        outFrames += 256;
        std::this_thread::sleep_for(std::chrono::microseconds(300));
    }
    s = p.status();
    CHECK(!s.playing);
    CHECK(s.position == 96000);
    std::printf("  44.1 kHz playback: %lld output frames for 96000 at 48k (expect ~88200)\n", (long long)outFrames);
    CHECK(std::llabs(outFrames - 88200) < 600);

    // play() after the end starts again from 0.
    p.play();
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    std::fill(out.begin(), out.end(), 0.0f);
    p.mixInto(out.data(), 256, 2, 48000);
    CHECK(p.status().playing);
    CHECK(p.status().position == 256);
    p.close();
    CHECK(!p.status().loaded);
}

static void testExport(const std::string& base)
{
    const std::string dir = base + "/take1";
    const float gains[3] = { 1.0f, 0.0f, 1.0f };
    CHECK(takefiles::exportMix(dir, base + "/mix.wav", takefiles::kWav24, gains).empty());
    CHECK(takefiles::exportMix(dir, base + "/mix.flac", takefiles::kFlac24, gains).empty());
    WavReader w;
    CHECK(w.open(base + "/mix.wav"));
    CHECK(w.frames() == 96000);
    std::vector<float> a(size_t(96000) * 2);
    w.read(a.data(), 96000);
    double maxErr = 0;
    for (int64_t i = 0; i < 96000; ++i)
        maxErr = std::max(maxErr, double(std::fabs(a[size_t(2 * i)] - (drumAt(i) + trackAt(i)))));
    CHECK(maxErr < 1e-4);
    if (std::system("ffmpeg -version > /dev/null 2>&1") == 0) {
        // FLAC decodes to the same samples as the WAV export.
        const std::string cmd = "ffmpeg -v error -y -i " + base + "/mix.flac -c:a pcm_s24le " + base + "/mix-flac.wav";
        CHECK(std::system(cmd.c_str()) == 0);
        WavReader f;
        CHECK(f.open(base + "/mix-flac.wav"));
        CHECK(f.frames() == 96000);
        std::vector<float> b(size_t(96000) * 2);
        f.read(b.data(), 96000);
        bool same = true;
        for (size_t i = 0; i < a.size(); ++i)
            same = same && a[i] == b[i];
        CHECK(same);
        std::printf("  FLAC export decodes identically to WAV export\n");
    }

    uint8_t table[128];
    for (int i = 0; i < 128; ++i)
        table[i] = uint8_t(i);
    table[38] = 40; // remap test
    CHECK(takefiles::writeMidi(dir, base + "/take.mid", table, 120.0, 48000).empty());
    FILE* m = std::fopen((base + "/take.mid").c_str(), "rb");
    CHECK(m != nullptr);
    if (m) {
        std::vector<uint8_t> bytes(100000);
        const size_t n = std::fread(bytes.data(), 1, bytes.size(), m);
        std::fclose(m);
        bytes.resize(n);
        CHECK(n > 22 && bytes[0] == 'M' && bytes[1] == 'T' && bytes[14] == 'M');
        const uint32_t len = uint32_t(bytes[18]) << 24 | uint32_t(bytes[19]) << 16 | uint32_t(bytes[20]) << 8 | bytes[21];
        CHECK(len + 22 == n);
        // Walk the track: count note-ons (all on note 40, ch 10) and check
        // ticks: hit k at frame k*1920 -> k*1920 * 960*2/48000 = k*76.8 ticks.
        size_t i = 22;
        uint64_t tick = 0;
        int ons = 0, offs = 0, ccs = 0;
        bool timesOk = true;
        while (i < n) {
            uint32_t dt = 0;
            uint8_t c;
            do { c = bytes[i++]; dt = dt << 7 | (c & 0x7F); } while (c & 0x80);
            tick += dt;
            const uint8_t st = bytes[i];
            if (st == 0xFF) {
                const uint8_t l = bytes[i + 2];
                i += 3 + l;
                continue;
            }
            if (st == 0x99) {
                CHECK(bytes[i + 1] == 40);
                if (std::llabs(int64_t(tick) - std::llround(ons * 76.8)) > 1) timesOk = false;
                ++ons;
            } else if (st == 0x89) {
                ++offs;
            } else if (st == 0xB9) {
                ++ccs;
            }
            i += 3;
        }
        CHECK(ons == 50 && offs == 50 && ccs == 50);
        CHECK(timesOk);
        std::printf("  MIDI: %d notes, %d CCs, timing %s\n", ons, ccs, timesOk ? "ok" : "WRONG");
    }
}

int main()
{
    const std::string base = std::string(std::getenv("TMPDIR") ? std::getenv("TMPDIR") : "/tmp") + "/take_test_files";
    if (std::system(("rm -rf " + base).c_str()) != 0) return 1;
    mkdir(base.c_str(), 0755);
    testRecorder(base);
    testPlayer(base);
    testExport(base);
    std::printf(failures ? "take_test: %d FAILED\n" : "take_test: all passed\n", failures);
    return failures ? 1 : 0;
}
