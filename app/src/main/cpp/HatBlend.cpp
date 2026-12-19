#include "HatBlend.h"

// sfizz internals: the region list. Kept to this file, as in CymbalChoke.cpp.
#include "sfizz/Region.h"
#include "sfizz/Synth.h"
#include "sfizz/SynthPrivate.h"
#include "sfizz/modulations/sources/Controller.h"
#include "sfizz/sfizz_private.hpp"

#include <algorithm>
#include <cmath>

namespace {

// sfizz keeps Synth::Impl behind a private pointer. This reaches it the one
// standard-conforming way (an explicit instantiation may name a private
// member), so a sfizz update that renames it fails to compile instead of
// misbehaving.
struct SynthImplTag {
    using type = std::unique_ptr<sfz::Synth::Impl> sfz::Synth::*;
};
template <typename Tag, typename Tag::type M>
struct Rob {
    friend typename Tag::type get(Tag) { return M; }
};
typename SynthImplTag::type get(SynthImplTag);
template struct Rob<SynthImplTag, &sfz::Synth::impl_>;

} // namespace

void HatBlend::settleCcSmoothing(sfz::Sfizz& synth)
{
    sfz::Synth& s = synth.handle()->synth;
    auto& impl = s.*get(SynthImplTag {});
    if (impl && impl->genController_)
        impl->genController_->resetSmoothers();
}

void HatBlend::clear()
{
    for (auto& v : regions_)
        v.clear();
    for (auto& v : zones_)
        v.clear();
}

void HatBlend::scan(sfz::Sfizz& synth)
{
    clear();
    sfz::Synth& s = synth.handle()->synth;
    const int n = s.getNumRegions();
    for (int i = 0; i < n; ++i) {
        // Regions live in the synth's layers; sfizz only hands out const views.
        auto* r = const_cast<sfz::Region*>(s.getRegionView(i));
        if (!r || r->isRelease())
            continue;
        const int k0 = std::clamp(int(r->keyRange.getStart()), 0, 127);
        const int k1 = std::clamp(int(r->keyRange.getEnd()), 0, 127);
        uint16_t zone = 0xFFFF;
        // Sample regions only: kits also put silent generator regions on
        // overlapping ranges (e.g. Big Rusty's 26-127, used to choke).
        if (!r->isGenerator() && r->volume > -100.0f && r->ccConditions.contains(4)) {
            // Same rounding as pedalZonesByKey (KitVelocityLayers.cpp).
            const auto range = r->ccConditions.getWithDefault(4);
            const float end = range.getEnd();
            const int lo = std::clamp(int(std::lround(range.getStart() * 127.0f)), 0, 127);
            const int hi = end >= 1.0f ? 127 : std::clamp(int(std::lround(end * 127.0f)) - 1, 0, 127);
            if (lo <= hi && !(lo == 0 && hi == 127))
                zone = uint16_t(lo << 8 | hi);
        }
        // A key range this wide is a kit-wide utility region, not a hi-hat.
        if (k1 - k0 > 12)
            continue;
        for (int k = k0; k <= k1; ++k) {
            regions_[size_t(k)].push_back(r);
            if (zone != 0xFFFF)
                zones_[size_t(k)].push_back(zone);
        }
    }
    for (auto& v : zones_) {
        std::sort(v.begin(), v.end());
        v.erase(std::unique(v.begin(), v.end()), v.end());
    }
}

int HatBlend::ladder(int openKey, int halfKey, int closedKey, Point out[kMaxPoints]) const
{
    if (openKey < 0 || openKey > 127 || closedKey < 0 || closedKey > 127)
        return 0;
    int n = 0;
    const auto& z = zones_[size_t(openKey)];
    if (z.size() >= 2) {
        // Pedal zones on the open key, open (low CC4) first. Each plays at its
        // middle value and sits at that point of the pedal's travel.
        for (uint16_t p : z) {
            if (n >= kMaxPoints - 1)
                break;
            const int lo = p >> 8, hi = p & 0xFF;
            const int mid = (lo + hi + 1) / 2;
            out[n++] = Point { openKey, mid, float(mid) / 127.0f };
        }
        // Zones can overlap (mic groups split differently); keep them in
        // order of their middles and drop repeats.
        std::sort(out, out + n, [](const Point& a, const Point& b) { return a.cc4 < b.cc4; });
        int m = 0;
        for (int i = 0; i < n; ++i)
            if (m == 0 || out[i].cc4 != out[m - 1].cc4)
                out[m++] = out[i];
        n = m;
    } else {
        if (regions_[size_t(openKey)].empty())
            return 0;
        out[n++] = Point { openKey, -1, 0.0f };
        if (halfKey >= 0 && halfKey <= 127 && halfKey != openKey && halfKey != closedKey
            && !regions_[size_t(halfKey)].empty())
            out[n++] = Point { halfKey, -1, 0.5f };
    }
    if (closedKey != openKey && !regions_[size_t(closedKey)].empty())
        out[n++] = Point { closedKey, 127, 1.0f };
    return n >= 2 ? n : 0;
}

void HatBlend::weights(const Point* pts, int n, float x, int& first, float& g0, float& g1)
{
    first = 0;
    g0 = 1.0f;
    g1 = 0.0f;
    if (n <= 0)
        return;
    if (x <= pts[0].pos)
        return;
    if (x >= pts[n - 1].pos) {
        first = n - 1;
        return;
    }
    int i = 0;
    while (i + 1 < n && x > pts[i + 1].pos)
        ++i;
    first = i;
    if (i + 1 >= n)
        return;
    const float span = std::max(pts[i + 1].pos - pts[i].pos, 1e-4f);
    const float t = std::clamp((x - pts[i].pos) / span, 0.0f, 1.0f);
    // Equal power, so the hit is as loud in between as on a recorded opening.
    g0 = std::cos(t * 1.5707963f);
    g1 = std::sin(t * 1.5707963f);
}

namespace {

struct Borrowed {
    sfz::Region* r;
    absl::optional<int64_t> offBy;
    absl::optional<uint32_t> notePolyphony;
};

} // namespace

int HatBlend::play(sfz::Sfizz& synth, int openKey, int halfKey, int closedKey, int pedal, int closedFrom,
                   int velocity, int cc4Now)
{
    Point pts[kMaxPoints];
    const int n = ladder(openKey, halfKey, closedKey, pts);
    if (n < 2)
        return 0;
    const float x = float(std::clamp(pedal, 0, 127)) / float(std::clamp(closedFrom, 1, 127));
    int first;
    float g[2];
    weights(pts, n, x, first, g[0], g[1]);

    // Below this a voice adds nothing you'd hear (-26 dB); skip it.
    constexpr float kMinGain = 0.05f;
    const Point* play[2] = { &pts[first], first + 1 < n ? &pts[first + 1] : nullptr };

    // Lift off_by / note_polyphony on the keys this hit plays, so its two
    // voices don't choke each other (each kit groups its openings its own way).
    static constexpr int kMaxBorrow = 4096;
    static Borrowed saved[kMaxBorrow]; // audio thread only
    int nSaved = 0;
    int keys[2] = { -1, -1 };
    for (int v = 0; v < 2; ++v) {
        if (!play[v] || g[v] < kMinGain)
            continue;
        const int k = play[v]->key;
        if (k == keys[0])
            continue;
        keys[v] = k;
        for (sfz::Region* r : regions_[size_t(k)]) {
            if (nSaved >= kMaxBorrow)
                break;
            saved[nSaved++] = Borrowed { r, r->offBy, r->notePolyphony };
            r->offBy.reset();
            r->notePolyphony.reset();
        }
    }

    int started = 0;
    for (int v = 0; v < 2; ++v) {
        if (!play[v] || g[v] < kMinGain)
            continue;
        const Point& p = *play[v];
        if (p.cc4 >= 0)
            synth.cc(0, 4, p.cc4);
        // Put back the exact values afterwards (no drift over many hits).
        static float amps[kMaxBorrow]; // audio thread only
        auto& regs = regions_[size_t(p.key)];
        const size_t m = std::min(regs.size(), size_t(kMaxBorrow));
        for (size_t i = 0; i < m; ++i) {
            amps[i] = regs[i]->amplitude;
            regs[i]->amplitude *= g[v];
        }
        synth.noteOn(0, p.key, velocity);
        for (size_t i = 0; i < m; ++i)
            regs[i]->amplitude = amps[i];
        started++;
    }
    synth.cc(0, 4, std::clamp(cc4Now, 0, 127));
    // The voices render with the pedal's real value (the CC events above all
    // land at frame 0), so let the kit's CC4 smoothing start there.
    settleCcSmoothing(synth);

    for (int i = 0; i < nSaved; ++i) {
        saved[i].r->offBy = saved[i].offBy;
        saved[i].r->notePolyphony = saved[i].notePolyphony;
    }
    return started;
}
