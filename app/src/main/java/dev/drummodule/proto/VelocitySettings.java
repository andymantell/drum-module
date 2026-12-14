package dev.drummodule.proto;

import android.content.SharedPreferences;

import java.util.Map;
import java.util.TreeMap;

/**
 * In-app velocity scaling: one curve for all pads, plus optional per-pad
 * curves keyed by the note the module sends. Saved in prefs and pushed to the
 * engine as one 128 x 128 lookup table.
 */
final class VelocitySettings {
    private static final String PREF = "velocityCurves"; // "g=1,127,1,0;38=5,110,12,0"

    private final SharedPreferences prefs;
    VelocityCheck.Curve global = new VelocityCheck.Curve();
    final TreeMap<Integer, VelocityCheck.Curve> perPad = new TreeMap<>();

    VelocitySettings(SharedPreferences prefs) {
        this.prefs = prefs;
        load();
    }

    /** The curve a pad's hits go through. */
    VelocityCheck.Curve forPad(int padNote) {
        VelocityCheck.Curve c = perPad.get(padNote);
        return c != null ? c : global;
    }

    boolean hasOwn(int padNote) {
        return perPad.containsKey(padNote);
    }

    /** Gives the pad its own curve (starting from the global one), or removes it. */
    void setOwn(int padNote, boolean own) {
        if (own) {
            if (!perPad.containsKey(padNote)) perPad.put(padNote, global.copy());
        } else {
            perPad.remove(padNote);
        }
    }

    void resetAll() {
        global = new VelocityCheck.Curve();
        perPad.clear();
    }

    void apply() {
        byte[] maps = new byte[128 * 128];
        for (int n = 0; n < 128; n++) {
            VelocityCheck.Curve c = forPad(n);
            for (int v = 0; v < 128; v++) maps[n * 128 + v] = (byte) c.map(v);
        }
        NativeEngine.setVelocityMaps(maps);
    }

    void save() {
        StringBuilder sb = new StringBuilder("g=").append(global.encode());
        for (Map.Entry<Integer, VelocityCheck.Curve> e : perPad.entrySet())
            sb.append(';').append(e.getKey()).append('=').append(e.getValue().encode());
        prefs.edit().putString(PREF, sb.toString()).apply();
    }

    private void load() {
        String s = prefs.getString(PREF, "");
        for (String part : s.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim();
            VelocityCheck.Curve c = VelocityCheck.Curve.decode(part.substring(eq + 1));
            if (key.equals("g")) {
                global = c;
            } else {
                try {
                    int n = Integer.parseInt(key);
                    if (n >= 0 && n < 128) perPad.put(n, c);
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }
}
