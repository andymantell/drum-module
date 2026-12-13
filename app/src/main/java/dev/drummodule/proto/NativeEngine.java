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

    static native void setBufferBursts(int bursts);

    /** Blocking. Returns null on success, otherwise an error message. */
    static native String loadSfz(String path);

    /** Opens the given output port of the device (data flowing from the device to us). */
    static native boolean openMidi(MidiDevice device, int portNumber);

    static native void closeMidi();

    static native void testHit(int note, int velocity);

    static native void resetStats();

    static native String stats();
}
