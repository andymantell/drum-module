package dev.drummodule.testing;

import android.media.midi.MidiDevice;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** Stands in for the native engine (no .so on the JVM) so MainActivity can be rendered. */
@Implements(className = "dev.drummodule.proto.NativeEngine")
public class ShadowNativeEngine {
    public static long hits;
    public static int note = -1, vel;

    @Implementation protected static void __staticInitializer__() {}
    @Implementation protected static boolean startAudio(int deviceId, int bufferBursts) { return true; }
    @Implementation protected static void stopAudio() {}
    @Implementation protected static String startUsbAudio(int fd, byte[] raw, int rate, int urbMicros, int urbCount, int minChannels, boolean midi, boolean probe) { return "stub"; }
    @Implementation protected static void stopUsbAudio() {}
    @Implementation protected static boolean usbActive() { return false; }
    @Implementation protected static boolean usbGone() { return false; }
    @Implementation protected static boolean usbMidiActive() { return false; }
    @Implementation protected static String usbReport() { return ""; }
    @Implementation protected static int currentDeviceId() { return -1; }
    @Implementation protected static void setBufferBursts(int bursts) {}
    @Implementation protected static String loadSfz(String path) { return null; }
    public static boolean[] keys = new boolean[128];
    @Implementation protected static boolean[] kitKeys() { return keys.clone(); }
    public static String[] samples = new String[128];
    @Implementation protected static String[] kitKeySamples() { return samples.clone(); }
    @Implementation protected static boolean openMidi(MidiDevice device, int port) { return true; }
    @Implementation protected static void closeMidi() {}
    @Implementation protected static void testHit(int n, int v) {}
    @Implementation protected static void resetStats() {}
    @Implementation protected static void setNoteMap(int a, int b) {}
    @Implementation protected static void resetNoteMap() {}
    @Implementation protected static void setHiHatSplit(int a, int b, int c) {}
    @Implementation protected static void setCcMap(int a, int b, boolean c) {}
    @Implementation protected static void resetCcMap() {}
    public static final int[] ccValues = new int[128];
    @Implementation protected static int ccValue(int cc) { return ccValues[cc & 0x7F]; }
    // Hi-hat pedal page.
    public static int[] hiHat = { -1, 0, 64, 0 };
    public static final java.util.Map<Integer, int[]> pedalZones = new java.util.HashMap<>();
    @Implementation protected static void setHiHatPedal(int cc, byte[] lut, int closedFrom) { hiHat[2] = closedFrom; }
    @Implementation protected static void setFootSplash(int kitNote, int windowMs) {}
    @Implementation protected static int[] hiHatState() { return hiHat.clone(); }
    @Implementation protected static int[] kitPedalZones(int kitNote) {
        int[] z = pedalZones.get(kitNote);
        return z == null ? new int[0] : z.clone();
    }
    @Implementation protected static long[] lastCc() { return new long[] { 0, -1, 0 }; }
    @Implementation protected static void setClickMode(boolean on) {}
    @Implementation protected static long[] lastHit() { return new long[] { hits, note, vel }; }
    // Velocity check: tests queue packed hits here (see NativeEngine.hitsSince).
    public static final java.util.List<Long> velocityHits = new java.util.ArrayList<>();
    public static int[] kitLayers = { 1, 26, 51, 77, 102 };
    @Implementation protected static void setVelocityMaps(byte[] maps) {}
    @Implementation protected static long[] hitsSince(long since) {
        int count = velocityHits.size();
        int from = (int) Math.max(0, Math.min(since, count));
        long[] out = new long[1 + count - from];
        out[0] = count;
        for (int i = from; i < count; i++) out[1 + i - from] = velocityHits.get(i);
        return out;
    }
    @Implementation protected static int[] kitVelocityLayers(int kitNote) { return kitLayers; }
    @Implementation protected static String stats() {
        return "Audio: AAudio, Shared, MMAP no, device id 3\nOutput latency (Oboe estimate): 21.4 ms\n(stubbed engine in a JVM test)";
    }
    @Implementation protected static void setCaptureActive(boolean on, int rate) {}
    @Implementation protected static void pushCapture(float[] s, int f) {}
    @Implementation protected static void setCaptureGain(float g) {}
    @Implementation protected static void setCaptureTargetMs(int ms) {}
    @Implementation protected static String captureStats() { return ""; }
    @Implementation protected static double[] captureInfo() { return new double[10]; }
    // Metronome: a running click on beat 2, so the screenshots show lit beats.
    @Implementation protected static void metronomeSetBpm(float bpm) {}
    @Implementation protected static void metronomeSetTimeSignature(int beats, int mask) {}
    @Implementation protected static void metronomeSetSound(int sound) {}
    @Implementation protected static void metronomeSetLevel(float level) {}
    @Implementation protected static void metronomeStart() {}
    @Implementation protected static void metronomeStop() {}
    @Implementation protected static void metronomeCountIn(int bars, boolean keep) {}
    @Implementation protected static float metronomeTap() { return 0f; }
    @Implementation protected static long[] metronomeState() { return new long[] { 1, 1, 6, 0, 0, 9600 }; }
    @Implementation protected static void loopSetSequence(float[] b, byte[] n, byte[] v, float len, int bpb, boolean rep, int id, int sw) { loopSeqId = id; }
    @Implementation protected static void loopStart() { loopRunning = true; }
    @Implementation protected static void loopStop() { loopRunning = false; }
    @Implementation protected static void loopSetNoteMap(byte[] m) {}
    @Implementation protected static void loopSetDynamics(float s) {}
    @Implementation protected static void loopSetClickAlong(boolean on) {}
    @Implementation protected static double[] loopState() { return new double[] { loopRunning ? 1 : 0, loopRunning ? 5.5 : 0, loopSeqId, 0 }; }
    @Implementation protected static long[] loopHitsSince(long since) { return new long[] { 0 }; }
    public static boolean loopRunning;
    public static int loopSeqId = -1;
    // Drum FX: a little gain reduction so the meter shows in screenshots.
    @Implementation protected static void fxSetCompressor(boolean on, float t, float r, float a, float rel, float m) {}
    @Implementation protected static void fxSetReverb(boolean on, int type, float size, float decay, float mix) {}
    @Implementation protected static void fxSetSend(int group, float level) {}
    @Implementation protected static void fxSetReverbImpulse(boolean on) {}
    @Implementation protected static void fxSetCompressorExtras(float mix, float hz) {}
    @Implementation protected static void fxSetLimiter(boolean on, float ceilingDb) {}
    @Implementation protected static float fxTakeLimiterReduction() { return 1.5f; }
    @Implementation protected static float fxBusPeakDb() { return -6f; }
    @Implementation protected static void mixSetComp(int c, boolean on, float t, float r, float a, float rel, float m) {}
    @Implementation protected static float mixTakeCompReduction(int c) { return c == 2 ? 4f : 0f; }
    @Implementation protected static void fxSetImpulseFile(String path) {}
    @Implementation protected static String fxImpulseStatus() { return ""; }
    @Implementation protected static float fxTakeGainReduction() { return 4.5f; }
    @Implementation protected static void setMasterVolume(float gain) {}
    // Kit mixer and routing: some level on the drums so the meters show.
    @Implementation protected static void mixSetChannel(int ch, float gain, float pan, boolean mute, boolean solo) {}
    @Implementation protected static void mixSetTune(int ch, float cents) {}
    @Implementation protected static void mixSetRoute(int ch, int dest, boolean alsoMain) {}
    @Implementation protected static void mixSetSourceRoute(int src, int dest, boolean alsoMain) {}
    @Implementation protected static void mixSetMainOutput(int first) {}
    @Implementation protected static int mixChannelsNeeded() { return 4; }
    @Implementation protected static void mixTakePeaks(float[] out) {
        float[] v = { 0.02f, 0.7f, 0.5f, 0.3f, 0.25f, 0.35f, 0.2f, 0.08f, 0.15f, 0f, 0.12f };
        for (int i = 0; i < out.length && i < v.length; i++) out[i] = v[i];
    }
    @Implementation protected static void setKitNoteChannels(byte[] t) {}
    @Implementation protected static String mixerState() { return "1:"; }
    @Implementation protected static int outputChannels() { return 2; }

    // Recording takes: a fake recorder/player so the Record card and Takes sheet render.
    public static boolean recording;
    public static long recFrames;
    public static long[] player = { 0, 0, 48000, 0, 0 };
    @Implementation protected static String recStart(String dir, int maxSeconds) { recording = true; return null; }
    @Implementation protected static void recStop() { recording = false; }
    @Implementation protected static double[] recStatus() {
        return new double[] { recording ? 1 : 0, 48000, recFrames, 0, 0.5, 0.2, 0.1, 10 };
    }
    @Implementation protected static String recMessage() { return ""; }
    @Implementation protected static String takeOpen(String[] stems) { player[0] = 1; player[4] = 48000L * 154; return null; }
    @Implementation protected static void takeClose() { player[0] = 0; player[1] = 0; }
    @Implementation protected static void takePlay() { player[1] = 1; }
    @Implementation protected static void takePause() { player[1] = 0; }
    @Implementation protected static void takeSeek(long frame) { player[3] = frame; }
    @Implementation protected static void takeSetGain(int stem, float gain) {}
    @Implementation protected static long[] takeStatus() { return player.clone(); }
    @Implementation protected static String takeExport(String d, String o, int f, float[] g) { return null; }
    @Implementation protected static String takeWriteMidi(String d, String o, byte[] t, double b, int r) { return null; }
    @Implementation protected static String takeRerender(String d, String o, String k, byte[] t, float[] fx, String ir) { return null; }
    @Implementation protected static float takeJobProgress() { return 0f; }
    @Implementation protected static void takeJobCancel() {}
}
