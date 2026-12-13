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

    /** Latency test: pads play a short click instead of the kit. */
    static native void setClickMode(boolean on);

    /** {hit count, last pad note or -1, last velocity}. */
    static native long[] lastHit();

    static native String stats();
}
