package dev.drummodule.proto;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlendMode;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.Map;

/**
 * The Play screen's drum kit: the rendered pad images laid out as on the
 * mockup (design space 358 x 332), flashing orange when hit. Tapping a pad
 * reports it to the listener, which plays its kit note.
 */
final class PadStageView extends View {
    static final float DESIGN_W = 358f, DESIGN_H = 332f;

    /** One pad on the stage. kitNotes[0] is what a tap plays. */
    static final class Pad {
        final String id, name, shortName;
        final float x, y, size;
        final int[] kitNotes;
        final int image;
        final boolean cymbal, pedal;
        Bitmap bitmap, shadow;
        long hitAt = -1;
        /** False when the loaded kit has no sample on any of this pad's notes. */
        boolean available = true;
        /** What the pad plays in the loaded kit, from its sample names (null when unknown). */
        String soundName;
        /** Cymbal lettering (option E): size numeral like 17″ and type like CRASH, or null. */
        String letterSize, letterType;
        /** On a lettered pad: the sound's name if it says more than the lettering, else null. */
        String extraLabel;

        Pad(String id, String name, String shortName, float x, float y, float size, int image, boolean cymbal,
                int... kitNotes) {
            this.id = id;
            this.name = name;
            this.shortName = shortName;
            this.x = x;
            this.y = y;
            this.size = size;
            this.image = image;
            this.cymbal = cymbal;
            this.pedal = id.equals("pedal");
            this.kitNotes = kitNotes;
        }
    }

    // Drawing order = mockup order (later pads sit on top). Positions and sizes
    // are the mockup's, in its 358 x 332 design space. Kit notes are General
    // MIDI drum notes; the first one is played when the pad is tapped.
    static final Pad[] PADS = {
            new Pad("crash", "Crash 1", "CRASH", 35, 11, 90, R.drawable.pad_crash, true, 49, 55),
            new Pad("hh", "Hi-hat", "HH", 3, 110, 85, R.drawable.pad_hihat, true, 42, 46),
            new Pad("tom1", "Tom 1", "TOM 1", 120, 73, 72, R.drawable.pad_tom, false, 48, 50),
            new Pad("tom2", "Tom 2", "TOM 2", 190, 73, 72, R.drawable.pad_tom, false, 45, 47),
            new Pad("crash2", "Crash 2", "CRASH 2", 245, 6, 87, R.drawable.pad_crash, true, 57, 52),
            new Pad("ride", "Ride", "RIDE", 263, 112, 94, R.drawable.pad_ride, true, 51, 53, 59),
            new Pad("snare", "Snare", "SNARE", 63, 197, 92, R.drawable.pad_snare, false, 38, 40, 37, 39),
            new Pad("floor", "Floor tom", "FLOOR", 241, 218, 94, R.drawable.pad_floor, false, 43, 41),
            new Pad("kick", "Kick", "KICK", 145, 230, 96, R.drawable.pad_kick, false, 36, 35),
            new Pad("pedal", "Hi-hat pedal", "HH PED", 0, 248, 82, R.drawable.pad_pedal, true, 44),
    };

    private static final Map<Integer, Pad> BY_KIT_NOTE = new HashMap<>();
    static {
        for (Pad p : PADS) for (int n : p.kitNotes) BY_KIT_NOTE.put(n, p);
    }

    /** The pad that shows a kit (General MIDI) note, or null if none does. */
    static Pad padForKitNote(int kitNote) {
        return BY_KIT_NOTE.get(kitNote);
    }

    interface Listener {
        void onPadTapped(Pad pad);
    }

    interface LongPressListener {
        void onPadLongPressed(Pad pad);
    }

    private static final long GLOW_HOLD_MS = 70, GLOW_FADE_MS = 140, PRESS_MS = 90;

    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint gridPaint = new Paint();
    private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint namePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint notePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint greyPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint greyShadowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private boolean dimmed;
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private Listener listener;
    private LongPressListener longPressListener;
    /** How long to hold a pad to open its sound picker. Fixed, not the system long-press delay, which a phone setting can stretch to 1.5 s. */
    static final long HOLD_MS = 500;
    /** The hold ring starts drawing after this, so a quick hit shows nothing. */
    private static final long HOLD_RING_DELAY_MS = 120;
    private Pad pressPad;
    private float pressX, pressY;
    private long pressAt;
    private final Paint holdPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint letterPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Path arcPath = new Path();
    private final Runnable longPress = () -> {
        Pad p = pressPad;
        cancelHold();
        if (p != null && longPressListener != null) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            longPressListener.onPadLongPressed(p);
        }
    };
    private float scale = 1f, originX, originY;

    PadStageView(Context c) {
        super(c);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        Map<Integer, Bitmap[]> cache = new HashMap<>();
        for (Pad p : PADS) {
            Bitmap[] pair = cache.get(p.image);
            if (pair == null) {
                Bitmap b = BitmapFactory.decodeResource(getResources(), p.image, o);
                pair = new Bitmap[] { b, b == null ? null : makeShadow(b) };
                cache.put(p.image, pair);
            }
            p.bitmap = pair[0];
            p.shadow = pair[1];
        }
        gridPaint.setColor(Skin.TRACK);
        gridPaint.setStrokeWidth(Math.max(1, Skin.dp(1)));
        flashPaint.setBlendMode(BlendMode.MULTIPLY);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setColor(0x59D93A12);
        namePaint.setTypeface(Skin.heavy);
        namePaint.setColor(Skin.INK);
        namePaint.setTextAlign(Paint.Align.CENTER);
        namePaint.setLetterSpacing(0.02f);
        notePaint.setTypeface(Skin.monoMedium);
        notePaint.setColor(Skin.INK);
        notePaint.setTextAlign(Paint.Align.CENTER);
        setContentDescription("Drum kit. Tap a pad to play it; long-press a pad to pick its sound.");
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setSaturation(0f);
        greyPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        greyPaint.setAlpha(80);
        greyShadowPaint.setAlpha(60);
        holdPaint.setStyle(Paint.Style.STROKE);
        holdPaint.setStrokeCap(Paint.Cap.ROUND);
        holdPaint.setColor(Skin.SIGNAL);
    }

    /**
     * Notes listed on a pad that are a different instrument in General MIDI
     * (50 high tom, 47 low-mid tom, 55 splash, 52 china). They still flash the
     * pad but don't count as "this kit has the drum": Big Rusty, for one, has
     * no tom on 48 but puts a crash choke on 50.
     */
    private static boolean countsForPad(int note) {
        return note != 50 && note != 47 && note != 55 && note != 52;
    }

    /**
     * Greys out pads the loaded kit has no sample for. keys[n] is true where the
     * kit has a note-on region for MIDI note n; null means unknown (all pads shown).
     * noteMap turns the pad's app (GM) note into the loaded kit's own note (store
     * kits carry one; null or identity for imported kits).
     */
    void setKitKeys(boolean[] keys, int[] noteMap) {
        for (Pad p : PADS) {
            p.available = keys == null || hasSample(p, keys, noteMap);
        }
        invalidate();
    }

    /** True if the kit has a sample on any of the pad's same-drum notes (after its note map). */
    static boolean hasSample(Pad p, boolean[] keys, int[] noteMap) {
        for (int n : p.kitNotes) if (countsForPad(n) && has(keys, noteMap, n)) return true;
        return false;
    }

    private static boolean has(boolean[] keys, int[] noteMap, int appNote) {
        int k = noteMap != null && appNote < noteMap.length ? noteMap[appNote] : appNote;
        return k >= 0 && k < keys.length && keys[k];
    }

    /** The first of the pad's app notes the kit has a sample for (else its main note). Map it with the kit's note map to play it. */
    static int playableNote(Pad p, boolean[] keys, int[] noteMap) {
        if (keys != null) for (int n : p.kitNotes) if (countsForPad(n) && has(keys, noteMap, n)) return n;
        return p.kitNotes[0];
    }

    /** Fades the whole stage while a kit is loading. */
    void setDimmed(boolean on) {
        if (dimmed == on) return;
        dimmed = on;
        setAlpha(on ? 0.3f : 1f);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setLongPressListener(LongPressListener l) {
        longPressListener = l;
    }

    /** Names the sound each pad plays (pad id -> name), shown under the pad's name. */
    void setSoundNames(java.util.Map<String, String> names) {
        for (Pad p : PADS) {
            p.soundName = names.get(p.id);
            p.letterType = p.cymbal ? cymbalType(p.id, p.soundName) : drumType(p.soundName);
            if (p.pedal && !"HI-HAT".equals(p.letterType)) p.letterType = null;
            p.letterSize = p.letterType == null ? null : cymbalSize(p.soundName);
            // The pedal's brand and model already show on the hi-hat above it.
            p.extraLabel = p.letterType == null || p.pedal ? null : labelBeyondLettering(p.soundName);
        }
        invalidate();
    }

    private static final java.util.regex.Pattern SIZE = java.util.regex.Pattern.compile("(\\d{1,2})(?:\"|\u2033|in\\b)");

    /**
     * The size a cymbal's sound name states ("17\" Sabian AAX crash" gives 17″),
     * or null. Names only carry a size where the kit's source gives one.
     */
    static String cymbalSize(String name) {
        if (name == null || name.toLowerCase(java.util.Locale.ROOT).contains("stack")) return null;
        java.util.regex.Matcher m = SIZE.matcher(name);
        return m.find() ? m.group(1) + "\u2033" : null;
    }

    /**
     * The kind of drum a sound name says (KICK, SNARE, TOM, FLOOR TOM), or null.
     * "22\" snare played as a tom" is a tom: the pad is what it's played as.
     */
    static String drumType(String name) {
        if (name == null) return null;
        String l = name.toLowerCase(java.util.Locale.ROOT);
        int as = l.indexOf("played as a");
        if (as >= 0) l = l.substring(as);
        if (l.contains("floor")) return "FLOOR TOM";
        if (l.matches(".*\\btoms?\\b.*")) return "TOM"; // not the "tom" in "Custom"
        if (l.contains("snare") || l.contains("side stick") || l.contains("cross-stick")) return "SNARE";
        if (l.contains("kick")) return "KICK";
        return null;
    }

    private static final java.util.regex.Pattern LETTERED_WORDS = java.util.regex.Pattern.compile(
            "\\d{1,2}(\"|\u2033|in\\b)|\\b(crash|ride|hi-hat|hat|china|splash|stack|floor|tom|kick|snare)\\b"
                    + "|[^\\p{L}\\p{N}]+");

    /**
     * The sound's name when it says more than the engraved size and type do
     * ("Hybrid snare 3", "16\" Sabian AA crash"), or null when the lettering
     * already says it all ("16\" crash", "Kick").
     */
    static String labelBeyondLettering(String name) {
        if (name == null) return null;
        String rest = LETTERED_WORDS.matcher(name.toLowerCase(java.util.Locale.ROOT)).replaceAll("");
        return rest.isEmpty() ? null : name;
    }

    /** The kind of cymbal a sound name says (CRASH, RIDE, CHINA, SPLASH, HI-HAT, STACK), or null. */
    static String cymbalType(String padId, String name) {
        if (name == null) return null;
        String l = name.toLowerCase(java.util.Locale.ROOT);
        if (l.contains("stack")) return "STACK";
        if (l.contains("china")) return "CHINA";
        if (l.contains("splash") && !l.contains("hat")) return "SPLASH";
        if (l.contains("hat")) return "HI-HAT";
        if (l.contains("ride")) return "RIDE";
        if (l.contains("crash")) return "CRASH";
        return null;
    }

    /**
     * Option E lettering on a cymbal (spec: project files drum-module/cymbal-lettering/spec.md),
     * in a 100 x 100 box over the pad image: the size round the top of a radius-22
     * circle, the type round the bottom of a radius-34 circle, engraved (a faint
     * light copy offset down-right, then a dark copy multiplied over the metal).
     */
    private void drawCymbalLettering(Canvas c, Pad p, float cx, float cy, float s) {
        if (p.letterSize == null && p.letterType == null) return;
        if (p.pedal) {
            drawPedalLettering(c, p, cx, cy, s);
            return;
        }
        float u = s / 100f;
        for (int pass = 0; pass < 2; pass++) {
            boolean light = pass == 0;
            // Engraved into the cymbal's bronze; printed in near-black on a drum head.
            letterPaint.setColor(light ? 0xFFFFF3CF : p.cymbal ? 0xFF3A2606 : 0xFF1A1A1A);
            letterPaint.setAlpha(Math.round((light ? (p.cymbal ? 0.5f : 0f) : (p.cymbal ? 0.85f : 0.8f)) * 255));
            letterPaint.setBlendMode(light ? null : BlendMode.MULTIPLY);
            c.save();
            if (light) c.translate(0.25f * u, 0.35f * u);
            if (p.letterSize != null) {
                letterPaint.setTypeface(Skin.condensedHeavy);
                letterPaint.setTextSize(15 * u);
                letterPaint.setLetterSpacing(0.2f / 15f);
                drawOnArc(c, p.letterSize, cx, cy, 22 * u, Path.Direction.CW);
            }
            if (p.letterType != null) {
                letterPaint.setTypeface(Skin.bold);
                letterPaint.setTextSize(6.2f * u);
                letterPaint.setLetterSpacing(3.2f / 6.2f);
                drawOnArc(c, p.letterType, cx, cy, 34 * u, Path.Direction.CCW);
            }
            c.restore();
        }
        letterPaint.setBlendMode(null);
    }

    /**
     * The hi-hat pedal: size and type running up the footboard (read bottom to
     * top), stamped into the chrome like a pedal maker's name. The footboard in
     * pad_pedal.webp spans x 155..265 and y 30..300 of 400.
     */
    private void drawPedalLettering(Canvas c, Pad p, float cx, float cy, float s) {
        String text = p.letterSize == null ? p.letterType : p.letterSize + " " + p.letterType;
        float bx = cx + s * 10f / 400f, by = cy - s * 35f / 400f, len = s * 250f / 400f;
        letterPaint.setTypeface(Skin.condensedHeavy);
        letterPaint.setLetterSpacing(0.08f);
        letterPaint.setTextSize(s * 0.15f);
        float w = letterPaint.measureText(text);
        if (w > len) letterPaint.setTextSize(s * 0.15f * len / w);
        float mid = -(letterPaint.ascent() + letterPaint.descent()) / 2f;
        for (int pass = 0; pass < 2; pass++) {
            boolean light = pass == 0;
            letterPaint.setColor(light ? 0xFFFFFFFF : 0xFF111111);
            letterPaint.setAlpha(Math.round((light ? 0.6f : 0.78f) * 255));
            letterPaint.setBlendMode(light ? null : BlendMode.MULTIPLY);
            c.save();
            c.translate(bx, by);
            c.rotate(-90);
            if (light) c.translate(-0.004f * s, 0.004f * s);
            letterPaint.setTextAlign(Paint.Align.CENTER);
            c.drawText(text, 0, mid, letterPaint);
            letterPaint.setTextAlign(Paint.Align.LEFT);
            c.restore();
        }
        letterPaint.setBlendMode(null);
    }

    /**
     * Text centred on a circle: clockwise puts it on top, glyphs outside, upright;
     * anticlockwise puts it at the bottom, glyphs inside, upright. Both paths start
     * at 3 o'clock, so the centre point is three quarters of the way round.
     */
    private void drawOnArc(Canvas c, String text, float cx, float cy, float r, Path.Direction dir) {
        arcPath.reset();
        arcPath.addCircle(cx, cy, r, dir);
        float len = (float) (2 * Math.PI * r);
        float w = letterPaint.measureText(text) - letterPaint.getLetterSpacing() * letterPaint.getTextSize();
        c.drawTextOnPath(text, arcPath, len * 0.75f - w / 2f, 0, letterPaint);
    }

    /** Splits text into at most two lines that fit maxWidth (empty text gives no lines). */
    static String[] wrap(String text, Paint paint, float maxWidth) {
        if (text.isEmpty()) return new String[0];
        if (paint.measureText(text) <= maxWidth) return new String[] { text };
        String[] words = text.split(" ");
        StringBuilder first = new StringBuilder();
        int i = 0;
        while (i < words.length) {
            String next = first.length() == 0 ? words[i] : first + " " + words[i];
            if (paint.measureText(next) > maxWidth && first.length() > 0) break;
            first.setLength(0);
            first.append(next);
            i++;
        }
        if (i >= words.length) return new String[] { fit(first.toString(), paint, maxWidth) };
        String rest = String.join(" ", java.util.Arrays.copyOfRange(words, i, words.length));
        return new String[] { fit(first.toString(), paint, maxWidth), fit(rest, paint, maxWidth) };
    }

    /** Cuts text to fit maxWidth, ending in an ellipsis. */
    private static String fit(String text, Paint paint, float maxWidth) {
        if (paint.measureText(text) <= maxWidth) return text;
        float ell = paint.measureText("\u2026");
        int n = paint.breakText(text, true, Math.max(0, maxWidth - ell), null);
        return text.substring(0, n).trim() + "\u2026";
    }

    /** A soft drop shadow like the mockup's drop-shadow(0 4px 5px rgba(0,0,0,.3)). */
    private static Bitmap makeShadow(Bitmap b) {
        // Rendered at the bitmap's own 400 px scale; the blur is sized so that
        // after scaling to roughly 90 dp on screen it reads as ~5 px.
        int pad = 24;
        Bitmap alpha = b.extractAlpha();
        Bitmap out = Bitmap.createBitmap(b.getWidth() + pad * 2, b.getHeight() + pad * 2, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x4D000000);
        p.setMaskFilter(new BlurMaskFilter(18, BlurMaskFilter.Blur.NORMAL));
        c.drawBitmap(alpha, pad, pad, p);
        alpha.recycle();
        return out;
    }

    /** Flash the pad that shows this kit note. */
    void flashKitNote(int kitNote) {
        Pad p = padForKitNote(kitNote);
        if (p != null) flash(p);
    }

    void flash(Pad p) {
        p.hitAt = SystemClock.uptimeMillis();
        postInvalidateOnAnimation();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = Math.round(w * DESIGN_H / DESIGN_W);
        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST || MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) {
            h = Math.min(h, MeasureSpec.getSize(heightSpec));
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        scale = Math.min(w / DESIGN_W, h / DESIGN_H);
        originX = (w - DESIGN_W * scale) / 2f;
        originY = (h - DESIGN_H * scale) / 2f;
        // Labels grow with the stage up to 1.6x their phone size, then stop
        // (on a tablet the stage is ~2x and the labels got huge).
        float textScale = Math.min(scale, Skin.dpf(1.6f));
        namePaint.setTextSize(10 * textScale * 1.05f);
        notePaint.setTextSize(9 * textScale * 1.05f);
        float halo = Math.max(2f, 3 * textScale);
        namePaint.setShadowLayer(halo, 0, 0, Skin.PAPER);
        notePaint.setShadowLayer(halo, 0, 0, Skin.PAPER);
        ringPaint.setStrokeWidth(4 * scale);
    }

    @Override
    protected void onDraw(Canvas c) {
        // Faint 13 x 12 grid, as on the mockup's stage.
        float left = originX, top = originY, right = originX + DESIGN_W * scale, bottom = originY + DESIGN_H * scale;
        for (int i = 0; i <= 13; i++) {
            float x = left + i * (DESIGN_W * scale / 13f);
            c.drawLine(x, top, x, bottom, gridPaint);
        }
        for (int i = 0; i <= 12; i++) {
            float y = top + i * (DESIGN_H * scale / 12f);
            c.drawLine(left, y, right, y, gridPaint);
        }

        long now = SystemClock.uptimeMillis();
        boolean animating = false;
        for (Pad p : PADS) {
            long age = p.hitAt < 0 ? Long.MAX_VALUE : now - p.hitAt;
            float glow = age < GLOW_HOLD_MS ? 1f
                    : age < GLOW_HOLD_MS + GLOW_FADE_MS ? 1f - (age - GLOW_HOLD_MS) / (float) GLOW_FADE_MS : 0f;
            float press = age < PRESS_MS ? 0.96f : 1f;
            if (glow > 0f || press < 1f) animating = true;

            float s = p.size * scale;
            float cx = originX + (p.x + p.size / 2f) * scale;
            float cy = originY + (p.y + p.size / 2f) * scale;
            c.save();
            c.scale(press, press, cx, cy);
            if (p.bitmap != null) {
                // Shadow: 4 design px down.
                float k = s / p.bitmap.getWidth();
                int padPx = (p.shadow.getWidth() - p.bitmap.getWidth()) / 2;
                dst.set(cx - s / 2f - padPx * k, cy - s / 2f - padPx * k + 4 * scale,
                        cx + s / 2f + padPx * k, cy + s / 2f + padPx * k + 4 * scale);
                c.drawBitmap(p.shadow, null, dst, p.available ? shadowPaint : greyShadowPaint);
                src.set(0, 0, p.bitmap.getWidth(), p.bitmap.getHeight());
                dst.set(cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f);
                c.drawBitmap(p.bitmap, src, dst, p.available ? bmpPaint : greyPaint);
            }
            // Engraved size and type on the cymbals; the hit flash stays on top.
            if (p.available) drawCymbalLettering(c, p, cx, cy, s);
            if (glow > 0f) drawFlash(c, p, cx, cy, s, glow);
            float pb = s * (p.pedal ? 0.42f : 0.17f);
            float noteBase = cy + s / 2f - pb - notePaint.descent();
            // Lettered cymbals: lift the labels clear of the type round the bottom edge.
            boolean lettered = p.available && p.letterType != null;
            if (lettered) noteBase = Math.min(noteBase, cy + s * 0.18f);
            if (lettered && p.extraLabel == null) {
                c.restore();
                continue; // the lettering says it all
            }
            int ink = p.available ? Skin.INK : Skin.MUTED;
            namePaint.setColor(ink);
            notePaint.setColor(ink);
            String sub = !p.available ? "NO SAMPLE"
                    : p.soundName == null ? "" : p.soundName.toUpperCase(java.util.Locale.ROOT);
            // The sound's name under the pad's: up to two lines, the second cut with an ellipsis.
            String[] lines = wrap(sub, notePaint, s * (p.pedal ? 1.3f : 0.95f));
            float lh = notePaint.getTextSize() * 1.05f;
            for (int i = 0; i < lines.length; i++)
                c.drawText(lines[i], cx, noteBase - (lines.length - 1 - i) * lh, notePaint);
            // On a lettered pad the lettering already names the pad.
            if (!lettered) c.drawText(p.shortName, cx, noteBase - Math.max(1, lines.length) * lh, namePaint);
            c.restore();
        }
        if (pressPad != null) {
            // Hold ring: fills clockwise while a pad is held; full = the picker opens.
            long held = now - pressAt;
            if (held >= HOLD_RING_DELAY_MS) {
                Pad p = pressPad;
                float s = p.size * scale;
                float cx = originX + (p.x + p.size / 2f) * scale;
                float cy = originY + (p.y + p.size / 2f) * scale;
                float r = p.pedal ? s * 0.32f : s / 2f + 4 * scale;
                holdPaint.setStrokeWidth(5 * scale);
                float sweep = 360f * Math.min(1f, (held - HOLD_RING_DELAY_MS) / (float) (HOLD_MS - HOLD_RING_DELAY_MS));
                dst.set(cx - r, cy - r, cx + r, cy + r);
                c.drawArc(dst, -90f, sweep, false, holdPaint);
            }
            animating = true;
        }
        if (animating) postInvalidateOnAnimation();
    }

    private void drawFlash(Canvas c, Pad p, float cx, float cy, float s, float glow) {
        int a = Math.round(glow * 255);
        if (p.pedal) {
            // Pedal: rounded rect, inset 2% top/bottom and 27% left/right.
            float l = cx - s / 2f + s * 0.27f, r = cx + s / 2f - s * 0.27f;
            float t = cy - s / 2f + s * 0.02f, b = cy + s / 2f - s * 0.02f;
            float rad = 7 * scale;
            flashPaint.setShader(new RadialGradient(cx, cy, Math.max(r - l, b - t) / 2f,
                    0xF2D93A12, 0x80D93A12, Shader.TileMode.CLAMP));
            flashPaint.setAlpha(a);
            dst.set(l, t, r, b);
            c.drawRoundRect(dst, rad, rad, flashPaint);
            ringPaint.setAlpha(Math.round(0x59 * glow));
            float o = 3 * scale;
            float rl = cx - s / 2f + s * 0.23f, rr = cx + s / 2f - s * 0.23f;
            dst.set(rl, t - o, rr, b + o);
            c.drawRoundRect(dst, rad, rad, ringPaint);
            return;
        }
        float radius = s / 2f * (p.cymbal ? 1f : 0.84f);
        flashPaint.setShader(new RadialGradient(cx, cy, radius, 0xF2D93A12, 0x80D93A12, Shader.TileMode.CLAMP));
        flashPaint.setAlpha(a);
        c.drawCircle(cx, cy, radius, flashPaint);
        ringPaint.setAlpha(Math.round(0x59 * glow));
        c.drawCircle(cx, cy, s / 2f + 5 * scale - ringPaint.getStrokeWidth() / 2f, ringPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            int i = e.getActionIndex();
            Pad p = padAt(e.getX(i), e.getY(i));
            if (p != null) {
                flash(p);
                if (listener != null) listener.onPadTapped(p);
            }
            // Holding one pad (and nothing else) opens its sound picker.
            cancelHold();
            if (action == MotionEvent.ACTION_DOWN && p != null) {
                pressPad = p;
                pressX = e.getX();
                pressY = e.getY();
                pressAt = SystemClock.uptimeMillis();
                postDelayed(longPress, HOLD_MS);
                // Keep the page's ScrollView from taking the touch (and cancelling
                // the hold) when a finger pressing a pad rolls a little.
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                postInvalidateOnAnimation();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && pressPad != null) {
            // Generous: a finger pressed on glass drifts. A real drag still scrolls the page.
            float slop = 3 * android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
            if (Math.abs(e.getX() - pressX) > slop || Math.abs(e.getY() - pressY) > slop) cancelHold();
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) cancelHold();
        if (action == MotionEvent.ACTION_UP) performClick();
        return true;
    }

    /** Stops a pad hold (lifted, dragged, second finger, or the picker opened). */
    private void cancelHold() {
        removeCallbacks(longPress);
        if (pressPad == null) return;
        pressPad = null;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelHold();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    /** Topmost pad under the point (pads drawn later win). */
    Pad padAt(float x, float y) {
        for (int i = PADS.length - 1; i >= 0; i--) {
            Pad p = PADS[i];
            float s = p.size * scale;
            float cx = originX + (p.x + p.size / 2f) * scale;
            float cy = originY + (p.y + p.size / 2f) * scale;
            if (p.pedal) {
                if (Math.abs(x - cx) <= s * 0.25f && Math.abs(y - cy) <= s / 2f) return p;
            } else {
                float dx = x - cx, dy = y - cy;
                if (dx * dx + dy * dy <= (s / 2f) * (s / 2f)) return p;
            }
        }
        return null;
    }
}
