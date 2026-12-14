#pragma once

// Parser for USB Audio Class 1.0 and 2.0 descriptors. Pure C++ with no
// Android or kernel dependencies, so it is unit-tested on the build machine.

#include <cstdint>
#include <string>
#include <vector>

namespace uac {

enum class SyncType { None = 0, Async = 1, Adaptive = 2, Sync = 3 };

struct Endpoint {
    uint8_t address = 0;     // bit 7 set = IN (device to host)
    uint8_t attributes = 0;
    int maxPacketBytes = 0;  // including high-bandwidth multiplier
    int bInterval = 1;
    int bRefresh = 0;        // UAC1 feedback endpoints
    uint8_t synchAddress = 0; // UAC1 data endpoints

    bool isIn() const { return address & 0x80; }
    int transferType() const { return attributes & 3; } // 1 iso, 2 bulk, 3 interrupt
    SyncType syncType() const { return SyncType((attributes >> 2) & 3); }
    int usage() const { return (attributes >> 4) & 3; } // 0 data, 1 feedback, 2 implicit fb
};

// One alternate setting of an AudioStreaming interface.
struct StreamAlt {
    int interfaceNumber = -1;
    int altSetting = 0;
    bool isOutput = false;     // host -> device (playback)
    bool pcm = false;          // Format Type I, integer PCM
    int channels = 0;
    int subslotBytes = 0;      // bytes per sample on the wire
    int bitResolution = 0;
    int terminalLink = 0;
    int clockId = -1;          // UAC2: resolved clock *source* entity, -1 if none
    int terminalClockId = -1;  // UAC2: the entity the terminal names (may be a selector)
    bool uac1RateControl = false;        // UAC1: endpoint accepts SET_CUR sampling freq
    std::vector<int> uac1Rates;          // UAC1 discrete rates (empty if continuous)
    int uac1RateMin = 0, uac1RateMax = 0; // UAC1 continuous range
    Endpoint data;
    bool hasFeedback = false;  // explicit feedback endpoint in this alt setting
    Endpoint feedback;

    int frameBytes() const { return channels * subslotBytes; }
    bool usable() const { return pcm && channels > 0 && subslotBytes >= 2 && subslotBytes <= 4 && data.address != 0; }
};

struct ClockEntity {
    int id = 0;
    int kind = 0;           // 0x0A source, 0x0B selector, 0x0C multiplier
    int attributes = 0;     // source: bmAttributes
    int controls = 0;       // source: bmControls (bits 1..0 = frequency control)
    std::vector<int> pins;  // selector inputs, or multiplier's single source
    bool frequencyWritable() const { return (controls & 3) == 3; }
};

struct MidiInterface {
    int interfaceNumber = -1;
    Endpoint in;   // device -> host, address 0 if absent
};

struct InterfaceInfo {
    int number = 0;
    int altCount = 0;
    int cls = 0, subclass = 0, protocol = 0;
};

struct Device {
    int vendorId = 0, productId = 0;
    int bcdUsb = 0;
    int version = 0;           // 1 = UAC1, 2 = UAC2, 3 = UAC3 (not supported), 0 = no audio
    int controlInterface = -1;
    std::vector<InterfaceInfo> interfaces;
    std::vector<ClockEntity> clocks;
    std::vector<StreamAlt> alts;  // all alt settings with a data endpoint, in and out
    std::vector<MidiInterface> midi;

    const ClockEntity* clock(int id) const;
    // Follows selectors (first pin) and multipliers down to a clock source.
    int resolveClockSource(int id) const;
    std::string describe() const;
};

// raw = device descriptor followed by the configuration descriptor(s), as
// returned by Android's UsbDeviceConnection.getRawDescriptors().
Device parse(const uint8_t* raw, size_t size);

// Picks the playback alt setting: PCM, at least minChannels channels,
// preferring 24-bit, then 32, then 16, and the fewest channels that cover
// minChannels (or the most channels, with widest). Returns nullptr if nothing
// fits.
const StreamAlt* choosePlaybackAlt(const Device& dev, int minChannels, bool widest = false);

// For implicit feedback: a capture alt sharing the playback alt's clock.
const StreamAlt* chooseCaptureAlt(const Device& dev, const StreamAlt& playback);

const char* syncName(SyncType t);

} // namespace uac
