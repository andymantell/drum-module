#include "UsbAudioDriver.h"

#include <algorithm>
#include <cerrno>
#include <climits>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <linux/usbdevice_fs.h>
#include <sched.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#define USB_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "UsbAudio", __VA_ARGS__)
#else
#define USB_LOGI(...) ((void)0)
#endif

namespace {

int64_t nowNs()
{
    timespec ts {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return int64_t(ts.tv_sec) * 1000000000LL + ts.tv_nsec;
}

void atomicMax(std::atomic<int>& a, int v)
{
    int cur = a.load(std::memory_order_relaxed);
    while (v > cur && !a.compare_exchange_weak(cur, v, std::memory_order_relaxed)) { }
}

// Iso packets per second for an endpoint at the given bus speed.
int packetRate(int speed, int bInterval)
{
    const int exp = std::clamp(bInterval, 1, 16) - 1;
    const int base = speed >= 3 ? 8000 : 1000; // microframes vs frames
    return std::max(1, base >> exp);
}

const char* errName(int negErrno)
{
    return strerror(-negErrno);
}

} // namespace

UsbAudioDriver::UsbAudioDriver(std::unique_ptr<UsbIo> io, std::vector<uint8_t> descriptors)
    : io_(std::move(io))
    , descriptors_(std::move(descriptors))
{
}

UsbAudioDriver::~UsbAudioDriver()
{
    stop();
}

void UsbAudioDriver::log(const char* fmt, ...)
{
    char line[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(line, sizeof(line), fmt, ap);
    va_end(ap);
    USB_LOGI("%s", line);
    std::lock_guard<std::mutex> lock(logMutex_);
    log_ += line;
    log_ += '\n';
}

std::string UsbAudioDriver::report() const
{
    std::lock_guard<std::mutex> lock(logMutex_);
    return log_;
}

// ---------------------------------------------------------------------------
// Setup
// ---------------------------------------------------------------------------

bool UsbAudioDriver::claim(int ifno, const char* what)
{
    if (std::find(claimed_.begin(), claimed_.end(), ifno) != claimed_.end())
        return true;
    const std::string before = io_->driverOf(ifno);
    const int r = io_->claim(ifno);
    if (r != 0) {
        log("FAILED to claim interface %d (%s): %s. Driver bound before: %s", ifno, what, errName(r),
            before.empty() ? "none" : before.c_str());
        return false;
    }
    log("Claimed interface %d (%s). Driver bound before: %s", ifno, what,
        before.empty() ? "none" : before.c_str());
    claimed_.push_back(ifno);
    // Only kernel drivers can be given the interface back; another process
    // that held it through usbfs has simply lost it.
    if (!before.empty() && before != "usbfs")
        reattach_.push_back(ifno);
    return true;
}

// The descriptor walk takes the first input of any clock selector. Ask the
// device which input is really selected (e.g. internal vs S/PDIF clock).
void UsbAudioDriver::followClockSelectors(uac::StreamAlt& alt)
{
    int id = alt.terminalClockId;
    for (int depth = 0; depth < 8 && id >= 0; ++depth) {
        const uac::ClockEntity* c = dev_.clock(id);
        if (!c)
            return;
        if (c->kind == 0x0A) {
            if (alt.clockId != c->id)
                log("Clock selector points at clock source %d", c->id);
            alt.clockId = c->id;
            return;
        }
        if (c->pins.empty())
            return;
        int next = c->pins[0];
        if (c->kind == 0x0B) {
            uint8_t pin = 0;
            const uint16_t index = uint16_t((c->id << 8) | dev_.controlInterface);
            if (io_->control(0xA1, 0x01, 0x0100, index, &pin, 1) == 1 && pin >= 1 && pin <= c->pins.size())
                next = c->pins[size_t(pin - 1)];
        }
        id = next;
    }
}

int UsbAudioDriver::chooseRate(const uac::StreamAlt& alt, int preferred)
{
    std::vector<int> wanted = { preferred, 48000, 44100, 96000, 88200 };
    if (dev_.version == 2) {
        if (alt.clockId < 0 || dev_.controlInterface < 0)
            return preferred;
        const uint16_t index = uint16_t((alt.clockId << 8) | dev_.controlInterface);
        // GET RANGE of the clock's sampling frequency.
        uint8_t buf[2 + 12 * 32] = {};
        const int n = io_->control(0xA1, 0x02, 0x0100, index, buf, sizeof(buf));
        if (n < 2) {
            log("Clock %d: could not read rate ranges (%s)", alt.clockId, n < 0 ? errName(n) : "short reply");
            return preferred;
        }
        const int ranges = std::min<int>(buf[0] | (buf[1] << 8), (n - 2) / 12);
        std::string list;
        auto supports = [&](int rate) {
            for (int i = 0; i < ranges; ++i) {
                const uint8_t* r = buf + 2 + i * 12;
                const uint32_t lo = r[0] | (r[1] << 8) | (r[2] << 16) | (uint32_t(r[3]) << 24);
                const uint32_t hi = r[4] | (r[5] << 8) | (r[6] << 16) | (uint32_t(r[7]) << 24);
                if (uint32_t(rate) >= lo && uint32_t(rate) <= hi)
                    return true;
            }
            return false;
        };
        for (int i = 0; i < ranges; ++i) {
            const uint8_t* r = buf + 2 + i * 12;
            const uint32_t lo = r[0] | (r[1] << 8) | (r[2] << 16) | (uint32_t(r[3]) << 24);
            const uint32_t hi = r[4] | (r[5] << 8) | (r[6] << 16) | (uint32_t(r[7]) << 24);
            char item[48];
            if (lo == hi)
                snprintf(item, sizeof(item), " %u", lo);
            else
                snprintf(item, sizeof(item), " %u-%u", lo, hi);
            list += item;
        }
        log("Clock %d supports:%s", alt.clockId, list.c_str());
        for (int r : wanted)
            if (supports(r))
                return r;
        return preferred;
    }
    // UAC1
    if (!alt.uac1Rates.empty()) {
        for (int r : wanted)
            if (std::find(alt.uac1Rates.begin(), alt.uac1Rates.end(), r) != alt.uac1Rates.end())
                return r;
        return alt.uac1Rates.front();
    }
    if (alt.uac1RateMax > 0) {
        for (int r : wanted)
            if (r >= alt.uac1RateMin && r <= alt.uac1RateMax)
                return r;
        return alt.uac1RateMax;
    }
    return preferred;
}

bool UsbAudioDriver::applyRateUac2(int clockId, int rate)
{
    const uint16_t index = uint16_t((clockId << 8) | dev_.controlInterface);
    uint8_t cur[4] = {};
    int n = io_->control(0xA1, 0x01, 0x0100, index, cur, 4);
    int current = n == 4 ? int(cur[0] | (cur[1] << 8) | (cur[2] << 16) | (uint32_t(cur[3]) << 24)) : -1;
    if (current != rate) {
        uint8_t data[4] = { uint8_t(rate), uint8_t(rate >> 8), uint8_t(rate >> 16), uint8_t(rate >> 24) };
        n = io_->control(0x21, 0x01, 0x0100, index, data, 4);
        if (n < 0)
            log("Clock %d: setting %d Hz failed (%s); it was at %d Hz", clockId, rate, errName(n), current);
        n = io_->control(0xA1, 0x01, 0x0100, index, cur, 4);
        current = n == 4 ? int(cur[0] | (cur[1] << 8) | (cur[2] << 16) | (uint32_t(cur[3]) << 24)) : -1;
    }
    if (current > 0) {
        log("Clock %d reports %d Hz", clockId, current);
        rate_ = current;
        return true;
    }
    log("Clock %d: could not read the rate back; assuming %d Hz", clockId, rate);
    rate_ = rate;
    return false;
}

void UsbAudioDriver::applyRateUac1(const uac::StreamAlt& alt, int rate)
{
    rate_ = rate;
    if (!alt.uac1RateControl)
        return; // fixed-rate endpoint
    uint8_t data[3] = { uint8_t(rate), uint8_t(rate >> 8), uint8_t(rate >> 16) };
    const int n = io_->control(0x22, 0x01, 0x0100, alt.data.address, data, 3);
    if (n < 0)
        log("Endpoint 0x%02x: setting %d Hz failed (%s)", alt.data.address, rate, errName(n));
    uint8_t cur[3] = {};
    if (io_->control(0xA2, 0x81, 0x0100, alt.data.address, cur, 3) == 3) {
        const int got = cur[0] | (cur[1] << 8) | (cur[2] << 16);
        log("Endpoint 0x%02x reports %d Hz", alt.data.address, got);
        // Some devices answer with garbage here, so the reply is only logged.
    }
}

UsbAudioDriver::Urb* UsbAudioDriver::makeUrb(Kind kind, int type, uint8_t endpoint, int packets, int bytes)
{
    auto urb = std::make_unique<Urb>();
    urb->kind = kind;
    urb->packets = packets;
    urb->buffer.assign(size_t(bytes), 0);
    const size_t size = sizeof(usbdevfs_urb) + size_t(packets) * sizeof(usbdevfs_iso_packet_desc);
    urb->u = static_cast<usbdevfs_urb*>(calloc(1, size));
    urb->u->type = uint8_t(type);
    urb->u->endpoint = endpoint;
    urb->u->buffer = urb->buffer.data();
    urb->u->buffer_length = bytes;
    urb->u->usercontext = urb.get();
    if (type == USBDEVFS_URB_TYPE_ISO) {
        urb->u->flags = USBDEVFS_URB_ISO_ASAP;
        urb->u->number_of_packets = packets;
        for (int i = 0; i < packets; ++i)
            urb->u->iso_frame_desc[i].length = unsigned(bytes / packets);
    }
    urbs_.push_back(std::move(urb));
    return urbs_.back().get();
}

bool UsbAudioDriver::setup(const UsbAudioOptions& options)
{
    opt_ = options;
    dev_ = uac::parse(descriptors_.data(), descriptors_.size());
    log("%s", dev_.describe().c_str());
    for (const auto& i : dev_.interfaces) {
        const std::string drv = io_->driverOf(i.number);
        log("Interface %d (class %d/%d): driver bound now: %s", i.number, i.cls, i.subclass,
            drv.empty() ? "none" : drv.c_str());
    }
    const int speed = io_->speed();
    log("Bus speed: %s", speed >= 5 ? "super" : speed == 3 ? "high (480 Mbit/s)" : speed == 2 ? "full (12 Mbit/s)"
            : "unknown");
    if (options.probeOnly) {
        log("Probe only: nothing claimed.");
        return false;
    }
    if (dev_.version == 0) {
        log("No USB audio class interface on this device.");
        return false;
    }
    if (dev_.version == 3) {
        log("UAC3 devices are not supported.");
        return false;
    }

    firstChannel_ = std::max(0, options.firstChannel);
    const uac::StreamAlt* out = uac::choosePlaybackAlt(dev_, firstChannel_);
    if (!out && firstChannel_ > 0) {
        log("No playback format has outputs %d-%d; using outputs 1-2.", firstChannel_ + 1, firstChannel_ + 2);
        firstChannel_ = 0;
        out = uac::choosePlaybackAlt(dev_, 0);
    }
    if (!out) {
        log("No usable PCM playback format (need 16/24/32-bit integer PCM with 2 or more channels).");
        return false;
    }
    out_ = *out;
    log("Playback: interface %d alt %d, %d ch %d-bit, endpoint 0x%02x (%s)", out_.interfaceNumber,
        out_.altSetting, out_.channels, out_.bitResolution, out_.data.address,
        uac::syncName(out_.data.syncType()));

    // The control interface is needed for class requests (UAC2 clock). A
    // failure here is survivable if the device already runs at our rate.
    bool haveControl = false;
    if (dev_.controlInterface >= 0)
        haveControl = claim(dev_.controlInterface, "audio control");
    if (!claim(out_.interfaceNumber, "playback streaming"))
        return false;

    int r = io_->setInterface(out_.interfaceNumber, 0);
    if (r != 0)
        log("Set interface %d alt 0: %s", out_.interfaceNumber, errName(r));

    // Speed fallback if the kernel didn't say: UAC2 implies high speed.
    const int busSpeed = speed ? speed : (dev_.version == 2 ? 3 : 2);

    if (dev_.version == 2 && haveControl)
        followClockSelectors(out_);
    const int want = chooseRate(out_, options.preferredRate);
    if (dev_.version == 2) {
        if (haveControl && out_.clockId >= 0) {
            applyRateUac2(out_.clockId, want);
        } else {
            rate_ = want;
            log("Cannot set the clock (no control interface or clock); assuming %d Hz", want);
        }
    }
    r = io_->setInterface(out_.interfaceNumber, out_.altSetting);
    if (r != 0) {
        log("FAILED to select playback alt %d: %s", out_.altSetting, errName(r));
        return false;
    }
    if (dev_.version == 1)
        applyRateUac1(out_, want);

    packetsPerSecond_ = packetRate(busSpeed, out_.data.bInterval);
    packetsPerUrb_ = int(std::lround(double(options.urbMicros) * packetsPerSecond_ / 1e6));
    packetsPerUrb_ = std::clamp(packetsPerUrb_, 1, 64);
    nominalFramesPerPacket_ = double(rate_) / packetsPerSecond_;
    maxFramesPerPacket_ = out_.data.maxPacketBytes / out_.frameBytes();
    if (std::ceil(nominalFramesPerPacket_) > maxFramesPerPacket_) {
        log("Endpoint packets are too small for %d Hz (%d frames max, %.1f needed).", rate_,
            maxFramesPerPacket_, nominalFramesPerPacket_);
        return false;
    }
    rateQ16_ = uint32_t(std::lround(nominalFramesPerPacket_ * 65536.0));
    rateQ16Shown_ = rateQ16_;
    acc_ = 0;
    feedbackShift_ = INT_MIN;
    const int urbCount = std::clamp(options.urbCount, 2, 16);
    log("%d Hz, %d packets/s, %d packets per URB, %d URBs queued (%.1f ms)", rate_, packetsPerSecond_,
        packetsPerUrb_, urbCount, 1000.0 * urbCount * packetsPerUrb_ / packetsPerSecond_);

    // --- Clocking ---
    clocking_ = Clocking::Nominal;
    if (out_.hasFeedback) {
        clocking_ = Clocking::ExplicitFeedback;
        log("Clocking: explicit feedback endpoint 0x%02x", out_.feedback.address);
    } else if (out_.data.syncType() == uac::SyncType::Async) {
        const uac::StreamAlt* in = uac::chooseCaptureAlt(dev_, out_);
        bool ok = in != nullptr;
        if (ok) {
            in_ = *in;
            ok = packetRate(busSpeed, in_.data.bInterval) == packetsPerSecond_;
            if (!ok)
                log("Capture endpoint has a different packet interval; cannot use it as feedback.");
        }
        if (ok)
            ok = claim(in_.interfaceNumber, "capture streaming (implicit feedback)");
        if (ok) {
            io_->setInterface(in_.interfaceNumber, 0);
            r = io_->setInterface(in_.interfaceNumber, in_.altSetting);
            if (r != 0) {
                log("Could not select capture alt %d: %s", in_.altSetting, errName(r));
                ok = false;
            } else if (dev_.version == 1 && in_.uac1RateControl) {
                uint8_t data[3] = { uint8_t(rate_), uint8_t(rate_ >> 8), uint8_t(rate_ >> 16) };
                io_->control(0x22, 0x01, 0x0100, in_.data.address, data, 3);
            }
        }
        if (ok) {
            clocking_ = Clocking::ImplicitFeedback;
            log("Clocking: implicit feedback from capture endpoint 0x%02x (interface %d alt %d, %d ch)",
                in_.data.address, in_.interfaceNumber, in_.altSetting, in_.channels);
        } else {
            log("WARNING: asynchronous endpoint with no feedback source. Running at the nominal rate; "
                "expect an occasional click as the clocks drift.");
        }
    } else {
        log("Clocking: %s endpoint, fixed nominal packet sizes", uac::syncName(out_.data.syncType()));
    }

    // --- MIDI ---
    midiInterface_ = -1;
    if (options.directMidi) {
        if (dev_.midi.empty()) {
            log("Direct MIDI requested but the device has no MIDI input endpoint.");
        } else if (claim(dev_.midi[0].interfaceNumber, "MIDI")) {
            midiInterface_ = dev_.midi[0].interfaceNumber;
        }
    }

    // --- URBs ---
    stereo_.assign(size_t(packetsPerUrb_) * maxFramesPerPacket_ * 2, 0.0f);
    std::vector<Urb*> outs;
    for (int i = 0; i < urbCount; ++i)
        outs.push_back(makeUrb(Kind::Out, USBDEVFS_URB_TYPE_ISO, out_.data.address, packetsPerUrb_,
                               packetsPerUrb_ * maxFramesPerPacket_ * out_.frameBytes()));

    if (clocking_ == Clocking::ExplicitFeedback) {
        const int bytes = std::clamp(out_.feedback.maxPacketBytes, 3, 8);
        for (int i = 0; i < 2; ++i)
            if (!submit(makeUrb(Kind::Feedback, USBDEVFS_URB_TYPE_ISO, out_.feedback.address, 1, bytes)))
                log("Could not start the feedback endpoint: %s", strerror(lastSubmitErrno_.load()));
    }
    if (clocking_ == Clocking::ImplicitFeedback) {
        captureAcc_ = 0;
        for (int i = 0; i < std::max(urbCount, 3); ++i) {
            if (!submit(makeUrb(Kind::Capture, USBDEVFS_URB_TYPE_ISO, in_.data.address, packetsPerUrb_,
                                packetsPerUrb_ * in_.data.maxPacketBytes))) {
                log("FAILED to start the capture stream: %s", strerror(lastSubmitErrno_.load()));
                return false;
            }
        }
    }
    if (midiInterface_ >= 0) {
        const uac::Endpoint& ep = dev_.midi[0].in;
        const int type = ep.transferType() == 3 ? USBDEVFS_URB_TYPE_INTERRUPT : USBDEVFS_URB_TYPE_BULK;
        const int bytes = std::max(ep.maxPacketBytes, 64);
        int started = 0;
        for (int i = 0; i < 2; ++i) {
            if (submit(makeUrb(Kind::Midi, type, ep.address, 0, bytes)))
                ++started;
            else
                log("Could not start MIDI input: %s", strerror(lastSubmitErrno_.load()));
        }
        midiReading_ = started > 0;
        if (started > 0)
            log("Direct MIDI: reading %s endpoint 0x%02x on interface %d",
                type == USBDEVFS_URB_TYPE_BULK ? "bulk" : "interrupt", ep.address, midiInterface_);
    }

    // Prime the playback queue. With implicit feedback one URB is held back
    // and from then on each completed capture URB releases one playback URB,
    // so the queue stays urbCount - 1 deep.
    outInFlight_ = 0;
    const int prime = clocking_ == Clocking::ImplicitFeedback ? urbCount - 1 : urbCount;
    for (int i = 0; i < urbCount; ++i) {
        if (i < prime)
            submitOut(outs[size_t(i)], false);
        else
            pendingOut_.push_back(outs[size_t(i)]);
    }
    if (outInFlight_ == 0) {
        log("FAILED to submit playback URBs: %s", strerror(lastSubmitErrno_.load()));
        return false;
    }
    return true;
}

bool UsbAudioDriver::start(const UsbAudioOptions& options, Callbacks callbacks, bool spawnThread)
{
    stop();
    {
        std::lock_guard<std::mutex> lock(logMutex_);
        log_.clear();
    }
    cb_ = std::move(callbacks);
    stop_ = false;
    gone_ = false;
    if (!setup(options)) {
        teardown();
        return false;
    }
    streaming_ = true;
    threaded_ = spawnThread;
    lastOutNs_ = 0;
    if (spawnThread)
        thread_ = std::thread([this] { threadMain(); });
    log("Streaming started.");
    return true;
}

void UsbAudioDriver::stop()
{
    stop_ = true;
    if (thread_.joinable())
        thread_.join();
    const bool was = streaming_.exchange(false);
    teardown();
    if (was)
        log("Stopped.");
}

void UsbAudioDriver::teardown()
{
    // Cancel what is still queued and collect it, so the kernel holds no
    // pointers into buffers we are about to free.
    int flying = 0;
    for (auto& urb : urbs_) {
        if (urb->inFlight) {
            io_->discard(urb->u);
            ++flying;
        }
    }
    for (int tries = 0; flying > 0 && tries < 50; ++tries) {
        usbdevfs_urb* u = nullptr;
        const int r = io_->reap(&u, 20);
        if (r == 0 && u) {
            static_cast<Urb*>(u->usercontext)->inFlight = false;
            --flying;
        } else if (r != -EAGAIN) {
            break; // device gone: the kernel has already dropped them
        }
    }
    if (!gone_) {
        if (out_.interfaceNumber >= 0
            && std::find(claimed_.begin(), claimed_.end(), out_.interfaceNumber) != claimed_.end())
            io_->setInterface(out_.interfaceNumber, 0);
        if (clocking_ == Clocking::ImplicitFeedback && in_.interfaceNumber >= 0)
            io_->setInterface(in_.interfaceNumber, 0);
    }
    // Streaming interfaces first, control interface last, so a kernel driver
    // re-probing the control interface finds the others free.
    std::sort(claimed_.begin(), claimed_.end(), [&](int a, int b) {
        return (a == dev_.controlInterface) < (b == dev_.controlInterface);
    });
    for (int ifno : claimed_) {
        const bool re = std::find(reattach_.begin(), reattach_.end(), ifno) != reattach_.end();
        io_->release(ifno, re && !gone_);
    }
    claimed_.clear();
    reattach_.clear();
    midiReading_ = false;
    midiInterface_ = -1;
    for (auto& urb : urbs_)
        free(urb->u);
    urbs_.clear();
    pendingOut_.clear();
    captureSizes_.clear();
    out_ = uac::StreamAlt {};
    in_ = uac::StreamAlt {};
    clocking_ = Clocking::Nominal;
}

// ---------------------------------------------------------------------------
// Stream loop
// ---------------------------------------------------------------------------

void UsbAudioDriver::threadMain()
{
    // Apps cannot normally get a real-time scheduling class for their own
    // threads (AAudio's callback threads get it from the system). Try, then
    // fall back to the highest ordinary priority.
    const pid_t tid = pid_t(syscall(SYS_gettid));
    sched_param sp {};
    sp.sched_priority = 2;
    if (sched_setscheduler(tid, SCHED_FIFO | SCHED_RESET_ON_FORK, &sp) == 0) {
        schedInfo_ = "SCHED_FIFO (real-time)";
    } else if (setpriority(PRIO_PROCESS, id_t(tid), -19) == 0) {
        schedInfo_ = "normal scheduling, nice -19 (real-time class refused)";
    } else {
        schedInfo_ = "default priority (could not raise it)";
    }
    log("Audio thread: %s", schedInfo_.load());

    while (!stop_.load(std::memory_order_relaxed)) {
        if (!pump(100))
            break;
    }
}

bool UsbAudioDriver::pump(int timeoutMs)
{
    usbdevfs_urb* u = nullptr;
    const int r = io_->reap(&u, timeoutMs);
    if (r == -EAGAIN)
        return true;
    if (r != 0 || !u) {
        log("Device gone (%s).", errName(r));
        gone_ = true;
        return false;
    }
    Urb* urb = static_cast<Urb*>(u->usercontext);
    urb->inFlight = false;
    if (u->status == -ENODEV || u->status == -ESHUTDOWN) {
        log("Device gone (URB status %d).", u->status);
        gone_ = true;
        return false;
    }
    handle(urb);
    return true;
}

bool UsbAudioDriver::submit(Urb* urb)
{
    urb->u->status = 0;
    urb->u->actual_length = 0;
    urb->u->error_count = 0;
    const int r = io_->submit(urb->u);
    if (r != 0) {
        submitErrors_++;
        lastSubmitErrno_ = -r;
        if (r == -ENODEV)
            gone_ = true;
        return false;
    }
    urb->inFlight = true;
    return true;
}

int UsbAudioDriver::nominalFrames()
{
    acc_ += rateQ16_;
    const int n = int(acc_ >> 16);
    acc_ &= 0xFFFF;
    return n;
}

void UsbAudioDriver::submitOut(Urb* urb, bool mirrorCapture)
{
    usbdevfs_urb* u = urb->u;
    int total = 0;
    for (int i = 0; i < urb->packets; ++i) {
        int n;
        if (mirrorCapture && !captureSizes_.empty()) {
            n = captureSizes_.front();
            captureSizes_.pop_front();
        } else {
            n = nominalFrames();
        }
        n = std::clamp(n, 0, maxFramesPerPacket_);
        u->iso_frame_desc[i].length = unsigned(n * out_.frameBytes());
        u->iso_frame_desc[i].actual_length = 0;
        u->iso_frame_desc[i].status = 0;
        total += n;
    }
    const int64_t t0 = nowNs();
    if (cb_.render)
        cb_.render(stereo_.data(), total);
    else
        std::fill(stereo_.begin(), stereo_.begin() + size_t(total) * 2, 0.0f);
    atomicMax(renderMaxUs_, int((nowNs() - t0) / 1000));
    convertSamples(stereo_.data(), total, urb->buffer.data(), out_.channels, out_.subslotBytes, firstChannel_);
    u->buffer_length = total * out_.frameBytes();
    u->number_of_packets = urb->packets;
    if (submit(urb)) {
        ++outInFlight_;
        outPackets_ += urb->packets;
        outFrames_ += total;
        outUrbs_++;
    }
}

void UsbAudioDriver::handle(Urb* urb)
{
    switch (urb->kind) {
    case Kind::Out: handleOut(urb); break;
    case Kind::Feedback: handleFeedback(urb); break;
    case Kind::Capture: handleCapture(urb); break;
    case Kind::Midi: handleMidi(urb); break;
    }
}

void UsbAudioDriver::handleOut(Urb* urb)
{
    --outInFlight_;
    for (int i = 0; i < urb->packets; ++i)
        if (urb->u->iso_frame_desc[i].status != 0)
            packetErrors_++;

    const int64_t now = nowNs();
    if (lastOutNs_ != 0)
        atomicMax(wakeGapMaxUs_, int((now - lastOutNs_) / 1000));
    lastOutNs_ = now;

    if (outInFlight_ == 0) {
        // The queue ran dry: we were too slow and the device has had a gap.
        underruns_++;
        if (clocking_ == Clocking::ImplicitFeedback) {
            // Rebuild the queue depth; capture-clocked URBs alone would
            // leave it at zero from now on.
            pendingOut_.push_back(urb);
            captureSizes_.clear();
            while (pendingOut_.size() > 1) {
                Urb* next = pendingOut_.front();
                pendingOut_.pop_front();
                submitOut(next, false);
            }
            return;
        }
    }
    if (clocking_ == Clocking::ImplicitFeedback) {
        pendingOut_.push_back(urb);
        while (!pendingOut_.empty() && int(captureSizes_.size()) >= packetsPerUrb_) {
            Urb* next = pendingOut_.front();
            pendingOut_.pop_front();
            submitOut(next, true);
        }
    } else {
        submitOut(urb, false);
    }
}

void UsbAudioDriver::handleFeedback(Urb* urb)
{
    const usbdevfs_iso_packet_desc& p = urb->u->iso_frame_desc[0];
    if (p.status == 0 && p.actual_length >= 3) {
        const uint32_t v = decodeFeedback(urb->buffer.data(), int(p.actual_length), nominalFramesPerPacket_,
                                          feedbackShift_);
        if (v != 0) {
            rateQ16_ = v;
            rateQ16Shown_.store(v, std::memory_order_relaxed);
            feedbackPackets_++;
        } else {
            feedbackRejected_++;
        }
    }
    urb->u->iso_frame_desc[0].length = unsigned(urb->buffer.size());
    urb->u->buffer_length = int(urb->buffer.size());
    urb->u->number_of_packets = 1;
    submit(urb);
}

void UsbAudioDriver::handleCapture(Urb* urb)
{
    usbdevfs_urb* u = urb->u;
    const int frameBytes = std::max(1, in_.frameBytes());
    int total = 0;
    for (int i = 0; i < urb->packets; ++i) {
        int n;
        if (u->iso_frame_desc[i].status == 0) {
            n = int(u->iso_frame_desc[i].actual_length) / frameBytes;
        } else {
            // Lost packet: assume a nominal one so the queue depth holds.
            captureAcc_ += uint32_t(std::lround(nominalFramesPerPacket_ * 65536.0));
            n = int(captureAcc_ >> 16);
            captureAcc_ &= 0xFFFF;
            packetErrors_++;
        }
        captureSizes_.push_back(n);
        total += n;
        u->iso_frame_desc[i].length = unsigned(in_.data.maxPacketBytes);
    }
    capturePackets_ += urb->packets;
    captureFrames_ += total;
    if (rate_ > 0 && urb->packets > 0)
        rateQ16Shown_.store(uint32_t((int64_t(total) << 16) / urb->packets), std::memory_order_relaxed);
    u->buffer_length = int(urb->buffer.size());
    u->number_of_packets = urb->packets;
    submit(urb);

    // Never let stale sizes pile up beyond what the playback URBs can use.
    const size_t cap = size_t(packetsPerUrb_) * (urbs_.size() + 2);
    while (captureSizes_.size() > cap)
        captureSizes_.pop_front();

    while (!pendingOut_.empty() && int(captureSizes_.size()) >= packetsPerUrb_) {
        Urb* next = pendingOut_.front();
        pendingOut_.pop_front();
        submitOut(next, true);
    }
}

void UsbAudioDriver::handleMidi(Urb* urb)
{
    usbdevfs_urb* u = urb->u;
    midiLastStatus_.store(u->status, std::memory_order_relaxed);
    if (u->status == 0)
        midiBytes_ += u->actual_length;
    if (u->status == 0 && cb_.midi) {
        // USB-MIDI event packets: 4 bytes each, code index in the low nibble
        // of byte 0. 0x8-0xE are channel voice messages, complete in one packet.
        for (int i = 0; i + 4 <= u->actual_length; i += 4) {
            const uint8_t* p = urb->buffer.data() + i;
            const int cin = p[0] & 0x0F;
            if (cin >= 0x8 && cin <= 0xE && (p[1] & 0x80)) {
                cb_.midi(p[1], p[2], (cin == 0xC || cin == 0xD) ? 0 : p[3]);
                midiMessages_++;
            }
        }
    }
    // A failing endpoint completes instantly; don't spin on it.
    midiErrorsInARow_ = u->status == 0 ? 0 : midiErrorsInARow_ + 1;
    if (midiErrorsInARow_ == 1)
        log("Direct MIDI: read error, URB status %d (%s).", u->status, strerror(-u->status));
    if (midiErrorsInARow_ == 20) {
        log("Direct MIDI stopped after repeated errors. Another process may have taken the MIDI interface.");
        midiReading_ = false;
    }
    u->buffer_length = int(urb->buffer.size());
    if (!stop_.load(std::memory_order_relaxed) && midiErrorsInARow_ < 20) {
        if (!submit(urb) && midiErrorsInARow_ == 0) {
            log("Direct MIDI: could not queue the next read (%s).", strerror(lastSubmitErrno_.load()));
            midiErrorsInARow_ = 1;
        }
    }
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

uint32_t UsbAudioDriver::decodeFeedback(const uint8_t* d, int length, double nominalFramesPerPacket, int& shift)
{
    uint32_t raw = 0;
    if (length == 3)
        raw = d[0] | (d[1] << 8) | (uint32_t(d[2]) << 16);
    else if (length >= 4)
        raw = d[0] | (d[1] << 8) | (uint32_t(d[2]) << 16) | (uint32_t(d[3]) << 24);
    if (raw == 0)
        return 0;
    const double nominal = nominalFramesPerPacket * 65536.0;
    if (shift == INT_MIN) {
        for (int k = -8; k <= 8; ++k) {
            const double v = std::ldexp(double(raw), k);
            if (v >= nominal * 0.75 && v < nominal * 1.5) {
                shift = k;
                break;
            }
        }
        if (shift == INT_MIN)
            return 0;
    }
    const double v = std::ldexp(double(raw), shift);
    if (v < nominal * 0.875 || v > nominal * 1.125) {
        shift = INT_MIN; // re-detect on the next packet
        return 0;
    }
    return uint32_t(std::lround(v));
}

void UsbAudioDriver::convertSamples(const float* stereo, int frames, uint8_t* dst, int channels,
                                    int subslotBytes, int firstChannel)
{
    const int frameBytes = channels * subslotBytes;
    memset(dst, 0, size_t(frames) * frameBytes);
    for (int ch = 0; ch < 2; ++ch) {
        if (firstChannel + ch >= channels)
            break;
        uint8_t* p = dst + (firstChannel + ch) * subslotBytes;
        const float* src = stereo + ch;
        for (int i = 0; i < frames; ++i, p += frameBytes, src += 2) {
            const float x = std::clamp(*src, -1.0f, 1.0f);
            if (subslotBytes == 2) {
                const int32_t v = int32_t(std::lrintf(x * 32767.0f));
                p[0] = uint8_t(v);
                p[1] = uint8_t(v >> 8);
            } else if (subslotBytes == 3) {
                const int32_t v = int32_t(std::lrintf(x * 8388607.0f));
                p[0] = uint8_t(v);
                p[1] = uint8_t(v >> 8);
                p[2] = uint8_t(v >> 16);
            } else {
                // 4-byte slots carry the sample left-justified, whatever the
                // bit resolution.
                const int32_t v = int32_t(std::lrint(double(x) * 2147483647.0));
                p[0] = uint8_t(v);
                p[1] = uint8_t(v >> 8);
                p[2] = uint8_t(v >> 16);
                p[3] = uint8_t(v >> 24);
            }
        }
    }
}

UsbAudioDriver::Counters UsbAudioDriver::counters() const
{
    Counters c;
    c.outPackets = outPackets_;
    c.outFrames = outFrames_;
    c.outUrbs = outUrbs_;
    c.underruns = underruns_;
    c.packetErrors = packetErrors_;
    c.submitErrors = submitErrors_;
    c.feedbackPackets = feedbackPackets_;
    c.feedbackRejected = feedbackRejected_;
    c.capturePackets = capturePackets_;
    c.captureFrames = captureFrames_;
    c.midiMessages = midiMessages_;
    return c;
}

std::string UsbAudioDriver::statsText() const
{
    if (!streaming_)
        return "";
    char line[320];
    std::string s;
    const double urbMs = 1000.0 * packetsPerUrb_ / std::max(1, packetsPerSecond_);
    const int urbCount = int(std::count_if(urbs_.begin(), urbs_.end(),
                                           [](const std::unique_ptr<Urb>& u) { return u->kind == Kind::Out; }));
    snprintf(line, sizeof(line), "Audio: direct USB (%s), %d Hz, %d ch %d-bit, outputs %d-%d\n",
             dev_.version == 2 ? "UAC2" : "UAC1", rate_, out_.channels, out_.bitResolution,
             firstChannel_ + 1, firstChannel_ + 2);
    s += line;
    snprintf(line, sizeof(line), "URB %.2f ms x %d queued = %.1f ms output buffer (plus the device's own)\n",
             urbMs, urbCount, urbMs * urbCount);
    s += line;
    const char* clk = clocking_ == Clocking::ExplicitFeedback ? "explicit feedback"
        : clocking_ == Clocking::ImplicitFeedback ? "implicit feedback" : "nominal";
    snprintf(line, sizeof(line), "Clocking: %s, device rate %.1f Hz\n", clk,
             rateQ16Shown_.load() / 65536.0 * packetsPerSecond_);
    s += line;
    snprintf(line, sizeof(line), "Underruns %lld, packet errors %lld, submit errors %lld%s\n",
             static_cast<long long>(underruns_.load()), static_cast<long long>(packetErrors_.load()),
             static_cast<long long>(submitErrors_.load()), gone_ ? ", DEVICE GONE" : "");
    s += line;
    snprintf(line, sizeof(line), "Thread: %s\nMax gap between wake-ups %.2f ms, max render %.2f ms\n",
             schedInfo_.load(), wakeGapMaxUs_.load() / 1000.0, renderMaxUs_.load() / 1000.0);
    s += line;
    if (clocking_ == Clocking::ExplicitFeedback) {
        snprintf(line, sizeof(line), "Feedback packets %lld (rejected %lld)\n",
                 static_cast<long long>(feedbackPackets_.load()),
                 static_cast<long long>(feedbackRejected_.load()));
        s += line;
    }
    if (midiInterface_ >= 0) {
        snprintf(line, sizeof(line), "Direct USB MIDI: %s, %lld bytes in, %lld messages, last read status %d\n",
                 midiReading_.load() ? "reading" : "STOPPED", static_cast<long long>(midiBytes_.load()),
                 static_cast<long long>(midiMessages_.load()), midiLastStatus_.load());
        s += line;
    } else {
        s += "Direct USB MIDI: off (MIDI comes through Android)\n";
    }
    return s;
}
