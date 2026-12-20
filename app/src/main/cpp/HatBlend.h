#pragma once

// Hi-hat blend: at each hi-hat hit, play the kit's two recorded openings
// either side of the pedal position, mixed by how far the pedal is between
// them, instead of jumping from one sample to the next.
//
// Works on whatever the loaded kit has, read from sfizz's region list:
//  - kits with pedal zones on the open-hat key (locc4/hicc4, e.g. open, half,
//    quarter, loose, closed) blend between neighbouring zones, by sending each
//    zone's CC4 value just before its note;
//  - kits with separate keys blend open -> half-open key (if the kit has one)
//    -> closed key.
//  - kits whose closed key has its openings on another controller (Salamander:
//    seven semi-open hats on key 42 chosen by CC64, high = open) blend open key
//    -> those zones -> closed, sending that controller instead (setAltCc).
// The closed key always sits at the calibrated meet point (closedFrom), so
// every zone the kit recorded is reachable from the pedal.
//
// Each voice gets its share of the hit by scaling its regions' amplitude for
// the one note-on (sfizz reads it once, when the voice starts). The kit's own
// off_by and note_polyphony are lifted on those keys for the same moment, so
// the two voices of one hit don't choke each other; the last hit is handed
// over (faded) by the caller instead.

#include <sfizz.hpp>

#include <algorithm>
#include <array>
#include <cstdint>
#include <map>
#include <string>
#include <vector>

namespace sfz {
struct Region;
}

class HatBlend {
public:
    static constexpr int kMaxPoints = 12;

    struct Point {
        int key;     // kit note
        int cc4;     // value of controller ccNum to send before it (-1 = leave as is)
        float pos;   // 0 = open .. 1 = closed (fraction of closedFrom)
        int ccNum = 4;
        bool onlyZone = false; // silence the key's regions outside this zone (alt CC only)
        int zone = -1;         // lo << 8 | hi of the zone it plays, -1 = whole key
    };

    // Reads the kit's regions. Call with the synth locked, after loading.
    void scan(sfz::Sfizz& synth);
    void clear();

    // The ladder of openings for this hi-hat (open -> closed). Returns the
    // number of points (0 when the kit has fewer than two openings).
    int ladder(int openKey, int halfKey, int closedKey, Point out[kMaxPoints]) const;

    // The kit's second openness controller (-1 = none) and its direction.
    // Audio thread (with the synth locked) or before any hit.
    void setAltCc(int cc, bool highIsOpen)
    {
        altCc_ = cc >= 0 && cc < 128 && cc != 4 ? cc : -1;
        altHighOpen_ = highIsOpen;
    }
    int altCc() const { return altCc_; }
    // The alt controller's value for a CC4 pedal value (0 when closed).
    int altValue(int pedal, int closedFrom) const
    {
        const int c = std::clamp(pedal, 0, 127) >= closedFrom ? 127
                                                              : std::clamp(pedal, 0, 127) * 127 / std::max(1, closedFrom);
        return altHighOpen_ ? 127 - c : c;
    }

    // Plays one blended hit. pedal is CC4 (127 = closed), closedFrom the
    // calibrated meet point, cc4Now the CC4 value to leave sfizz on.
    // Returns the number of note-ons (0 = not blended: the caller plays it).
    // blend false: only the nearest opening plays (still every opening is
    // reachable along the pedal).
    int play(sfz::Sfizz& synth, int openKey, int halfKey, int closedKey, int pedal, int closedFrom,
             int velocity, int cc4Now, bool blend = true);

    // A readable name for a point ("half open", "semi-open 3"), from its
    // samples' file names; "" when nothing matched.
    std::string name(const Point& p) const;

    // The kit's own level (volume + amplitude, dB) of a point's regions at a velocity.
    float levelDb(const Point& p, int velocity) const;

    // Jumps every CC smoother (amplitude_smoothccN and the like) to its CC's
    // current value. Kits such as Big Rusty and Unruly smooth their CC4
    // level over 150 ms, which suits a pedal that streams its position, but
    // the ATV xD3 sends the pedal only with each hit: the hit would start at
    // the level of the last opening and swell for 150 ms (an open hit right
    // after a closed one measured ~15 dB quiet). Call after the hit's CC4,
    // before its note-on.
    static void settleCcSmoothing(sfz::Sfizz& synth);

    // Gains for a pedal position on a ladder: index of the first point and the
    // two gains (equal power). Exposed for tests.
    static void weights(const Point* pts, int n, float x, int& first, float& g0, float& g1);

private:
    std::array<std::vector<sfz::Region*>, 128> regions_ {};
    std::array<std::vector<uint16_t>, 128> zones_ {}; // CC4 zones, lo << 8 | hi
    std::vector<uint32_t> otherZones_;                 // key << 24 | cc << 16 | lo << 8 | hi
    std::map<uint32_t, std::string> names_;            // same packing; cc 255 + zone 0 = whole key
    int altCc_ = -1;
    bool altHighOpen_ = true;
};
