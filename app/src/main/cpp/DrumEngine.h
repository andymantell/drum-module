#pragma once

#include <amidi/AMidi.h>
#include <oboe/Oboe.h>
#include <sfizz.hpp>

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "DrumFx.h"
#include "Metronome.h"
#include "CaptureMixer.h"
#include "MidiParser.h"
#include "usb/UsbAudioDriver.h"

// Single-producer / single-consumer queue for note events triggered from the
// UI ("Test hit" button). Lock-free so the audio callback never blocks.
class TestHitQueue {
public:
    bool push(uint8_t note, uint8_t velocity, int64_t timeNs)
    {
        const uint32_t w = write_.load(std::memory_order_relaxed);
        const uint32_t next = (w + 1) % kSize;
        if (next == read_.load(std::memory_order_acquire))
            return false;
        items_[w] = { note, velocity, timeNs };
        write_.store(next, std::memory_order_release);
        return true;
    }
    template <typename F>
    void drain(F&& f)
    {
        uint32_t r = read_.load(std::memory_order_relaxed);
        while (r != write_.load(std::memory_order_acquire)) {
            f(items_[r]);
            r = (r + 1) % kSize;
            read_.store(r, std::memory_order_release);
        }
    }
    struct Item {
        uint8_t note;
        uint8_t velocity;
        int64_t timeNs;
    };

private:
    static constexpr uint32_t kSize = 64;
    std::array<Item, kSize> items_ {};
    std::atomic<uint32_t> write_ { 0 };
    std::atomic<uint32_t> read_ { 0 };
};

class DrumEngine : public oboe::AudioStreamDataCallback,
                   public oboe::AudioStreamErrorCallback {
public:
    DrumEngine();
    ~DrumEngine() override;

    // Audio. deviceId 0 = let Android choose (normally the USB interface when
    // one is attached). bufferBursts = how many hardware bursts to buffer.
    bool startAudio(int deviceId, int bufferBursts);
    void stopAudio();
    int currentDeviceId();
    void setBufferBursts(int bursts);

    // Direct USB output, bypassing Android's audio stack. fd is a usbfs file
    // descriptor (owned by the caller, must stay open until stopUsbAudio).
    // Stops the Oboe stream first. Returns true if streaming started; the
    // setup log is available from usbReport() either way.
    bool startUsbAudio(int fd, std::vector<uint8_t> descriptors, const UsbAudioOptions& options);
    void stopUsbAudio();
    bool usbActive();
    bool usbGone();
    bool usbMidiActive();
    std::string usbReport();

    // Loads an .sfz file. Blocks until sfizz has parsed it and preloaded the
    // sample heads; audio outputs silence meanwhile. Returns "" on success.
    std::string loadSfz(const std::string& path);
    // Which MIDI notes the loaded kit has note-on regions for (all false if no kit).
    void kitKeys(bool out[128]);

    // MIDI. The AMidiDevice is created by the JNI layer from a Java MidiDevice.
    bool openMidi(AMidiDevice* device, int portNumber);
    void closeMidi();

    void testHit(int note, int velocity);

    // Pad mapping: incoming note padNote plays kit note kitNote.
    void setNoteMap(int padNote, int kitNote);
    void resetNoteMap();
    // Cymbal choke group of an incoming pad note (0 = none: aftertouch on it
    // chokes only its own kit note). Poly aftertouch on a pad chokes every
    // kit note played by pads in the same group (bow, edge and bell of one
    // cymbal), whatever the kit maps them to.
    void setChokeGroup(int padNote, int group);
    // Hi-hat split: incoming padNote plays openNote or closedNote depending on
    // the current hi-hat pedal position (CC4 after CC mapping, 0 = open,
    // 127 = closed). Pass -1 for both notes to remove the split.
    void setHiHatSplit(int padNote, int openNote, int closedNote);
    // CC mapping: incoming CC fromCc is passed on as toCc, optionally inverted
    // (value -> 127 - value). Used to turn a module's pedal CC into CC4.
    void setCcMap(int fromCc, int toCc, bool invert);
    void resetCcMap(); // also removes all hi-hat splits
    int ccValue(int cc) const { return ccIn_[cc & 0x7F].load(std::memory_order_relaxed); }
    void lastHit(int64_t& count, int& note, int& velocity) const;

    // Velocity scaling: the incoming pad note's velocity v (1..127) plays as
    // maps[padNote * 128 + v]. maps must hold 128 * 128 bytes; 0 entries mean 1.
    void setVelocityMaps(const uint8_t* maps);
    // Every pad hit since `since` (at most the last kHitLogSize), oldest first,
    // packed as padNote << 16 | raw velocity << 8 | played velocity. Returns
    // the total hit count, to pass as `since` next time.
    int64_t hitsSince(int64_t since, std::vector<uint32_t>& out) const;
    static constexpr int kHitLogSize = 256;
    // Sorted lovel values (1..127) of the loaded kit's layers on kitNote.
    std::vector<uint8_t> kitVelocityLayers(int kitNote);
    void lastCc(int64_t& count, int& cc, int& value) const;

    // Metronome (click track), mixed after the drums. Its setters are
    // thread-safe; see Metronome.h.
    Metronome& metronome() { return metronome_; }
    // Drum-bus effects (compressor, reverb with per-group sends). Setters are
    // thread-safe; see DrumFx.h.
    DrumFx& fx() { return fx_; }
    // Master volume, 0..1 linear gain on the whole output. Thread-safe.
    void setMasterVolume(float gain) { masterGain_.store(std::max(0.0f, std::min(gain, 1.0f)), std::memory_order_relaxed); }
    // Audio captured from other apps (playback capture), mixed into the output.
    CaptureMixer& capture() { return capture_; }
    std::string captureStatsText();

    // Latency test: pads play a short click instead of the kit.
    void setClickMode(bool on) { clickMode_ = on; }
    void resetStats();
    std::string statsText();

    // Oboe callbacks
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    bool openStreamLocked();
    // The whole real-time block: MIDI in, render, stats. Shared by the Oboe
    // callback and the USB driver's audio thread (never both at once).
    void renderAudio(float* out, int numFrames, int channels, int sampleRate);
    void pollMidi(int64_t nowNs);
    void handleMidi(const MidiMessage& m);
    void chokeCymbal(int padNote, int value);
    static constexpr float kChokeSeconds = 0.1f;
    int mapNote(int note) const
    {
        const int n = note & 0x7F;
        const int open = hhOpen_[n].load(std::memory_order_relaxed);
        if (open < 128) {
            return hhPedal_.load(std::memory_order_relaxed) >= kHiHatClosedFrom
                ? hhClosed_[n].load(std::memory_order_relaxed) : open;
        }
        return noteMap_[n].load(std::memory_order_relaxed);
    }
    static constexpr int kHiHatClosedFrom = 64;

    static constexpr int kMaxBlock = 1024;

    // Guarded by synthMutex_. The audio callback only ever try_locks it.
    sfz::Sfizz synth_;
    std::mutex synthMutex_;
    std::string kitPath_;
    std::mutex kitKeysMutex_;
    std::array<bool, 128> kitKeys_ {};
    std::string kitInfo_;

    // Audio stream. streamMutex_ guards open/close and stats reads.
    std::mutex streamMutex_;
    std::shared_ptr<oboe::AudioStream> stream_;
    int requestedDeviceId_ = 0;
    std::atomic<int> bufferBursts_ { 2 };
    std::atomic<bool> wantAudio_ { false };
    std::atomic<int> streamRestarts_ { 0 };

    // MIDI. midiMutex_ guards device/port lifetime; callback try_locks it.
    std::mutex midiMutex_;
    AMidiDevice* midiDevice_ = nullptr;
    AMidiOutputPort* midiPort_ = nullptr;
    MidiParser parser_;

    // Direct USB driver. usbMutex_ guards the pointer (start/stop/stats).
    std::mutex usbMutex_;
    std::unique_ptr<UsbAudioDriver> usb_;
    std::string usbLastReport_;
    bool usbRateApplied_ = false;
    // MIDI read by the USB driver, handed over on its audio thread.
    std::array<MidiMessage, 64> directMidi_ {};
    int directMidiCount_ = 0;

    CaptureMixer capture_;

    TestHitQueue testHits_;
    std::array<std::atomic<uint8_t>, 128> noteMap_ {};
    std::array<std::atomic<uint8_t>, 128> hhOpen_ {};   // 255 = no split
    std::array<std::atomic<uint8_t>, 128> hhClosed_ {};
    std::array<std::atomic<uint8_t>, 128> chokeGroup_ {};
    std::array<std::atomic<uint8_t>, 128> ccMap_ {};    // target CC, bit 7 = invert
    std::array<std::atomic<int>, 128> ccIn_ {};         // last raw value per incoming CC (-1 = never)
    std::array<std::array<std::atomic<uint8_t>, 128>, 128> velMap_ {}; // [pad note][raw] -> played
    std::array<std::atomic<uint32_t>, kHitLogSize> hitLog_ {};
    std::atomic<int64_t> hitLogCount_ { 0 };
    std::mutex layersMutex_;
    std::array<std::vector<uint8_t>, 128> kitLayers_;
    std::atomic<int> hhPedal_ { 0 };                    // last CC4 value sent to sfizz
    std::atomic<int64_t> ccMessages_ { 0 };
    std::atomic<bool> clickMode_ { false };
    std::atomic<bool> pendingClick_ { false };
    std::vector<float> left_, right_;
    std::array<std::vector<float>, 2 * DrumFx::kNumGroups> groupBufs_;
    DrumFx fx_;
    std::atomic<float> masterGain_ { 1.0f };
    float masterNow_ = 1.0f; // audio thread
    Metronome metronome_;

    // Stats written by the audio thread, read by the UI thread.
    std::atomic<int64_t> callbacks_ { 0 };
    std::atomic<int64_t> midiMessages_ { 0 };
    std::atomic<int64_t> notesOn_ { 0 };
    std::atomic<int64_t> droppedWhileLoading_ { 0 };
    std::atomic<int> lastNote_ { -1 };
    std::atomic<int> lastVelocity_ { 0 };
    std::atomic<int> lastChannel_ { 0 };
    std::atomic<int> lastCc_ { -1 };
    std::atomic<int> lastCcValue_ { 0 };
    // Poly aftertouch (cymbal choke) received, and what it did.
    std::atomic<int64_t> chokeMessages_ { 0 };
    std::atomic<int> lastChokeNote_ { -1 };
    std::atomic<int> lastChokeValue_ { 0 };
    std::atomic<int> lastChokeVoices_ { 0 };
    std::atomic<int> activeVoices_ { 0 };
    // MIDI wait = time from Android timestamping the incoming MIDI bytes to
    // the audio callback handing the note to sfizz (microseconds).
    std::atomic<int64_t> midiWaitLastUs_ { 0 };
    std::atomic<int64_t> midiWaitMaxUs_ { 0 };
    std::atomic<int64_t> midiWaitSumUs_ { 0 };
    std::atomic<int64_t> midiWaitCount_ { 0 };
    // Callback load = render time / buffer duration (per mille).
    std::atomic<int> loadLastPm_ { 0 };
    std::atomic<int> loadMaxPm_ { 0 };
    std::atomic<int> lastCallbackFrames_ { 0 };
};
