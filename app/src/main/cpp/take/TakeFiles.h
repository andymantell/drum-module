#pragma once

// Offline work on a recorded take folder (see TakeRecorder.h for its files):
// mixing the stems down for export (WAV or FLAC) and writing the recorded
// events as a Standard MIDI File. No Android dependencies (host-tested).

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

namespace takefiles {

struct Event {
    int64_t frame;
    uint8_t status, d1, d2;
};

// Reads events.bin; false if missing or unreadable.
bool readEvents(const std::string& path, std::vector<Event>& out);

enum Format { kWav24 = 0, kFlac24 = 1, kWav16 = 2, kFlac16 = 3 };

// Mixes the take's stems (drums, click, track; missing ones count as silent)
// at the given gains into one stereo file. progress (0..1) is updated if
// given; setting *cancel stops early (the output is then deleted).
// Returns "" or an error message.
std::string exportMix(const std::string& takeDir, const std::string& outPath, int format, const float gains[3],
                      std::atomic<float>* progress = nullptr, const std::atomic<bool>* cancel = nullptr);

// Writes events.bin as a type-0 MIDI file on channel 10 (GM drums).
// noteTable maps each recorded note to the note to write (e.g. the kit's own
// note back to the General MIDI drum note); entries > 127 drop the note.
// Note-offs are written 1/32 note after each hit (shortened if the same note
// is hit again sooner), CCs (hi-hat pedal) and poly aftertouch (cymbal chokes)
// as recorded. bpm sets the file's tempo (timing is exact at any tempo).
std::string writeMidi(const std::string& takeDir, const std::string& outPath, const uint8_t noteTable[128],
                      double bpm, int sampleRate);

} // namespace takefiles
