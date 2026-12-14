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
            int urbCount, int firstChannel, boolean directMidi, boolean probeOnly);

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

    /** Opens the given output port of the device (data flowing from the device to us). */
    static native boolean openMidi(MidiDevice device, int portNumber);

    static native void closeMidi();

    static native void testHit(int note, int velocity);

    static native void resetStats();

    /** Incoming pad note padNote will play kit note kitNote. */
    static native void setNoteMap(int padNote, int kitNote);

    static native void resetNoteMap();

    /** Incoming padNote plays openNote or closedNote by hi-hat pedal (CC4) position; -1s remove it. */
    static native void setHiHatSplit(int padNote, int openNote, int closedNote);

    /** Incoming CC fromCc is passed on as toCc, optionally inverted (127 - value). */
    static native void setCcMap(int fromCc, int toCc, boolean invert);

    /** Resets CC mapping to identity and removes all hi-hat splits. */
    static native void resetCcMap();

    /** Last raw value received for this CC, or -1 if none yet. */
    static native int ccValue(int cc);

    /** {CC message count, last CC number or -1, last CC value}. */
    static native long[] lastCc();
    /** Latency test: pads play a short click instead of the kit. */
    static native void setClickMode(boolean on);

    /** {hit count, last pad note or -1, last velocity}. */
    static native long[] lastHit();

    static native String stats();

    // ---- Play-along: other apps' audio (playback capture) mixed into the output ----

    /** Call with true (and the capture rate) before the first push, false after the last. */
    static native void setCaptureActive(boolean on, int sampleRate);

    /** Interleaved stereo frames from the capture thread. */
    static native void pushCapture(float[] stereo, int frames);

    static native void setCaptureGain(float gain);

    /** How much captured audio to keep buffered (absorbs capture/output clock jitter). */
    static native void setCaptureTargetMs(int ms);

    static native String captureStats();

    /**
     * {active, input rate, buffer ms, target ms, rate trim ppm, input peak, mixed peak,
     * underruns, skips, dropped frames}. Peaks reset on each call: poll from one place.
     */
    static native double[] captureInfo();
}
