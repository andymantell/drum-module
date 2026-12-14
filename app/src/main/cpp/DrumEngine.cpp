#include "DrumEngine.h"
#include "KitVelocityLayers.h"
#include "SfzGroupRouting.h"

#include <android/log.h>
#include <oboe/OboeExtensions.h>

#include <algorithm>
#include <cstdio>
#include <ctime>
#include <thread>

#define LOG_TAG "DrumEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

int64_t monotonicNs()
{
    timespec ts {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return int64_t(ts.tv_sec) * 1000000000LL + ts.tv_nsec;
}

void atomicMax(std::atomic<int64_t>& a, int64_t v)
{
    int64_t cur = a.load(std::memory_order_relaxed);
    while (v > cur && !a.compare_exchange_weak(cur, v, std::memory_order_relaxed)) { }
}

void atomicMax(std::atomic<int>& a, int v)
{
    int cur = a.load(std::memory_order_relaxed);
    while (v > cur && !a.compare_exchange_weak(cur, v, std::memory_order_relaxed)) { }
}

} // namespace

DrumEngine::DrumEngine()
    : left_(kMaxBlock)
    , right_(kMaxBlock)
{
    for (auto& b : groupBufs_)
        b.assign(kMaxBlock, 0.0f);
    synth_.setSamplesPerBlock(kMaxBlock);
    synth_.setSampleRate(48000.0f);
    synth_.setNumVoices(64);
    resetNoteMap();
    resetCcMap();
    for (auto& row : velMap_)
        for (size_t v = 0; v < row.size(); ++v)
            row[v].store(uint8_t(v), std::memory_order_relaxed);
    for (auto& v : ccIn_)
        v.store(-1, std::memory_order_relaxed);
}

DrumEngine::~DrumEngine()
{
    closeMidi();
    stopUsbAudio();
    stopAudio();
}

// ---------------------------------------------------------------------------
// Audio stream
// ---------------------------------------------------------------------------

bool DrumEngine::startAudio(int deviceId, int bufferBursts)
{
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (stream_) {
        stream_->stop();
        stream_->close();
        stream_.reset();
    }
    requestedDeviceId_ = deviceId;
    bufferBursts_ = std::max(1, bufferBursts);
    wantAudio_ = true;
    return openStreamLocked();
}

bool DrumEngine::openStreamLocked()
{
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setUsage(oboe::Usage::Game)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    if (requestedDeviceId_ > 0)
        builder.setDeviceId(requestedDeviceId_);

    oboe::Result r = builder.openStream(stream_);
    if (r != oboe::Result::OK) {
        LOGE("openStream failed: %s", oboe::convertToText(r));
        stream_.reset();
        return false;
    }

    {
        // Tell sfizz the real sample rate before any audio is rendered.
        std::lock_guard<std::mutex> synthLock(synthMutex_);
        synth_.setSampleRate(float(stream_->getSampleRate()));
    }

    const int burst = stream_->getFramesPerBurst();
    stream_->setBufferSizeInFrames(burst * bufferBursts_.load());

    r = stream_->requestStart();
    if (r != oboe::Result::OK) {
        LOGE("requestStart failed: %s", oboe::convertToText(r));
        stream_->close();
        stream_.reset();
        return false;
    }
    LOGI("Stream open: device %d, %d Hz, burst %d, buffer %d, sharing %s",
         stream_->getDeviceId(), stream_->getSampleRate(), burst,
         stream_->getBufferSizeInFrames(),
         oboe::convertToText(stream_->getSharingMode()));
    return true;
}

int DrumEngine::currentDeviceId()
{
    std::lock_guard<std::mutex> lock(streamMutex_);
    return stream_ ? stream_->getDeviceId() : -1;
}

void DrumEngine::stopAudio()
{
    std::lock_guard<std::mutex> lock(streamMutex_);
    wantAudio_ = false;
    if (stream_) {
        stream_->stop();
        stream_->close();
        stream_.reset();
    }
}

void DrumEngine::setBufferBursts(int bursts)
{
    bufferBursts_ = std::max(1, bursts);
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (stream_)
        stream_->setBufferSizeInFrames(stream_->getFramesPerBurst() * bufferBursts_.load());
}

void DrumEngine::onErrorAfterClose(oboe::AudioStream*, oboe::Result error)
{
    // Typically ErrorDisconnected: the USB interface was unplugged or the
    // route changed. Oboe calls this on its own thread, so reopening here is
    // allowed; we reopen on the default device.
    LOGE("Stream closed: %s", oboe::convertToText(error));
    std::lock_guard<std::mutex> lock(streamMutex_);
    stream_.reset();
    if (wantAudio_) {
        streamRestarts_++;
        if (!openStreamLocked() && requestedDeviceId_ != 0) {
            // The chosen device has gone (e.g. unplugged): fall back to default.
            requestedDeviceId_ = 0;
            openStreamLocked();
        }
    }
}

// ---------------------------------------------------------------------------
// Real-time callback
// ---------------------------------------------------------------------------

oboe::DataCallbackResult DrumEngine::onAudioReady(oboe::AudioStream* stream, void* audioData,
                                                  int32_t numFrames)
{
    renderAudio(static_cast<float*>(audioData), numFrames, stream->getChannelCount(),
                stream->getSampleRate());
    return oboe::DataCallbackResult::Continue;
}

void DrumEngine::renderAudio(float* out, int numFrames, int channels, int sampleRate)
{
    const int64_t startNs = monotonicNs();

    std::unique_lock<std::mutex> synthLock(synthMutex_, std::try_to_lock);
    const bool synthReady = synthLock.owns_lock();

    // 1. MIDI from the USB device. Events are applied at the start of this
    //    buffer (delay 0), so worst-case jitter is one buffer.
    if (synthReady) {
        pollMidi(startNs);
        for (int i = 0; i < directMidiCount_; ++i)
            handleMidi(directMidi_[size_t(i)]);
        testHits_.drain([&](const TestHitQueue::Item& it) {
            // Test hits play the kit note directly (no pad mapping) and don't
            // count as a pad hit, so they don't disturb "map last hit".
            synth_.noteOn(0, it.note, it.velocity);
        });
    } else {
        // Kit is loading: drain MIDI so stale hits don't fire afterwards.
        pollMidi(-1);
        droppedWhileLoading_ += directMidiCount_;
        testHits_.drain([](const TestHitQueue::Item&) {});
    }
    directMidiCount_ = 0;

    // 2. Render. sfizz renders one stereo output per drum group (see
    //    SfzGroupRouting.h); DrumFx sends each group to the reverb at its
    //    own level and compresses the sum. Everything mixed in after this
    //    (metronome, latency click, play-along) never goes through the FX.
    if (!synthReady) {
        std::fill(out, out + size_t(numFrames) * channels, 0.0f);
    } else {
        int done = 0;
        while (done < numFrames) {
            const int n = std::min(kMaxBlock, numFrames - done);
            float* bufs[2 * DrumFx::kNumGroups];
            const float* gl[DrumFx::kNumGroups];
            const float* gr[DrumFx::kNumGroups];
            for (int g = 0; g < DrumFx::kNumGroups; ++g) {
                bufs[2 * g] = groupBufs_[size_t(2 * g)].data();
                bufs[2 * g + 1] = groupBufs_[size_t(2 * g + 1)].data();
                gl[g] = bufs[2 * g];
                gr[g] = bufs[2 * g + 1];
            }
            synth_.renderBlock(bufs, size_t(n), DrumFx::kNumGroups);
            fx_.process(gl, gr, left_.data(), right_.data(), n, sampleRate);
            float* dst = out + size_t(done) * channels;
            for (int i = 0; i < n; ++i) {
                dst[0] = left_[i];
                if (channels > 1)
                    dst[1] = right_[i];
                for (int c = 2; c < channels; ++c)
                    dst[c] = 0.0f;
                dst += channels;
            }
            done += n;
        }
        activeVoices_.store(synth_.getNumActiveVoices(), std::memory_order_relaxed);
    }

    // 2a. Metronome, after the drums (so drum-bus FX never touch it) and also
    //     while a kit is loading. Beats land on their exact frame.
    metronome_.render(out, numFrames, channels, sampleRate);

    // 2b. Other apps' audio (YouTube etc.), when playback capture is on.
    //     Added after the drums on purpose: the drum FX above never touch the
    //     play-along audio, which has its own volume (CaptureMixer::setGain).
    capture_.mixInto(out, numFrames, channels, sampleRate);

    // 2c. Master volume: the whole output (drums, click, play-along), ramped
    //     across the buffer so slider moves don't click.
    {
        const float target = masterGain_.load(std::memory_order_relaxed);
        const float start = masterNow_;
        if (start != 1.0f || target != 1.0f) {
            const float step = (target - start) / float(std::max(1, numFrames));
            float g = start;
            float* p = out;
            for (int i = 0; i < numFrames; ++i) {
                g += step;
                for (int c = 0; c < channels; ++c)
                    p[c] *= g;
                p += channels;
            }
        }
        masterNow_ = target;
    }

    // 2d. Latency click: a 2 ms full-scale square burst at the start of the
    //     buffer after a pad hit, so the onset is easy to spot in a recording.
    //     Last, so neither FX nor master volume change it.
    if (pendingClick_.exchange(false, std::memory_order_relaxed)) {
        const int clickFrames = std::min(numFrames, sampleRate / 500);
        for (int i = 0; i < clickFrames; ++i) {
            const float v = ((i / 12) & 1) ? -0.9f : 0.9f;
            for (int c = 0; c < channels; ++c)
                out[size_t(i) * channels + c] = v;
        }
    }

    // 3. Stats.
    callbacks_++;
    lastCallbackFrames_ = numFrames;
    const int64_t elapsedNs = monotonicNs() - startNs;
    const int64_t bufferNs = int64_t(numFrames) * 1000000000LL / std::max(1, sampleRate);
    if (bufferNs > 0) {
        const int pm = int(elapsedNs * 1000 / bufferNs);
        loadLastPm_.store(pm, std::memory_order_relaxed);
        atomicMax(loadMaxPm_, pm);
    }
}

// ---------------------------------------------------------------------------
// Direct USB output
// ---------------------------------------------------------------------------

bool DrumEngine::startUsbAudio(int fd, std::vector<uint8_t> descriptors, const UsbAudioOptions& options)
{
    stopUsbAudio();
    if (!options.probeOnly)
        stopAudio(); // one output at a time: both would drive the synth

    std::lock_guard<std::mutex> lock(usbMutex_);
    usb_ = std::make_unique<UsbAudioDriver>(std::make_unique<UsbfsIo>(fd), std::move(descriptors));
    usbRateApplied_ = false;
    directMidiCount_ = 0;
    UsbAudioDriver* drv = usb_.get();

    UsbAudioDriver::Callbacks cb;
    cb.render = [this, drv](float* stereo, int frames) {
        if (!usbRateApplied_) {
            // First call comes from start() itself, before the audio thread
            // exists, so blocking on the synth lock here is fine.
            std::lock_guard<std::mutex> synthLock(synthMutex_);
            synth_.setSampleRate(float(drv->sampleRate()));
            usbRateApplied_ = true;
        }
        renderAudio(stereo, frames, 2, drv->sampleRate());
    };
    cb.midi = [this](uint8_t status, uint8_t d1, uint8_t d2) {
        if (directMidiCount_ < int(directMidi_.size()))
            directMidi_[size_t(directMidiCount_++)] = MidiMessage { status, d1, d2 };
    };
    const bool ok = usb_->start(options, std::move(cb));
    usbLastReport_ = usb_->report();
    if (!ok)
        usb_.reset();
    return ok;
}

void DrumEngine::stopUsbAudio()
{
    std::lock_guard<std::mutex> lock(usbMutex_);
    if (usb_) {
        usb_->stop();
        usbLastReport_ = usb_->report();
        usb_.reset();
    }
}

bool DrumEngine::usbActive()
{
    std::lock_guard<std::mutex> lock(usbMutex_);
    return usb_ && usb_->streaming();
}

bool DrumEngine::usbGone()
{
    std::lock_guard<std::mutex> lock(usbMutex_);
    return usb_ && usb_->deviceGone();
}

bool DrumEngine::usbMidiActive()
{
    std::lock_guard<std::mutex> lock(usbMutex_);
    return usb_ && usb_->streaming() && usb_->midiActive();
}

std::string DrumEngine::usbReport()
{
    std::lock_guard<std::mutex> lock(usbMutex_);
    return usb_ ? usb_->report() : usbLastReport_;
}

void DrumEngine::pollMidi(int64_t nowNs)
{
    std::unique_lock<std::mutex> lock(midiMutex_, std::try_to_lock);
    if (!lock.owns_lock() || !midiPort_)
        return;

    uint8_t buffer[1024];
    int32_t opcode = 0;
    size_t numBytes = 0;
    int64_t timestampNs = 0;
    // AMidiOutputPort_receive is non-blocking; returns 0 when nothing is queued.
    for (int guard = 0; guard < 64; ++guard) {
        ssize_t n = AMidiOutputPort_receive(midiPort_, &opcode, buffer, sizeof(buffer),
                                            &numBytes, &timestampNs);
        if (n <= 0)
            break;
        if (opcode != AMIDI_OPCODE_DATA || numBytes == 0)
            continue;
        if (nowNs < 0) {
            droppedWhileLoading_++;
            continue;
        }
        if (timestampNs > 0 && nowNs > timestampNs) {
            const int64_t waitUs = (nowNs - timestampNs) / 1000;
            midiWaitLastUs_.store(waitUs, std::memory_order_relaxed);
            atomicMax(midiWaitMaxUs_, waitUs);
            midiWaitSumUs_ += waitUs;
            midiWaitCount_++;
        }
        parser_.feed(buffer, numBytes, [this](const MidiMessage& m) { handleMidi(m); });
    }
}

void DrumEngine::handleMidi(const MidiMessage& m)
{
    midiMessages_++;
    const uint8_t type = m.status & 0xF0;
    lastChannel_ = (m.status & 0x0F) + 1;
    switch (type) {
    case 0x90:
        if (m.data2 > 0) {
            const int pad = m.data1 & 0x7F;
            const int raw = m.data2 & 0x7F;
            const int played = std::max<int>(1, velMap_[size_t(pad)][size_t(raw)].load(std::memory_order_relaxed));
            if (clickMode_.load(std::memory_order_relaxed))
                pendingClick_.store(true, std::memory_order_relaxed);
            else
                synth_.noteOn(0, mapNote(m.data1), played);
            {
                const int64_t c = hitLogCount_.load(std::memory_order_relaxed);
                const uint32_t pedal = uint32_t(hhPedal_.load(std::memory_order_relaxed) & 0x7F);
                hitLog_[size_t(c % kHitLogSize)].store(pedal << 24 | uint32_t(pad << 16 | raw << 8 | played),
                                                      std::memory_order_relaxed);
                hitLogCount_.store(c + 1, std::memory_order_release);
            }
            lastNote_ = m.data1;
            lastVelocity_ = m.data2;
            notesOn_++;
        } else {
            synth_.noteOff(0, mapNote(m.data1), 0);
        }
        break;
    case 0x80:
        synth_.noteOff(0, mapNote(m.data1), m.data2);
        break;
    case 0xB0: { // e.g. CC4 hi-hat pedal position
        int cc, value;
        if ((m.data1 & 0x7F) == pedalCc_.load(std::memory_order_relaxed)) {
            pedalRaw_.store(m.data2 & 0x7F, std::memory_order_relaxed);
            cc = 4;
            value = pedalLut_[m.data2 & 0x7F].load(std::memory_order_relaxed);
        } else {
            const uint8_t mapped = ccMap_[m.data1 & 0x7F].load(std::memory_order_relaxed);
            cc = mapped & 0x7F;
            value = (mapped & 0x80) ? 127 - m.data2 : m.data2;
            if (cc == 4 && pedalCc_.load(std::memory_order_relaxed) >= 0)
                cc = -1; // the calibrated pedal owns CC4; drop any other CC mapped to it
            else if (cc == 4)
                pedalRaw_.store(m.data2 & 0x7F, std::memory_order_relaxed);
        }
        if (cc == 4) {
            hhPedal_.store(value, std::memory_order_relaxed);
            footSplashCheck(value);
        }
        if (cc >= 0)
            synth_.cc(0, cc, value);
        ccIn_[m.data1 & 0x7F].store(m.data2, std::memory_order_relaxed);
        lastCc_ = m.data1;
        lastCcValue_ = m.data2;
        ccMessages_++;
        break;
    }
    case 0xA0: // cymbal choke on many modules
        synth_.polyAftertouch(0, mapNote(m.data1), m.data2);
        break;
    case 0xC0:
        synth_.programChange(0, m.data1);
        break;
    case 0xD0:
        synth_.channelAftertouch(0, m.data1);
        break;
    case 0xE0:
        synth_.pitchWheel(0, (int(m.data2) << 7 | m.data1) - 8192);
        break;
    default:
        break;
    }
}

// ---------------------------------------------------------------------------
// Kit loading
// ---------------------------------------------------------------------------

std::string DrumEngine::loadSfz(const std::string& path)
{
    std::lock_guard<std::mutex> lock(synthMutex_);
    synth_.allSoundOff();
    const int64_t t0 = monotonicNs();
    // Load through a small wrapper so sfizz gives each drum group its own
    // output (per-group reverb sends); fall back to the plain file.
    std::string routing;
    bool ok = false;
    bool wrapped = false;
    const std::string wrapper = groupRoutingWrapper(path);
    if (!wrapper.empty()) {
        const size_t slash = path.find_last_of('/');
        const std::string dir = slash == std::string::npos ? std::string(".") : path.substr(0, slash);
        // A name that doesn't exist: only its folder matters (relative sample
        // paths resolve from it, as for the kit file itself).
        ok = synth_.loadSfzString(dir + "/.drum-module-fx-wrapper.sfz", wrapper);
        wrapped = ok && synth_.getNumRegions() > 1;
    }
    if (!wrapped) {
        ok = synth_.loadSfzFile(path);
        routing = "per-group sends off (kit loaded directly)";
    } else {
        std::string why;
        const int routed = routeRegionsByGroup(synth_, why);
        routing = routed >= 0 ? "per-group reverb sends on (" + std::to_string(routed) + " regions routed)"
                              : "per-group sends off (" + why + ")";
    }
    const int64_t ms = (monotonicNs() - t0) / 1000000;
    const int regions = synth_.getNumRegions() - (wrapped ? 1 : 0);
    if (!ok || regions <= 0) {
        {
            std::lock_guard<std::mutex> l(layersMutex_);
            for (auto& v : kitLayers_)
                v.clear();
            for (auto& v : kitZones_)
                v.clear();
        }
        kitPath_.clear();
        kitInfo_.clear();
        {
            std::lock_guard<std::mutex> kl(kitKeysMutex_);
            kitKeys_.fill(false);
        }
        return ok ? "File parsed but contains no regions (check sample paths)" : "sfizz could not load the file";
    }
    kitPath_ = path;
    {
        bool keys[128];
        playableKeys(synth_, keys);
        std::lock_guard<std::mutex> kl(kitKeysMutex_);
        for (int k = 0; k < 128; ++k)
            kitKeys_[k] = keys[k];
    }
    {
        auto layers = velocityLayersByKey(synth_);
        auto zones = pedalZonesByKey(synth_);
        std::lock_guard<std::mutex> l(layersMutex_);
        kitLayers_ = std::move(layers);
        kitZones_ = std::move(zones);
    }
    fx_.reset();
    char info[320];
    snprintf(info, sizeof(info), "%d regions, %d groups, %zu samples preloaded, loaded in %lld ms; %s",
             regions, synth_.getNumGroups(), synth_.getNumPreloadedSamples(),
             static_cast<long long>(ms), routing.c_str());
    kitInfo_ = info;
    LOGI("Loaded %s: %s", path.c_str(), info);
    return "";
}

// ---------------------------------------------------------------------------
// MIDI
// ---------------------------------------------------------------------------

bool DrumEngine::openMidi(AMidiDevice* device, int portNumber)
{
    closeMidi();
    AMidiOutputPort* port = nullptr;
    media_status_t s = AMidiOutputPort_open(device, portNumber, &port);
    if (s != AMEDIA_OK || !port) {
        LOGE("AMidiOutputPort_open failed: %d", s);
        AMidiDevice_release(device);
        return false;
    }
    std::lock_guard<std::mutex> lock(midiMutex_);
    midiDevice_ = device;
    midiPort_ = port;
    parser_.reset();
    return true;
}

void DrumEngine::closeMidi()
{
    std::lock_guard<std::mutex> lock(midiMutex_);
    if (midiPort_)
        AMidiOutputPort_close(midiPort_);
    if (midiDevice_)
        AMidiDevice_release(midiDevice_);
    midiPort_ = nullptr;
    midiDevice_ = nullptr;
}

// ---------------------------------------------------------------------------
// UI helpers
// ---------------------------------------------------------------------------

void DrumEngine::setNoteMap(int padNote, int kitNote)
{
    if (padNote >= 0 && padNote < 128)
        noteMap_[padNote].store(uint8_t(kitNote & 0x7F), std::memory_order_relaxed);
}

void DrumEngine::resetNoteMap()
{
    for (int i = 0; i < 128; ++i)
        noteMap_[i].store(uint8_t(i), std::memory_order_relaxed);
}

void DrumEngine::setHiHatSplit(int padNote, int openNote, int closedNote)
{
    if (padNote < 0 || padNote >= 128)
        return;
    if (openNote < 0 || closedNote < 0) {
        hhOpen_[padNote].store(255, std::memory_order_relaxed);
        return;
    }
    hhClosed_[padNote].store(uint8_t(closedNote & 0x7F), std::memory_order_relaxed);
    hhOpen_[padNote].store(uint8_t(openNote & 0x7F), std::memory_order_relaxed);
}

void DrumEngine::setCcMap(int fromCc, int toCc, bool invert)
{
    if (fromCc >= 0 && fromCc < 128)
        ccMap_[fromCc].store(uint8_t((toCc & 0x7F) | (invert ? 0x80 : 0)), std::memory_order_relaxed);
}

void DrumEngine::resetCcMap()
{
    for (int i = 0; i < 128; ++i) {
        ccMap_[i].store(uint8_t(i), std::memory_order_relaxed);
        hhOpen_[i].store(255, std::memory_order_relaxed);
    }
}

void DrumEngine::setHiHatPedal(int pedalCc, const uint8_t* lut, int closedFrom)
{
    if (lut)
        for (int i = 0; i < 128; ++i)
            pedalLut_[size_t(i)].store(uint8_t(lut[i] & 0x7F), std::memory_order_relaxed);
    hhClosedFrom_.store(std::clamp(closedFrom, 1, 127), std::memory_order_relaxed);
    pedalCc_.store(pedalCc >= 0 && pedalCc < 128 && lut ? pedalCc : -1, std::memory_order_relaxed);
}

void DrumEngine::setFootSplash(int kitNote, int windowMs)
{
    splashWindowMs_.store(std::clamp(windowMs, 20, 2000), std::memory_order_relaxed);
    splashNote_.store(kitNote >= 0 && kitNote < 128 ? kitNote : -1, std::memory_order_relaxed);
}

// Audio thread, on every CC4 value. A splash is the pedal snapping shut and
// straight back open: closed (>= closedFrom), then below closedFrom - kSplashDrop
// within the window. Faster = louder.
void DrumEngine::footSplashCheck(int cc4)
{
    const int note = splashNote_.load(std::memory_order_relaxed);
    const int closedFrom = hhClosedFrom_.load(std::memory_order_relaxed);
    const int64_t now = monotonicNs();
    if (cc4 >= closedFrom) {
        closedAtNs_ = now;
        splashArmed_ = true;
        return;
    }
    if (note < 0 || !splashArmed_ || cc4 >= closedFrom - kSplashDrop)
        return;
    splashArmed_ = false;
    const int64_t windowNs = int64_t(splashWindowMs_.load(std::memory_order_relaxed)) * 1000000;
    const int64_t dt = now - closedAtNs_;
    if (closedAtNs_ < 0 || dt > windowNs)
        return;
    const int vel = std::clamp(int(127 - (96 * dt) / std::max<int64_t>(windowNs, 1)), 31, 127);
    if (!clickMode_.load(std::memory_order_relaxed))
        synth_.noteOn(0, note, vel);
    splashes_.fetch_add(1, std::memory_order_relaxed);
}

void DrumEngine::hiHatState(int out[4]) const
{
    out[0] = pedalRaw_.load(std::memory_order_relaxed);
    out[1] = hhPedal_.load(std::memory_order_relaxed);
    out[2] = hhClosedFrom_.load(std::memory_order_relaxed);
    out[3] = int(splashes_.load(std::memory_order_relaxed));
}

std::vector<uint16_t> DrumEngine::kitPedalZones(int kitNote)
{
    std::lock_guard<std::mutex> l(layersMutex_);
    return kitZones_[size_t(kitNote & 0x7F)];
}

void DrumEngine::lastCc(int64_t& count, int& cc, int& value) const
{
    count = ccMessages_.load();
    cc = lastCc_.load();
    value = lastCcValue_.load();
}

void DrumEngine::lastHit(int64_t& count, int& note, int& velocity) const
{
    count = notesOn_.load();
    note = lastNote_.load();
    velocity = lastVelocity_.load();
}

void DrumEngine::setVelocityMaps(const uint8_t* maps)
{
    for (size_t n = 0; n < 128; ++n)
        for (size_t v = 0; v < 128; ++v)
            velMap_[n][v].store(uint8_t(std::min<int>(maps[n * 128 + v], 127)), std::memory_order_relaxed);
}

int64_t DrumEngine::hitsSince(int64_t since, std::vector<uint32_t>& out) const
{
    const int64_t count = hitLogCount_.load(std::memory_order_acquire);
    const int64_t from = std::max<int64_t>({ since, count - kHitLogSize, 0 });
    out.clear();
    for (int64_t i = from; i < count; ++i)
        out.push_back(hitLog_[size_t(i % kHitLogSize)].load(std::memory_order_relaxed));
    return count;
}

std::vector<uint8_t> DrumEngine::kitVelocityLayers(int kitNote)
{
    std::lock_guard<std::mutex> l(layersMutex_);
    return kitLayers_[size_t(kitNote & 0x7F)];
}

void DrumEngine::testHit(int note, int velocity)
{
    testHits_.push(uint8_t(note & 0x7F), uint8_t(std::clamp(velocity, 1, 127)), monotonicNs());
}

void DrumEngine::resetStats()
{
    midiWaitLastUs_ = 0;
    midiWaitMaxUs_ = 0;
    midiWaitSumUs_ = 0;
    midiWaitCount_ = 0;
    loadMaxPm_ = 0;
    {
        std::lock_guard<std::mutex> lock(usbMutex_);
        if (usb_)
            usb_->resetStats();
    }
    // Oboe's xrun counter can't be reset.
}

std::string DrumEngine::statsText()
{
    std::string s;
    char line[256];

    bool usbStats = false;
    {
        std::lock_guard<std::mutex> lock(usbMutex_);
        if (usb_ && usb_->streaming()) {
            usbStats = true;
            s += usb_->statsText();
            snprintf(line, sizeof(line), "Render: %d frames, CPU load %.0f%% (max %.0f%%)\n",
                     lastCallbackFrames_.load(), loadLastPm_.load() / 10.0, loadMaxPm_.load() / 10.0);
            s += line;
        }
    }
    if (!usbStats) {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) {
            s += "Audio: stopped\n";
        } else {
            const int sr = stream_->getSampleRate();
            const int burst = stream_->getFramesPerBurst();
            const int buf = stream_->getBufferSizeInFrames();
            snprintf(line, sizeof(line), "Audio: %s, %s, MMAP %s, device id %d\n",
                     stream_->getAudioApi() == oboe::AudioApi::AAudio ? "AAudio" : "OpenSL ES",
                     oboe::convertToText(stream_->getSharingMode()),
                     oboe::OboeExtensions::isMMapUsed(stream_.get()) ? "yes" : "no",
                     stream_->getDeviceId());
            s += line;
            snprintf(line, sizeof(line), "Rate %d Hz, %d ch, burst %d fr (%.2f ms), buffer %d fr (%.2f ms)\n",
                     sr, stream_->getChannelCount(), burst, burst * 1000.0 / sr, buf, buf * 1000.0 / sr);
            s += line;
            auto lat = stream_->calculateLatencyMillis();
            auto xruns = stream_->getXRunCount();
            const double latMs = lat ? lat.value() : -1.0;
            if (latMs >= 0)
                snprintf(line, sizeof(line), "Output latency (Oboe estimate): %.1f ms\n", latMs);
            else
                snprintf(line, sizeof(line), "Output latency (Oboe estimate): n/a\n");
            s += line;
            snprintf(line, sizeof(line), "Underruns (xruns): %d, stream restarts: %d\n",
                     xruns ? xruns.value() : -1, streamRestarts_.load());
            s += line;
            snprintf(line, sizeof(line), "Callback: %d frames, CPU load %.0f%% (max %.0f%%)\n",
                     lastCallbackFrames_.load(), loadLastPm_.load() / 10.0, loadMaxPm_.load() / 10.0);
            s += line;

            const int64_t count = midiWaitCount_.load();
            if (count > 0) {
                const double avg = midiWaitSumUs_.load() / 1000.0 / count;
                snprintf(line, sizeof(line), "MIDI wait (Android rx -> sfizz): last %.2f, avg %.2f, max %.2f ms\n",
                         midiWaitLastUs_.load() / 1000.0, avg, midiWaitMaxUs_.load() / 1000.0);
                s += line;
                if (latMs >= 0) {
                    snprintf(line, sizeof(line), "Estimated MIDI-in to sound out: ~%.1f ms avg\n", avg + latMs);
                    s += line;
                }
            } else {
                s += "MIDI wait: no timestamped MIDI yet\n";
            }
        }
    }

    {
        std::lock_guard<std::mutex> lock(midiMutex_);
        s += midiPort_ ? "MIDI (Android): port open\n" : "MIDI (Android): not connected\n";
    }
    const int ln = lastNote_.load();
    snprintf(line, sizeof(line), "MIDI msgs %lld, notes %lld, last pad note %d -> kit %d, vel %d ch %d",
             static_cast<long long>(midiMessages_.load()), static_cast<long long>(notesOn_.load()),
             ln, ln >= 0 ? mapNote(ln) : -1, lastVelocity_.load(), lastChannel_.load());
    s += line;
    if (lastCc_.load() >= 0) {
        snprintf(line, sizeof(line), ", last CC%d=%d", lastCc_.load(), lastCcValue_.load());
        s += line;
    }
    s += "\n";
    if (droppedWhileLoading_.load() > 0) {
        snprintf(line, sizeof(line), "MIDI dropped while loading: %lld\n",
                 static_cast<long long>(droppedWhileLoading_.load()));
        s += line;
    }

    {
        std::unique_lock<std::mutex> lock(synthMutex_, std::try_to_lock);
        if (!lock.owns_lock()) {
            s += "Kit: loading...\n";
        } else if (kitPath_.empty()) {
            s += "Kit: none loaded\n";
        } else {
            s += "Kit: " + kitPath_.substr(kitPath_.find_last_of('/') + 1) + "\n  " + kitInfo_ + "\n";
            snprintf(line, sizeof(line), "Voices: %d active of %d\n", activeVoices_.load(),
                     synth_.getNumVoices());
            s += line;
        }
    }
    return s;
}

std::string DrumEngine::captureStatsText()
{
    if (!capture_.active())
        return "Play-along capture: off\n";
    const CaptureMixer::Stats st = capture_.takeStats();
    char line[256];
    const double rate = std::max(1, capture_.inputRate());
    snprintf(line, sizeof(line),
             "Play-along capture: %d Hz, buffer %.1f ms (target %d), rate trim %+d ppm\n"
             "  in peak %.2f, mixed peak %.2f, underruns %lld, skips %lld, dropped %lld fr\n",
             capture_.inputRate(), st.fillFrames * 1000.0 / rate, capture_.targetMs(), st.ratioPpm,
             st.inPeak, st.outPeak, static_cast<long long>(st.underruns),
             static_cast<long long>(st.skips), static_cast<long long>(st.overflowFrames));
    return line;
}

void DrumEngine::kitKeys(bool out[128])
{
    std::lock_guard<std::mutex> kl(kitKeysMutex_);
    for (int k = 0; k < 128; ++k)
        out[k] = kitKeys_[k];
}
