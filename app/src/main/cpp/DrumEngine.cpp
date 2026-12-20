#include "DrumEngine.h"
#include "HatRecorder.h"

#include "CymbalChoke.h"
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
    for (auto& b : padBufs_)
        b.assign(kMaxBlock, 0.0f);
    sourceBuf_.assign(size_t(2 * kMaxBlock), 0.0f);
    for (int n = 0; n < 128; ++n)
        noteChannel_[size_t(n)].store(uint8_t(KitMixer::channelForGmNote(n)), std::memory_order_relaxed);
    for (auto& t : tuneCents_)
        t.store(0.0f, std::memory_order_relaxed);
    synth_.setSamplesPerBlock(kMaxBlock);
    synth_.setSampleRate(48000.0f);
    synthRate_ = 48000.0f;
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
        synthRate_ = float(stream_->getSampleRate());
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
    outputChannels_.store(0, std::memory_order_relaxed);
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
    recorder_.beginBlock(numFrames, sampleRate);

    // 1. MIDI from the USB device. Events are applied at the start of this
    //    buffer (delay 0), so worst-case jitter is one buffer.
    if (synthReady) {
        pollMidi(startNs);
        for (int i = 0; i < directMidiCount_; ++i)
            handleMidi(directMidi_[size_t(i)]);
        testHits_.drain([&](const TestHitQueue::Item& it) {
            // Test hits play the kit note directly (no pad mapping) and don't
            // count as a pad hit, so they don't disturb "map last hit".
            if (modelHatActive())
                synthHatTestHit(it.note, it.velocity);
            else
                synth_.noteOn(0, it.note, it.velocity);
            recorder_.midi(0x90, it.note, it.velocity);
        });
    } else {
        // Kit is loading: drain MIDI so stale hits don't fire afterwards.
        pollMidi(-1);
        droppedWhileLoading_ += directMidiCount_;
        testHits_.drain([](const TestHitQueue::Item&) {});
    }
    directMidiCount_ = 0;

    outputChannels_.store(channels, std::memory_order_relaxed);
    if (synthReady && regionsDirty_.exchange(false, std::memory_order_acq_rel))
        applyRegionsLocked();

    // 2. Render. sfizz renders one stereo output per mixer channel (pad, see
    //    SfzGroupRouting.h). KitMixer applies each pad's volume, pan and
    //    mute/solo, sends separately routed pads straight to their own
    //    interface outputs (dry), and sums the rest by drum group for DrumFx,
    //    which sends each group to the reverb at its own level and compresses
    //    the sum. Everything mixed in after this (metronome, latency click,
    //    play-along) never goes through the FX.
    std::fill(out, out + size_t(numFrames) * channels, 0.0f);
    // Drum loops: start/stop at frame 0 of this buffer, restarting the click
    // there too so loop and click line up (the click renders later in this
    // same buffer and applies its command at frame 0).
    {
        const LoopPlayer::BufferInfo li = loops_.beginBuffer(metronome_.state().running);
        if (li.startClick)
            metronome_.start();
        else if (li.stopClick)
            metronome_.stop();
        if (!synthReady) // kit loading: keep time, drop the notes
            loops_.render(numFrames, sampleRate, metronome_.bpm(), [](int, int, int) {});
    }
    if (synthReady) {
        int done = 0;
        while (done < numFrames) {
            const int n = std::min(kMaxBlock, numFrames - done);
            float* bufs[2 * KitMixer::kNumChannels];
            const float* pl[KitMixer::kNumChannels];
            const float* pr[KitMixer::kNumChannels];
            for (int c = 0; c < KitMixer::kNumChannels; ++c) {
                bufs[2 * c] = padBufs_[size_t(2 * c)].data();
                bufs[2 * c + 1] = padBufs_[size_t(2 * c + 1)].data();
                pl[c] = bufs[2 * c];
                pr[c] = bufs[2 * c + 1];
            }
            float* gbl[DrumFx::kNumGroups];
            float* gbr[DrumFx::kNumGroups];
            const float* gl[DrumFx::kNumGroups];
            const float* gr[DrumFx::kNumGroups];
            for (int g = 0; g < DrumFx::kNumGroups; ++g) {
                gbl[g] = groupBufs_[size_t(2 * g)].data();
                gbr[g] = groupBufs_[size_t(2 * g + 1)].data();
                gl[g] = gbl[g];
                gr[g] = gbr[g];
            }
            // Loop notes land on their exact frame inside this block.
            loops_.render(n, sampleRate, metronome_.bpm(), [this](int offset, int kitNote, int velocity) {
                synth_.noteOn(offset, kitNote, velocity);
            });
            synth_.renderBlock(bufs, size_t(n), KitMixer::kNumChannels);
            if (synthHat_.active()) // into the hi-hat's mixer channel, like the kit's own hat
                synthHat_.render(bufs[2 * KitMixer::HiHat], bufs[2 * KitMixer::HiHat + 1], n, sampleRate);
            if (hybridHat_.active())
                hybridHat_.render(bufs[2 * KitMixer::HiHat], bufs[2 * KitMixer::HiHat + 1], n, sampleRate);
            float* dst = out + size_t(done) * channels;
            mixer_.mixPads(pl, pr, n, gbl, gbr, dst, channels, sampleRate);
            fx_.process(gl, gr, left_.data(), right_.data(), n, sampleRate);
            mixer_.addMain(left_.data(), right_.data(), n, dst, channels);
            done += n;
        }
        activeVoices_.store(synth_.getNumActiveVoices(), std::memory_order_relaxed);
    }

    // Takes record the main outputs (the pair KitMixer::mainChannel picks),
    // so pads or sources routed only to a separate output are not in a take.
    const int mainCh = mixer_.mainChannel(channels);
    float* mainOut = out + mainCh;
    recorder_.tap(TakeRecorder::kDrums, mainOut, numFrames, channels);

    // 2a. Metronome, after the drums so the drum FX never touch it, and also
    //     while a kit is loading. Rendered to stereo and routed on its own
    //     (main outputs and/or a separate output, e.g. the click to
    //     headphones only). Beats land on their exact frame.
    int countInEnd = -1; // frame in this buffer where a count-in ended
    for (int done = 0; done < numFrames;) {
        const int n = std::min(kMaxBlock, numFrames - done);
        float* dst = out + size_t(done) * channels;
        std::fill(sourceBuf_.begin(), sourceBuf_.begin() + 2 * n, 0.0f);
        metronome_.render(sourceBuf_.data(), n, 2, sampleRate);
        if (countInEnd < 0 && metronome_.countInEndOffset() >= 0)
            countInEnd = done + metronome_.countInEndOffset();
        mixer_.routeSource(KitMixer::Click, sourceBuf_.data(), n, dst, channels);
        done += n;
    }
    recorder_.tap(TakeRecorder::kClick, mainOut, numFrames, channels);

    // 2b. Play-along, routed like the click (the Play-along route of the
    //     mixer): other apps' audio (YouTube etc., when playback capture is
    //     on) and 2b'. a song file played by the app, which starts on the
    //     exact frame the metronome's count-in ends when armed. Each has its
    //     own volume (CaptureMixer::setGain, FilePlayer::setGain).
    const bool captureOn = capture_.active();
    if (!captureOn)
        capture_.mixInto(sourceBuf_.data(), 0, 2, sampleRate); // still honours resets
    for (int done = 0; done < numFrames;) {
        const int n = std::min(kMaxBlock, numFrames - done);
        float* dst = out + size_t(done) * channels;
        std::fill(sourceBuf_.begin(), sourceBuf_.begin() + 2 * n, 0.0f);
        if (captureOn)
            capture_.mixInto(sourceBuf_.data(), n, 2, sampleRate);
        const int cie = (countInEnd >= done && countInEnd < done + n) ? countInEnd - done : -1;
        filePlayer_.render(sourceBuf_.data(), n, 2, sampleRate, cie);
        mixer_.routeSource(KitMixer::PlayAlong, sourceBuf_.data(), n, dst, channels);
        done += n;
    }
    // Anything else mixed in up to here counts as the take's "track" stem.
    recorder_.tap(TakeRecorder::kTrack, mainOut, numFrames, channels);

    // 2b2. Playback of a recorded take (not itself recorded), on the main
    //      outputs, under master volume.
    takePlayer_.mixInto(mainOut, numFrames, channels, sampleRate);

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
        const int m = mixer_.mainChannel(channels);
        for (int i = 0; i < clickFrames; ++i) {
            const float v = ((i / 12) & 1) ? -0.9f : 0.9f;
            for (int c = m; c < std::min(channels, m + 2); ++c)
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
    cb.render = [this, drv](float* buf, int frames, int channels) {
        if (!usbRateApplied_) {
            // First call comes from start() itself, before the audio thread
            // exists, so blocking on the synth lock here is fine.
            std::lock_guard<std::mutex> synthLock(synthMutex_);
            synth_.setSampleRate(float(drv->sampleRate()));
            synthRate_ = float(drv->sampleRate());
            usbRateApplied_ = true;
        }
        renderAudio(buf, frames, channels, drv->sampleRate());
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
        outputChannels_.store(0, std::memory_order_relaxed);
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
            else {
                const int kitNote = mapNote(m.data1);
                if (KitMixer::channelForGmNote(pad) == KitMixer::Pedal && modelHatActive())
                    modelHatChoke(kXfadeChokeSeconds); // the foot closed the hat: stop the ring
                if (!playSynthHat(pad, played) && !playBlendedHat(pad, played)) {
                    if (hhOpen_[size_t(pad)].load(std::memory_order_relaxed) < 128)
                        HatBlend::settleCcSmoothing(synth_); // see HatBlend.h
                    synth_.noteOn(0, kitNote, played);
                }
                recorder_.midi(0x90, uint8_t(kitNote), uint8_t(played));
            }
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
            const int kitNote = mapNote(m.data1);
            synth_.noteOff(0, kitNote, 0);
            recorder_.midi(0x80, uint8_t(kitNote), 0);
        }
        break;
    case 0x80: {
        const int kitNote = mapNote(m.data1);
        synth_.noteOff(0, kitNote, m.data2);
        recorder_.midi(0x80, uint8_t(kitNote), m.data2);
        break;
    }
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
            else if (cc >= 0 && cc == hhAltCc_.load(std::memory_order_relaxed))
                cc = -1; // the pedal drives the kit's second openness CC (setHiHatAltCc)
            else if (cc == 4)
                pedalRaw_.store(m.data2 & 0x7F, std::memory_order_relaxed);
        }
        if (cc == 4) {
            const int closedFrom = hhClosedFrom_.load(std::memory_order_relaxed);
            if (modelHatActive() && value >= closedFrom && hhPedal_.load(std::memory_order_relaxed) < closedFrom)
                modelHatChoke(kXfadeChokeSeconds); // a pedal that streams its position closed the hat
            hhPedal_.store(value, std::memory_order_relaxed);
            footSplashCheck(value);
        }
        if (cc >= 0) {
            synth_.cc(0, cc, value);
            recorder_.midi(0xB0, uint8_t(cc), uint8_t(value));
        }
        if (cc == 4) {
            // The kit's second openness controller follows the pedal too
            // (setHiHatAltCc), replacing whatever the module sent on it.
            const int alt = hhAltCc_.load(std::memory_order_relaxed);
            if (alt >= 0) {
                hatBlend_.setAltCc(alt, hhAltHighOpen_.load(std::memory_order_relaxed));
                synth_.cc(0, alt, hatBlend_.altValue(value, hhClosedFrom_.load(std::memory_order_relaxed)));
            }
        }
        ccIn_[m.data1 & 0x7F].store(m.data2, std::memory_order_relaxed);
        lastCc_ = m.data1;
        lastCcValue_ = m.data2;
        ccMessages_++;
        break;
    }
    case 0xA0: { // cymbal choke on many modules
        // Still passed on, for kits whose SFZ reacts to polyaft itself.
        const int kitNote = mapNote(m.data1);
        synth_.polyAftertouch(0, kitNote, m.data2);
        recorder_.midi(0xA0, uint8_t(kitNote), m.data2);
        chokeCymbal(m.data1 & 0x7F, m.data2 & 0x7F);
        break;
    }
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
// Kit mixer: region routing and tuning
// ---------------------------------------------------------------------------

void DrumEngine::setKitNoteChannels(const uint8_t channels[128])
{
    for (int n = 0; n < 128; ++n) {
        const uint8_t c = channels[n] < KitMixer::kNumChannels ? channels[n] : 0;
        noteChannel_[size_t(n)].store(c, std::memory_order_relaxed);
    }
    regionsDirty_.store(true, std::memory_order_release);
}

void DrumEngine::setChannelTune(int channel, float cents)
{
    if (channel < 0 || channel >= KitMixer::kNumChannels)
        return;
    tuneCents_[size_t(channel)].store(std::max(-2400.0f, std::min(cents, 2400.0f)), std::memory_order_relaxed);
    regionsDirty_.store(true, std::memory_order_release);
}

int DrumEngine::mixerState(std::string& why)
{
    std::lock_guard<std::mutex> lock(synthMutex_);
    why = kitRegions_.why;
    return kitRegions_.routable ? 1 : kitRegions_.layoutOk ? 0 : -1;
}

// Caller holds synthMutex_. Runs on the audio thread (or while loading), so
// no allocation: applyRegionSettings only walks the region list.
int DrumEngine::applyRegionsLocked()
{
    uint8_t table[128];
    for (int n = 0; n < 128; ++n)
        table[n] = noteChannel_[size_t(n)].load(std::memory_order_relaxed);
    float tune[KitMixer::kNumChannels];
    for (int c = 0; c < KitMixer::kNumChannels; ++c)
        tune[c] = tuneCents_[size_t(c)].load(std::memory_order_relaxed);
    return applyRegionSettings(kitRegions_, table, tune, KitMixer::kNumChannels);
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
        kitRegions_ = KitRegions {};
        routing = "mixer channels off (kit loaded directly)";
    } else {
        kitRegions_ = collectKitRegions(synth_);
        regionsDirty_.store(false, std::memory_order_relaxed);
        const int routed = applyRegionsLocked();
        routing = kitRegions_.routable ? "mixer channels on (" + std::to_string(routed) + " regions routed)"
            : kitRegions_.layoutOk ? "mixer channels off (" + kitRegions_.why + "), tuning on"
                                   : "mixer channels off (" + kitRegions_.why + ")";
    }
    const int64_t ms = (monotonicNs() - t0) / 1000000;
    const int regions = synth_.getNumRegions() - (wrapped ? 1 : 0);
    if (!ok || regions <= 0) {
        kitRegions_ = KitRegions {};
        hatBlend_.clear();
        {
            std::lock_guard<std::mutex> l(layersMutex_);
            hatBlendUi_.clear();
        }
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
            for (auto& f : kitKeySamples_)
                f.clear();
        }
        return ok ? "File parsed but contains no regions (check sample paths)" : "sfizz could not load the file";
    }
    kitPath_ = path;
    {
        bool keys[128];
        playableKeys(synth_, keys);
        std::string files[128];
        keySamples(synth_, files);
        std::lock_guard<std::mutex> kl(kitKeysMutex_);
        for (int k = 0; k < 128; ++k) {
            kitKeys_[k] = keys[k];
            kitKeySamples_[k] = std::move(files[k]);
        }
    }
    {
        auto layers = velocityLayersByKey(synth_);
        auto zones = pedalZonesByKey(synth_);
        std::lock_guard<std::mutex> l(layersMutex_);
        kitLayers_ = std::move(layers);
        kitZones_ = std::move(zones);
    }
    hatBlend_.scan(synth_);
    {
        std::lock_guard<std::mutex> l(layersMutex_);
        hatBlendUi_ = hatBlend_; // for hiHatLadder on the UI thread (no region access)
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

void DrumEngine::chokeCymbal(int padNote, int value)
{
    chokeMessages_++;
    lastChokeNote_.store(padNote, std::memory_order_relaxed);
    lastChokeValue_.store(value, std::memory_order_relaxed);
    // Roland modules send 0 when the cymbal is let go: nothing to do then.
    // The ATV xD3 sends a single 48 per grab.
    if (value == 0)
        return;
    // Not on the hi-hat: the pedal closes it. The ATV aD-H14 sends poly
    // aftertouch when its edge is hit (Andy, 2026-12-19), which would cut the hit.
    if (hhOpen_[size_t(padNote & 0x7F)].load(std::memory_order_relaxed) < 128
        || KitMixer::channelForGmNote(padNote & 0x7F) == KitMixer::HiHat)
        return;
    std::array<bool, 128> kitNotes {};
    kitNotes[size_t(mapNote(padNote))] = true;
    const int group = chokeGroup_[size_t(padNote)].load(std::memory_order_relaxed);
    if (group != 0) {
        for (int p = 0; p < 128; ++p) {
            if (chokeGroup_[size_t(p)].load(std::memory_order_relaxed) == group)
                kitNotes[size_t(mapNote(p))] = true;
        }
    }
    lastChokeVoices_.store(chokeKitNotes(synth_, kitNotes, kChokeSeconds), std::memory_order_relaxed);
}

void DrumEngine::setChokeGroup(int padNote, int group)
{
    if (padNote >= 0 && padNote < 128)
        chokeGroup_[size_t(padNote)].store(uint8_t(group & 0xFF), std::memory_order_relaxed);
}

void DrumEngine::resetNoteMap()
{
    for (int i = 0; i < 128; ++i) {
        noteMap_[i].store(uint8_t(i), std::memory_order_relaxed);
        chokeGroup_[size_t(i)].store(0, std::memory_order_relaxed);
    }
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

void DrumEngine::setHiHatHalfNote(int halfNote)
{
    hhHalf_.store(halfNote >= 0 && halfNote < 128 ? halfNote : -1, std::memory_order_relaxed);
}

void DrumEngine::setHiHatXfade(bool on)
{
    hhXfade_.store(on, std::memory_order_relaxed);
}

void DrumEngine::setHiHatAltCc(int cc, bool highIsOpen)
{
    hhAltHighOpen_.store(highIsOpen, std::memory_order_relaxed);
    hhAltCc_.store(cc >= 0 && cc < 128 && cc != 4 ? cc : -1, std::memory_order_relaxed);
}

// Audio thread, synth locked. True when the hit was played through HatBlend.
bool DrumEngine::playBlendedHat(int pad, int velocity)
{
    // Every hat hit goes through the kit's ladder of openings, so all of them
    // are reachable along the pedal; blend off plays the nearest one alone.
    const int open = hhOpen_[size_t(pad & 0x7F)].load(std::memory_order_relaxed);
    if (open >= 128)
        return false;
    const int closed = hhClosed_[size_t(pad & 0x7F)].load(std::memory_order_relaxed);
    const int half = hhHalf_.load(std::memory_order_relaxed);
    hatBlend_.setAltCc(hhAltCc_.load(std::memory_order_relaxed), hhAltHighOpen_.load(std::memory_order_relaxed));
    HatBlend::Point pts[HatBlend::kMaxPoints];
    int n = hatBlend_.ladder(open, half, closed, pts);
    if (n < 2) { // an alt controller the kit doesn't zone on: plain ladder
        hatBlend_.setAltCc(-1, true);
        n = hatBlend_.ladder(open, half, closed, pts);
    }
    if (n < 2)
        return false;
    // One hi-hat, one ring: each hit hands over from the last one. Quickly if
    // the hat closed since, so a closed hit stops an open ring as off_by would
    // (the blend lifts off_by on these keys while it starts its voices).
    const int pedal = hhPedal_.load(std::memory_order_relaxed);
    const bool closing = hhXfadeLastPedal_ >= 0 && pedal > hhXfadeLastPedal_ + kXfadeChokeMargin;
    std::array<bool, 128> notes {};
    for (int i = 0; i < n; ++i)
        notes[size_t(pts[i].key & 0x7F)] = true;
    chokeKitNotes(synth_, notes, closing ? kXfadeChokeSeconds : kXfadeHandOverSeconds);
    hhXfadeLastPedal_ = pedal;
    const int closedFrom = hhClosedFrom_.load(std::memory_order_relaxed);
    return hatBlend_.play(synth_, open, half, closed, pedal, closedFrom, velocity, pedal,
                          hhXfade_.load(std::memory_order_relaxed)) > 0;
}

// Audio thread, synth locked. True when the hit was played by the synthesised hi-hat.
bool DrumEngine::playSynthHat(int pad, int velocity)
{
    if (!modelHatActive() || hhOpen_[size_t(pad & 0x7F)].load(std::memory_order_relaxed) >= 128)
        return false;
    // Pedal (CC4, 127 = closed) to openness: closed from the calibrated meet
    // point, fully open at 0, every position in between its own hat.
    const int pedal = hhPedal_.load(std::memory_order_relaxed);
    const int closedFrom = std::max(1, hhClosedFrom_.load(std::memory_order_relaxed));
    const float openness = 1.0f - std::min(1.0f, float(pedal) / float(closedFrom));
    const bool closing = hhXfadeLastPedal_ >= 0 && pedal > hhXfadeLastPedal_ + kXfadeChokeMargin;
    hhXfadeLastPedal_ = pedal;
    // Pedal more closed than at the last hit: the plates damp the old ring. Otherwise
    // the hit adds to the hat that is already ringing.
    modelHatHit(openness, velocity, closing ? kXfadeChokeSeconds : kXfadeHandOverSeconds, !closing);
    return true;
}

// Audio thread, synth locked. On-screen pads send kit notes: the kit's closed,
// half-open and open hat notes play the synthesised hat at that opening.
void DrumEngine::synthHatTestHit(int kitNote, int velocity)
{
    for (int pad = 0; pad < 128; ++pad) {
        if (hhOpen_[size_t(pad)].load(std::memory_order_relaxed) >= 128)
            continue;
        if (kitNote == hhClosed_[size_t(pad)].load(std::memory_order_relaxed)) {
            modelHatHit(0.0f, velocity, kXfadeChokeSeconds);
            return;
        }
        if (kitNote == hhOpen_[size_t(pad)].load(std::memory_order_relaxed)) {
            modelHatHit(1.0f, velocity, kXfadeHandOverSeconds, true);
            return;
        }
    }
    if (kitNote == hhHalf_.load(std::memory_order_relaxed)) {
        modelHatHit(0.5f, velocity, kXfadeHandOverSeconds);
        return;
    }
    synth_.noteOn(0, kitNote, velocity);
}

std::string DrumEngine::setSynthHat(const uint8_t* data, size_t size)
{
    std::unique_ptr<SynthHatModel> model;
    std::string err;
    if (data && size) {
        model = SynthHatModel::load(data, size, err);
        if (!model)
            return err;
    }
    std::unique_ptr<SynthHatModel> old;
    std::unique_ptr<HybridHatModel> oldHybrid;
    {
        std::lock_guard<std::mutex> lock(synthMutex_);
        synthHat_.setModel(model.get());
        old = std::move(synthHatModel_);
        synthHatModel_ = std::move(model);
        if (synthHatModel_) { // one model hat at a time
            hybridHat_.setModel(nullptr);
            oldHybrid = std::move(hybridHatModel_);
        }
        synthHatOn_.store(synthHatModel_ != nullptr || hybridHatModel_ != nullptr, std::memory_order_relaxed);
    }
    return ""; // old models freed here, outside the lock
}

std::string DrumEngine::setHybridHat(const uint8_t* data, size_t size, const std::string& kitDir)
{
    std::unique_ptr<HybridHatModel> model;
    std::string err;
    if (data && size) {
        model = HybridHatModel::load(data, size, err);
        if (!model)
            return err;
        if (model->needsRecording()) {
            // The model has no takes of its own: play the loaded kit's hi-hat
            // through the synth and keep that (HatRecorder.h). The audio thread
            // finds the lock taken and plays silence meanwhile, as during a kit load.
            std::lock_guard<std::mutex> lock(synthMutex_);
            synth_.setSampleRate(float(model->sampleRate()));
            synth_.enableFreeWheeling(); // streamed samples are read in full
            recordHatTakes(synth_, *model, KitMixer::kNumChannels, kMaxBlock);
            synth_.disableFreeWheeling();
            synth_.setSampleRate(synthRate_);
            synth_.cc(0, 4, hhPedal_.load(std::memory_order_relaxed)); // the pedal as it was
            if (!model->hasAudio())
                return "the kit's hi-hat gave no sound to record";
        } else if (!model->loadAudio(kitDir, err)) {
            return err;
        }
    }
    std::unique_ptr<HybridHatModel> old;
    std::unique_ptr<SynthHatModel> oldSynth;
    {
        std::lock_guard<std::mutex> lock(synthMutex_);
        hybridHat_.setModel(model.get());
        old = std::move(hybridHatModel_);
        hybridHatModel_ = std::move(model);
        if (hybridHatModel_) {
            synthHat_.setModel(nullptr);
            oldSynth = std::move(synthHatModel_);
        }
        synthHatOn_.store(synthHatModel_ != nullptr || hybridHatModel_ != nullptr, std::memory_order_relaxed);
    }
    return "";
}

// Audio thread, synth locked: whichever model hat is on (at most one).
bool DrumEngine::modelHatActive() const { return synthHat_.active() || hybridHat_.active(); }

void DrumEngine::modelHatHit(float openness, int velocity, float handOverSeconds, bool ringOn)
{
    if (hybridHat_.active())
        hybridHat_.hit(openness, velocity, handOverSeconds, ringOn);
    else
        synthHat_.hit(openness, velocity, handOverSeconds, ringOn);
}

void DrumEngine::modelHatChoke(float seconds)
{
    synthHat_.choke(seconds);
    hybridHat_.choke(seconds);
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
    if (!clickMode_.load(std::memory_order_relaxed)) {
        synth_.noteOn(0, note, vel);
        recorder_.midi(0x90, uint8_t(note), uint8_t(vel));
    }
    splashes_.fetch_add(1, std::memory_order_relaxed);
}

void DrumEngine::hiHatState(int out[4]) const
{
    out[0] = pedalRaw_.load(std::memory_order_relaxed);
    out[1] = hhPedal_.load(std::memory_order_relaxed);
    out[2] = hhClosedFrom_.load(std::memory_order_relaxed);
    out[3] = int(splashes_.load(std::memory_order_relaxed));
}

std::string DrumEngine::hiHatLadder(int openKey, int halfKey, int closedKey)
{
    std::lock_guard<std::mutex> l(layersMutex_);
    hatBlendUi_.setAltCc(hhAltCc_.load(std::memory_order_relaxed), hhAltHighOpen_.load(std::memory_order_relaxed));
    HatBlend::Point pts[HatBlend::kMaxPoints];
    int n = hatBlendUi_.ladder(openKey, halfKey, closedKey, pts);
    if (n < 2) {
        hatBlendUi_.setAltCc(-1, true);
        n = hatBlendUi_.ladder(openKey, halfKey, closedKey, pts);
    }
    std::string out;
    for (int i = 0; i < n; ++i)
        out += std::to_string(int(std::lround(pts[i].pos * 1000.0f))) + "|" + std::to_string(pts[i].key) + "|"
            + hatBlendUi_.name(pts[i]) + "\n";
    return out;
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
    if (chokeMessages_.load() > 0) {
        const int cn = lastChokeNote_.load();
        snprintf(line, sizeof(line),
                 "Cymbal choke (poly aftertouch): %lld received, last pad note %d -> kit %d, value %d, "
                 "faded %d voice(s)\n",
                 static_cast<long long>(chokeMessages_.load()), cn, mapNote(cn), lastChokeValue_.load(),
                 lastChokeVoices_.load());
        s += line;
    } else {
        s += "Cymbal choke (poly aftertouch): none received yet. Hit a cymbal, then grab its edge.\n";
    }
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

void DrumEngine::kitKeySamples(std::string out[128])
{
    std::lock_guard<std::mutex> kl(kitKeysMutex_);
    for (int k = 0; k < 128; ++k)
        out[k] = kitKeySamples_[k];
}
