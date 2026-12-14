#include "UacDescriptors.h"

#include <algorithm>
#include <cstdio>

namespace uac {

namespace {

constexpr uint8_t DT_DEVICE = 1, DT_INTERFACE = 4, DT_ENDPOINT = 5;
constexpr uint8_t DT_CS_INTERFACE = 0x24, DT_CS_ENDPOINT = 0x25;

int le16(const uint8_t* p) { return p[0] | (p[1] << 8); }
int le24(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16); }

struct Terminal {
    int id = 0;
    int clockId = -1;
};

} // namespace

const char* syncName(SyncType t)
{
    switch (t) {
    case SyncType::Async: return "async";
    case SyncType::Adaptive: return "adaptive";
    case SyncType::Sync: return "sync";
    default: return "none";
    }
}

const ClockEntity* Device::clock(int id) const
{
    for (const auto& c : clocks)
        if (c.id == id)
            return &c;
    return nullptr;
}

int Device::resolveClockSource(int id) const
{
    for (int depth = 0; depth < 8; ++depth) {
        const ClockEntity* c = clock(id);
        if (!c)
            return -1;
        if (c->kind == 0x0A)
            return c->id;
        if (c->pins.empty())
            return -1;
        id = c->pins[0];
    }
    return -1;
}

Device parse(const uint8_t* raw, size_t size)
{
    Device dev;
    std::vector<Terminal> terminals;

    int curIf = -1, curAlt = 0, curClass = 0, curSub = 0, curProto = 0;
    StreamAlt alt;          // being built for the current AS alt setting
    bool altOpen = false;
    Endpoint* lastEp = nullptr;
    MidiInterface midi;
    bool midiOpen = false;

    auto closeAlt = [&] {
        if (altOpen && alt.data.address != 0)
            dev.alts.push_back(alt);
        altOpen = false;
        if (midiOpen && midi.in.address != 0)
            dev.midi.push_back(midi);
        midiOpen = false;
        lastEp = nullptr;
    };

    size_t pos = 0;
    while (pos + 2 <= size) {
        const uint8_t* d = raw + pos;
        const int len = d[0];
        const int type = d[1];
        if (len < 2 || pos + len > size)
            break;

        if (type == DT_DEVICE && len >= 18) {
            dev.bcdUsb = le16(d + 2);
            dev.vendorId = le16(d + 8);
            dev.productId = le16(d + 10);
        } else if (type == DT_INTERFACE && len >= 9) {
            closeAlt();
            curIf = d[2];
            curAlt = d[3];
            curClass = d[5];
            curSub = d[6];
            curProto = d[7];
            bool known = false;
            for (auto& i : dev.interfaces) {
                if (i.number == curIf) {
                    i.altCount++;
                    known = true;
                }
            }
            if (!known)
                dev.interfaces.push_back({ curIf, 1, curClass, curSub, curProto });
            if (curClass == 1 && curSub == 1 && dev.controlInterface < 0) {
                dev.controlInterface = curIf;
                dev.version = curProto == 0x20 ? 2 : curProto == 0x30 ? 3 : 1;
            } else if (curClass == 1 && curSub == 2) {
                alt = StreamAlt {};
                alt.interfaceNumber = curIf;
                alt.altSetting = curAlt;
                altOpen = true;
            } else if (curClass == 1 && curSub == 3) {
                midi = MidiInterface {};
                midi.interfaceNumber = curIf;
                midiOpen = true;
            }
        } else if (type == DT_CS_INTERFACE && len >= 3 && curClass == 1) {
            const int sub = d[2];
            const bool v2 = curProto == 0x20;
            if (curSub == 1 && v2) {
                // AudioControl, UAC2
                if (sub == 0x02 && len >= 8) { // input terminal
                    terminals.push_back({ d[3], d[7] });
                } else if (sub == 0x03 && len >= 9) { // output terminal
                    terminals.push_back({ d[3], d[8] });
                } else if (sub == 0x0A && len >= 6) { // clock source
                    ClockEntity c;
                    c.id = d[3];
                    c.kind = sub;
                    c.attributes = d[4];
                    c.controls = d[5];
                    dev.clocks.push_back(c);
                } else if (sub == 0x0B && len >= 5) { // clock selector
                    ClockEntity c;
                    c.id = d[3];
                    c.kind = sub;
                    const int pins = d[4];
                    for (int i = 0; i < pins && 5 + i < len; ++i)
                        c.pins.push_back(d[5 + i]);
                    dev.clocks.push_back(c);
                } else if (sub == 0x0C && len >= 5) { // clock multiplier
                    ClockEntity c;
                    c.id = d[3];
                    c.kind = sub;
                    c.pins.push_back(d[4]);
                    dev.clocks.push_back(c);
                }
            } else if (curSub == 2 && altOpen) {
                if (sub == 0x01) { // AS_GENERAL
                    if (v2 && len >= 16) {
                        alt.terminalLink = d[3];
                        const int formatType = d[5];
                        const uint32_t formats = uint32_t(d[6]) | (uint32_t(d[7]) << 8)
                            | (uint32_t(d[8]) << 16) | (uint32_t(d[9]) << 24);
                        alt.pcm = formatType == 1 && (formats & 1);
                        alt.channels = d[10];
                    } else if (!v2 && len >= 7) {
                        alt.terminalLink = d[3];
                        alt.pcm = le16(d + 5) == 0x0001;
                    }
                } else if (sub == 0x02) { // FORMAT_TYPE
                    if (v2 && len >= 6) {
                        if (d[3] != 1)
                            alt.pcm = false;
                        alt.subslotBytes = d[4];
                        alt.bitResolution = d[5];
                    } else if (!v2 && len >= 8) {
                        if (d[3] != 1)
                            alt.pcm = false;
                        alt.channels = d[4];
                        alt.subslotBytes = d[5];
                        alt.bitResolution = d[6];
                        const int n = d[7];
                        if (n == 0 && len >= 14) {
                            alt.uac1RateMin = le24(d + 8);
                            alt.uac1RateMax = le24(d + 11);
                        } else {
                            for (int i = 0; i < n && 8 + i * 3 + 3 <= len; ++i)
                                alt.uac1Rates.push_back(le24(d + 8 + i * 3));
                        }
                    }
                }
            }
        } else if (type == DT_ENDPOINT && len >= 7) {
            Endpoint ep;
            ep.address = d[2];
            ep.attributes = d[3];
            const int mps = le16(d + 4);
            ep.maxPacketBytes = (mps & 0x7FF) * (1 + ((mps >> 11) & 3));
            ep.bInterval = d[6];
            if (len >= 9) {
                ep.bRefresh = d[7];
                ep.synchAddress = d[8];
            }
            lastEp = nullptr;
            if (altOpen && ep.transferType() == 1) {
                const bool v2 = curProto == 0x20;
                const bool fb = ep.isIn() && alt.data.address != 0 && !alt.data.isIn()
                    && (ep.usage() == 1 || (!v2 && ep.usage() != 2));
                const bool fbFirst = ep.isIn() && ep.usage() == 1; // feedback listed before data
                if (fb || fbFirst) {
                    alt.feedback = ep;
                    alt.hasFeedback = true;
                } else if (alt.data.address == 0) {
                    alt.data = ep;
                    alt.isOutput = !ep.isIn();
                    lastEp = &alt.data;
                }
            } else if (midiOpen && ep.isIn() && (ep.transferType() == 2 || ep.transferType() == 3)
                       && midi.in.address == 0) {
                midi.in = ep;
            }
        } else if (type == DT_CS_ENDPOINT && len >= 4 && altOpen && lastEp && curProto != 0x20) {
            if (d[2] == 0x01) // EP_GENERAL, UAC1: bit 0 = sampling frequency control
                alt.uac1RateControl = d[3] & 1;
        }
        pos += len;
    }
    closeAlt();

    // A capture alt can never have a feedback endpoint; a stray flag there
    // would only come from a feedback endpoint listed before the data one.
    for (auto& a : dev.alts) {
        if (!a.isOutput)
            a.hasFeedback = false;
        if (dev.version == 2) {
            for (const auto& t : terminals)
                if (t.id == a.terminalLink) {
                    a.terminalClockId = t.clockId;
                    a.clockId = dev.resolveClockSource(t.clockId);
                }
        }
    }
    return dev;
}

const StreamAlt* choosePlaybackAlt(const Device& dev, int minChannels, bool widest)
{
    const StreamAlt* best = nullptr;
    int bestScore = -1;
    for (const auto& a : dev.alts) {
        if (!a.isOutput || !a.usable() || a.channels < std::max(2, minChannels))
            continue;
        if (a.data.maxPacketBytes < a.frameBytes())
            continue;
        int score = a.bitResolution == 24 ? 3000 : a.bitResolution >= 32 ? 2000
            : a.bitResolution >= 16 ? 1000 : 0;
        score += widest ? a.channels : 500 - a.channels; // fewer channels = less bandwidth
        if (score > bestScore) {
            bestScore = score;
            best = &a;
        }
    }
    return best;
}

const StreamAlt* chooseCaptureAlt(const Device& dev, const StreamAlt& playback)
{
    const StreamAlt* best = nullptr;
    for (const auto& a : dev.alts) {
        if (a.isOutput || !a.usable())
            continue;
        if (dev.version == 2 && a.clockId != playback.clockId)
            continue;
        // Prefer one whose endpoint says it carries implicit feedback, then
        // the same sample format as playback.
        const int score = (a.data.usage() == 2 ? 4 : 0) + (a.subslotBytes == playback.subslotBytes ? 2 : 0)
            + (a.bitResolution == playback.bitResolution ? 1 : 0);
        const int bestScore = !best ? -1
            : (best->data.usage() == 2 ? 4 : 0) + (best->subslotBytes == playback.subslotBytes ? 2 : 0)
                + (best->bitResolution == playback.bitResolution ? 1 : 0);
        if (score > bestScore)
            best = &a;
    }
    return best;
}

std::string Device::describe() const
{
    std::string s;
    char line[256];
    snprintf(line, sizeof(line), "Device %04x:%04x, USB %x.%02x, audio class %s, control interface %d\n",
             vendorId, productId, bcdUsb >> 8, bcdUsb & 0xFF,
             version == 2 ? "UAC2" : version == 1 ? "UAC1" : version == 3 ? "UAC3 (unsupported)" : "none",
             controlInterface);
    s += line;
    for (const auto& c : clocks) {
        if (c.kind == 0x0A) {
            snprintf(line, sizeof(line), "  clock source %d: %s, frequency %s\n", c.id,
                     (c.attributes & 3) == 0 ? "external" : (c.attributes & 3) == 3 ? "internal programmable"
                         : "internal fixed/variable",
                     c.frequencyWritable() ? "settable" : "read-only");
        } else {
            snprintf(line, sizeof(line), "  clock %s %d -> %d\n", c.kind == 0x0B ? "selector" : "multiplier",
                     c.id, c.pins.empty() ? -1 : c.pins[0]);
        }
        s += line;
    }
    for (const auto& a : alts) {
        snprintf(line, sizeof(line),
                 "  if %d alt %d: %s %s %d ch, %d-bit in %d bytes, ep 0x%02x %s max %d B interval %d%s",
                 a.interfaceNumber, a.altSetting, a.isOutput ? "OUT" : "IN ", a.pcm ? "PCM" : "non-PCM",
                 a.channels, a.bitResolution, a.subslotBytes, a.data.address, syncName(a.data.syncType()),
                 a.data.maxPacketBytes, a.data.bInterval, a.data.usage() == 2 ? " (implicit fb source)" : "");
        s += line;
        if (a.hasFeedback) {
            snprintf(line, sizeof(line), ", feedback ep 0x%02x max %d B interval %d", a.feedback.address,
                     a.feedback.maxPacketBytes, a.feedback.bInterval);
            s += line;
        }
        if (version == 2) {
            snprintf(line, sizeof(line), ", clock %d", a.clockId);
            s += line;
        } else if (!a.uac1Rates.empty()) {
            s += ", rates";
            for (int r : a.uac1Rates) {
                snprintf(line, sizeof(line), " %d", r);
                s += line;
            }
        } else if (a.uac1RateMax > 0) {
            snprintf(line, sizeof(line), ", rates %d-%d", a.uac1RateMin, a.uac1RateMax);
            s += line;
        }
        s += "\n";
    }
    for (const auto& m : midi) {
        snprintf(line, sizeof(line), "  if %d: MIDI, IN ep 0x%02x (%s) max %d B\n", m.interfaceNumber,
                 m.in.address, m.in.transferType() == 2 ? "bulk" : "interrupt", m.in.maxPacketBytes);
        s += line;
    }
    return s;
}

} // namespace uac
