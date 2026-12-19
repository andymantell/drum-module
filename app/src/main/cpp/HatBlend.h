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
// The closed key always sits at the calibrated meet point (closedFrom), so
// every zone the kit recorded is reachable from the pedal.
//
// Each voice gets its share of the hit by scaling its regions' amplitude for
// the one note-on (sfizz reads it once, when the voice starts). The kit's own
// off_by and note_polyphony are lifted on those keys for the same moment, so
// the two voices of one hit don't choke each other; the last hit is handed
// over (faded) by the caller instead.

#include <sfizz.hpp>

#include <array>
#include <cstdint>
#include <vector>

namespace sfz {
struct Region;
}

class HatBlend {
public:
    static constexpr int kMaxPoints = 12;

    struct Point {
        int key;     // kit note
        int cc4;     // CC4 value to send before it (-1 = leave as is)
        float pos;   // 0 = open .. 1 = closed (fraction of closedFrom)
    };

    // Reads the kit's regions. Call with the synth locked, after loading.
    void scan(sfz::Sfizz& synth);
    void clear();

    // The ladder of openings for this hi-hat (open -> closed). Returns the
    // number of points (0 when the kit has fewer than two openings).
    int ladder(int openKey, int halfKey, int closedKey, Point out[kMaxPoints]) const;

    // Plays one blended hit. pedal is CC4 (127 = closed), closedFrom the
    // calibrated meet point, cc4Now the CC4 value to leave sfizz on.
    // Returns the number of note-ons (0 = not blended: the caller plays it).
    int play(sfz::Sfizz& synth, int openKey, int halfKey, int closedKey, int pedal, int closedFrom,
             int velocity, int cc4Now);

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
    std::array<std::vector<uint16_t>, 128> zones_ {}; // lo << 8 | hi
};
