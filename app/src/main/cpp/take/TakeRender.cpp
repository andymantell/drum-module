#include "TakeRender.h"

#include "../DrumFx.h"
#include "../KitMixer.h"
#include "../SfzGroupRouting.h"
#include "TakeFiles.h"
#include "WavFile.h"

#include <sfizz.hpp>

#include <algorithm>
#include <array>
#include <vector>

std::string rerenderDrums(const std::string& takeDir, const std::string& outWav, const std::string& kitPath,
                          const unsigned char noteTable[128], const float fx[20], const std::string& impulsePath,
                          std::atomic<float>* progress,
                          const std::atomic<bool>* cancel, const unsigned char* channelOfNote)
{
    std::vector<takefiles::Event> events;
    if (!takefiles::readEvents(takeDir + "/events.bin", events))
        return "This take has no recorded hits to re-render";
    WavReader orig;
    if (!orig.open(takeDir + "/drums.wav"))
        return "This take's drum audio is missing";
    const int rate = orig.sampleRate();
    const int64_t length = orig.frames();
    orig.close();

    constexpr int kBlock = 1024;
    sfz::Sfizz synth;
    synth.setSamplesPerBlock(kBlock);
    synth.setSampleRate(float(rate));
    synth.setNumVoices(64);
    // Same loading as the live engine (DrumEngine::loadSfz): through the
    // per-group routing wrapper when possible, so reverb sends match.
    bool ok = false, wrapped = false;
    const std::string wrapper = groupRoutingWrapper(kitPath);
    if (!wrapper.empty()) {
        const size_t slash = kitPath.find_last_of('/');
        const std::string dir = slash == std::string::npos ? std::string(".") : kitPath.substr(0, slash);
        ok = synth.loadSfzString(dir + "/.drum-module-fx-wrapper.sfz", wrapper);
        wrapped = ok && synth.getNumRegions() > 1;
    }
    if (!wrapped) {
        ok = synth.loadSfzFile(kitPath); // everything on output 0 (Other)
    } else {
        uint8_t table[128];
        for (int n = 0; n < 128; ++n) {
            const int c = channelOfNote ? channelOfNote[n] : KitMixer::channelForGmNote(n);
            table[n] = uint8_t(c >= 0 && c < KitMixer::kNumChannels ? c : 0);
        }
        const float tune[KitMixer::kNumChannels] = {};
        KitRegions regions = collectKitRegions(synth);
        applyRegionSettings(regions, table, tune, KitMixer::kNumChannels);
    }
    if (!ok || synth.getNumRegions() <= (wrapped ? 1 : 0))
        return "Couldn't load the kit";
    // Offline: wait for samples to stream in rather than play silence.
    synth.enableFreeWheeling();

    DrumFx drumFx;
    drumFx.setCompressor(fx[0] > 0.5f, fx[1], fx[2], fx[3], fx[4], fx[5]);
    drumFx.setCompressorExtras(fx[16], fx[17]);
    drumFx.setLimiter(fx[18] > 0.5f, fx[19]);
    drumFx.setReverb(fx[6] > 0.5f, int(fx[7]), fx[8], fx[9], fx[10]);
    for (int g = 1; g <= 4; ++g)
        drumFx.setSend(g, fx[10 + g]);
    if (fx[15] > 0.5f && !impulsePath.empty()) {
        // Same space as the live reverb. If the file can't be read, fall back to
        // the algorithmic reverb rather than failing the whole render.
        std::string err;
        drumFx.setReverbImpulse(drumFx.loadImpulseNow(impulsePath, rate, err));
    }

    WavWriter out;
    if (!out.open(outWav, rate, 2, 24))
        return "Couldn't create " + outWav;

    static_assert(kBlock <= KitMixer::kMaxBlock, "KitMixer block size");
    KitMixer mixer; // defaults: unity, centre, everything to the main mix
    std::array<std::vector<float>, 2 * KitMixer::kNumChannels> bufs;
    for (auto& b : bufs)
        b.assign(kBlock, 0.0f);
    std::array<std::vector<float>, 2 * DrumFx::kNumGroups> groups;
    for (auto& b : groups)
        b.assign(kBlock, 0.0f);
    std::vector<float> separate(size_t(kBlock) * 2); // nothing is routed here by default
    std::vector<float> L(kBlock), R(kBlock), inter(size_t(kBlock) * 2);
    size_t next = 0;
    for (int64_t pos = 0; pos < length; pos += kBlock) {
        if (cancel && cancel->load(std::memory_order_relaxed)) {
            out.close();
            std::remove(outWav.c_str());
            return "Cancelled";
        }
        const int n = int(std::min<int64_t>(kBlock, length - pos));
        while (next < events.size() && events[next].frame < pos + n) {
            const takefiles::Event& e = events[next++];
            const int delay = int(std::max<int64_t>(0, e.frame - pos));
            const int type = e.status & 0xF0;
            const unsigned char note = noteTable[e.d1 & 0x7F];
            if (type == 0x90 && e.d2 > 0) {
                if (note <= 127)
                    synth.noteOn(delay, note, e.d2);
            } else if (type == 0x80 || type == 0x90) {
                if (note <= 127)
                    synth.noteOff(delay, note, e.d2);
            } else if (type == 0xB0) {
                synth.cc(delay, e.d1 & 0x7F, e.d2 & 0x7F);
            } else if (type == 0xA0) {
                if (note <= 127)
                    synth.polyAftertouch(delay, note, e.d2 & 0x7F);
            }
        }
        float* ptrs[2 * KitMixer::kNumChannels];
        const float* pl[KitMixer::kNumChannels];
        const float* pr[KitMixer::kNumChannels];
        for (int c = 0; c < KitMixer::kNumChannels; ++c) {
            ptrs[2 * c] = bufs[size_t(2 * c)].data();
            ptrs[2 * c + 1] = bufs[size_t(2 * c + 1)].data();
            pl[c] = ptrs[2 * c];
            pr[c] = ptrs[2 * c + 1];
        }
        float* gbl[DrumFx::kNumGroups];
        float* gbr[DrumFx::kNumGroups];
        const float* gl[DrumFx::kNumGroups];
        const float* gr[DrumFx::kNumGroups];
        for (int g = 0; g < DrumFx::kNumGroups; ++g) {
            gbl[g] = groups[size_t(2 * g)].data();
            gbr[g] = groups[size_t(2 * g + 1)].data();
            gl[g] = gbl[g];
            gr[g] = gbr[g];
        }
        synth.renderBlock(ptrs, size_t(n), KitMixer::kNumChannels);
        mixer.mixPads(pl, pr, n, gbl, gbr, separate.data(), 2, rate);
        drumFx.process(gl, gr, L.data(), R.data(), n, rate);
        for (int i = 0; i < n; ++i) {
            inter[size_t(2 * i)] = L[size_t(i)];
            inter[size_t(2 * i + 1)] = R[size_t(i)];
        }
        if (!out.write(inter.data(), n)) {
            out.close();
            std::remove(outWav.c_str());
            return "Writing failed (storage full?)";
        }
        if (progress)
            progress->store(float(double(pos + n) / double(length)), std::memory_order_relaxed);
    }
    out.close();
    return "";
}
