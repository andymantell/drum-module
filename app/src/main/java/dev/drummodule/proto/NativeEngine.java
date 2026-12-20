package dev.drummodule.proto;

import android.media.midi.MidiDevice;

/** Thin JNI wrapper around the C++ DrumEngine (Oboe + sfizz + AMidi). */
final class NativeEngine {
    static {
        System.loadLibrary("drumengine");
    }

    private NativeEngine() {}

    /** deviceId 0 lets Android pick the output (normally the USB interface when attached). */
    static native boolean startAudio(int deviceId, int bufferBursts);

    static native void stopAudio();

    /**
     * Starts the direct USB driver on an open UsbDeviceConnection's file descriptor
     * (which must stay open until stopUsbAudio). Stops the Oboe stream first, unless
     * probeOnly. Returns the setup report; usbActive() says whether it is streaming.
     */
    static native String startUsbAudio(int fd, byte[] rawDescriptors, int sampleRate, int urbMicros,
            int urbCount, int minChannels, boolean directMidi, boolean probeOnly);

    static native void stopUsbAudio();

    static native boolean usbActive();

    /** True once the driver has noticed the device was unplugged. */
    static native boolean usbGone();

    /** True while the direct USB driver is reading the interface's MIDI itself. */
    static native boolean usbMidiActive();

    static native String usbReport();

    /** Device id the stream is actually playing to, or -1 if stopped. */
    static native int currentDeviceId();

    static native void setBufferBursts(int bursts);

    /** Blocking. Returns null on success, otherwise an error message. */
    static native String loadSfz(String path);

    /** boolean[128]: true where the loaded kit has a note-on region for that MIDI note. */
    static native boolean[] kitKeys();

    /** String[128]: the sample file behind each kit note (loudest region), null where none. */
    static native String[] kitKeySamples();

    /** Opens the given output port of the device (data flowing from the device to us). */
    static native boolean openMidi(MidiDevice device, int portNumber);

    static native void closeMidi();

    static native void testHit(int note, int velocity);

    static native void resetStats();

    /** Incoming pad note padNote will play kit note kitNote. */
    static native void setNoteMap(int padNote, int kitNote);

    /**
     * Cymbal choke group of an incoming pad note (0 = none). Poly aftertouch on
     * a pad fades out every kit note played by pads in the same group. Cleared
     * by {@link #resetNoteMap()}.
     */
    static native void setChokeGroup(int padNote, int group);

    static native void resetNoteMap();

    /** Incoming padNote plays openNote or closedNote by hi-hat pedal (CC4) position; -1s remove it. */
    static native void setHiHatSplit(int padNote, int openNote, int closedNote);
    /** Kit note for the half-open band of every split (CC4 from closedFrom / 2), -1 = none. */
    static native void setHiHatHalfNote(int halfNote);
    /** Hi-hat blend on: each split-pad hit mixes the two kit openings either side of the pedal (HatBlend.h). */
    static native void setHiHatXfade(boolean on);
    /** The kit's second hi-hat openness CC (Salamander: 64, high = open), driven by the pedal; -1 = none. */
    static native void setHiHatAltCc(int cc, boolean highIsOpen);
    /** Synthesised hi-hat model bytes (assets/hats), or null = off. Returns null or an error. Not on the UI thread. */
    static native String setSynthHat(byte[] model);
    /**
     * Hybrid hi-hat: model bytes (assets/hats/*.hyb) and the kit's folder. Reads the kit's hi-hat recordings
     * from there, or plays the loaded kit's hi-hat through the engine and records it (the kit is silent for
     * those seconds). nulls = off. Returns null or an error. Not on the UI thread.
     */
    static native String setHybridHat(byte[] model, String kitDir);
    /** The hi-hat's openings as the engine plays them, open to closed: "pos(0..1000 of CLOSED FROM)|key|name" lines. */
    static native String hiHatLadder(int openKey, int halfKey, int closedKey);

    /** Incoming CC fromCc is passed on as toCc, optionally inverted (127 - value). */
    static native void setCcMap(int fromCc, int toCc, boolean invert);

    /** Resets CC mapping to identity and removes all hi-hat splits. */
    static native void resetCcMap();

    // ---- Hi-hat pedal (Setup > Hi-hat pedal) ----

    /**
     * Incoming CC pedalCc becomes CC4 through lut (128 bytes: raw value -> CC4, 127 = closed);
     * pedalCc -1 or a null lut turns that off. Hi-hat splits play closed from CC4 >= closedFrom.
     */
    static native void setHiHatPedal(int pedalCc, byte[] lut, int closedFrom);

    /** Splash made in the app when the pedal closes and snaps open within windowMs; kitNote -1 = off. */
    static native void setFootSplash(int kitNote, int windowMs);

    /** {last raw pedal CC value or -1, last CC4, closedFrom, app splashes played}. */
    static native int[] hiHatState();

    /** The loaded kit's CC4 zones on this kit note, packed lo << 8 | hi; empty if none. */
    static native int[] kitPedalZones(int kitNote);

    /** Last raw value received for this CC, or -1 if none yet. */
    static native int ccValue(int cc);

    /** {CC message count, last CC number or -1, last CC value}. */
    static native long[] lastCc();
    /** Latency test: pads play a short click instead of the kit. */
    static native void setClickMode(boolean on);

    /** {hit count, last pad note or -1, last velocity}. */
    static native long[] lastHit();

    static native String stats();

    // ---- Velocity check and scaling (Setup > Velocity) ----

    /** 128 x 128 bytes: maps[padNote * 128 + raw velocity] = velocity the kit gets. */
    static native void setVelocityMaps(byte[] maps);

    /**
     * {total hit count, then each pad hit since {@code since} (last 256 at most), oldest first,
     * packed as CC4 at the hit << 24 | padNote << 16 | raw velocity << 8 | played velocity}.
     * Pass the count back next time.
     */
    static native long[] hitsSince(long since);

    /** Sorted lovel values (velocity layer starts) of the loaded kit on this kit note; empty if none. */
    static native int[] kitVelocityLayers(int kitNote);

    // --- Metronome (sample-accurate click, mixed after the drums; works on both
    //     Oboe and the direct USB driver). Settings apply from the next buffer. ---

    /** Clicks per minute (one click per beat of the time signature), 20..300. */
    static native void metronomeSetBpm(float bpm);

    /** beatsPerBar 1..16; accentMask bit i = secondary accent on beat i (0-based). */
    static native void metronomeSetTimeSignature(int beatsPerBar, int accentMask);

    /** 0 woodblock, 1 beep, 2 cowbell. */
    static native void metronomeSetSound(int sound);

    /** 0..1. */
    static native void metronomeSetLevel(float level);

    /** Starts on beat 1 (restarts if already running). */
    static native void metronomeStart();

    static native void metronomeStop();

    /**
     * Plays {@code bars} bars from beat 1. When they end, count-ins finished (see
     * metronomeState) goes up at the frame where the next bar starts; the click then
     * stops unless keepRunning.
     */
    static native void metronomeCountIn(int bars, boolean keepRunning);

    /** Tap tempo: call on each tap. Returns the new BPM, or 0 if more taps are needed. */
    static native float metronomeTap();

    /**
     * {running 0/1, beat in bar (-1 none), total clicks, count-in clicks left,
     * count-ins finished, bpm x 100}.
     */
    static native long[] metronomeState();

    // --- Drum loops (Loops tab): a note sequence played through the kit at the
    //     metronome's tempo, sample-accurately, on both outputs. ---

    /**
     * Sets the sequence: event i plays app (GM) note notes[i] at velocity velocities[i],
     * beats[i] beats from the start. switchMode while playing: 0 = at the next bar line
     * from its start, 1 = at the next bar line keeping the bar count, 2 = now.
     */
    static native void loopSetSequence(float[] beats, byte[] notes, byte[] velocities, float lengthBeats,
            int beatsPerBar, boolean repeat, int id, int switchMode);

    /** Starts from the top at the next buffer (restarting a running click with it). */
    static native void loopStart();

    static native void loopStop();

    /** 128 bytes: app note -> kit note, (byte) 255 = silent with this kit. */
    static native void loopSetNoteMap(byte[] map);

    /** Velocity scale 0.3..1.5. */
    static native void loopSetDynamics(float scale);

    /** The click starts and stops with the loop. */
    static native void loopSetClickAlong(boolean on);

    /** {running 0/1, position in beats, playing sequence id, one-shot sequences finished}. */
    static native double[] loopState();

    /** {total loop notes played, then the app notes played since {@code since}}. */
    static native long[] loopHitsSince(long since);
    // ---- Play-along: other apps' audio (playback capture) mixed into the output ----

    /** Call with true (and the capture rate) before the first push, false after the last. */
    static native void setCaptureActive(boolean on, int sampleRate);

    /** Interleaved stereo frames from the capture thread. */
    static native void pushCapture(float[] stereo, int frames);

    static native void setCaptureGain(float gain);

    /** How much captured audio to keep buffered (absorbs capture/output clock jitter). */
    static native void setCaptureTargetMs(int ms);

    static native String captureStats();

    // Drum-bus FX (see DrumFx.h). Settings take effect at the next buffer.
    static native void fxSetCompressor(boolean on, float thresholdDb, float ratio, float attackMs, float releaseMs,
            float makeupDb);

    /** type: 0 Room, 1 Studio, 2 Hall, 3 Plate. size 0..1, decay = RT60 seconds, mix 0..1. */
    static native void fxSetReverb(boolean on, int type, float size, float decaySeconds, float mix);

    /** group: 1 kick, 2 snare, 3 toms, 4 cymbals. level 0..1. */
    static native void fxSetSend(int group, float level);

    /** Reverb source: true = the impulse response (fxSetImpulseFile), false = the algorithmic reverb. */
    static native void fxSetReverbImpulse(boolean on);

    /** Impulse-response .wav for the reverb ("" = none). Loads in the background. */
    static native void fxSetImpulseFile(String path);

    /** "" (no IR), "loading", "ready" or "error: ...". */
    static native String fxImpulseStatus();

    /** Drum-bus compressor: parallel mix 0..1 (1 = fully compressed), sidechain high-pass Hz (0 = off). */
    static native void fxSetCompressorExtras(float mix, float sidechainHz);

    /** Output limiter on the drums (instant attack, 80 ms release). */
    static native void fxSetLimiter(boolean on, float ceilingDb);

    /** Largest limiter gain reduction (dB, positive) since the last call. */
    static native float fxTakeLimiterReduction();

    /** The drums' recent loud peak in dBFS (holds, falls 0.5 dB/s; -120 = nothing played yet). */
    static native float fxBusPeakDb();

    /** Per-pad insert compressor on a mixer channel (before the fader). */
    static native void mixSetComp(int channel, boolean on, float thresholdDb, float ratio, float attackMs,
            float releaseMs, float makeupDb);

    /** Largest gain reduction (dB) of a channel's compressor since the last call. */
    static native float mixTakeCompReduction(int channel);

    /** Largest compressor gain reduction (dB, positive) since the last call. */
    static native float fxTakeGainReduction();

    /** Master volume: linear gain 0..1 on the whole output (drums, click, play-along). */
    static native void setMasterVolume(float gain);

    /**
     * {active, input rate, buffer ms, target ms, rate trim ppm, input peak, mixed peak,
     * underruns, skips, dropped frames}. Peaks reset on each call: poll from one place.
     */
    static native double[] captureInfo();

    // ---- Kit mixer and output routing (see KitMixer.h) ----

    /** Volume (linear gain, 1 = unity), pan (-1..1), mute and solo of a mixer channel. */
    static native void mixSetChannel(int channel, float gain, float pan, boolean mute, boolean solo);

    /** Tuning of a mixer channel in cents; applies to hits that start afterwards. */
    static native void mixSetTune(int channel, float cents);

    /**
     * Where a mixer channel goes: -1 = main mix, else a 0-based interface
     * channel (stereo pair from there), | 0x100 for that one output alone.
     * alsoMain keeps it in the main mix too.
     */
    static native void mixSetRoute(int channel, int dest, boolean alsoMain);

    /** Same, for the click (0) and the play-along audio (1). */
    static native void mixSetSourceRoute(int source, int dest, boolean alsoMain);

    /** First interface channel of the main mix (0 = outputs 1-2). */
    static native void mixSetMainOutput(int firstChannel);

    /** Interface channels the current routing needs. */
    static native int mixChannelsNeeded();

    /** Post-fader peak per mixer channel since the last call (linear). */
    static native void mixTakePeaks(float[] out);

    /** Mixer channel of each kit note (128 entries). */
    static native void setKitNoteChannels(byte[] channels);

    /** "1:", "0:reason" (tuning only) or "-1:reason" (no per-pad control) for the loaded kit. */
    static native String mixerState();

    /** Channels of the running output (0 when stopped). */
    static native int outputChannels();

    // ---- Recording takes (see take/TakeRecorder.h): drums, click and play-along as
    //      separate stems, recorded before master volume, plus every note/CC the kit got. ----

    /** Starts recording into dir (must exist). Returns null, or an error message. */
    static native String recStart(String dir, int maxSeconds);

    /** Stops and finishes the files (blocks briefly). */
    static native void recStop();

    /** {recording 0/1, sample rate, frames, dropped frames, peak drums, peak click, peak track, events}. */
    static native double[] recStatus();

    /** Why the last take ended by itself and/or what went wrong; "" if nothing. */
    static native String recMessage();

    /** Loads a take's stems {drums, click, track} for playback (null/missing entries skipped). */
    static native String takeOpen(String[] stemPaths);

    static native void takeClose();

    static native void takePlay();

    static native void takePause();

    static native void takeSeek(long frame);

    /** stem 0 drums, 1 click, 2 track; gain 0..2. */
    static native void takeSetGain(int stem, float gain);

    /** {loaded, playing, sample rate, position frames, length frames}. */
    static native long[] takeStatus();

    /** Blocking (worker thread). format: 0 WAV 24-bit, 1 FLAC 24-bit, 2 WAV 16, 3 FLAC 16. */
    static native String takeExport(String dir, String outPath, int format, float[] gains);

    /** Writes the take's hits as a MIDI file; table maps recorded kit notes to written notes (-1 drops). */
    static native String takeWriteMidi(String dir, String outPath, byte[] table, double bpm, int sampleRate);

    /** Blocking (worker thread). Renders the take's hits with another kit to outWav. */
    static native String takeRerender(String dir, String outWav, String kitPath, byte[] table, float[] fx,
            String impulsePath);

    /** 0..1 progress of the running export or re-render. */
    static native float takeJobProgress();

    static native void takeJobCancel();
}
