package dev.drummodule.proto;

import android.content.SharedPreferences;

/**
 * Setup > Hi-hat pedal settings: which CC the module sends for the pedal, the
 * raw values at fully open and fully closed, a curve between them, where the
 * hi-hat counts as closed, and the app-made foot splash. Saved in prefs and
 * pushed to the engine as a 128-entry raw-to-CC4 lookup table.
 *
 * CC4 in the app always runs 0 = open to 127 = closed (the e-kit convention).
 * Open and closed raw values may come in either order, so a pedal that sends
 * 127 when open is handled without a separate invert switch.
 */
final class HiHatSettings {
    static final int CURVE_LINEAR = 0, CURVE_LATE = 1, CURVE_EARLY = 2;
    static final String[] CURVE_NAMES = { "Linear", "Stays open longer", "Closes sooner" };
    static final int DEFAULT_CLOSED_FROM = 64;
    static final int DEFAULT_SPLASH_MS = 200;
    /** App pad note the splash plays (open hi-hat), run through the kit's note map. */
    static final int SPLASH_APP_NOTE = 46;

    private static final String PREF = "hiHatPedal"; // "cc,open,closed,curve,closedFrom,splashOn,splashMs,blend"

    private final SharedPreferences prefs;
    /** The pedal CC calibrated; -1 = not calibrated (the CC map from the preset applies). */
    int cc = -1;
    int openRaw = 0, closedRaw = 127;
    int curve = CURVE_LINEAR;
    int closedFrom = DEFAULT_CLOSED_FROM;
    boolean splashOn;
    int splashMs = DEFAULT_SPLASH_MS;
    /** Blend the kit's two recorded openings either side of the pedal at each hit (HatBlend.h). */
    boolean blend = true;

    /** prefs may be null for a throwaway instance that is never saved. */
    HiHatSettings(SharedPreferences prefs) {
        this.prefs = prefs;
        if (prefs != null) load();
    }

    boolean calibrated() {
        return cc >= 0 && openRaw != closedRaw;
    }

    /** CC4 (0 open .. 127 closed) for a raw pedal value, with the current calibration. */
    int map(int raw) {
        return map(raw, openRaw, closedRaw, curve);
    }

    static int map(int raw, int openRaw, int closedRaw, int curve) {
        if (openRaw == closedRaw) return raw >= closedRaw ? 127 : 0;
        double t = (raw - openRaw) / (double) (closedRaw - openRaw);
        t = Math.max(0, Math.min(1, t));
        if (curve == CURVE_LATE) t = t * t;
        else if (curve == CURVE_EARLY) t = 1 - (1 - t) * (1 - t);
        return (int) Math.round(t * 127);
    }

    /** Smallest raw travel position (0 = the open stop .. 1 = the closed stop) whose CC4 reaches cc4. */
    double travelFor(int cc4) {
        double t = Math.max(0, Math.min(127, cc4)) / 127.0;
        if (curve == CURVE_LATE) t = Math.sqrt(t);
        else if (curve == CURVE_EARLY) t = 1 - Math.sqrt(1 - t);
        return t;
    }

    byte[] lut() {
        byte[] l = new byte[128];
        for (int r = 0; r < 128; r++) l[r] = (byte) map(r);
        return l;
    }

    /** Pushes everything to the engine. splashKitNote is the loaded kit's note for the splash. */
    void apply(int splashKitNote) {
        NativeEngine.setHiHatPedal(calibrated() ? cc : -1, calibrated() ? lut() : null, closedFrom);
        NativeEngine.setFootSplash(splashOn ? splashKitNote : -1, splashMs);
        NativeEngine.setHiHatXfade(blend);
    }

    void reset() {
        cc = -1;
        openRaw = 0;
        closedRaw = 127;
        curve = CURVE_LINEAR;
        closedFrom = DEFAULT_CLOSED_FROM;
        splashOn = false;
        splashMs = DEFAULT_SPLASH_MS;
        blend = true;
    }

    void save() {
        if (prefs == null) return;
        prefs.edit().putString(PREF, cc + "," + openRaw + "," + closedRaw + "," + curve + "," + closedFrom + ","
                + (splashOn ? 1 : 0) + "," + splashMs + "," + (blend ? 1 : 0)).apply();
    }

    private void load() {
        String[] f = prefs.getString(PREF, "").split(",");
        if (f.length < 7) return;
        try {
            int[] v = new int[7];
            for (int i = 0; i < 7; i++) v[i] = Integer.parseInt(f[i].trim());
            cc = v[0] >= 0 && v[0] < 128 ? v[0] : -1;
            openRaw = clamp(v[1]);
            closedRaw = clamp(v[2]);
            curve = v[3] >= 0 && v[3] <= 2 ? v[3] : CURVE_LINEAR;
            closedFrom = Math.max(1, clamp(v[4]));
            splashOn = false; // app-made foot splash removed 2026-12-20 (can't work on the xD3)
            splashMs = Math.max(50, Math.min(1000, v[6]));
            blend = f.length < 8 || !f[7].trim().equals("0");
        } catch (NumberFormatException ignored) {
            reset();
        }
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(127, v));
    }
}
