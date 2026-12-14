package dev.drummodule.proto;

/** JNI for the engine's song-file player (FilePlayer.h): play-along from files. */
final class SongNative {
    static {
        System.loadLibrary("drumengine");
    }

    private SongNative() {}

    static final int STOPPED = 0, COUNTING_IN = 1, PLAYING = 2;

    // ---- Loading (one loader thread at a time). PCM is 16-bit interleaved stereo. ----
    static native void beginLoad(int sampleRate, long expectedFrames);

    /** Returns false once the 15-minute limit is reached (the rest is dropped). */
    static native boolean append(short[] stereo, int frames);

    /** Puts the decoded song in the player (stopped, at 0). Returns its length in seconds, 0 if empty. */
    static native double finishLoad();

    static native void cancelLoad();

    static native void unload();

    // ---- Transport (applied at the engine's next buffer). ----
    static native void play();

    /** Starts on the exact frame the metronome's count-in ends. */
    static native void playAfterCountIn();

    static native void pause();

    static native void seek(double seconds);

    /** Loops between a and b (seconds); ignored while b - a < 0.2 s. */
    static native void setLoop(boolean on, double a, double b);

    /** 0.5..1.25, pitch unchanged. */
    static native void setSpeed(float speed);

    static native void setGain(float gain);

    /** {transport, position s, duration s, speed, peak since last call, times played to the end}. */
    static native double[] state();

    /** Peak level 0..1 of each of `buckets` slices of the song. */
    static native float[] waveform(int buckets);
}
