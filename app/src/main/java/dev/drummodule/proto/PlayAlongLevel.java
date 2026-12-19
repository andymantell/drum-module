package dev.drummodule.proto;

import android.app.Activity;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * The play-along "Track level" fader, shared by the other-apps capture and
 * the song-file player.
 *
 * Commercial tracks (and YouTube, which normalises to roughly -14 LUFS) are
 * mastered far louder than a drum kit played through the sampler, which keeps
 * headroom for many voices at once. At unity gain a track buries the kit: on
 * hardware the balance came out around 8% of full level (about -22 dB). So
 * the fader works in dB around a reference that already sits the track down
 * by {@link #REF_DB}: 0 dB on the fader is a sensible starting balance, and
 * the whole travel is useful instead of the bottom tenth of a linear slider.
 *
 * Older builds saved a linear percentage (100 = unity). That is converted
 * once, so a balance already dialled in sounds the same after the update.
 */
final class PlayAlongLevel {
    /** Gain at 0 dB on the fader, in dB relative to the track's own level. */
    static final float REF_DB = -20f;
    /** Fader range, relative to REF_DB. MIN means off; MAX is the track's own level. */
    static final float MIN_DB = -30f, MAX_DB = 20f, STEP_DB = 0.5f;

    interface Sink {
        void setGain(float linear);
    }

    private final SharedPreferences prefs;
    private final String key;
    private final Sink sink;
    private float db;
    private TextView value;

    /**
     * @param key       pref for the level in dB (float)
     * @param legacyKey pref an older build wrote as a linear percentage (int), or null
     */
    PlayAlongLevel(SharedPreferences prefs, String key, String legacyKey, Sink sink) {
        this.prefs = prefs;
        this.key = key;
        this.sink = sink;
        if (prefs.contains(key)) {
            db = clamp(prefs.getFloat(key, 0f));
        } else if (legacyKey != null && prefs.contains(legacyKey)) {
            db = fromLegacyPercent(prefs.getInt(legacyKey, 100));
            prefs.edit().putFloat(key, db).remove(legacyKey).apply();
        } else {
            db = 0f;
        }
        sink.setGain(gain(db));
    }

    float db() {
        return db;
    }

    /** Linear gain for a fader position. */
    static float gain(float faderDb) {
        if (faderDb <= MIN_DB)
            return 0f;
        return (float) Math.pow(10, (faderDb + REF_DB) / 20.0);
    }

    /** Fader position (dB, snapped to STEP_DB) for an old linear percentage, 100 = unity. */
    static float fromLegacyPercent(int percent) {
        if (percent <= 0)
            return MIN_DB;
        float d = (float) (20 * Math.log10(percent / 100.0)) - REF_DB;
        return clamp(Math.round(d / STEP_DB) * STEP_DB);
    }

    static String text(float faderDb) {
        if (faderDb <= MIN_DB)
            return "Off";
        if (Math.abs(faderDb) < STEP_DB / 2)
            return "0 dB";
        String n = faderDb == Math.rint(faderDb)
                ? String.format(Locale.US, "%d", Math.round(faderDb))
                : String.format(Locale.US, "%.1f", faderDb);
        return (faderDb > 0 ? "+" : "") + n + " dB";
    }

    private static float clamp(float d) {
        return Math.max(MIN_DB, Math.min(MAX_DB, d));
    }

    private static int progress(float d) {
        return Math.round((d - MIN_DB) / STEP_DB);
    }

    /** Builds the "Track level" row. Tap the value to go back to 0 dB. */
    LinearLayout row(Activity activity, String description) {
        LinearLayout row = Skin.row(activity, 8);
        row.addView(Skin.text(activity, "Track level", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar bar = new SeekBar(activity);
        Skin.seekBar(bar);
        bar.setMax(progress(MAX_DB));
        bar.setProgress(progress(db));
        bar.setContentDescription(description);
        row.addView(bar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        value = Skin.text(activity, text(db), 12, Skin.regular, Skin.INK);
        value.setGravity(Gravity.END);
        value.setContentDescription("Reset track level to 0 dB");
        value.setOnClickListener(v -> bar.setProgress(progress(0f)));
        row.addView(value, new LinearLayout.LayoutParams(Skin.dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                db = MIN_DB + p * STEP_DB;
                value.setText(text(db));
                sink.setGain(gain(db));
                if (!fromUser)
                    save();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                save();
            }
        });
        return row;
    }

    private void save() {
        prefs.edit().putFloat(key, db).apply();
    }
}
