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
#include "KitMixer.h"
#include "SfzGroupRouting.h"
#include "Metronome.h"
#include "LoopPlayer.h"
#include "CaptureMixer.h"
#include "HatBlend.h"
#include "HybridHat.h"
#include "SynthHat.h"
#include "FilePlayer.h"
#include "MidiParser.h"
#include "usb/UsbAudioDriver.h"
#include "take/TakePlayer.h"
#include "take/TakeRecorder.h"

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
    // The sample file behind each of those notes ("" where none), for naming them.
    void kitKeySamples(std::string out[128]);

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
    // 127 = closed; closed from setHiHatPedal's closedFrom, default 64).
    // Pass -1 for both notes to remove the split.
    void setHiHatSplit(int padNote, int openNote, int closedNote);
    // Kit note for a half-open band on every split (kits with separate
    // tight / loose / open samples and no CC4 openness, e.g. SM Drums):
    // CC4 from half closedFrom up to closedFrom plays it. -1 = no band.
    void setHiHatHalfNote(int halfNote);
    // Hi-hat blend (HatBlend.h): each hit on a split pad mixes the kit's two
    // recorded openings either side of the pedal, for any kit, and hands over
    // from the last hit (fast if the hat closed since). Off = the kit's own
    // single sample per hit, chosen as mapNote does.
    void setHiHatXfade(bool on);
    // The kit's second hi-hat openness controller (Salamander: CC64 on its
    // closed key, high = open), driven from the pedal; -1 = none.
    void setHiHatAltCc(int cc, bool highIsOpen);
    // Synthesised hi-hat (SynthHat.h): a model file's bytes play the hi-hat
    // pads instead of the kit's hi-hat samples; null/0 turns it off. Builds
    // the model on the calling thread (not the audio thread). Returns an
    // error message, or "" when done.
    std::string setSynthHat(const uint8_t* data, size_t size);
    // Hybrid hi-hat (HybridHat.h): the kit's own hi-hat recordings, read from
    // kitDir (the folder of its .sfz), or, for a model that asks for it, recorded
    // by playing the loaded kit's hi-hat through the synth (a few seconds, with
    // the kit silent), reshaped to the model in the file.
    // Turns the synthesised hat off, and the other way round. null/0 = off.
    std::string setHybridHat(const uint8_t* data, size_t size, const std::string& kitDir);
    bool synthHatOn() const { return synthHatOn_.load(std::memory_order_relaxed); }
    // CC mapping: incoming CC fromCc is passed on as toCc, optionally inverted
    // (value -> 127 - value). Used to turn a module's pedal CC into CC4.
    void setCcMap(int fromCc, int toCc, bool invert);
    void resetCcMap(); // also removes all hi-hat splits

    // Hi-hat pedal calibration (Setup > Hi-hat pedal). When pedalCc >= 0,
    // incoming CC pedalCc is turned into CC4 through lut (128 entries, raw
    // value -> CC4, 0 = open, 127 = closed) instead of the CC map. pedalCc -1
    // turns the calibration off. closedFrom is where hi-hat splits switch to
    // the closed note (CC4 >= closedFrom), calibrated or not.
    void setHiHatPedal(int pedalCc, const uint8_t* lut, int closedFrom);
    // App-made foot splash: when CC4 reaches closedFrom and then drops back
    // below closedFrom - kSplashDrop within windowMs, play kitNote. -1 = off.
    void setFootSplash(int kitNote, int windowMs);
    // {last raw value of the pedal CC (-1 none), last CC4, closedFrom, splashes played}.
    void hiHatState(int out[4]) const;
    // CC4 ranges (lo << 8 | hi) that the loaded kit's regions on kitNote are limited to.
    std::vector<uint16_t> kitPedalZones(int kitNote);
    // The hi-hat's openings as the engine plays them, open to closed, one per
    // line: "pos (0..1000 of CLOSED FROM)|kit key|name". Empty = no ladder.
    std::string hiHatLadder(int openKey, int halfKey, int closedKey);
    static constexpr int kSplashDrop = 24;
    int ccValue(int cc) const { return ccIn_[cc & 0x7F].load(std::memory_order_relaxed); }
    void lastHit(int64_t& count, int& note, int& velocity) const;

    // Velocity scaling: the incoming pad note's velocity v (1..127) plays as
    // maps[padNote * 128 + v]. maps must hold 128 * 128 bytes; 0 entries mean 1.
    void setVelocityMaps(const uint8_t* maps);
    // Every pad hit since `since` (at most the last kHitLogSize), oldest first,
    // packed as CC4 at the hit << 24 | padNote << 16 | raw velocity << 8 |
    // played velocity. Returns
    // the total hit count, to pass as `since` next time.
    int64_t hitsSince(int64_t since, std::vector<uint32_t>& out) const;
    static constexpr int kHitLogSize = 256;
    // Sorted lovel values (1..127) of the loaded kit's layers on kitNote.
    std::vector<uint8_t> kitVelocityLayers(int kitNote);
    void lastCc(int64_t& count, int& cc, int& value) const;

    // Metronome (click track), mixed after the drums. Its setters are
    // thread-safe; see Metronome.h.
    Metronome& metronome() { return metronome_; }
    // Drum loops (Loops tab), played through the kit at the metronome's
    // tempo. Thread-safe from the UI side; see LoopPlayer.h.
    LoopPlayer& loops() { return loops_; }
    // Drum-bus effects (compressor, reverb with per-group sends). Setters are
    // thread-safe; see DrumFx.h.
    DrumFx& fx() { return fx_; }
    // Kit mixer (per-pad volume, pan, mute/solo) and output routing of pads,
    // click and play-along. Setters are thread-safe; see KitMixer.h.
    KitMixer& mixer() { return mixer_; }
    // Which mixer channel each kit note (the note the loaded kit plays, after
    // the kit's note map) belongs to. 128 entries. Takes effect on the next
    // audio block.
    void setKitNoteChannels(const uint8_t channels[128]);
    // Per-channel tuning in cents (applies to hits that start afterwards).
    void setChannelTune(int channel, float cents);
    // Whether the loaded kit's pads have their own mixer channels (1), can
    // only be retuned (0), or neither (-1), with the reason.
    int mixerState(std::string& why);
    // Interface channels of the running output (2 for phone audio, the
    // interface's channel count for direct USB, 0 when stopped).
    int outputChannels() const { return outputChannels_.load(std::memory_order_relaxed); }
    // Master volume, 0..1 linear gain on the whole output. Thread-safe.
    void setMasterVolume(float gain) { masterGain_.store(std::max(0.0f, std::min(gain, 1.0f)), std::memory_order_relaxed); }
    // Audio captured from other apps (playback capture), mixed into the output.
    CaptureMixer& capture() { return capture_; }
    std::string captureStatsText();
    // Recording takes (stems + events, see take/TakeRecorder.h) and playing
    // them back through the output. Both are thread-safe from the UI side.
    TakeRecorder& recorder() { return recorder_; }
    TakePlayer& takePlayer() { return takePlayer_; }
    // The kit mixer channel of each kit note (for re-rendering takes).
    void kitNoteChannels(uint8_t out[128]) const
    {
        for (int n = 0; n < 128; ++n)
            out[n] = noteChannel_[size_t(n)].load(std::memory_order_relaxed);
    }
    // A song file played by the app (play-along from files), mixed in like
    // the capture. Setters are thread-safe; see FilePlayer.h.
    FilePlayer& filePlayer() { return filePlayer_; }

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
            const int pedal = hhPedal_.load(std::memory_order_relaxed);
            const int closedFrom = hhClosedFrom_.load(std::memory_order_relaxed);
            if (pedal >= closedFrom)
                return hhClosed_[n].load(std::memory_order_relaxed);
            const int half = hhHalf_.load(std::memory_order_relaxed);
            return half >= 0 && pedal >= closedFrom / 2 ? half : open;
        }
        return noteMap_[n].load(std::memory_order_relaxed);
    }
    static constexpr int kHiHatClosedFrom = 64; // default for hhClosedFrom_
    void footSplashCheck(int cc4);

    static constexpr int kMaxBlock = 1024;

    // Guarded by synthMutex_. The audio callback only ever try_locks it.
    sfz::Sfizz synth_;
    float synthRate_ = 48000.0f; // the rate synth_ renders at (guarded by synthMutex_)
    std::mutex synthMutex_;
    std::string kitPath_;
    std::mutex kitKeysMutex_;
    std::array<bool, 128> kitKeys_ {};
    std::array<std::string, 128> kitKeySamples_ {};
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
    FilePlayer filePlayer_;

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
    std::atomic<int> hhClosedFrom_ { kHiHatClosedFrom };
    std::atomic<int> hhHalf_ { -1 };                    // half-open kit note, -1 = none
    std::atomic<bool> hhXfade_ { false };
    int hhXfadeLastPedal_ = -1;                         // audio thread only
    static constexpr int kXfadeChokeMargin = 8;
    static constexpr float kXfadeChokeSeconds = 0.05f;
    static constexpr float kXfadeHandOverSeconds = 0.15f;
    HatBlend hatBlend_;                                 // guarded by synthMutex_
    std::unique_ptr<SynthHatModel> synthHatModel_;      // guarded by synthMutex_
    SynthHat synthHat_;                                 // guarded by synthMutex_
    std::atomic<bool> synthHatOn_ { false };
    std::unique_ptr<HybridHatModel> hybridHatModel_;    // guarded by synthMutex_
    HybridHat hybridHat_;                               // guarded by synthMutex_
    bool modelHatActive() const;                        // audio thread, synth locked
    void modelHatHit(float openness, int velocity, float handOverSeconds, bool ringOn = false);
    void modelHatChoke(float seconds);
    bool playSynthHat(int pad, int velocity);           // audio thread, synth locked
    void synthHatTestHit(int kitNote, int velocity);    // audio thread, synth locked
    HatBlend hatBlendUi_;                               // copy for the UI, guarded by layersMutex_
    std::atomic<int> hhAltCc_ { -1 };
    std::atomic<bool> hhAltHighOpen_ { true };
    bool playBlendedHat(int pad, int velocity);         // audio thread
    std::atomic<int> pedalCc_ { -1 };                   // calibrated pedal CC, -1 = off
    std::atomic<int> pedalRaw_ { -1 };
    std::array<std::atomic<uint8_t>, 128> pedalLut_ {};
    std::atomic<int> splashNote_ { -1 };
    std::atomic<int> splashWindowMs_ { 200 };
    std::atomic<int64_t> splashes_ { 0 };
    int64_t closedAtNs_ = -1;                           // audio thread: when CC4 last reached closed
    bool splashArmed_ = false;
    std::array<std::vector<uint16_t>, 128> kitZones_;   // guarded by layersMutex_
    std::atomic<int64_t> ccMessages_ { 0 };
    std::atomic<bool> clickMode_ { false };
    std::atomic<bool> pendingClick_ { false };
    std::vector<float> left_, right_;
    std::array<std::vector<float>, 2 * KitMixer::kNumChannels> padBufs_;
    std::array<std::vector<float>, 2 * DrumFx::kNumGroups> groupBufs_;
    std::vector<float> sourceBuf_; // interleaved stereo, kMaxBlock frames
    KitMixer mixer_;
    // Region routing/tuning. kitRegions_ is guarded by synthMutex_; the
    // tables are atomics written by the UI and applied by whoever holds the
    // synth lock when regionsDirty_ is set.
    KitRegions kitRegions_;
    std::array<std::atomic<uint8_t>, 128> noteChannel_ {};
    std::array<std::atomic<float>, KitMixer::kNumChannels> tuneCents_ {};
    std::atomic<bool> regionsDirty_ { false };
    int applyRegionsLocked(); // returns the regions not on channel 0
    std::atomic<int> outputChannels_ { 0 };
    DrumFx fx_;
    std::atomic<float> masterGain_ { 1.0f };
    float masterNow_ = 1.0f; // audio thread
    Metronome metronome_;
    LoopPlayer loops_;
    TakeRecorder recorder_;
    TakePlayer takePlayer_;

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
