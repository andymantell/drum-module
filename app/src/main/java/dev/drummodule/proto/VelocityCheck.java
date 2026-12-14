package dev.drummodule.proto;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Velocity check logic for Setup > Velocity, kept free of Android views so it
 * can be unit tested: the "ideal" range for a pad, the scaling curve, and the
 * assessment of a soft-to-hard run of hits.
 *
 * Where the ideal comes from: SFZ kits split each drum into velocity layers
 * (lovel/hivel), and those splits say which velocities a kit expects for soft
 * and hard playing. When a kit is loaded we read its real layers for the kit
 * note the pad plays (KitVelocityLayers.cpp): soft hits should land in the
 * bottom layer, the hardest hits in the top layer. With no kit, or a
 * single-layer sound, we fall back to typical splits from the store kits
 * (checked 2026-12-14): DrumGizmo kits use 1-25 / 102-127 (5 layers) and
 * 1-31 / 96-127 (4 layers); Big Rusty Drums' bottom layers end at 9-31 and its
 * top layers start at 101-119; Sam's Sonor's bottom layer ends at 30-50.
 */
final class VelocityCheck {
    private VelocityCheck() {}

    /** Default ideal when the kit gives nothing better (see class comment). */
    static final int DEFAULT_SOFT_TOP = 25, DEFAULT_HARD_FROM = 100;
    /** Hits in a soft-to-hard run we ask for, and the fewest we assess. */
    static final int TARGET_HITS = 12, MIN_HITS = 6, MAX_HITS = 24;

    // ------------------------------------------------------------------ ideal

    static final class Ideal {
        /** Soft hits should reach 1..softTop; hard hits hardFrom..127. */
        final int softTop, hardFrom;
        /** Layer start velocities of the kit sound (may be empty). */
        final int[] layers;
        /** True when the numbers come from the loaded kit. */
        final boolean fromKit;

        Ideal(int softTop, int hardFrom, int[] layers, boolean fromKit) {
            this.softTop = softTop;
            this.hardFrom = hardFrom;
            this.layers = layers;
            this.fromKit = fromKit;
        }

        String describe() {
            if (fromKit) {
                return layers.length + " velocity layers in this kit sound: softest 1-" + softTop
                        + ", loudest " + hardFrom + "-127";
            }
            return (layers.length == 1 ? "This kit sound has one layer (velocity changes only its volume), so this uses "
                    : "No kit layers to go by, so this uses ")
                    + "typical splits from the store kits: soft 1-" + softTop + ", loud " + hardFrom + "-127";
        }
    }

    /** layers: sorted lovel values of the kit note (from NativeEngine.kitVelocityLayers). */
    static Ideal idealFor(int[] layers) {
        if (layers == null) layers = new int[0];
        if (layers.length >= 2) {
            int softTop = Math.max(1, layers[1] - 1);
            int hardFrom = layers[layers.length - 1];
            return new Ideal(softTop, hardFrom, layers, true);
        }
        return new Ideal(DEFAULT_SOFT_TOP, DEFAULT_HARD_FROM, layers, false);
    }

    // ------------------------------------------------------------------ curve

    /**
     * Velocity scaling for one pad (or all pads). Hits at or below inLo play as
     * floor, hits at or above inHi play as 127, and in between follow the curve
     * (shape < 0 lifts soft hits, > 0 holds them back). Defaults pass velocity
     * through unchanged.
     */
    static final class Curve {
        int inLo = 1, inHi = 127, floor = 1, shape = 0;

        Curve copy() {
            Curve c = new Curve();
            c.inLo = inLo;
            c.inHi = inHi;
            c.floor = floor;
            c.shape = shape;
            return c;
        }

        boolean isIdentity() {
            return inLo == 1 && inHi == 127 && floor == 1 && shape == 0;
        }

        void sanitise() {
            inHi = clamp(inHi, 2, 127);
            inLo = clamp(inLo, 1, inHi - 1);
            floor = clamp(floor, 1, 126);
            shape = clamp(shape, -100, 100);
        }

        int map(int v) {
            if (v <= 0) return 0;
            if (v <= inLo) return floor;
            if (v >= inHi) return 127;
            double x = (v - inLo) / (double) (inHi - inLo);
            double y = Math.pow(x, Math.pow(2, shape / 50.0));
            return clamp((int) Math.round(floor + (127 - floor) * y), 1, 127);
        }

        String encode() {
            return inLo + "," + inHi + "," + floor + "," + shape;
        }

        static Curve decode(String s) {
            Curve c = new Curve();
            try {
                String[] p = s.split(",");
                c.inLo = Integer.parseInt(p[0].trim());
                c.inHi = Integer.parseInt(p[1].trim());
                c.floor = Integer.parseInt(p[2].trim());
                c.shape = Integer.parseInt(p[3].trim());
            } catch (RuntimeException e) {
                return new Curve();
            }
            c.sanitise();
            return c;
        }

        String describe() {
            if (isIdentity()) return "No scaling (the kit gets what the module sends)";
            StringBuilder sb = new StringBuilder();
            sb.append("Module ").append(inLo).append("-").append(inHi).append(" plays as ").append(floor).append("-127");
            if (shape < 0) sb.append(", soft hits lifted");
            else if (shape > 0) sb.append(", soft hits held back");
            return sb.toString();
        }
    }

    // ------------------------------------------------------------------ assessment

    enum Verdict { NOT_ENOUGH, GOOD, CLIPPING, TOO_HOT, TOO_QUIET, NARROW, UNEVEN }

    static final class Result {
        Verdict verdict = Verdict.NOT_ENOUGH;
        int hits, rawMin, rawMax, playedMin, playedMax, at127;
        double rise; // correlation of velocity with hit order, -1..1
        String headline = "";
        final List<String> findings = new ArrayList<>();
        String moduleAdvice = "";
        String appAdvice = "";
        /** Suggested in-app scaling for this pad, or null if the app can't help. */
        Curve suggestion;
    }

    /**
     * raw: velocities the module sent, in the order they were played (meant to
     * go from softest to hardest). curve: the scaling the app applies now.
     */
    static Result assess(int[] raw, Curve curve, Ideal ideal) {
        Result r = new Result();
        r.hits = raw.length;
        if (raw.length < MIN_HITS) {
            r.headline = raw.length == 0 ? "Waiting for hits"
                    : "Keep going: " + raw.length + " of about " + TARGET_HITS + " hits";
            return r;
        }
        int[] played = new int[raw.length];
        for (int i = 0; i < raw.length; i++) played[i] = curve.map(raw[i]);
        r.rawMin = min(raw);
        r.rawMax = max(raw);
        r.playedMin = min(played);
        r.playedMax = max(played);
        for (int v : raw) if (v >= 127) r.at127++;
        r.rise = correlation(raw);

        // The module maxing out is checked on what it sends: no app scaling
        // can tell those hits apart again.
        boolean clipping = r.at127 >= Math.max(2, Math.round(raw.length * 0.2f));
        boolean softHot = r.playedMin > ideal.softTop;
        boolean hardWeak = r.playedMax < ideal.hardFrom;
        boolean uneven = raw.length >= 8 && r.rise < 0.6;
        int spread = r.playedMax - r.playedMin;

        if (clipping) {
            r.findings.add(r.at127 + " of " + raw.length + " hits came in at 127, the most MIDI can send. The module is "
                    + "maxing out, so your harder hits all play the same top sample.");
        }
        if (softHot) {
            r.findings.add("Your softest hit played at " + r.playedMin + ", but the kit's softest samples are for 1-"
                    + ideal.softTop + ". Ghost notes won't sound soft.");
        }
        if (hardWeak) {
            r.findings.add("Your hardest hit played at " + r.playedMax + ", but the kit's loudest samples start at "
                    + ideal.hardFrom + ". You'll never hear them.");
        }
        if (uneven) {
            r.findings.add(String.format(Locale.ROOT, "Velocity didn't rise steadily as you hit harder (score %.2f, "
                    + "1.00 = perfectly in step). Try the run again; if it stays uneven, the pad's trigger settings "
                    + "need a look.", r.rise));
        }

        if (clipping) r.verdict = Verdict.CLIPPING;
        else if (softHot && hardWeak) r.verdict = Verdict.NARROW;
        else if (softHot) r.verdict = Verdict.TOO_HOT;
        else if (hardWeak) r.verdict = Verdict.TOO_QUIET;
        else if (uneven) r.verdict = Verdict.UNEVEN;
        else r.verdict = Verdict.GOOD;

        switch (r.verdict) {
            case GOOD:
                r.headline = "Good: " + r.playedMin + " to " + r.playedMax + " covers the kit's soft and loud samples";
                break;
            case CLIPPING:
                r.headline = "Too hot: the module is maxing out at 127";
                break;
            case TOO_HOT:
                r.headline = "Too hot: soft hits come in too loud";
                break;
            case TOO_QUIET:
                r.headline = "Too quiet: hard hits don't reach the loud samples";
                break;
            case NARROW:
                r.headline = "Squashed: only " + r.playedMin + " to " + r.playedMax + " (" + spread + " steps) of 1 to 127";
                break;
            case UNEVEN:
                r.headline = "Uneven: velocity didn't follow how hard you hit";
                break;
            default:
                break;
        }

        // Advice. Sensitivity is what most modules call the input gain: higher
        // makes soft hits louder (Roland V-Drums manual; the ATV xD3 manual's
        // Trigger tab has Sensitivity per pad and Total Pad Response for all).
        String sens = "On the module: in its trigger settings, ";
        switch (r.verdict) {
            case CLIPPING:
            case TOO_HOT:
                r.moduleAdvice = sens + "lower this pad's Sensitivity a step at a time and run the check again. "
                        + "On the ATV xD3 that's Sensitivity for this pad on the Trigger tab (Total Pad Response "
                        + "lowers every pad at once).";
                break;
            case TOO_QUIET:
                r.moduleAdvice = sens + "raise this pad's Sensitivity a step at a time and run the check again. "
                        + "On the ATV xD3 that's Sensitivity for this pad on the Trigger tab (Total Pad Response "
                        + "raises every pad at once).";
                break;
            case NARROW:
                r.moduleAdvice = sens + "the module is squeezing your dynamics. If it has a velocity curve, pick one "
                        + "with more range; otherwise set Sensitivity so your hardest hit just reaches about 120, then "
                        + "let the app stretch the soft end.";
                break;
            case UNEVEN:
                r.moduleAdvice = sens + "check this pad's Sensitivity and pad type, and run Cross-Talk Cancel if "
                        + "hitting other pads sets this one off.";
                break;
            default:
                r.moduleAdvice = "Nothing to change on the module.";
                break;
        }

        r.suggestion = suggest(raw, ideal, clipping);
        if (clipping) {
            r.appAdvice = "The app can't undo this: once hits arrive as 127 they can't be told apart. Fix it on the "
                    + "module first.";
            if (r.suggestion != null) r.appAdvice += " The suggestion below only fixes the soft end.";
        } else if (r.suggestion == null) {
            r.appAdvice = r.verdict == Verdict.GOOD ? "No app scaling needed." : "App scaling won't help with this.";
        } else {
            r.appAdvice = "Or let the app rescale this pad: " + r.suggestion.describe() + ".";
        }
        return r;
    }

    /**
     * Scaling that moves this run onto the ideal: the softest hit into the kit's
     * bottom layer and the hardest hit to 127. Null if none is needed.
     */
    static Curve suggest(int[] raw, Ideal ideal, boolean clipping) {
        int lo = min(raw), hi = max(raw);
        Curve c = new Curve();
        if (lo > ideal.softTop) {
            c.inLo = lo;
            c.floor = Math.max(1, Math.min(lo, ideal.softTop / 2));
        }
        if (!clipping && hi < ideal.hardFrom) c.inHi = Math.max(hi, c.inLo + 1);
        c.sanitise();
        return c.isIdentity() ? null : c;
    }

    // ------------------------------------------------------------------ helpers

    /** Pearson correlation of the values with their order (0, 1, 2, ...). */
    static double correlation(int[] v) {
        int n = v.length;
        if (n < 2) return 0;
        double mx = (n - 1) / 2.0, my = 0;
        for (int x : v) my += x;
        my /= n;
        double sxy = 0, sxx = 0, syy = 0;
        for (int i = 0; i < n; i++) {
            double dx = i - mx, dy = v[i] - my;
            sxy += dx * dy;
            sxx += dx * dx;
            syy += dy * dy;
        }
        if (syy == 0) return 0;
        return sxy / Math.sqrt(sxx * syy);
    }

    static int min(int[] v) {
        return Arrays.stream(v).min().orElse(0);
    }

    static int max(int[] v) {
        return Arrays.stream(v).max().orElse(0);
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
