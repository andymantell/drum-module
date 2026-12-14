#pragma once

// Routes each sfizz region to a synth output by drum group (kick, snare, toms,
// cymbals, other), so DrumFx can give each group its own reverb send.
//
// sfizz picks a region's output from the `output=` opcode, and sizes its
// outputs while loading. Kits don't set it, so:
//  1. load the kit through groupRoutingWrapper(), which adds a silent
//     placeholder region on the last output (sfizz then creates all of them),
//  2. call routeRegionsByGroup() right after loading, with the synth locked,
//     to set each region's output from the kit notes it plays.

#include <sfizz.hpp>

#include <string>

// SFZ text for sfz::Sfizz::loadSfzString(<some path in the kit's folder>, text).
// Empty if the path can't be used in an #include (then load the file directly).
std::string groupRoutingWrapper(const std::string& sfzPath);

// Returns the number of regions moved off output 0, or -1 (with the reason in
// `why`) if the kit was left as it is.
int routeRegionsByGroup(sfz::Sfizz& synth, std::string& why);

// Marks keys[n] for every MIDI note that triggers at least one note-on region
// of the loaded kit (the routing placeholder and CC-triggered regions don't
// count). Regions that span all 128 keys say nothing about which drums exist,
// so they are skipped too. Returns the number of keys marked. Call with the
// synth locked.
int playableKeys(sfz::Sfizz& synth, bool keys[128]);
