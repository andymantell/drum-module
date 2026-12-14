#pragma once

// Velocity layers of the loaded kit, per kit note, read from sfizz's region
// list. Used by Setup > Velocity to show where a kit's soft and hard samples
// start, so the "ideal" velocity range comes from the kit actually loaded.

#include <sfizz.hpp>

#include <array>
#include <cstdint>
#include <vector>

// For each MIDI key, the sorted, distinct lovel values (1..127) of the
// attack-triggered regions that play on that key. One entry = a single layer
// (velocity only changes the volume); empty = no regions on that key.
// Call with the synth locked, right after loading.
std::array<std::vector<uint8_t>, 128> velocityLayersByKey(sfz::Sfizz& synth);

// For each MIDI key, the sorted, distinct hi-hat pedal (CC4) ranges, packed
// lo << 8 | hi (0..127), that its attack regions are limited to (locc4/hicc4).
// Regions open to the whole range are left out, so a key with no CC4 zones
// is empty. Call with the synth locked, right after loading.
std::array<std::vector<uint16_t>, 128> pedalZonesByKey(sfz::Sfizz& synth);
