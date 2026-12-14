package dev.drummodule.proto;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Drum-bus FX settings (compressor, reverb, per-group reverb sends), saved per
 * kit, plus the master volume (one for the whole app). Values are in the units
 * the FX tab shows; apply() pushes them to the native engine.
 */
final class FxSettings {
    /** Same order as DrumFx::ReverbType in the engine. */
    static final String[] REVERB_TYPES = { "Room", "Studio", "Hall", "Plate" };
    /** Pad groups with a send slider, and their DrumFx::Group numbers. */
    static final String[] SEND_GROUPS = { "Kick", "Snare", "Toms", "Cymbals" };
    private static final int[] SEND_GROUP_IDS = { 1, 2, 3, 4 };

    private static final String P_KIT_PREFIX = "fx:", P_DEFAULT = "fx:default", P_MASTER = "masterVolume";

    // Compressor
    boolean compOn;
    float threshold; // dB
    float ratio;     // n:1
    float attack;    // ms
    float release;   // ms
    float makeup;    // dB
    // Reverb
    boolean revOn;
    int revType;     // index into REVERB_TYPES
    int size;        // %
    float decay;     // s
    int mix;         // %
    final int[] sends = new int[SEND_GROUPS.length]; // %
    // Global
    int master;      // 0..100

    private final SharedPreferences prefs;
    private String kitKey = P_DEFAULT;

    FxSettings(SharedPreferences prefs) {
        this.prefs = prefs;
        master = clamp(prefs.getInt(P_MASTER, 100), 0, 100);
        load(P_DEFAULT);
    }

    /** Defaults from the approved mockup. */
    private void defaults() {
        compOn = true;
        threshold = -18;
        ratio = 4;
        attack = 10;
        release = 120;
        makeup = 3;
        revOn = true;
        revType = 0;
        size = 40;
        decay = 1.2f;
        mix = 18;
        sends[0] = 0;
        sends[1] = 30;
        sends[2] = 25;
        sends[3] = 15;
    }

    /** Switches to a kit's settings (defaults if it has none yet) and applies them. */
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
            compOn = o.optBoolean("compOn", compOn);
            threshold = (float) o.optDouble("threshold", threshold);
            ratio = (float) o.optDouble("ratio", ratio);
            attack = (float) o.optDouble("attack", attack);
            release = (float) o.optDouble("release", release);
            makeup = (float) o.optDouble("makeup", makeup);
            revOn = o.optBoolean("revOn", revOn);
            revType = clamp(o.optInt("revType", revType), 0, REVERB_TYPES.length - 1);
            size = clamp(o.optInt("size", size), 0, 100);
            decay = (float) o.optDouble("decay", decay);
            mix = clamp(o.optInt("mix", mix), 0, 100);
            JSONArray s = o.optJSONArray("sends");
            if (s != null) for (int i = 0; i < sends.length && i < s.length(); i++) sends[i] = clamp(s.optInt(i, sends[i]), 0, 100);
        } catch (JSONException e) {
            defaults();
        }
    }

    /** Saves the current kit's FX settings. */
    void save() {
        try {
            JSONObject o = new JSONObject();
            o.put("compOn", compOn).put("threshold", threshold).put("ratio", ratio).put("attack", attack)
                    .put("release", release).put("makeup", makeup);
            o.put("revOn", revOn).put("revType", revType).put("size", size).put("decay", decay).put("mix", mix);
            JSONArray s = new JSONArray();
            for (int v : sends) s.put(v);
            o.put("sends", s);
            prefs.edit().putString(kitKey, o.toString()).apply();
        } catch (JSONException ignored) {
            // Only thrown for NaN/infinite numbers, which the sliders can't produce.
        }
    }

    /**
     * A kit's FX settings as the 15 values NativeEngine.takeRerender takes: compressor
     * on, threshold, ratio, attack, release, makeup; reverb on, type, size, decay, mix;
     * sends kick, snare, toms, cymbals. Doesn't change the current settings.
     */
    static float[] rerenderParams(SharedPreferences prefs, String kitPath) {
        FxSettings f = new FxSettings(prefs);
        f.load(kitPath == null ? P_DEFAULT : P_KIT_PREFIX + kitPath);
        return new float[] { f.compOn ? 1 : 0, f.threshold, f.ratio, f.attack, f.release, f.makeup,
                f.revOn ? 1 : 0, f.revType, f.size / 100f, f.decay, f.mix / 100f,
                f.sends[0] / 100f, f.sends[1] / 100f, f.sends[2] / 100f, f.sends[3] / 100f };
    }

    /** Pushes every setting to the engine. */
    void apply() {
        applyCompressor();
        applyReverb();
        for (int i = 0; i < sends.length; i++) applySend(i);
        applyMaster();
    }

    void applyCompressor() {
        NativeEngine.fxSetCompressor(compOn, threshold, ratio, attack, release, makeup);
    }

    void applyReverb() {
        NativeEngine.fxSetReverb(revOn, revType, size / 100f, decay, mix / 100f);
    }

    void applySend(int i) {
        NativeEngine.fxSetSend(SEND_GROUP_IDS[i], sends[i] / 100f);
    }

    void setMaster(int v) {
        master = clamp(v, 0, 100);
        applyMaster();
    }

    void saveMaster() {
        prefs.edit().putInt(P_MASTER, master).apply();
    }

    private void applyMaster() {
        // Square law: even-feeling slider, 100 = unity (no change), 50 = -12 dB.
        float g = master / 100f;
        NativeEngine.setMasterVolume(g * g);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
