package dev.drummodule.proto;

/**
 * One-tap compression set-ups for the FX tab. Each sets the drum-bus
 * compressor (and its parallel mix, sidechain high-pass and the output
 * limiter) and the per-pad compressors in the kit mixer; "Live room" also sets
 * the reverb.
 *
 * Thresholds are relative to how loud the kit has just been played (the
 * engine's recent drum-bus peak), so a preset works the same for quiet and
 * loud kits. With nothing played yet, a typical peak of -12 dBFS is assumed.
 *
 * These are starting points from common mixing practice, not measured
 * targets: bus "glue" at low ratios and slow attack, kick and snare with an
 * attack slow enough to keep the stick click, parallel compression blended in
 * under the dry kit.
 */
final class CompPresets {
    static final String[] NAMES = { "Natural", "Punchy rock", "Tight studio", "Parallel smash", "Live room" };

    /** Peak assumed when the kit hasn't been played yet. */
    static final float DEFAULT_PEAK_DB = -12f;

    private CompPresets() {}

    /** Peak to set thresholds from: the recent bus peak, or the default if nothing was played. */
    static float referencePeak(float busPeakDb) {
        return busPeakDb > -60f ? Math.min(0f, busPeakDb) : DEFAULT_PEAK_DB;
    }

    /** Applies preset `index` to both settings objects (does not push or save them). */
    static void apply(int index, FxSettings fx, MixerSettings mix, float busPeakDb) {
        float peak = referencePeak(busPeakDb);
        for (int c = 0; c < MixerSettings.COUNT; c++) {
            mix.compDefaults(c);
        }
        fx.compOn = true;
        fx.limOn = true;
        fx.limCeil = -1f;
        switch (index) {
            case 0: // Natural: gentle bus glue, nothing on the pads.
                bus(fx, peak - 6f, 2f, 30f, 150f, 1f, 100, 90);
                break;
            case 1: // Punchy rock: firmer bus, kick/snare/toms compressed with transients kept.
                bus(fx, peak - 10f, 4f, 10f, 100f, 3f, 100, 120);
                pad(mix, MixerSettings.KICK, peak - 8f, 4f, 15f, 80f, 2f);
                pad(mix, MixerSettings.SNARE, peak - 8f, 4f, 8f, 100f, 2f);
                for (int c : new int[] { MixerSettings.TOM1, MixerSettings.TOM2, MixerSettings.FLOOR })
                    pad(mix, c, peak - 10f, 3f, 15f, 150f, 2f);
                break;
            case 2: // Tight studio: fast, controlled pads and an even bus.
                bus(fx, peak - 8f, 3f, 5f, 60f, 2f, 100, 90);
                pad(mix, MixerSettings.KICK, peak - 10f, 6f, 2f, 50f, 3f);
                pad(mix, MixerSettings.SNARE, peak - 10f, 6f, 2f, 60f, 3f);
                for (int c : new int[] { MixerSettings.TOM1, MixerSettings.TOM2, MixerSettings.FLOOR })
                    pad(mix, c, peak - 12f, 5f, 3f, 80f, 3f);
                for (int c : new int[] { MixerSettings.HIHAT, MixerSettings.PEDAL })
                    pad(mix, c, peak - 16f, 3f, 5f, 100f, 1f);
                break;
            case 3: // Parallel smash: heavy bus compression blended under the dry kit.
                bus(fx, peak - 20f, 10f, 1f, 60f, 8f, 40, 60);
                break;
            default: // Live room: light bus, partly parallel, plus a room reverb.
                bus(fx, peak - 6f, 2f, 20f, 200f, 1f, 70, 90);
                fx.revOn = true;
                fx.revIr = false;
                fx.revType = 0;
                fx.size = 60;
                fx.decay = 1.4f;
                fx.mix = 25;
                break;
        }
        fx.preset = NAMES[Math.max(0, Math.min(index, NAMES.length - 1))];
    }

    private static void bus(FxSettings fx, float thr, float ratio, float att, float rel, float makeup, int mixPct,
            int scHz) {
        fx.threshold = Math.max(-40f, Math.min(0f, Math.round(thr)));
        fx.ratio = ratio;
        fx.attack = att;
        fx.release = rel;
        fx.makeup = makeup;
        fx.compMix = mixPct;
        fx.scHpf = scHz;
    }

    private static void pad(MixerSettings m, int c, float thr, float ratio, float att, float rel, float makeup) {
        m.compOn[c] = true;
        m.compThr[c] = Math.max(-60f, Math.min(0f, Math.round(thr)));
        m.compRatio[c] = ratio;
        m.compAttack[c] = att;
        m.compRelease[c] = rel;
        m.compMakeup[c] = makeup;
    }
}
