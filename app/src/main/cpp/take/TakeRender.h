#pragma once

// Re-renders a take's drums from its recorded events with another kit (or
// the same kit with other FX), offline, at the take's own sample rate.
// Uses its own sfizz instance, so the live kit keeps playing meanwhile.

#include <atomic>
#include <string>

// fx: compOn, thresholdDb, ratio, attackMs, releaseMs, makeupDb,
//     revOn, revType, size (0..1), decaySeconds, mix (0..1),
//     send kick, snare, toms, cymbals (0..1); impulse-response reverb on;
//     compressor mix (0..1), sidechain high-pass Hz; limiter on, ceiling dB -> 20 values.
// impulsePath: the IR .wav used when fx[15] is on (falls back to the algorithmic reverb if unreadable).
// noteTable maps each recorded (old kit) note to the new kit's note; > 127 drops it.
// channelOfNote: the kit mixer channel (KitMixer::Channel) of each new-kit
// note, as the live engine has it (null: the General MIDI defaults). Pads are
// split by channel and summed into the FX groups like the live kit mixer, at
// unity level and centre pan (per-pad mixer settings are not applied).
// Writes a 24-bit stereo WAV the length of the take. Returns "" or an error.
std::string rerenderDrums(const std::string& takeDir, const std::string& outWav, const std::string& kitPath,
                          const unsigned char noteTable[128], const float fx[20], const std::string& impulsePath,
                          std::atomic<float>* progress,
                          const std::atomic<bool>* cancel, const unsigned char* channelOfNote = nullptr);
