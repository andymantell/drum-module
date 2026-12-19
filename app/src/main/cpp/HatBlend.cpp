#include "HatBlend.h"

// sfizz internals: the region list. Kept to this file, as in CymbalChoke.cpp.
#include "sfizz/Region.h"
#include "sfizz/Synth.h"
#include "sfizz/SynthPrivate.h"
#include "sfizz/modulations/sources/Controller.h"
#include "sfizz/sfizz_private.hpp"

#include <algorithm>
#include <cctype>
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

namespace {

// "ht_qo_vl3_rr2.flac" -> "quarter open", "hihatSemiOpen3_OH_F_1.wav" -> "semi-open 3".
std::string openingName(const std::string& path)
{
    std::string f = path.substr(path.find_last_of("/\\") + 1);
    std::string l;
    for (char c : f)
        l += char(std::tolower(static_cast<unsigned char>(c)));
    const size_t dot = l.rfind('.');
    if (dot != std::string::npos)
        l.resize(dot);
    auto has = [&](const char* w) { return l.find(w) != std::string::npos; };
    auto token = [&](const char* t) {
        // t as a whole token between separators
        const std::string w(t);
        for (size_t i = l.find(w); i != std::string::npos; i = l.find(w, i + 1)) {
            const bool a = i == 0 || !std::isalpha(static_cast<unsigned char>(l[i - 1]));
            const size_t e = i + w.size();
            const bool b = e >= l.size() || !std::isalpha(static_cast<unsigned char>(l[e]));
            if (a && b)
                return true;
        }
        return false;
    };
    if (has("semiopen")) {
        const size_t i = l.find("semiopen") + 8;
        std::string n;
        for (size_t j = i; j < l.size() && std::isdigit(static_cast<unsigned char>(l[j])); ++j)
            n += l[j];
        return n.empty() ? "semi-open" : "semi-open " + n;
    }
    if ((has("three") && has("quarter")) || has("_34_") || has("_34.")) return "three-quarter open"; // Virtuosity hh_34
    if (has("quarter") || token("qo")) return "quarter open";
    if (has("half") || token("ho")) return "half open";
    if (has("sizzl")) return "sizzling";
    if (has("loose") || token("lc")) return "loose";
    if (has("tight") || token("tc")) return "tight";
    if (has("closed") || token("cl")) return "closed";
    if (has("open")) return "open";
    return "";
}

} // namespace

namespace {

// lo << 8 | hi of a region's range on controller cc, -1 if it has none (or the full range).
int zoneOf(const sfz::Region* r, int cc)
{
    if (!r->ccConditions.contains(cc))
        return -1;
    const auto range = r->ccConditions.getWithDefault(cc);
    const float end = range.getEnd();
    const int lo = std::clamp(int(std::lround(range.getStart() * 127.0f)), 0, 127);
    const int hi = end >= 1.0f ? 127 : std::clamp(int(std::lround(end * 127.0f)) - 1, 0, 127);
    if (lo > hi || (lo == 0 && hi == 127))
        return -1;
    return lo << 8 | hi;
}

} // namespace

float HatBlend::levelDb(const Point& p, int velocity) const
{
    const float v = float(std::clamp(velocity, 1, 127)) / 127.0f;
    float sum = 0.0f;
    int count = 0;
    for (const sfz::Region* r : regions_[size_t(p.key & 0x7F)]) {
        if (r->isGenerator() || r->volume <= -100.0f || !r->velocityRange.containsWithEnd(v))
            continue;
        if (p.zone >= 0) {
            if (zoneOf(r, p.ccNum) != p.zone)
                continue;
        } else if (zoneOf(r, 4) >= 0 || (altCc_ >= 0 && zoneOf(r, altCc_) >= 0)) {
            continue;
        }
        sum += r->volume + 20.0f * std::log10(std::max(r->amplitude, 1e-4f));
        count++;
    }
    return count > 0 ? sum / float(count) : 0.0f;
}

std::string HatBlend::name(const Point& p) const
{
    const uint32_t id = uint32_t(p.key & 0x7F) << 24
        | (p.zone >= 0 ? uint32_t(p.ccNum & 0xFF) << 16 | uint32_t(p.zone) : 0xFFu << 16);
    auto it = names_.find(id);
    return it == names_.end() ? std::string() : it->second;
}

void HatBlend::clear()
{
    for (auto& v : regions_)
        v.clear();
    for (auto& v : zones_)
        v.clear();
    otherZones_.clear();
    names_.clear();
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
        // Zones on other controllers (for setAltCc).
        if (!r->isGenerator() && r->volume > -100.0f) {
            for (const auto& cond : r->ccConditions) {
                if (cond.cc == 4 || cond.cc < 0 || cond.cc > 127)
                    continue;
                const float end = cond.data.getEnd();
                const int lo = std::clamp(int(std::lround(cond.data.getStart() * 127.0f)), 0, 127);
                const int hi = end >= 1.0f ? 127 : std::clamp(int(std::lround(end * 127.0f)) - 1, 0, 127);
                if (lo > hi || (lo == 0 && hi == 127))
                    continue;
                for (int k = k0; k <= k1; ++k) {
                    const uint32_t id = uint32_t(k) << 24 | uint32_t(cond.cc) << 16 | uint32_t(lo << 8 | hi);
                    otherZones_.push_back(id);
                    const std::string nm = openingName(r->sampleId->filename());
                    if (!nm.empty() && names_.find(id) == names_.end())
                        names_[id] = nm;
                }
            }
        }
        const std::string nm = r->isGenerator() ? std::string() : openingName(r->sampleId->filename());
        auto nameIt = [&](uint32_t id) {
            if (!nm.empty() && names_.find(id) == names_.end())
                names_[id] = nm;
        };
        for (int k = k0; k <= k1; ++k) {
            regions_[size_t(k)].push_back(r);
            if (zone != 0xFFFF) {
                zones_[size_t(k)].push_back(zone);
                nameIt(uint32_t(k) << 24 | 4u << 16 | zone);
            } else if (!r->isGenerator() && r->ccConditions.empty()) {
                nameIt(uint32_t(k) << 24 | 0xFFu << 16);
            }
        }
    }
    std::sort(otherZones_.begin(), otherZones_.end());
    otherZones_.erase(std::unique(otherZones_.begin(), otherZones_.end()), otherZones_.end());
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
            Point q { openKey, mid, float(mid) / 127.0f };
            q.zone = p;
            out[n++] = q;
        }
        // Zones can overlap (mic groups split differently); keep them in
        // order of their middles and drop repeats.
        std::sort(out, out + n, [](const Point& a, const Point& b) { return a.cc4 < b.cc4; });
        int m = 0;
        for (int i = 0; i < n; ++i)
            if (m == 0 || out[i].cc4 != out[m - 1].cc4)
                out[m++] = out[i];
        n = m;
    } else if (altCc_ >= 0 && closedKey != openKey && !regions_[size_t(openKey)].empty()
               && !regions_[size_t(closedKey)].empty()) {
        // Openings on one of the two keys, chosen by the alt controller
        // (Salamander: semi-open hats on its 42). Usually the closed key; if
        // the player's mapping puts that key on the open side, the open key.
        auto zonesOn = [&](int key) {
            const uint32_t base = uint32_t(key) << 24 | uint32_t(altCc_) << 16;
            auto it = std::lower_bound(otherZones_.begin(), otherZones_.end(), base);
            int c = 0;
            for (; it != otherZones_.end() && (*it & 0xFFFF0000u) == base; ++it)
                c++;
            return c;
        };
        const bool onClosed = zonesOn(closedKey) >= 2;
        const int zoneKey = onClosed ? closedKey : openKey;
        if (!onClosed && zonesOn(openKey) < 2)
            return 0; // not really a zoned key: let the caller use the plain ladder
        if (onClosed)
            out[n++] = Point { openKey, -1, 0.0f };
        const uint32_t base = uint32_t(zoneKey) << 24 | uint32_t(altCc_) << 16;
        auto it = std::lower_bound(otherZones_.begin(), otherZones_.end(), base);
        const int first = n;
        for (; it != otherZones_.end() && (*it & 0xFFFF0000u) == base && n < kMaxPoints - 1; ++it) {
            const int lo = (*it >> 8) & 0xFF, hi = *it & 0xFF;
            const int mid = (lo + hi + 1) / 2;
            const int closedness = altHighOpen_ ? 127 - mid : mid;
            // On the open key the zones stop short of the closed key (which
            // sits at 1), so squeeze them into 0..0.85.
            const float pos = float(closedness) / 127.0f * (onClosed ? 1.0f : 0.85f);
            Point p { zoneKey, mid, pos };
            p.ccNum = altCc_;
            p.onlyZone = true;
            p.zone = int(*it & 0xFFFF);
            out[n++] = p;
        }
        std::sort(out + first, out + n, [](const Point& a, const Point& b) { return a.pos < b.pos; });
        Point c { closedKey, onClosed ? (altHighOpen_ ? 0 : 127) : -1, 1.0f };
        c.ccNum = altCc_;
        out[n++] = c;
        return n;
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
                   int velocity, int cc4Now, bool blend)
{
    Point pts[kMaxPoints];
    int n = ladder(openKey, halfKey, closedKey, pts);
    if (n < 2 && altCc_ >= 0) {
        const int saved = altCc_;
        altCc_ = -1;
        n = ladder(openKey, halfKey, closedKey, pts);
        altCc_ = saved;
    }
    if (n < 2)
        return 0;
    const float x = float(std::clamp(pedal, 0, 127)) / float(std::clamp(closedFrom, 1, 127));
    int first;
    float g[2];
    weights(pts, n, x, first, g[0], g[1]);
    if (!blend) { // nearest opening only
        if (g[1] > g[0])
            first++;
        g[0] = 1.0f;
        g[1] = 0.0f;
    }

    // Even out the kit's own level settings between openings: Salamander sets
    // its open hat 1 to 8 dB above its semi-opens and closed hat (the samples
    // themselves peak within 1.5 dB of each other). Each point is moved to the
    // middle level of the ladder at this velocity, at most 12 dB.
    {
        float lv[kMaxPoints];
        for (int i = 0; i < n; ++i)
            lv[i] = levelDb(pts[i], velocity);
        float sorted[kMaxPoints];
        std::copy(lv, lv + n, sorted);
        std::sort(sorted, sorted + n);
        const float mid = sorted[n / 2];
        for (int v = 0; v < 2; ++v) {
            const int i = first + v;
            if (i < n && g[v] > 0.0f)
                g[v] *= std::pow(10.0f, std::clamp(mid - lv[i], -12.0f, 12.0f) / 20.0f);
        }
    }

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
            synth.cc(0, p.ccNum, p.cc4);
        // Put back the exact values afterwards (no drift over many hits).
        static float amps[kMaxBorrow]; // audio thread only
        auto& regs = regions_[size_t(p.key)];
        const size_t m = std::min(regs.size(), size_t(kMaxBorrow));
        for (size_t i = 0; i < m; ++i) {
            amps[i] = regs[i]->amplitude;
            // An alt-controller opening is its zone alone: Salamander also
            // layers its closed hat (no CC64 range) under every semi-open hit.
            const bool outside = p.onlyZone && !regs[i]->ccConditions.contains(p.ccNum);
            regs[i]->amplitude *= outside ? 0.0f : g[v];
        }
        synth.noteOn(0, p.key, velocity);
        for (size_t i = 0; i < m; ++i)
            regs[i]->amplitude = amps[i];
        started++;
    }
    synth.cc(0, 4, std::clamp(cc4Now, 0, 127));
    if (altCc_ >= 0)
        synth.cc(0, altCc_, altValue(cc4Now, closedFrom));
    // The voices render with the pedal's real value (the CC events above all
    // land at frame 0), so let the kit's CC4 smoothing start there.
    settleCcSmoothing(synth);

    for (int i = 0; i < nSaved; ++i) {
        saved[i].r->offBy = saved[i].offBy;
        saved[i].r->notePolyphony = saved[i].notePolyphony;
    }
    return started;
}
