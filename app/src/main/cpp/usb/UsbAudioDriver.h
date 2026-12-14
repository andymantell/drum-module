#pragma once

// Userspace USB Audio Class playback driver. Talks to the device through
// usbfs (UsbIo), bypassing Android's audio stack entirely: it claims the
// AudioControl and AudioStreaming interfaces, sets the sample rate, and
// streams isochronous packets from its own thread.
//
// Generic over UAC1 and UAC2 devices with PCM (Format Type I) playback:
//  - asynchronous endpoints with an explicit feedback endpoint,
//  - asynchronous endpoints with implicit feedback (clocked by the capture
//    stream, which is then run and discarded),
//  - adaptive / synchronous endpoints (fixed nominal packet sizes).

#include <atomic>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "UacDescriptors.h"
#include "UsbIo.h"

struct UsbAudioOptions {
    int preferredRate = 48000;
    int urbMicros = 1000;    // audio per URB (one wake-up of the audio thread)
    int urbCount = 4;        // URBs kept queued; latency ~ urbCount * urbMicros
    int minChannels = 2;     // output channels the app wants (picks a format with at least this many)
    bool directMidi = false; // also claim the MIDI interface and read it here
    bool probeOnly = false;  // parse and report, claim nothing
};

class UsbAudioDriver {
public:
    struct Callbacks {
        // Fill `frames` interleaved float frames, `channels` wide (all of the
        // playback format's channels). Audio thread.
        std::function<void(float* buf, int frames, int channels)> render;
        // A channel voice message from the MIDI interface. Audio thread,
        // always called before the render that follows it.
        std::function<void(uint8_t status, uint8_t data1, uint8_t data2)> midi;
    };

    UsbAudioDriver(std::unique_ptr<UsbIo> io, std::vector<uint8_t> descriptors);
    ~UsbAudioDriver();

    // Returns false on failure; report() says why. With spawnThread false the
    // caller drives the stream by calling pump() (used by the tests).
    bool start(const UsbAudioOptions& options, Callbacks callbacks, bool spawnThread = true);
    void stop();
    // One step of the stream loop: waits for a URB and handles it.
    // Returns false once the device has gone.
    bool pump(int timeoutMs);

    bool streaming() const { return streaming_.load(); }
    bool deviceGone() const { return gone_.load(); }
    // True while the driver itself is reading the device's MIDI input.
    bool midiActive() const { return midiReading_.load(); }
    int sampleRate() const { return rate_; }
    // Channels of the playback format in use (0 before start()).
    int outputChannels() const { return out_.channels; }
    std::string report() const;
    std::string statsText() const;
    void resetStats()
    {
        wakeGapMaxUs_ = 0;
        renderMaxUs_ = 0;
    }

    // --- exposed for unit tests ---
    // Decodes a feedback packet into frames-per-packet (Q16.16). The wire
    // format differs by speed and device, so the scale is auto-detected from
    // the nominal value; shift keeps the detected scale. Returns 0 if the
    // value is implausible.
    static uint32_t decodeFeedback(const uint8_t* data, int length, double nominalFramesPerPacket,
                                   int& shift);
    static void convertSamples(const float* src, int frames, uint8_t* dst, int channels, int subslotBytes);
    struct Counters {
        int64_t outPackets = 0, outFrames = 0, outUrbs = 0;
        int64_t underruns = 0, packetErrors = 0, submitErrors = 0;
        int64_t feedbackPackets = 0, feedbackRejected = 0;
        int64_t capturePackets = 0, captureFrames = 0;
        int64_t midiMessages = 0;
    };
    Counters counters() const;

private:
    enum class Kind { Out, Feedback, Capture, Midi };
    enum class Clocking { Nominal, ExplicitFeedback, ImplicitFeedback };
    struct Urb {
        Kind kind = Kind::Out;
        usbdevfs_urb* u = nullptr;
        std::vector<uint8_t> buffer;
        int packets = 0;
        bool inFlight = false;
    };

    void log(const char* fmt, ...) __attribute__((format(printf, 2, 3)));
    bool setup(const UsbAudioOptions& options);
    bool claim(int ifno, const char* what);
    void followClockSelectors(uac::StreamAlt& alt);
    int chooseRate(const uac::StreamAlt& alt, int preferred);
    bool applyRateUac2(int clockId, int rate);
    void applyRateUac1(const uac::StreamAlt& alt, int rate);
    Urb* makeUrb(Kind kind, int type, uint8_t endpoint, int packets, int bytes);
    bool submit(Urb* urb);
    void submitOut(Urb* urb, bool mirrorCapture);
    void handle(Urb* urb);
    void handleOut(Urb* urb);
    void handleFeedback(Urb* urb);
    void handleCapture(Urb* urb);
    void handleMidi(Urb* urb);
    int nominalFrames();
    void threadMain();
    void teardown();

    std::unique_ptr<UsbIo> io_;
    std::vector<uint8_t> descriptors_;
    uac::Device dev_;
    UsbAudioOptions opt_;
    Callbacks cb_;

    mutable std::mutex logMutex_;
    std::string log_;

    // Stream parameters, fixed once start() has returned.
    uac::StreamAlt out_;
    uac::StreamAlt in_;
    Clocking clocking_ = Clocking::Nominal;
    int rate_ = 0;
    int packetsPerSecond_ = 0;
    int packetsPerUrb_ = 0;
    int maxFramesPerPacket_ = 0;
    double nominalFramesPerPacket_ = 0;
    std::vector<int> claimed_;        // interfaces we hold
    std::vector<int> reattach_;       // of those, the ones a kernel driver had
    int midiInterface_ = -1;

    // Audio thread state.
    std::vector<std::unique_ptr<Urb>> urbs_;
    std::deque<Urb*> pendingOut_;     // implicit feedback: waiting for capture data
    std::deque<int> captureSizes_;    // implicit feedback: frames per capture packet
    std::vector<float> render_;       // interleaved, out_.channels wide
    uint32_t rateQ16_ = 0;            // frames per packet, Q16.16
    uint32_t acc_ = 0;
    uint32_t captureAcc_ = 0;
    int feedbackShift_ = 0;
    int outInFlight_ = 0;
    int64_t lastOutNs_ = 0;

    std::thread thread_;
    std::atomic<bool> stop_ { false };
    std::atomic<bool> streaming_ { false };
    std::atomic<bool> gone_ { false };
    bool threaded_ = false;
    std::atomic<const char*> schedInfo_ { "not started" };
    int midiErrorsInARow_ = 0;

    // Stats (audio thread writes, UI reads).
    std::atomic<int64_t> outPackets_ { 0 }, outFrames_ { 0 }, outUrbs_ { 0 };
    std::atomic<int64_t> underruns_ { 0 }, packetErrors_ { 0 }, submitErrors_ { 0 };
    std::atomic<int64_t> feedbackPackets_ { 0 }, feedbackRejected_ { 0 };
    std::atomic<int64_t> capturePackets_ { 0 }, captureFrames_ { 0 }, midiMessages_ { 0 };
    std::atomic<uint32_t> rateQ16Shown_ { 0 };
    std::atomic<int> lastSubmitErrno_ { 0 };
    std::atomic<bool> midiReading_ { false };
    std::atomic<int64_t> midiBytes_ { 0 };
    std::atomic<int> midiLastStatus_ { 0 };
    std::atomic<int> wakeGapMaxUs_ { 0 };
    std::atomic<int> renderMaxUs_ { 0 };
};
