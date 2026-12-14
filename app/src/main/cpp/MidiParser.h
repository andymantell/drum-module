#pragma once

#include <cstddef>
#include <cstdint>

// Minimal MIDI 1.0 byte-stream parser. Handles running status, ignores
// real-time bytes (0xF8-0xFF) and skips SysEx. Only channel voice messages
// are reported.
struct MidiMessage {
    uint8_t status = 0; // includes channel in the low nibble
    uint8_t data1 = 0;
    uint8_t data2 = 0;
};

class MidiParser {
public:
    // Feeds bytes; calls onMessage(const MidiMessage&) for each complete message.
    template <typename F>
    void feed(const uint8_t* bytes, size_t count, F&& onMessage)
    {
        for (size_t i = 0; i < count; ++i) {
            if (pushByte(bytes[i]))
                onMessage(current_);
        }
    }

    void reset()
    {
        runningStatus_ = 0;
        dataIndex_ = 0;
        inSysex_ = false;
    }

private:
    bool pushByte(uint8_t b);
    static int dataBytesFor(uint8_t status);

    MidiMessage current_;
    uint8_t runningStatus_ = 0;
    int dataIndex_ = 0;
    bool inSysex_ = false;
};
