#pragma once

// Routes each sfizz region to a synth output per kit-mixer channel (kick,
// snare, tom 1, ... other), so KitMixer can give each pad its own volume, pan
// and output, and retunes regions per channel.
//
// sfizz picks a region's output from the `output=` opcode, and sizes its
// outputs while loading. Kits don't set it, so:
//  1. load the kit through groupRoutingWrapper(), which adds a silent
//     placeholder region on the last output (sfizz then creates all of them),
//  2. call collectKitRegions() right after loading, with the synth locked,
//  3. call applyRegionSettings() (synth locked, e.g. from the audio thread
//     while it owns the lock) whenever the note-to-channel table or the
//     tuning changes. It sets each region's output and pitch.

#include <sfizz.hpp>

#include <cstdint>
#include <string>
#include <vector>

namespace sfz {
struct Region;
}

// The loaded kit's regions, as the router sees them.
struct KitRegions {
    struct Entry {
        sfz::Region* region = nullptr;
        float basePitch = 0.0f; // the kit's own tune= (cents)
        uint8_t lo = 0, hi = 0; // key range
    };
    std::vector<Entry> entries;
    bool layoutOk = false; // region data looks as expected: tuning may be written
    bool routable = false; // outputs may be reassigned
    std::string why;       // reason routing is off, if it is
};

// SFZ text for sfz::Sfizz::loadSfzString(<some path in the kit's folder>, text).
// Empty if the path can't be used in an #include (then load the file directly).
std::string groupRoutingWrapper(const std::string& sfzPath);

// Collects the regions (not the placeholder) and checks whether they can be
// retuned and rerouted. Call with the synth locked, right after loading.
// The pointers stay valid until the next load.
KitRegions collectKitRegions(sfz::Sfizz& synth);

// Sets every region's output to the channel of the notes it plays
// (channelOfNote[note]; a region spanning notes of different channels goes to
// channel 0) when routable, and its pitch to the kit's own tuning plus
// tuneCents[channel] when layoutOk. numChannels bounds both tables.
// Returns the number of regions not on channel 0. No allocation: safe on the
// audio thread while it holds the synth lock.
int applyRegionSettings(KitRegions& regions, const uint8_t channelOfNote[128], const float* tuneCents,
                        int numChannels);

// Marks keys[n] for every MIDI note that triggers at least one note-on region
// of the loaded kit (the routing placeholder and CC-triggered regions don't
// count). Regions that span all 128 keys say nothing about which drums exist,
// so they are skipped too. Returns the number of keys marked. Call with the
// synth locked.
int playableKeys(sfz::Sfizz& synth, bool keys[128]);

// For each key playableKeys() marks, the sample file of the loudest region on
// it (highest hivel; the first such region wins), as the .sfz wrote it. Empty
// for keys with no sample. Lets the app name a kit's sounds when the player
// swaps which one a pad plays. Call with the synth locked.
void keySamples(sfz::Sfizz& synth, std::string out[128]);
