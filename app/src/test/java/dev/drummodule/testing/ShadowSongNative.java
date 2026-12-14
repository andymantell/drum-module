package dev.drummodule.testing;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** Stands in for the native song-file player in JVM tests. */
@Implements(className = "dev.drummodule.proto.SongNative")
public class ShadowSongNative {
    public static double position = 70.0, duration = 214.0;

    @Implementation protected static void __staticInitializer__() {}
    @Implementation protected static void beginLoad(int rate, long frames) {}
    @Implementation protected static boolean append(short[] s, int frames) { return true; }
    @Implementation protected static double finishLoad() { return duration; }
    @Implementation protected static void cancelLoad() {}
    @Implementation protected static void unload() {}
    @Implementation protected static void play() {}
    @Implementation protected static void playAfterCountIn() {}
    @Implementation protected static void pause() {}
    @Implementation protected static void seek(double s) {}
    @Implementation protected static void setLoop(boolean on, double a, double b) {}
    @Implementation protected static void setSpeed(float s) {}
    @Implementation protected static void setGain(float g) {}
    @Implementation protected static double[] state() { return new double[] {0, position, duration, 0.8, 0, 0}; }
    @Implementation protected static float[] waveform(int buckets) {
        // A song-like shape: quiet intro, verses and louder choruses.
        float[] w = new float[buckets];
        long s = 7;
        for (int i = 0; i < buckets; i++) {
            double t = i / (double) buckets;
            double env = t < 0.06 ? 0.25 : ((int) (t * 8) % 2 == 1 ? 0.9 : 0.6);
            if (t > 0.95) env *= (1 - t) / 0.05;
            s = s * 6364136223846793005L + 1442695040888963407L;
            double r = ((s >>> 33) & 0xFFFF) / 65535.0;
            w[i] = (float) Math.min(1, env * (0.55 + 0.45 * r));
        }
        return w;
    }
}
