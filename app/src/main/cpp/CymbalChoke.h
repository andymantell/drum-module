#pragma once

// Cymbal choke: fade out the voices that are playing given kit notes.
//
// E-kit modules report a grabbed cymbal as polyphonic aftertouch on the
// cymbal's note (the ATV xD3 sends value 48 once and nothing afterwards;
// Roland sends 127 on grab and 0 on release). sfizz only reacts to poly
// aftertouch when the kit's SFZ uses *polyaft opcodes, which keyboard-built
// kits don't, so the engine chokes the ringing voices itself.

#include <sfizz.hpp>

#include <array>

// Releases every sounding voice started by a note-on for a kit note marked in
// `kitNotes`, with a release of `seconds` (amplitude envelope). Returns the
// number of voices choked. Call on the audio thread with the synth locked,
// between renders.
int chokeKitNotes(sfz::Sfizz& synth, const std::array<bool, 128>& kitNotes, float seconds);
