#include "TakeFiles.h"

#include "FlacEncoder.h"
#include "WavFile.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <map>

namespace takefiles {

bool readEvents(const std::string& path, std::vector<Event>& out)
{
    out.clear();
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f)
        return false;
    uint8_t b[12];
    while (std::fread(b, 1, sizeof(b), f) == sizeof(b)) {
        uint64_t frame = 0;
        for (int i = 0; i < 8; ++i)
            frame |= uint64_t(b[i]) << (8 * i);
        out.push_back(Event { int64_t(frame), b[8], b[9], b[10] });
    }
    std::fclose(f);
    return true;
}

std::string exportMix(const std::string& takeDir, const std::string& outPath, int format, const float gains[3],
                      std::atomic<float>* progress, const std::atomic<bool>* cancel)
{
    static const char* kStems[3] = { "drums.wav", "click.wav", "track.wav" };
    WavReader in[3];
    bool have[3] = {};
    int rate = 0;
    int64_t length = 0;
    for (int s = 0; s < 3; ++s) {
        if (gains[s] <= 0.0f)
            continue;
        have[s] = in[s].open(takeDir + "/" + kStems[s]);
        if (!have[s])
            continue;
        if (rate == 0)
            rate = in[s].sampleRate();
        if (in[s].sampleRate() != rate) {
            have[s] = false;
            continue;
        }
        length = std::max(length, in[s].frames());
    }
    if (rate == 0)
        return "Nothing to export (no audio in the parts you chose)";

    const bool flac = format == kFlac24 || format == kFlac16;
    const int bits = (format == kWav16 || format == kFlac16) ? 16 : 24;
    WavWriter wav;
    FlacEncoder enc;
    const bool opened = flac ? enc.open(outPath, rate, 2, bits) : wav.open(outPath, rate, 2, bits);
    if (!opened)
        return "Couldn't create " + outPath;

    constexpr int kChunk = 4096;
    std::vector<float> mix(size_t(kChunk) * 2), tmp(size_t(kChunk) * 8);
    std::vector<int32_t> ints(size_t(kChunk) * 2);
    const float scale = bits == 16 ? 32767.0f : 8388607.0f;
    bool ok = true;
    for (int64_t pos = 0; pos < length && ok; pos += kChunk) {
        if (cancel && cancel->load(std::memory_order_relaxed)) {
            ok = false;
            break;
        }
        const int n = int(std::min<int64_t>(kChunk, length - pos));
        std::fill(mix.begin(), mix.begin() + 2 * n, 0.0f);
        for (int s = 0; s < 3; ++s) {
            if (!have[s])
                continue;
            const int ch = in[s].channels();
            const int got = in[s].read(tmp.data(), n);
            for (int i = 0; i < got; ++i) {
                mix[size_t(2 * i)] += tmp[size_t(i * ch)] * gains[s];
                mix[size_t(2 * i + 1)] += tmp[size_t(i * ch + (ch > 1 ? 1 : 0))] * gains[s];
            }
        }
        if (flac) {
            for (int i = 0; i < 2 * n; ++i)
                ints[size_t(i)] = WavWriter::toInt(mix[size_t(i)], scale);
            ok = enc.write(ints.data(), n);
        } else {
            ok = wav.write(mix.data(), n);
        }
        if (progress)
            progress->store(float(double(pos + n) / double(length)), std::memory_order_relaxed);
    }
    if (flac)
        ok = enc.finish() && ok;
    else
        wav.close();
    if (!ok) {
        std::remove(outPath.c_str());
        return (cancel && cancel->load()) ? "Cancelled" : "Writing the file failed (storage full?)";
    }
    return "";
}

namespace {

void putVar(std::vector<uint8_t>& o, uint32_t v)
{
    uint8_t tmp[5];
    int n = 0;
    tmp[n++] = uint8_t(v & 0x7F);
    while (v >>= 7)
        tmp[n++] = uint8_t(0x80 | (v & 0x7F));
    while (n)
        o.push_back(tmp[--n]);
}

void put32be(std::vector<uint8_t>& o, uint32_t v)
{
    o.push_back(uint8_t(v >> 24));
    o.push_back(uint8_t(v >> 16));
    o.push_back(uint8_t(v >> 8));
    o.push_back(uint8_t(v));
}

} // namespace

std::string writeMidi(const std::string& takeDir, const std::string& outPath, const uint8_t noteTable[128],
                      double bpm, int sampleRate)
{
    std::vector<Event> ev;
    if (!readEvents(takeDir + "/events.bin", ev))
        return "This take has no MIDI events file";
    if (sampleRate <= 0)
        return "Unknown sample rate";
    bpm = std::max(20.0, std::min(bpm, 300.0));
    constexpr int kPpq = 960;
    const double ticksPerFrame = kPpq * bpm / 60.0 / sampleRate;
    auto tick = [&](int64_t frame) { return uint64_t(std::llround(double(frame) * ticksPerFrame)); };

    // (tick, order, bytes): order puts note-offs before note-ons on one tick.
    struct Out {
        uint64_t tick;
        int order;
        uint8_t b[3];
    };
    std::vector<Out> outs;
    const uint64_t gate = kPpq / 8; // 1/32 note
    for (size_t i = 0; i < ev.size(); ++i) {
        const Event& e = ev[i];
        const uint8_t type = e.status & 0xF0;
        if (type == 0x90 && e.d2 > 0) {
            const uint8_t note = noteTable[e.d1 & 0x7F];
            if (note > 127)
                continue;
            const uint64_t t = tick(e.frame);
            uint64_t off = t + gate;
            for (size_t j = i + 1; j < ev.size(); ++j) {
                const Event& n = ev[j];
                if ((n.status & 0xF0) == 0x90 && n.d2 > 0 && noteTable[n.d1 & 0x7F] == note) {
                    const uint64_t tn = tick(n.frame);
                    if (tn < off)
                        off = std::max(t + 1, tn);
                    break;
                }
                if (tick(n.frame) > off)
                    break;
            }
            outs.push_back(Out { t, 1, { 0x99, note, e.d2 } });
            outs.push_back(Out { off, 0, { 0x89, note, 0 } });
        } else if (type == 0xB0) {
            outs.push_back(Out { tick(e.frame), 1, { 0xB9, uint8_t(e.d1 & 0x7F), uint8_t(e.d2 & 0x7F) } });
        } else if (type == 0xA0) {
            const uint8_t note = noteTable[e.d1 & 0x7F];
            if (note <= 127)
                outs.push_back(Out { tick(e.frame), 1, { 0xA9, note, uint8_t(e.d2 & 0x7F) } });
        }
        // Recorded note-offs are replaced by the fixed gate above.
    }
    std::stable_sort(outs.begin(), outs.end(), [](const Out& a, const Out& b) {
        return a.tick != b.tick ? a.tick < b.tick : a.order < b.order;
    });

    std::vector<uint8_t> trk;
    // Tempo meta event.
    const uint32_t usPerQuarter = uint32_t(std::lround(60000000.0 / bpm));
    trk.insert(trk.end(), { 0x00, 0xFF, 0x51, 0x03, uint8_t(usPerQuarter >> 16), uint8_t(usPerQuarter >> 8),
                            uint8_t(usPerQuarter) });
    const char* name = "Drums";
    trk.insert(trk.end(), { 0x00, 0xFF, 0x03, 5 });
    trk.insert(trk.end(), name, name + 5);
    uint64_t last = 0;
    for (const Out& o : outs) {
        putVar(trk, uint32_t(std::min<uint64_t>(o.tick - last, 0x0FFFFFFF)));
        last = o.tick;
        trk.insert(trk.end(), o.b, o.b + 3);
    }
    trk.insert(trk.end(), { 0x00, 0xFF, 0x2F, 0x00 });

    std::vector<uint8_t> file = { 'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, uint8_t(kPpq >> 8), uint8_t(kPpq & 0xFF) };
    file.insert(file.end(), { 'M', 'T', 'r', 'k' });
    put32be(file, uint32_t(trk.size()));
    file.insert(file.end(), trk.begin(), trk.end());
    FILE* f = std::fopen(outPath.c_str(), "wb");
    if (!f)
        return "Couldn't create " + outPath;
    const bool ok = std::fwrite(file.data(), 1, file.size(), f) == file.size();
    std::fclose(f);
    return ok ? "" : "Writing the MIDI file failed";
}

} // namespace takefiles
