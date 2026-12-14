package dev.drummodule.proto;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * "Daylight chrome" look: ink on warm white, one orange-red signal colour,
 * Archivo headings, IBM Plex Mono caps labels, steel buttons and chrome thumbs.
 * Values come from the approved mockup (project memory ui-design.md).
 */
final class Skin {
    static final int PAPER = 0xFFF5F4F0;
    static final int CARD = 0xFFFCFBF8;
    static final int INK = 0xFF111111;
    static final int SIGNAL = 0xFFD93A12;
    static final int MUTED = 0xFF55554F;
    static final int BODY2 = 0xFF33332F;
    static final int RULE = 0xFFC9C8C1;
    static final int TRACK = 0xFFDDDCD5;
    static final int WELL = 0xFFECEBE6;
    static final int STEEL_EDGE = 0xFF7D8187;
    static final int CHROME_EDGE = 0xFF6F747B;
    static final int DASH = 0xFFB9BBBF;

    private static final int[] STEEL = { 0xFFFAFAFB, 0xFFD3D6DA, 0xFFB4B8BE, 0xFFE4E6E9 };
    private static final int[] STEEL_DOWN = { 0xFFDCDDE0, 0xFFB9BCC1, 0xFF9DA1A8, 0xFFC9CCD0 };
    private static final float[] STEEL_STOPS = { 0f, 0.45f, 0.55f, 1f };
    private static final int[] CHROME_SWEEP = { 0xFFF6F7F8, 0xFF868B92, 0xFFF6F7F8, 0xFFA9ADB3,
            0xFFF6F7F8, 0xFF868B92, 0xFFF6F7F8 };

    /** Cymbal lettering: a condensed heavy numeral and a bold type line (Archivo's wdth and wght axes). */
    static Typeface condensedHeavy = Typeface.DEFAULT_BOLD, bold = Typeface.DEFAULT_BOLD;
    static Typeface heavy = Typeface.DEFAULT_BOLD, semi = Typeface.DEFAULT_BOLD, regular = Typeface.DEFAULT,
            mono = Typeface.MONOSPACE, monoMedium = Typeface.MONOSPACE;
    private static float density = 1f;
    private static boolean ready;

    private Skin() {}

    /** Loads the fonts once. Archivo is a variable font, so weights are axis settings. */
    static void init(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        if (ready) return;
        ready = true;
        try {
            File f = copyFont(c, R.font.archivo, "archivo.ttf");
            heavy = new Typeface.Builder(f).setFontVariationSettings("'wght' 800").build();
            semi = new Typeface.Builder(f).setFontVariationSettings("'wght' 600").build();
            regular = new Typeface.Builder(f).setFontVariationSettings("'wght' 400").build();
            condensedHeavy = new Typeface.Builder(f).setFontVariationSettings("'wght' 800, 'wdth' 75").build();
            bold = new Typeface.Builder(f).setFontVariationSettings("'wght' 700").build();
        } catch (Exception e) {
            android.util.Log.w("Skin", "Archivo not loaded: " + e);
        }
        try {
            mono = c.getResources().getFont(R.font.plex_mono);
            monoMedium = c.getResources().getFont(R.font.plex_mono_medium);
        } catch (Exception e) {
            android.util.Log.w("Skin", "Plex Mono not loaded: " + e);
        }
        if (heavy == null) heavy = Typeface.DEFAULT_BOLD;
        if (semi == null) semi = Typeface.DEFAULT_BOLD;
        if (regular == null) regular = Typeface.DEFAULT;
    }

    private static File copyFont(Context c, int res, String name) throws Exception {
        File f = new File(c.getCacheDir(), "font-v1-" + name);
        if (f.isFile() && f.length() > 0) return f;
        try (InputStream in = c.getResources().openRawResource(res); OutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        return f;
    }

    static int dp(float v) {
        return Math.round(v * density);
    }

    static float dpf(float v) {
        return v * density;
    }

    // ------------------------------------------------------------------ text

    static TextView text(Context c, CharSequence s, float sp, Typeface tf, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        return t;
    }

    /** Mono caps section label, e.g. AUDIO OUTPUT. */
    static TextView label(Context c, String s) {
        TextView t = text(c, s.toUpperCase(java.util.Locale.ROOT), 10, mono, MUTED);
        t.setLetterSpacing(0.08f);
        return t;
    }

    static TextView heading(Context c, String s, float sp) {
        TextView t = text(c, s, sp, heavy, INK);
        t.setLetterSpacing(-0.02f);
        return t;
    }

    static TextView body(Context c, CharSequence s) {
        TextView t = text(c, s, 14, regular, INK);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    static TextView hint(Context c, CharSequence s) {
        TextView t = text(c, s, 12, regular, MUTED);
        t.setLineSpacing(0, 1.2f);
        return t;
    }

    /** Selectable monospace readout (debug, reports). */
    static TextView readout(Context c) {
        TextView t = text(c, "", 11, mono, BODY2);
        t.setTextIsSelectable(true);
        t.setLineSpacing(0, 1.12f);
        t.setBackground(rounded(WELL, RULE, 1, 6));
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        return t;
    }

    // ------------------------------------------------------------------ surfaces

    static GradientDrawable rounded(int fill, int stroke, float strokeDp, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dpf(radiusDp));
        if (strokeDp > 0) d.setStroke(Math.max(1, Math.round(dpf(strokeDp))), stroke);
        return d;
    }

    static GradientDrawable steel(boolean pressed) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, null);
        d.setColors(pressed ? STEEL_DOWN : STEEL, STEEL_STOPS);
        d.setCornerRadius(dpf(6));
        d.setStroke(Math.max(1, dp(1)), STEEL_EDGE);
        return d;
    }

    /** Raised card: off-white with a hairline rule. */
    static LinearLayout card(Context c) {
        LinearLayout l = column(c, 8);
        l.setBackground(rounded(CARD, RULE, 1, 8));
        l.setPadding(dp(14), dp(12), dp(14), dp(14));
        return l;
    }

    static LinearLayout column(Context c, int gapDp) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        if (gapDp > 0) l.setDividerDrawable(gap(gapDp));
        l.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        return l;
    }

    static LinearLayout row(Context c, int gapDp) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        if (gapDp > 0) {
            l.setDividerDrawable(gap(gapDp));
            l.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        }
        return l;
    }

    private static Drawable gap(int dpSize) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0);
        g.setSize(dp(dpSize), dp(dpSize));
        return g;
    }

    /** Solid ink rule, as under the top bar and above the tab bar. */
    static View rule(Context c, float thicknessDp, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Math.round(dpf(thicknessDp)))));
        return v;
    }

    // ------------------------------------------------------------------ buttons

    private static ColorStateList textStates(int normal) {
        return new ColorStateList(new int[][] { { -android.R.attr.state_enabled }, {} },
                new int[] { 0xFF9A9A93, normal });
    }

    private static void baseButton(Button b, float sp) {
        b.setAllCaps(false);
        b.setTypeface(semi);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        b.setMinHeight(dp(44));
        b.setMinimumHeight(dp(44));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setStateListAnimator(null);
        b.setElevation(0);
    }

    /** Ink primary button (one per screen: the main action). */
    static Button primary(Button b) {
        baseButton(b, 15);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { -android.R.attr.state_enabled }, rounded(0xFFB9B8B2, 0, 0, 6));
        s.addState(new int[] { android.R.attr.state_pressed }, rounded(0xFF3A3A36, 0, 0, 6));
        s.addState(new int[] {}, rounded(INK, 0, 0, 6));
        b.setBackground(s);
        b.setTextColor(textStates(PAPER));
        return b;
    }

    /** Steel secondary button. */
    static Button secondary(Button b) {
        baseButton(b, 14);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { -android.R.attr.state_enabled }, rounded(WELL, RULE, 1, 6));
        s.addState(new int[] { android.R.attr.state_pressed }, steel(true));
        s.addState(new int[] {}, steel(false));
        b.setBackground(s);
        b.setTextColor(textStates(INK));
        return b;
    }

    /** Outline button, for quieter actions (Cancel, Clear). */
    static Button outline(Button b) {
        baseButton(b, 14);
        b.setTypeface(regular);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_pressed }, rounded(WELL, INK, 1.5f, 6));
        s.addState(new int[] { -android.R.attr.state_enabled }, rounded(0, RULE, 1.5f, 6));
        s.addState(new int[] {}, rounded(0, INK, 1.5f, 6));
        b.setBackground(s);
        b.setTextColor(textStates(INK));
        return b;
    }

    static Button button(Context c, String text, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setOnClickListener(l);
        return secondary(b);
    }

    /** Full-width tappable row with a title, a muted second line and a chevron. */
    static LinearLayout navRow(Context c, String title, String sub, boolean dashed, View.OnClickListener l) {
        LinearLayout r = row(c, 10);
        r.setPadding(dp(14), dp(12), dp(14), dp(12));
        r.setMinimumHeight(dp(56));
        StateListDrawable s = new StateListDrawable();
        GradientDrawable normal = dashed ? rounded(0, DASH, 1, 8) : rounded(CARD, RULE, 1, 8);
        if (dashed) normal.setStroke(Math.max(1, dp(1)), DASH, dpf(4), dpf(3));
        s.addState(new int[] { android.R.attr.state_pressed }, rounded(WELL, RULE, 1, 8));
        s.addState(new int[] {}, normal);
        r.setBackground(s);
        r.setClickable(true);
        r.setOnClickListener(l);
        LinearLayout texts = column(c, 2);
        TextView t = text(c, title, 14, dashed ? regular : semi, dashed ? MUTED : INK);
        texts.addView(t);
        if (sub != null) {
            TextView st = hint(c, sub);
            st.setTag("sub");
            texts.addView(st);
        }
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(text(c, "›", 22, regular, dashed ? MUTED : INK));
        return r;
    }

    /** "‹ Setup" back link used on sub-pages. */
    static TextView backLink(Context c, String to, View.OnClickListener l) {
        TextView t = text(c, "‹ " + to, 14, heavy, INK);
        t.setPaintFlags(t.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        t.setMinHeight(dp(44));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setOnClickListener(l);
        return t;
    }

    // ------------------------------------------------------------------ controls

    /** Chrome knob thumb with an orange centre dot, as on the mockup's sliders. */
    static Drawable chromeThumb() {
        GradientDrawable knob = new GradientDrawable();
        knob.setShape(GradientDrawable.OVAL);
        knob.setGradientType(GradientDrawable.SWEEP_GRADIENT);
        knob.setColors(CHROME_SWEEP);
        knob.setStroke(Math.max(1, dp(1)), CHROME_EDGE);
        knob.setSize(dp(26), dp(26));
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(SIGNAL);
        dot.setSize(dp(6), dp(6));
        LayerDrawable l = new LayerDrawable(new Drawable[] { knob, dot });
        l.setLayerSize(1, dp(6), dp(6));
        l.setLayerGravity(1, Gravity.CENTER);
        return l;
    }

    static void seekBar(SeekBar s) {
        s.setThumb(chromeThumb());
        s.setProgressTintList(ColorStateList.valueOf(SIGNAL));
        s.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF8E8D86));
        s.setMinimumHeight(dp(32));
    }

    /**
     * Restyles a view tree built elsewhere (the USB and play-along panels)
     * without touching its behaviour: fonts, buttons, sliders.
     */
    static void styleTree(View v) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) styleTree(g.getChildAt(i));
            return;
        }
        if (v instanceof SeekBar) {
            seekBar((SeekBar) v);
        } else if (v instanceof CompoundButton) {
            CompoundButton cb = (CompoundButton) v;
            cb.setTypeface(regular);
            cb.setTextColor(BODY2);
            cb.setButtonTintList(new ColorStateList(new int[][] { { android.R.attr.state_checked }, {} },
                    new int[] { SIGNAL, MUTED }));
        } else if (v instanceof Button) {
            secondary((Button) v);
            if (v.getParent() instanceof LinearLayout
                    && ((LinearLayout) v.getParent()).getOrientation() == LinearLayout.HORIZONTAL
                    && v.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) v.getLayoutParams()).setMarginEnd(dp(6));
            }
            if (v.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)
                ((ViewGroup.MarginLayoutParams) v.getLayoutParams()).topMargin = dp(4);
        } else if (v instanceof TextView) {
            TextView t = (TextView) v;
            Typeface tf = t.getTypeface();
            if (tf == Typeface.MONOSPACE) {
                t.setTypeface(mono);
                t.setTextColor(BODY2);
            } else if (tf == Typeface.DEFAULT_BOLD) {
                t.setTypeface(heavy);
                t.setTextColor(INK);
            } else {
                t.setTypeface(regular);
                if (t.getTextSize() <= dpf(12.5f) * 1.0f) t.setTextColor(MUTED);
                else t.setTextColor(BODY2);
            }
        }
    }

    /** Small horizontal meter (velocity, levels). */
    static final class Meter extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float value;

        Meter(Context c) {
            super(c);
            track.setColor(TRACK);
            fill.setColor(SIGNAL);
        }

        void set(float v) {
            value = Math.max(0f, Math.min(1f, v));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float h = getHeight(), rad = h / 2f;
            r.set(0, 0, getWidth(), h);
            c.drawRoundRect(r, rad, rad, track);
            if (value > 0) {
                r.set(0, 0, Math.max(h, getWidth() * value), h);
                c.drawRoundRect(r, rad, rad, fill);
            }
        }
    }

    /** Indeterminate progress: a signal-coloured segment sweeping along a track. */
    static final class SweepBar extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final long start = android.os.SystemClock.uptimeMillis();

        SweepBar(Context c, int trackColor) {
            super(c);
            track.setColor(trackColor);
            fill.setColor(SIGNAL);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), rad = h / 2f;
            r.set(0, 0, w, h);
            c.drawRoundRect(r, rad, rad, track);
            // A 35%-wide segment crossing the track every 1.1 s, eased.
            float t = ((android.os.SystemClock.uptimeMillis() - start) % 1100) / 1100f;
            float e = t * t * (3 - 2 * t);
            float seg = w * 0.35f;
            float x = -seg + e * (w + seg);
            r.set(Math.max(0, x), 0, Math.min(w, x + seg), h);
            if (r.width() > 0) c.drawRoundRect(r, rad, rad, fill);
            if (isShown()) postInvalidateOnAnimation();
        }
    }

    static void ellipsize(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
    }
}
