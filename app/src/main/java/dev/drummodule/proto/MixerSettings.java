package dev.drummodule.proto;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The kit mixer: volume, pan, tuning and mute per pad, saved per kit (solo is
 * not saved). Channel numbers are the engine's (KitMixer::Channel); apply()
 * pushes everything to the native engine.
 */
final class MixerSettings {
    /** Engine channel order: KitMixer::Channel. */
    static final int OTHER = 0, KICK = 1, SNARE = 2, TOM1 = 3, TOM2 = 4, FLOOR = 5, HIHAT = 6, PEDAL = 7,
            CRASH1 = 8, CRASH2 = 9, RIDE = 10, COUNT = 11;
    static final String[] NAMES = { "Other sounds", "Kick", "Snare", "Tom 1", "Tom 2", "Floor tom", "Hi-hat",
            "Hi-hat pedal", "Crash 1", "Crash 2", "Ride" };
    /** PadStageView pad id of each channel (null for Other). */
    static final String[] PAD_IDS = { null, "kick", "snare", "tom1", "tom2", "floor", "hh", "pedal", "crash",
            "crash2", "ride" };
    /** Order the mixer and outputs pages list channels in. */
    static final int[] DISPLAY_ORDER = { KICK, SNARE, TOM1, TOM2, FLOOR, HIHAT, PEDAL, CRASH1, CRASH2, RIDE, OTHER };

    static final float VOL_MIN = -30f, VOL_MAX = 6f; // dB; VOL_MIN means off
    static final float TUNE_RANGE = 12f;             // semitones each way

    final float[] volume = new float[COUNT]; // dB
    final int[] pan = new int[COUNT];        // -100 (left) .. 100 (right)
    final float[] tune = new float[COUNT];   // semitones
    final boolean[] mute = new boolean[COUNT];
    final boolean[] solo = new boolean[COUNT];
    // Per-pad insert compressor.
    final boolean[] compOn = new boolean[COUNT];
    final float[] compThr = new float[COUNT];     // dB
    final float[] compRatio = new float[COUNT];
    final float[] compAttack = new float[COUNT];  // ms
    final float[] compRelease = new float[COUNT]; // ms
    final float[] compMakeup = new float[COUNT];  // dB

    private static final String P_KIT_PREFIX = "mix:", P_DEFAULT = "mix:default";
    private final SharedPreferences prefs;
    private String kitKey = P_DEFAULT;

    MixerSettings(SharedPreferences prefs) {
        this.prefs = prefs;
        load(P_DEFAULT);
    }

    static int channelForPad(String padId) {
        for (int c = 1; c < COUNT; c++) if (PAD_IDS[c].equals(padId)) return c;
        return OTHER;
    }

    /**
     * Mixer channel of each note the loaded kit plays: every pad's notes
     * (PadStageView.PADS), passed through the kit's note map (app note to kit
     * note). Everything else is Other.
     */
    static byte[] noteChannels(int[] kitNoteMap) {
        byte[] t = new byte[128];
        for (PadStageView.Pad p : PadStageView.PADS) {
            int ch = channelForPad(p.id);
            for (int n : p.kitNotes) {
                int k = kitNoteMap != null && n < kitNoteMap.length ? kitNoteMap[n] : n;
                if (k >= 0 && k < 128) t[k] = (byte) ch;
            }
        }
        // The pads' real slots win over their spare General MIDI notes (a crash
        // swapped onto a kit note that another pad lists as a spare is still that crash).
        for (KitSwaps.Slot s : KitSwaps.SLOTS) {
            int k = kitNoteMap != null && s.appNote < kitNoteMap.length ? kitNoteMap[s.appNote] : s.appNote;
            if (k >= 0 && k < 128) t[k] = (byte) channelForPad(s.padId);
        }
        return t;
    }

    private void defaults() {
        for (int c = 0; c < COUNT; c++) {
            volume[c] = 0f;
            pan[c] = 0;
            tune[c] = 0f;
            mute[c] = false;
            solo[c] = false;
            compDefaults(c);
        }
    }

    /** Starting compressor settings for a pad: drums fast and firm, cymbals gentle. */
    void compDefaults(int c) {
        compOn[c] = false;
        boolean cymbal = c == HIHAT || c == PEDAL || c == CRASH1 || c == CRASH2 || c == RIDE;
        boolean tom = c == TOM1 || c == TOM2 || c == FLOOR;
        compThr[c] = cymbal ? -24f : -20f;
        compRatio[c] = cymbal ? 2f : tom ? 3f : 4f;
        compAttack[c] = cymbal ? 20f : c == SNARE ? 5f : 10f;
        compRelease[c] = cymbal ? 200f : tom ? 150f : c == KICK ? 80f : 100f;
        compMakeup[c] = cymbal ? 1f : 2f;
    }

    /** Switches to a kit's mixer (flat if it has none yet) and applies it. */
    void loadForKit(String kitPath) {
        load(kitPath == null ? P_DEFAULT : P_KIT_PREFIX + kitPath);
        apply();
    }

    private void load(String key) {
        kitKey = key;
        defaults();
        String json = prefs.getString(key, null);
        if (json == null) return;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray v = o.optJSONArray("volume"), p = o.optJSONArray("pan"), t = o.optJSONArray("tune"),
                    m = o.optJSONArray("mute");
            for (int c = 0; c < COUNT; c++) {
                if (v != null && c < v.length()) volume[c] = clamp((float) v.optDouble(c, 0), VOL_MIN, VOL_MAX);
                if (p != null && c < p.length()) pan[c] = Math.max(-100, Math.min(100, p.optInt(c, 0)));
                if (t != null && c < t.length()) tune[c] = clamp((float) t.optDouble(c, 0), -TUNE_RANGE, TUNE_RANGE);
                if (m != null && c < m.length()) mute[c] = m.optBoolean(c, false);
            }
            JSONArray cp = o.optJSONArray("comp");
            for (int c = 0; cp != null && c < COUNT && c < cp.length(); c++) {
                JSONObject k = cp.optJSONObject(c);
                if (k == null) continue;
                compOn[c] = k.optBoolean("on", false);
                compThr[c] = clamp((float) k.optDouble("thr", compThr[c]), -60f, 0f);
                compRatio[c] = clamp((float) k.optDouble("ratio", compRatio[c]), 1f, 20f);
                compAttack[c] = clamp((float) k.optDouble("att", compAttack[c]), 0.1f, 100f);
                compRelease[c] = clamp((float) k.optDouble("rel", compRelease[c]), 10f, 1000f);
                compMakeup[c] = clamp((float) k.optDouble("makeup", compMakeup[c]), 0f, 18f);
            }
        } catch (JSONException e) {
            defaults();
        }
    }

    void save() {
        try {
            JSONArray v = new JSONArray(), p = new JSONArray(), t = new JSONArray(), m = new JSONArray();
            for (int c = 0; c < COUNT; c++) {
                v.put(volume[c]);
                p.put(pan[c]);
                t.put(tune[c]);
                m.put(mute[c]);
            }
            JSONArray cp = new JSONArray();
            for (int c = 0; c < COUNT; c++) {
                cp.put(new JSONObject().put("on", compOn[c]).put("thr", compThr[c]).put("ratio", compRatio[c])
                        .put("att", compAttack[c]).put("rel", compRelease[c]).put("makeup", compMakeup[c]));
            }
            JSONObject o = new JSONObject().put("volume", v).put("pan", p).put("tune", t).put("mute", m)
                    .put("comp", cp);
            prefs.edit().putString(kitKey, o.toString()).apply();
        } catch (JSONException ignored) {
            // Only thrown for NaN/infinite numbers, which the sliders can't produce.
        }
    }

    /** Resets the current kit's mixer to flat (and saves). */
    void reset() {
        defaults();
        apply();
        save();
    }

    boolean isFlat(int c) {
        return volume[c] == 0f && pan[c] == 0 && tune[c] == 0f && !mute[c] && !compOn[c];
    }

    void apply() {
        for (int c = 0; c < COUNT; c++) {
            applyLevel(c);
            applyTune(c);
            applyComp(c);
        }
    }

    void applyComp(int c) {
        NativeEngine.mixSetComp(c, compOn[c], compThr[c], compRatio[c], compAttack[c], compRelease[c], compMakeup[c]);
    }

    void applyLevel(int c) {
        float gain = volume[c] <= VOL_MIN ? 0f : (float) Math.pow(10, volume[c] / 20.0);
        NativeEngine.mixSetChannel(c, gain, pan[c] / 100f, mute[c], solo[c]);
    }

    void applyTune(int c) {
        NativeEngine.mixSetTune(c, tune[c] * 100f);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
