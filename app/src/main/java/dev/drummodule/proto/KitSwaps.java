package dev.drummodule.proto;

import android.content.SharedPreferences;

import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The player's choice of which of the loaded kit's sounds each pad plays
 * (long-press a pad on Play). A kit with four crashes or five snares only has
 * one in each slot by default; this swaps them around.
 *
 * Each pad has one or more slots, each an app note of the internal layout that
 * every module preset maps into (snare head 38, rim 40, cross-stick 37 and so
 * on). A swap replaces the kit's note for that app note, on top of the kit's
 * own note map, so it follows the kit whichever module is plugged in, and the
 * MIDI pads, on-screen taps, loops, mixer channels and hi-hat split all pick
 * it up. Saved per kit, under "swap:" + the kit's .sfz path.
 */
final class KitSwaps {
    /** One sound a pad can play: an app note and what to call it. */
    static final class Slot {
        final String padId;
        final int appNote;
        final String name;

        Slot(String padId, int appNote, String name) {
            this.padId = padId;
            this.appNote = appNote;
            this.name = name;
        }
    }

    /** Every swappable slot, in pad order. The first slot of a pad is the one a tap plays. */
    static final Slot[] SLOTS = {
            new Slot("kick", 36, "Kick"),
            new Slot("snare", 38, "Head"),
            new Slot("snare", 40, "Rim"),
            new Slot("snare", 37, "Cross-stick"),
            new Slot("tom1", 48, "Tom 1"),
            new Slot("tom2", 45, "Tom 2"),
            new Slot("floor", 43, "Floor tom"),
            new Slot("floor", 41, "Low floor tom"),
            new Slot("hh", 42, "Closed"),
            new Slot("hh", 46, "Open"),
            new Slot("pedal", 44, "Foot"),
            new Slot("crash", 49, "Crash 1"),
            new Slot("crash2", 57, "Crash 2"),
            new Slot("ride", 51, "Bow"),
            new Slot("ride", 53, "Bell"),
    };

    static Slot[] slotsFor(String padId) {
        int n = 0;
        for (Slot s : SLOTS) if (s.padId.equals(padId)) n++;
        Slot[] out = new Slot[n];
        int i = 0;
        for (Slot s : SLOTS) if (s.padId.equals(padId)) out[i++] = s;
        return out;
    }

    static Slot slotFor(int appNote) {
        for (Slot s : SLOTS) if (s.appNote == appNote) return s;
        return null;
    }

    private static final String P_PREFIX = "swap:";

    /** App note -> kit note, only where the player changed it. */
    static TreeMap<Integer, Integer> load(SharedPreferences prefs, String kitPath) {
        return parse(kitPath == null ? null : prefs.getString(P_PREFIX + kitPath, null));
    }

    static void save(SharedPreferences prefs, String kitPath, Map<Integer, Integer> swaps) {
        if (kitPath == null) return;
        SharedPreferences.Editor e = prefs.edit();
        if (swaps.isEmpty()) e.remove(P_PREFIX + kitPath);
        else e.putString(P_PREFIX + kitPath, format(swaps));
        e.apply();
    }

    /** Forgets a removed kit's swaps. */
    static void forget(SharedPreferences prefs, String kitPath) {
        if (kitPath != null) prefs.edit().remove(P_PREFIX + kitPath).apply();
    }

    static String format(Map<Integer, Integer> swaps) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : swaps.entrySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    static TreeMap<Integer, Integer> parse(String s) {
        TreeMap<Integer, Integer> out = new TreeMap<>();
        if (s == null || s.isEmpty()) return out;
        for (String part : s.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            try {
                int app = Integer.parseInt(part.substring(0, eq).trim());
                int kit = Integer.parseInt(part.substring(eq + 1).trim());
                if (slotFor(app) != null && kit >= 0 && kit < 128) out.put(app, kit);
            } catch (NumberFormatException ignored) {
                // Skip a damaged entry; keep the rest.
            }
        }
        return out;
    }

    /** The kit's note map with the player's swaps on top (a new array). */
    static int[] apply(int[] kitNoteMap, Map<Integer, Integer> swaps) {
        int[] out = kitNoteMap.clone();
        for (Map.Entry<Integer, Integer> e : swaps.entrySet()) {
            int app = e.getKey();
            if (app >= 0 && app < out.length) out[app] = e.getValue();
        }
        return out;
    }

    /**
     * Points one slot at a kit note, editing swaps in place. If another slot
     * already plays that kit note, the two trade sounds (that's the swap).
     * Returns the slot that traded, or null. defaults is the kit's own note
     * map (without swaps).
     */
    static Slot choose(Map<Integer, Integer> swaps, int[] defaults, int appNote, int kitNote) {
        int[] now = apply(defaults, swaps);
        int old = now[appNote];
        if (old == kitNote) return null;
        Slot traded = null;
        for (Slot s : SLOTS) {
            if (s.appNote != appNote && now[s.appNote] == kitNote) {
                traded = s;
                break;
            }
        }
        set(swaps, defaults, appNote, kitNote);
        if (traded != null) set(swaps, defaults, traded.appNote, old);
        return traded;
    }

    private static void set(Map<Integer, Integer> swaps, int[] defaults, int appNote, int kitNote) {
        if (defaults[appNote] == kitNote) swaps.remove(appNote);
        else swaps.put(appNote, kitNote);
    }

    /** Puts a pad's slots back to the kit's own notes. */
    static void reset(Map<Integer, Integer> swaps, String padId) {
        for (Slot s : slotsFor(padId)) swaps.remove(s.appNote);
    }

    static boolean padSwapped(Map<Integer, Integer> swaps, String padId) {
        for (Slot s : slotsFor(padId)) if (swaps.containsKey(s.appNote)) return true;
        return false;
    }

    /**
     * A readable name for a kit sound from its sample file:
     * "..\Samples\Crash 13 (Samples)\RR1\01_Crash_13in_R_edge_RR1.wav" gives
     * "Crash 13in R edge". Velocity and round-robin numbers are dropped; when
     * the file name is only numbers, the folder names it instead.
     */
    static String soundName(String samplePath) {
        if (samplePath == null || samplePath.isEmpty()) return "";
        String[] parts = samplePath.replace('\\', '/').split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            String p = parts[i];
            if (i == parts.length - 1) {
                int dot = p.lastIndexOf('.');
                if (dot > 0) p = p.substring(0, dot);
            }
            String name = cleanName(p);
            if (!name.isEmpty()) return name;
        }
        return "";
    }

    static String cleanName(String raw) {
        String s = raw.replaceAll("\\((?i:samples?)\\)", " ");
        String[] tokens = s.split("[\\s_\\-.]+");
        java.util.ArrayList<String> keep = new java.util.ArrayList<>();
        for (String t : tokens) {
            if (t.isEmpty()) continue;
            String l = t.toLowerCase(Locale.ROOT);
            // Round robin, velocity layer, sample number.
            if (l.matches("(rr|r|v|vl|vel|velo|velocity|layer|take|hit|var|alt)\\d+")) continue;
            if (l.matches("(rr|stereo|mono)")) continue;
            if (l.matches("\\d+") && keep.isEmpty()) continue;
            keep.add(t);
        }
        // Trailing bare numbers are usually a layer or round robin too.
        while (!keep.isEmpty() && keep.get(keep.size() - 1).matches("\\d+")) keep.remove(keep.size() - 1);
        boolean letters = false;
        for (String t : keep) letters |= t.matches(".*[A-Za-z].*");
        if (!letters) return "";
        return String.join(" ", keep);
    }
}
