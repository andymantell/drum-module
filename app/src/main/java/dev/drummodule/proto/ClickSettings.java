package dev.drummodule.proto;

import android.content.SharedPreferences;

/**
 * Metronome settings as the UI shows them (the mockup's Click tab), saved in
 * prefs and pushed to the native engine. One instance per activity.
 */
final class ClickSettings {
    /** Time signatures offered: label, clicks per bar, secondary accent mask. */
    static final String[] SIGNATURES = { "4/4", "3/4", "6/8", "7/8" };
    private static final int[] BEATS = { 4, 3, 6, 7 };
    // 6/8 felt in two (accent on beat 4); 7/8 as 2+2+3 (accents on 3 and 5).
    private static final int[] ACCENTS = { 0, 0, 1 << 3, (1 << 2) | (1 << 4) };

    /** Same order as Metronome::Sound in the engine. */
    static final String[] SOUNDS = { "Woodblock", "Beep", "Cowbell" };

    static final int MIN_BPM = 40, MAX_BPM = 240;

    private static final String P_BPM = "clickBpm", P_SIG = "clickSig", P_SOUND = "clickSound",
            P_LEVEL = "clickLevel", P_COUNT_IN = "clickCountIn";

    private final SharedPreferences prefs;
    int bpm;
    int signature; // index into SIGNATURES
    int sound;     // index into SOUNDS
    int level;     // 0..100
    boolean countIn;

    ClickSettings(SharedPreferences prefs) {
        this.prefs = prefs;
        // Defaults from the mockup.
        bpm = clamp(prefs.getInt(P_BPM, 96), MIN_BPM, MAX_BPM);
        signature = clamp(prefs.getInt(P_SIG, 0), 0, SIGNATURES.length - 1);
        sound = clamp(prefs.getInt(P_SOUND, 0), 0, SOUNDS.length - 1);
        level = clamp(prefs.getInt(P_LEVEL, 70), 0, 100);
        countIn = prefs.getBoolean(P_COUNT_IN, true);
    }

    /** Pushes every setting to the engine (call once at start-up). */
    void applyAll() {
        NativeEngine.metronomeSetBpm(bpm);
        NativeEngine.metronomeSetTimeSignature(BEATS[signature], ACCENTS[signature]);
        NativeEngine.metronomeSetSound(sound);
        NativeEngine.metronomeSetLevel(level / 100f);
    }

    int beatsPerBar() {
        return BEATS[signature];
    }

    void setBpm(int v) {
        bpm = clamp(v, MIN_BPM, MAX_BPM);
        NativeEngine.metronomeSetBpm(bpm);
        save();
    }

    void setSignature(int index) {
        signature = clamp(index, 0, SIGNATURES.length - 1);
        NativeEngine.metronomeSetTimeSignature(BEATS[signature], ACCENTS[signature]);
        save();
    }

    void setSound(int index) {
        sound = clamp(index, 0, SOUNDS.length - 1);
        NativeEngine.metronomeSetSound(sound);
        save();
    }

    void setLevel(int v) {
        level = clamp(v, 0, 100);
        NativeEngine.metronomeSetLevel(level / 100f);
        save();
    }

    void setCountIn(boolean on) {
        countIn = on;
        save();
    }

    /** Tap tempo. Returns true if the tempo changed. */
    boolean tap() {
        float b = NativeEngine.metronomeTap();
        if (b <= 0) return false;
        // The engine allows 20..300; keep it within the UI's range.
        setBpm(Math.round(b));
        return true;
    }

    /** Engine state: running, beat in bar (-1 none), total clicks, count-in left, count-ins done. */
    static long[] state() {
        return NativeEngine.metronomeState();
    }

    private void save() {
        prefs.edit().putInt(P_BPM, bpm).putInt(P_SIG, signature).putInt(P_SOUND, sound)
                .putInt(P_LEVEL, level).putBoolean(P_COUNT_IN, countIn).apply();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
