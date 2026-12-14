#include "SfzGroupRouting.h"

// sfizz internals: the region list and its `output` field. Kept to this one
// file so the rest of the app only uses sfizz's public API.
#include "sfizz/Effects.h"
#include "sfizz/Region.h"
#include "sfizz/Synth.h"
#include "sfizz/sfizz_private.hpp"

#include <cstdio>

#include "KitMixer.h"

namespace {
constexpr int kPlaceholderOutput = KitMixer::kNumChannels - 1;

bool isPlaceholder(const sfz::Region& r)
{
    return r.output == kPlaceholderOutput && r.keyRange.getStart() == 0 && r.keyRange.getEnd() == 0;
}
} // namespace

std::string groupRoutingWrapper(const std::string& sfzPath)
{
    // Refuse paths the #include directive can't carry.
    if (sfzPath.find_first_of("\"\r\n$") != std::string::npos)
        return "";
    // The placeholder region comes first so it inherits no opcodes from the
    // kit's own headers. It is silent and only answers note 0 at velocity 1
    // (never sent: kit notes come from the pad map). Its only job is to make
    // sfizz create KitMixer::kNumChannels outputs, since sfizz sizes its outputs
    // from the highest `output=` it sees while loading.
    char head[160];
    std::snprintf(head, sizeof(head),
                  "<region> sample=*silence lokey=0 hikey=0 lovel=1 hivel=1 volume=-144 output=%d\n",
                  kPlaceholderOutput);
    return std::string(head) + "#include \"" + sfzPath + "\"\n";
}

KitRegions collectKitRegions(sfz::Sfizz& synth)
{
    KitRegions out;
    sfz::Synth& s = synth.handle()->synth;
    const int n = s.getNumRegions();
    // Sanity check that this file sees sfizz's Region layout the way the
    // library was built (same headers and defines): exactly one placeholder,
    // and every key range valid. Otherwise write nothing.
    int placeholders = 0;
    for (int i = 0; i < n; ++i) {
        const sfz::Region* r = s.getRegionView(i);
        if (!r || r->keyRange.getStart() > r->keyRange.getEnd() || r->keyRange.getEnd() > 127) {
            out.why = "unexpected sfizz region data";
            return out;
        }
        if (isPlaceholder(*r))
            ++placeholders;
    }
    if (placeholders != 1) {
        out.why = n > 0 && placeholders == 0 ? "kit loaded directly" : "unexpected sfizz region data";
        return out;
    }
    out.layoutOk = true;
    out.entries.reserve(size_t(n));
    for (int i = 0; i < n; ++i) {
        const sfz::Region* r = s.getRegionView(i);
        if (isPlaceholder(*r))
            continue;
        // The Region objects are owned (non-const) by the synth; getRegionView
        // only hands out const pointers. Writes happen with the synth locked.
        KitRegions::Entry e;
        e.region = const_cast<sfz::Region*>(r);
        e.basePitch = r->pitch;
        e.lo = uint8_t(r->keyRange.getStart());
        e.hi = uint8_t(r->keyRange.getEnd());
        out.entries.push_back(e);
    }
    // Leave kits that route their own outputs, or have their own <effect>
    // sections (which sit on output 0 and would be bypassed by moved
    // regions), on output 0. They can still be retuned.
    for (const auto& e : out.entries) {
        if (e.region->output != 0) {
            out.why = "kit routes its own outputs";
            return out;
        }
    }
    for (int b = 0; b < 8; ++b) {
        const sfz::EffectBus* bus = s.getEffectBusView(b, 0);
        if (bus && bus->numEffects() > 0) {
            out.why = "kit has its own effects";
            return out;
        }
    }
    out.routable = true;
    return out;
}

int applyRegionSettings(KitRegions& regions, const uint8_t channelOfNote[128], const float* tuneCents,
                        int numChannels)
{
    if (!regions.layoutOk)
        return 0;
    int routed = 0;
    for (auto& e : regions.entries) {
        // A region normally covers one kit note. If it spans notes of
        // different channels it stays on channel 0 (Other).
        int ch = channelOfNote[e.lo];
        for (int k = e.lo + 1; k <= e.hi && ch != 0; ++k) {
            if (channelOfNote[k] != ch)
                ch = 0;
        }
        if (ch >= numChannels)
            ch = 0;
        if (regions.routable) {
            e.region->output = uint16_t(ch);
            routed += ch != 0 ? 1 : 0;
        }
        e.region->pitch = e.basePitch + tuneCents[ch];
    }
    return routed;
}

int playableKeys(sfz::Sfizz& synth, bool keys[128])
{
    for (int k = 0; k < 128; ++k)
        keys[k] = false;
    sfz::Synth& s = synth.handle()->synth;
    const int n = s.getNumRegions();
    for (int i = 0; i < n; ++i) {
        const sfz::Region* r = s.getRegionView(i);
        if (!r || isPlaceholder(*r) || !r->triggerOnNote || r->triggerOnCC)
            continue;
        const int lo = r->keyRange.getStart(), hi = r->keyRange.getEnd();
        if (lo > hi || hi > 127 || (lo == 0 && hi == 127))
            continue;
        for (int k = lo; k <= hi; ++k)
            keys[k] = true;
    }
    int count = 0;
    for (int k = 0; k < 128; ++k)
        count += keys[k] ? 1 : 0;
    return count;
}

void keySamples(sfz::Sfizz& synth, std::string out[128])
{
    float best[128];
    for (int k = 0; k < 128; ++k) {
        out[k].clear();
        best[k] = -1.0f;
    }
    sfz::Synth& s = synth.handle()->synth;
    const int n = s.getNumRegions();
    for (int i = 0; i < n; ++i) {
        const sfz::Region* r = s.getRegionView(i);
        if (!r || isPlaceholder(*r) || !r->triggerOnNote || r->triggerOnCC || !r->sampleId)
            continue;
        const int lo = r->keyRange.getStart(), hi = r->keyRange.getEnd();
        if (lo > hi || hi > 127 || (lo == 0 && hi == 127))
            continue;
        const std::string& file = r->sampleId->filename();
        if (file.empty())
            continue;
        const float vel = r->velocityRange.getEnd();
        for (int k = lo; k <= hi; ++k) {
            if (vel > best[k]) {
                best[k] = vel;
                out[k] = file;
            }
        }
    }
}
