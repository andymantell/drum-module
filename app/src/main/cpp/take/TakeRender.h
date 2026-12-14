#pragma once

// Re-renders a take's drums from its recorded events with another kit (or
// the same kit with other FX), offline, at the take's own sample rate.
// Uses its own sfizz instance, so the live kit keeps playing meanwhile.

#include <atomic>
#include <string>

// fx: compOn, thresholdDb, ratio, attackMs, releaseMs, makeupDb,
//     revOn, revType, size (0..1), decaySeconds, mix (0..1),
//     send kick, snare, toms, cymbals (0..1)  -> 15 values.
// noteTable maps each recorded (old kit) note to the new kit's note; > 127 drops it.
// Writes a 24-bit stereo WAV the length of the take. Returns "" or an error.
std::string rerenderDrums(const std::string& takeDir, const std::string& outWav, const std::string& kitPath,
                          const unsigned char noteTable[128], const float fx[15], std::atomic<float>* progress,
                          const std::atomic<bool>* cancel);
