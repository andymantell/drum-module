// Host-side tests for the USB audio driver: descriptor parsing, sample
// conversion, feedback decoding, and the stream loop run against a simulated
// device with its own clock. Build and run with app/src/test/cpp/run.sh.

#include <cassert>
#include <cerrno>
#include <climits>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <deque>
#include <linux/usbdevice_fs.h>
#include <map>
#include <vector>

#include "UacDescriptors.h"
#include "UsbAudioDriver.h"

static int failures = 0;
#define CHECK(cond) \
    do { \
        if (!(cond)) { \
            printf("  FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
            ++failures; \
        } \
    } while (0)

using Bytes = std::vector<uint8_t>;
static void put(Bytes& b, std::initializer_list<int> v)
{
    for (int x : v)
        b.push_back(uint8_t(x));
}
static void deviceDesc(Bytes& b, int vid, int pid)
{
    put(b, { 18, 1, 0x00, 0x02, 0xEF, 2, 1, 64, vid & 0xFF, vid >> 8, pid & 0xFF, pid >> 8, 0, 1, 1, 2, 0, 1 });
    put(b, { 9, 2, 0, 0, 4, 1, 0, 0x80, 50 }); // config header (total length unused by the parser)
}
static void iface(Bytes& b, int num, int alt, int eps, int sub, int proto)
{
    put(b, { 9, 4, num, alt, eps, 1, sub, proto, 0 });
}

// UAC2, high speed. Playback: `ch` channels, 24-bit in 4 bytes, async.
// feedback: 0 none (implicit via capture), 1 explicit endpoint.
static Bytes uac2Device(int ch, bool explicitFb, bool withMidi)
{
    Bytes b;
    deviceDesc(b, 0x1397, 0x0503);
    iface(b, 0, 0, 0, 1, 0x20);
    put(b, { 9, 0x24, 0x01, 0x00, 0x02, 0x08, 0, 0, 0 });           // AC header
    put(b, { 8, 0x24, 0x0A, 41, 0x03, 0x07, 0, 0 });                // clock source 41, programmable
    put(b, { 17, 0x24, 0x02, 2, 0x01, 0x01, 0, 41, ch, 0, 0, 0, 0, 0, 0, 0, 0 }); // input terminal 2 (USB)
    put(b, { 12, 0x24, 0x03, 20, 0x01, 0x03, 0, 2, 41, 0, 0, 0 });  // output terminal 20 (speaker)
    put(b, { 17, 0x24, 0x02, 1, 0x01, 0x02, 0, 41, ch, 0, 0, 0, 0, 0, 0, 0, 0 }); // input terminal 1 (mic)
    put(b, { 12, 0x24, 0x03, 22, 0x01, 0x01, 0, 1, 41, 0, 0, 0 });  // output terminal 22 (USB)
    // Playback streaming interface 1
    iface(b, 1, 0, 0, 2, 0x20);
    iface(b, 1, 1, explicitFb ? 2 : 1, 2, 0x20);
    put(b, { 16, 0x24, 0x01, 2, 0, 1, 1, 0, 0, 0, ch, 0, 0, 0, 0, 0 });
    put(b, { 6, 0x24, 0x02, 1, 4, 24 });
    const int mps = (6 + 1) * ch * 4;
    put(b, { 7, 5, 0x01, 0x05, mps & 0xFF, mps >> 8, 1 });
    put(b, { 8, 0x25, 0x01, 0, 0, 0, 0, 0 });
    if (explicitFb)
        put(b, { 7, 5, 0x81, 0x11, 4, 0, 4 });
    // Capture streaming interface 2
    iface(b, 2, 0, 0, 2, 0x20);
    iface(b, 2, 1, 1, 2, 0x20);
    put(b, { 16, 0x24, 0x01, 22, 0, 1, 1, 0, 0, 0, ch, 0, 0, 0, 0, 0 });
    put(b, { 6, 0x24, 0x02, 1, 4, 24 });
    put(b, { 7, 5, 0x82, explicitFb ? 0x05 : 0x25, mps & 0xFF, mps >> 8, 1 });
    put(b, { 8, 0x25, 0x01, 0, 0, 0, 0, 0 });
    if (withMidi) {
        iface(b, 3, 0, 2, 3, 0);
        put(b, { 7, 0x24, 0x01, 0x00, 0x01, 0x41, 0x00 });
        put(b, { 7, 5, 0x03, 0x02, 0x00, 0x02, 0 });
        put(b, { 7, 5, 0x83, 0x02, 0x00, 0x02, 0 });
    }
    return b;
}

// UAC1, full speed, stereo 16-bit. adaptive: no feedback. Otherwise async
// with a feedback endpoint named by bSynchAddress.
static Bytes uac1Device(bool adaptive)
{
    Bytes b;
    deviceDesc(b, 0x0763, 0x1234);
    iface(b, 0, 0, 0, 1, 0);
    put(b, { 9, 0x24, 0x01, 0x00, 0x01, 30, 0, 1, 1 });
    iface(b, 1, 0, 0, 2, 0);
    iface(b, 1, 1, adaptive ? 1 : 2, 2, 0);
    put(b, { 7, 0x24, 0x01, 1, 1, 0x01, 0x00 });
    put(b, { 14, 0x24, 0x02, 1, 2, 2, 16, 2, 0x44, 0xAC, 0x00, 0x80, 0xBB, 0x00 }); // 44100, 48000
    put(b, { 9, 5, 0x01, adaptive ? 0x09 : 0x05, 200, 0, 1, 0, adaptive ? 0 : 0x81 });
    put(b, { 7, 0x25, 0x01, 0x01, 0, 0, 0 });
    if (!adaptive)
        put(b, { 9, 5, 0x81, 0x01, 3, 0, 1, 2, 0 });
    return b;
}

// ---------------------------------------------------------------------------
// Simulated device. Time is counted in microframes (125 us). Each endpoint
// consumes one packet per interval; a URB completes when its last packet has
// been transferred.
// ---------------------------------------------------------------------------
class FakeIo : public UsbIo {
public:
    struct Ep {
        std::deque<usbdevfs_urb*> queue;
        int64_t next = -1;   // microframe of the next packet of the head URB
        int done = 0;        // packets of the head URB already transferred
        int interval = 1;    // microframes per packet
        bool started = false;
        int64_t gaps = 0;    // times the queue ran dry after starting
        int64_t frames = 0, packets = 0;
    };
    double deviceRate = 48000;
    bool highSpeed = true;
    int outFrameBytes = 40, inFrameBytes = 40;
    int fbInterval = 8;          // microframes
    bool fbFullSpeedFormat = false;
    int clockRate = 44100;
    std::map<int, std::string> drivers;
    std::vector<int> claimedNow;
    std::map<int, int> altNow;
    std::map<int, Ep> eps;
    int64_t now = 0;
    double capAcc = 0;
    bool unplugged = false;
    Bytes lastOut;
    std::vector<int> outSizes;
    std::deque<Bytes> midiData;
    int failClaim = -1;

    std::string driverOf(int ifno) override { return drivers.count(ifno) ? drivers[ifno] : ""; }
    int claim(int ifno) override
    {
        if (ifno == failClaim)
            return -EBUSY;
        claimedNow.push_back(ifno);
        drivers[ifno] = "usbfs";
        return 0;
    }
    int release(int ifno, bool reattach) override
    {
        for (auto it = claimedNow.begin(); it != claimedNow.end(); ++it) {
            if (*it == ifno) {
                claimedNow.erase(it);
                break;
            }
        }
        drivers[ifno] = reattach ? "snd-usb-audio" : "";
        return 0;
    }
    int setInterface(int ifno, int alt) override
    {
        altNow[ifno] = alt;
        return 0;
    }
    int control(uint8_t type, uint8_t req, uint16_t value, uint16_t index, uint8_t* data, uint16_t len) override
    {
        if ((index >> 8) == 41 && value == 0x0100) {
            if (type == 0xA1 && req == 0x02) { // RANGE: 44100, 48000, 96000
                const uint32_t rates[] = { 44100, 48000, 96000 };
                Bytes r = { 3, 0 };
                for (uint32_t x : rates)
                    for (int rep = 0; rep < 3; ++rep) {
                        const uint32_t v = rep == 2 ? 0 : x;
                        put(r, { int(v & 0xFF), int((v >> 8) & 0xFF), int((v >> 16) & 0xFF), int(v >> 24) });
                    }
                memcpy(data, r.data(), std::min<size_t>(len, r.size()));
                return int(std::min<size_t>(len, r.size()));
            }
            if (type == 0xA1 && req == 0x01) {
                memcpy(data, &clockRate, 4);
                return 4;
            }
            if (type == 0x21 && req == 0x01) {
                memcpy(&clockRate, data, 4);
                return 4;
            }
        }
        if (type == 0x22 && req == 0x01) { // UAC1 endpoint rate
            clockRate = data[0] | (data[1] << 8) | (data[2] << 16);
            return 3;
        }
        return -EPIPE;
    }
    int speed() override { return highSpeed ? 3 : 2; }

    int submit(usbdevfs_urb* u) override
    {
        if (unplugged)
            return -ENODEV;
        Ep& ep = eps[u->endpoint];
        if (u->type == USBDEVFS_URB_TYPE_ISO) {
            if (u->endpoint == 0x81 && outFrameBytes && (lastFbEp))
                ep.interval = fbInterval;
            if (ep.queue.empty()) {
                if (ep.started)
                    ep.gaps++;
                ep.next = now + 1;
                ep.done = 0;
            }
            ep.started = true;
        }
        ep.queue.push_back(u);
        return 0;
    }
    int discard(usbdevfs_urb* u) override
    {
        Ep& ep = eps[u->endpoint];
        for (auto it = ep.queue.begin(); it != ep.queue.end(); ++it) {
            if (*it == u) {
                ep.queue.erase(it);
                u->status = -ENOENT;
                discarded.push_back(u);
                return 0;
            }
        }
        return -EINVAL;
    }
    int reap(usbdevfs_urb** out, int) override
    {
        if (!discarded.empty()) {
            *out = discarded.front();
            discarded.pop_front();
            return 0;
        }
        if (unplugged)
            return -ENODEV;
        // MIDI data completes immediately when available.
        for (auto& [addr, ep] : eps) {
            if (!ep.queue.empty() && ep.queue.front()->type != USBDEVFS_URB_TYPE_ISO && !midiData.empty()) {
                usbdevfs_urb* u = ep.queue.front();
                ep.queue.pop_front();
                memcpy(u->buffer, midiData.front().data(), midiData.front().size());
                u->actual_length = int(midiData.front().size());
                u->status = 0;
                midiData.pop_front();
                *out = u;
                return 0;
            }
        }
        // Otherwise advance time to the next iso URB completion.
        Ep* best = nullptr;
        int64_t bestEnd = 0;
        for (auto& [addr, ep] : eps) {
            if (ep.queue.empty() || ep.queue.front()->type != USBDEVFS_URB_TYPE_ISO)
                continue;
            const usbdevfs_urb* u = ep.queue.front();
            const int64_t end = ep.next + int64_t(u->number_of_packets - ep.done - 1) * ep.interval;
            if (!best || end < bestEnd) {
                best = &ep;
                bestEnd = end;
            }
        }
        if (!best)
            return -EAGAIN;
        now = std::max(now, bestEnd);
        usbdevfs_urb* u = best->queue.front();
        best->queue.pop_front();
        const bool in = u->endpoint & 0x80;
        int offset = 0;
        for (int i = 0; i < u->number_of_packets; ++i) {
            auto& d = u->iso_frame_desc[i];
            d.status = 0;
            if (!in) {
                d.actual_length = d.length;
                best->frames += d.length / outFrameBytes;
                outSizes.push_back(int(d.length) / outFrameBytes);
            } else if (u->endpoint == 0x81 && lastFbEp) {
                // Feedback: frames per microframe 16.16 (HS) or per frame 10.14 (FS).
                uint32_t v;
                if (fbFullSpeedFormat)
                    v = uint32_t(std::lround(deviceRate / 1000.0 * 16384.0));
                else
                    v = uint32_t(std::lround(deviceRate / 8000.0 * 65536.0));
                const int n = fbFullSpeedFormat ? 3 : 4;
                memcpy(static_cast<uint8_t*>(u->buffer) + offset, &v, size_t(n));
                d.actual_length = unsigned(n);
            } else {
                // Capture: the device's clock decides the packet size.
                capAcc += deviceRate * best->interval / 8000.0;
                const int n = int(capAcc);
                capAcc -= n;
                d.actual_length = unsigned(n * inFrameBytes);
                best->frames += n;
            }
            offset += int(d.length);
            best->packets++;
        }
        if (!in)
            lastOut.assign(static_cast<uint8_t*>(u->buffer), static_cast<uint8_t*>(u->buffer) + u->buffer_length);
        u->status = 0;
        best->next = bestEnd + best->interval;
        best->done = 0;
        *out = u;
        return 0;
    }
    bool lastFbEp = false; // endpoint 0x81 is a feedback endpoint
    std::deque<usbdevfs_urb*> discarded;
};

struct Rig {
    FakeIo* io;
    std::unique_ptr<UsbAudioDriver> drv;
    int64_t rendered = 0;
    int firstOut = 0;
    int renderChannels = 0;
    std::vector<int> midi;
    Rig(const Bytes& desc)
    {
        auto f = std::make_unique<FakeIo>();
        io = f.get();
        drv = std::make_unique<UsbAudioDriver>(std::move(f), desc);
    }
    UsbAudioDriver::Callbacks callbacks()
    {
        UsbAudioDriver::Callbacks cb;
        cb.render = [this](float* s, int n, int channels) {
            renderChannels = channels;
            for (int i = 0; i < n; ++i) {
                for (int c = 0; c < channels; ++c)
                    s[i * channels + c] = 0.0f;
                s[i * channels + firstOut] = 0.5f;
                s[i * channels + firstOut + 1] = -0.25f;
            }
            rendered += n;
        };
        cb.midi = [this](uint8_t st, uint8_t d1, uint8_t d2) {
            midi.push_back(st);
            midi.push_back(d1);
            midi.push_back(d2);
        };
        return cb;
    }
    // Runs until the simulated clock has advanced by `seconds`.
    void run(double seconds)
    {
        const int64_t end = io->now + int64_t(seconds * 8000);
        while (io->now < end)
            if (!drv->pump(0))
                break;
    }
};

static void testParser()
{
    printf("parser\n");
    Bytes d = uac2Device(10, true, true);
    uac::Device dev = uac::parse(d.data(), d.size());
    CHECK(dev.version == 2);
    CHECK(dev.vendorId == 0x1397 && dev.productId == 0x0503);
    CHECK(dev.controlInterface == 0);
    CHECK(dev.alts.size() == 2);
    CHECK(dev.midi.size() == 1 && dev.midi[0].interfaceNumber == 3 && dev.midi[0].in.address == 0x83);
    const uac::StreamAlt* out = uac::choosePlaybackAlt(dev, 0);
    CHECK(out && out->interfaceNumber == 1 && out->altSetting == 1);
    CHECK(out && out->channels == 10 && out->subslotBytes == 4 && out->bitResolution == 24);
    CHECK(out && out->clockId == 41);
    CHECK(out && out->hasFeedback && out->feedback.address == 0x81);
    CHECK(out && out->data.syncType() == uac::SyncType::Async);
    CHECK(uac::choosePlaybackAlt(dev, 10) != nullptr);
    CHECK(uac::choosePlaybackAlt(dev, 11) == nullptr);
    CHECK(uac::choosePlaybackAlt(dev, 2, true) == out);

    d = uac2Device(48, false, false);
    dev = uac::parse(d.data(), d.size());
    out = uac::choosePlaybackAlt(dev, 0);
    CHECK(out && !out->hasFeedback);
    const uac::StreamAlt* in = out ? uac::chooseCaptureAlt(dev, *out) : nullptr;
    CHECK(in && in->interfaceNumber == 2 && in->data.address == 0x82 && in->data.usage() == 2);

    d = uac1Device(false);
    dev = uac::parse(d.data(), d.size());
    CHECK(dev.version == 1);
    out = uac::choosePlaybackAlt(dev, 0);
    CHECK(out && out->channels == 2 && out->subslotBytes == 2 && out->uac1Rates.size() == 2);
    CHECK(out && out->hasFeedback && out->feedback.address == 0x81 && out->uac1RateControl);

    // Truncated and garbage input must not crash.
    for (size_t n = 0; n < d.size(); ++n)
        uac::parse(d.data(), n);
    Bytes junk(300, 0xFF);
    uac::parse(junk.data(), junk.size());
    Bytes zeros(300, 0);
    uac::parse(zeros.data(), zeros.size());
}

static void testConvert()
{
    printf("sample conversion\n");
    const float s[4] = { 1.0f, -1.0f, 0.5f, 2.0f };
    uint8_t b[64];
    UsbAudioDriver::convertSamples(s, 2, b, 2, 2);
    CHECK(int16_t(b[0] | (b[1] << 8)) == 32767 && int16_t(b[2] | (b[3] << 8)) == -32767);
    CHECK(int16_t(b[4] | (b[5] << 8)) == 16384 && int16_t(b[6] | (b[7] << 8)) == 32767); // clipped
    UsbAudioDriver::convertSamples(s, 1, b, 2, 3);
    CHECK(b[0] == 0xFF && b[1] == 0xFF && b[2] == 0x7F && b[3] == 0x01 && b[4] == 0x00 && b[5] == 0x80);
    UsbAudioDriver::convertSamples(s, 1, b, 4, 4); // one frame of 4 channels
    int32_t v[4];
    memcpy(v, b, 16);
    CHECK(v[0] == 2147483647 && v[1] == -2147483647 && v[2] == 1073741824 && v[3] == 2147483647);
}

static void testFeedbackDecode()
{
    printf("feedback decoding\n");
    int shift = INT_MIN;
    uint32_t raw = uint32_t(6.001 * 65536); // HS, 16.16 per microframe, 1 packet per microframe
    uint32_t v = UsbAudioDriver::decodeFeedback(reinterpret_cast<uint8_t*>(&raw), 4, 6.0, shift);
    CHECK(shift == 0 && std::abs(v / 65536.0 - 6.001) < 0.0001);
    shift = INT_MIN; // same device value, but 1 ms packets
    v = UsbAudioDriver::decodeFeedback(reinterpret_cast<uint8_t*>(&raw), 4, 48.0, shift);
    CHECK(shift == 3 && std::abs(v / 65536.0 - 48.008) < 0.001);
    shift = INT_MIN; // FS, 10.14 per frame in 3 bytes
    raw = uint32_t(44.1 * 16384);
    v = UsbAudioDriver::decodeFeedback(reinterpret_cast<uint8_t*>(&raw), 3, 44.1, shift);
    CHECK(shift == 2 && std::abs(v / 65536.0 - 44.1) < 0.001);
    // Once the scale is known, a value far from nominal is rejected, and zero always is.
    raw = uint32_t(44.1 * 1.3 * 16384);
    CHECK(UsbAudioDriver::decodeFeedback(reinterpret_cast<uint8_t*>(&raw), 3, 44.1, shift) == 0);
    raw = 0;
    shift = INT_MIN;
    CHECK(UsbAudioDriver::decodeFeedback(reinterpret_cast<uint8_t*>(&raw), 4, 6.0, shift) == 0);
}

static void testExplicitFeedback()
{
    printf("stream: UAC2 high speed, explicit feedback, device clock 48 010 Hz\n");
    Rig rig(uac2Device(10, true, true));
    rig.io->lastFbEp = true;
    rig.io->deviceRate = 48010;
    rig.io->drivers = { { 0, "snd-usb-audio" }, { 1, "snd-usb-audio" }, { 2, "snd-usb-audio" }, { 3, "usbfs" } };
    UsbAudioOptions opt;
    CHECK(rig.drv->start(opt, rig.callbacks(), false));
    CHECK(rig.drv->sampleRate() == 48000);
    CHECK(rig.io->clockRate == 48000);
    CHECK(rig.io->altNow[1] == 1);
    // Control + playback claimed; capture and MIDI left alone.
    CHECK(rig.io->claimedNow.size() == 2);
    CHECK(rig.io->drivers[3] == "usbfs" && rig.io->drivers[2] == "snd-usb-audio");
    rig.run(0.5);
    const int64_t f0 = rig.io->eps[0x01].frames, t0 = rig.io->now;
    rig.run(10.0);
    const double rate = double(rig.io->eps[0x01].frames - f0) / ((rig.io->now - t0) / 8000.0);
    printf("  measured playback rate %.2f Hz, gaps %lld, underruns %lld\n", rate,
           static_cast<long long>(rig.io->eps[0x01].gaps), static_cast<long long>(rig.drv->counters().underruns));
    CHECK(std::abs(rate - 48010) < 1.0);
    CHECK(rig.io->eps[0x01].gaps == 0);
    CHECK(rig.drv->counters().underruns == 0);
    CHECK(rig.drv->counters().feedbackPackets > 1000);
    for (int n : rig.io->outSizes)
        CHECK(n == 6 || n == 7);
    // 10 channels x 4 bytes, stereo on outputs 1-2, rest silent.
    int32_t frame[10];
    memcpy(frame, rig.io->lastOut.data(), 40);
    CHECK(frame[0] == 1073741824 && frame[1] == -536870912);
    for (int c = 2; c < 10; ++c)
        CHECK(frame[c] == 0);
    rig.drv->stop();
    CHECK(rig.io->claimedNow.empty());
    CHECK(rig.io->altNow[1] == 0);
    CHECK(rig.io->drivers[0] == "snd-usb-audio" && rig.io->drivers[1] == "snd-usb-audio"); // handed back
}

static void testImplicitFeedback()
{
    printf("stream: UAC2 high speed, implicit feedback, device clock 47 990 Hz, with direct MIDI\n");
    Rig rig(uac2Device(10, false, true));
    rig.io->deviceRate = 47990;
    UsbAudioOptions opt;
    opt.directMidi = true;
    opt.minChannels = 4;
    rig.firstOut = 2;
    opt.urbMicros = 2000;
    opt.urbCount = 3;
    CHECK(rig.drv->start(opt, rig.callbacks(), false));
    CHECK(rig.drv->outputChannels() == 10);
    CHECK(rig.io->claimedNow.size() == 4); // control, playback, capture, MIDI
    CHECK(rig.io->altNow[2] == 1);
    rig.run(0.5);
    const int64_t f0 = rig.io->eps[0x01].frames, c0 = rig.io->eps[0x82].frames, t0 = rig.io->now;
    rig.io->midiData.push_back({ 0x09, 0x99, 38, 100, 0x0B, 0xB9, 4, 64, 0x0F, 0xF8, 0, 0 });
    rig.run(10.0);
    const double rate = double(rig.io->eps[0x01].frames - f0) / ((rig.io->now - t0) / 8000.0);
    const int64_t played = rig.io->eps[0x01].frames - f0, captured = rig.io->eps[0x82].frames - c0;
    printf("  measured playback rate %.2f Hz, played %lld vs captured %lld frames, gaps %lld\n", rate,
           static_cast<long long>(played), static_cast<long long>(captured),
           static_cast<long long>(rig.io->eps[0x01].gaps));
    CHECK(std::abs(rate - 47990) < 1.0);
    CHECK(std::llabs(played - captured) <= 16 * 7 * 2); // bounded by what is queued, no drift
    CHECK(rig.io->eps[0x01].gaps == 0);
    CHECK(rig.drv->counters().underruns == 0);
    CHECK(rig.midi == (std::vector<int> { 0x99, 38, 100, 0xB9, 4, 64 }));
    int32_t frame[10];
    memcpy(frame, rig.io->lastOut.data(), 40);
    CHECK(frame[0] == 0 && frame[1] == 0 && frame[2] == 1073741824 && frame[3] == -536870912);
    rig.drv->stop();
    CHECK(rig.io->claimedNow.empty());
}

static void testUac1()
{
    printf("stream: UAC1 full speed, async with feedback endpoint, device clock 44 090 Hz\n");
    {
        Rig rig(uac1Device(false));
        rig.io->highSpeed = false;
        rig.io->lastFbEp = true;
        rig.io->fbFullSpeedFormat = true;
        rig.io->fbInterval = 8;
        rig.io->outFrameBytes = 4;
        rig.io->deviceRate = 44090;
        rig.io->eps[0x01].interval = 8; // 1 ms frames
        UsbAudioOptions opt;
        opt.preferredRate = 44100;
        CHECK(rig.drv->start(opt, rig.callbacks(), false));
        CHECK(rig.drv->sampleRate() == 44100 && rig.io->clockRate == 44100);
        rig.run(0.5);
        const int64_t f0 = rig.io->eps[0x01].frames, t0 = rig.io->now;
        rig.run(10.0);
        const double rate = double(rig.io->eps[0x01].frames - f0) / ((rig.io->now - t0) / 8000.0);
        printf("  measured playback rate %.2f Hz, gaps %lld\n", rate, static_cast<long long>(rig.io->eps[0x01].gaps));
        CHECK(std::abs(rate - 44090) < 1.0);
        CHECK(rig.io->eps[0x01].gaps == 0);
        int16_t frame[2];
        memcpy(frame, rig.io->lastOut.data(), 4);
        CHECK(frame[0] == 16384 && frame[1] == -8192);
    }
    printf("stream: UAC1 full speed, adaptive (no feedback), 48 000 Hz\n");
    {
        Rig rig(uac1Device(true));
        rig.io->highSpeed = false;
        rig.io->outFrameBytes = 4;
        rig.io->eps[0x01].interval = 8;
        UsbAudioOptions opt;
        CHECK(rig.drv->start(opt, rig.callbacks(), false));
        rig.run(0.5);
        const int64_t f0 = rig.io->eps[0x01].frames, t0 = rig.io->now;
        rig.run(10.0);
        const double rate = double(rig.io->eps[0x01].frames - f0) / ((rig.io->now - t0) / 8000.0);
        printf("  measured playback rate %.2f Hz\n", rate);
        CHECK(std::abs(rate - 48000) < 0.5);
        CHECK(rig.io->claimedNow.size() == 2);
    }
}

static void testFailures()
{
    printf("failure handling\n");
    {
        // The kernel refuses to hand over the streaming interface.
        Rig rig(uac2Device(10, true, false));
        rig.io->failClaim = 1;
        CHECK(!rig.drv->start(UsbAudioOptions {}, rig.callbacks(), false));
        CHECK(rig.io->claimedNow.empty()); // control interface given back
        CHECK(rig.drv->report().find("FAILED to claim interface 1") != std::string::npos);
    }
    {
        // Probe only: nothing is claimed.
        Rig rig(uac2Device(10, true, true));
        UsbAudioOptions opt;
        opt.probeOnly = true;
        CHECK(!rig.drv->start(opt, rig.callbacks(), false));
        CHECK(rig.io->claimedNow.empty() && rig.io->altNow.empty());
        CHECK(rig.drv->report().find("UAC2") != std::string::npos);
    }
    {
        // Unplugged mid-stream.
        Rig rig(uac2Device(2, true, false));
        rig.io->lastFbEp = true;
        rig.io->outFrameBytes = 8;
        CHECK(rig.drv->start(UsbAudioOptions {}, rig.callbacks(), false));
        rig.run(0.2);
        rig.io->unplugged = true;
        CHECK(!rig.drv->pump(0));
        CHECK(rig.drv->deviceGone());
        rig.drv->stop();
    }
    {
        // A descriptor with no audio at all.
        Bytes d;
        deviceDesc(d, 1, 2);
        put(d, { 9, 4, 0, 0, 0, 3, 1, 1, 0 });
        Rig rig(d);
        CHECK(!rig.drv->start(UsbAudioOptions {}, rig.callbacks(), false));
    }
}

int main()
{
    testParser();
    testConvert();
    testFeedbackDecode();
    testExplicitFeedback();
    testImplicitFeedback();
    testUac1();
    testFailures();
    printf(failures ? "\n%d CHECK(S) FAILED\n" : "\nAll tests passed\n", failures);
    return failures ? 1 : 0;
}
