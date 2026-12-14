package dev.drummodule.proto;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Hi-hat pedal graphic. Top bar: the raw value the module sends, laid out
 * from the open stop (left) to the closed stop (right), with draggable
 * handles for both stops. Bottom bar: CC4 as the kit hears it (0 open,
 * 127 closed), split into the sounds the kit plays along the travel, with a
 * draggable "closed from" marker. A needle follows the pedal through both
 * bars, and recent hi-hat hits show as dots at the position they were played.
 */
final class HiHatPedalView extends View {
    interface Listener {
        void openStopMoved(int raw, boolean done);

        void closedStopMoved(int raw, boolean done);

        void closedFromMoved(int cc4, boolean done);
    }

    /** A stretch of CC4 that plays one sound. shade 0 = open (light) .. 1 = closed (dark). */
    static final class Zone {
        final int lo, hi;
        final String label;
        final float shade;

        Zone(int lo, int hi, String label, float shade) {
            this.lo = lo;
            this.hi = hi;
            this.label = label;
            this.shade = shade;
        }
    }

    private static final int OPEN_FILL = 0xFFF3E1D8, CLOSED_FILL = 0xFFD93A12;

    private Listener listener;
    private int openRaw = 0, closedRaw = 127, raw = -1, cc4 = -1, closedFrom = 64;
    private int seenLo = -1, seenHi = -1;
    private boolean stopsEditable = true, closedFromShown = true;
    private String rawLabel = "PEDAL CC4";
    private List<Zone> zones = new ArrayList<>();
    private int[] hitPedal = new int[0];
    private boolean[] hitClosed = new boolean[0];
    private HiHatSettings curve;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF top = new RectF(), bottom = new RectF();
    private final Path path = new Path();
    private int dragging = -1; // 0 open stop, 1 closed stop, 2 closed-from
    private boolean reversedDown; // axis direction, fixed for the length of a drag

    HiHatPedalView(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(Skin.dpf(1));
        dash.setColor(Skin.DASH);
        dash.setPathEffect(new DashPathEffect(new float[] { Skin.dpf(3), Skin.dpf(3) }, 0));
        text.setTypeface(Skin.mono);
        text.setTextSize(Skin.dpf(9));
        setMinimumHeight(Skin.dp(270));
        setContentDescription("Hi-hat pedal graphic");
    }

    void setListener(Listener l) {
        listener = l;
    }

    /** The calibration: stops in raw units (either order) and the curve used between them. */
    void setCalibration(String rawLabel, int openRaw, int closedRaw, HiHatSettings curve, boolean stopsEditable) {
        this.rawLabel = rawLabel;
        this.openRaw = openRaw;
        this.closedRaw = closedRaw;
        this.curve = curve;
        this.stopsEditable = stopsEditable;
        invalidate();
    }

    void setZones(List<Zone> zones, int closedFrom, boolean closedFromShown) {
        this.zones = zones;
        this.closedFrom = closedFrom;
        this.closedFromShown = closedFromShown;
        invalidate();
    }

    void setLive(int raw, int cc4, int seenLo, int seenHi) {
        if (raw == this.raw && cc4 == this.cc4 && seenLo == this.seenLo && seenHi == this.seenHi) return;
        this.raw = raw;
        this.cc4 = cc4;
        this.seenLo = seenLo;
        this.seenHi = seenHi;
        invalidate();
    }

    void setHits(int[] pedal, boolean[] closed) {
        hitPedal = pedal;
        hitClosed = closed;
        invalidate();
    }

    // Raw axis: the open stop's side is on the left.
    private boolean reversed() {
        return openRaw > closedRaw;
    }

    private float xRaw(int r) {
        float t = r / 127f;
        if (reversed()) t = 1 - t;
        return top.left + t * top.width();
    }

    private float xCc(int v) {
        return bottom.left + v / 127f * bottom.width();
    }

    private int ccAt(float x) {
        float t = (x - bottom.left) / bottom.width();
        return Math.round(Math.max(0, Math.min(1, t)) * 127);
    }

    @Override
    protected void onDraw(Canvas c) {
        float pad = Skin.dpf(14);
        float barH = Skin.dpf(26);
        top.set(pad, Skin.dpf(30), getWidth() - pad, Skin.dpf(30) + barH);
        bottom.set(pad, getHeight() - Skin.dpf(36) - barH, getWidth() - pad, getHeight() - Skin.dpf(36));
        float funnelEnd = bottom.top - Skin.dpf(34);

        // Labels.
        text.setColor(Skin.MUTED);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(rawLabel + " (WHAT THE MODULE SENDS)", top.left, top.top - Skin.dpf(16), text);
        c.drawText("CC4 (WHAT THE KIT HEARS)", bottom.left, bottom.top - Skin.dpf(22), text);
        c.drawText("OPEN", bottom.left, bottom.bottom + Skin.dpf(13), text);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText("CLOSED", bottom.right, bottom.bottom + Skin.dpf(13), text);

        // Top bar: raw travel.
        fill.setColor(Skin.WELL);
        c.drawRoundRect(top, Skin.dpf(4), Skin.dpf(4), fill);
        if (seenLo >= 0 && seenHi >= seenLo) {
            fill.setColor(0x33111111);
            float a = xRaw(seenLo), b = xRaw(seenHi);
            c.drawRect(Math.min(a, b), top.top + Skin.dpf(9), Math.max(a, b) + Skin.dpf(1), top.bottom - Skin.dpf(9), fill);
        }
        float xo = xRaw(openRaw), xc = xRaw(closedRaw);
        fill.setColor(0x22D93A12);
        c.drawRect(Math.min(xo, xc), top.top, Math.max(xo, xc), top.bottom, fill);
        // Scale ticks every 32.
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(Skin.MUTED);
        for (int r : new int[] { 0, 32, 64, 96, 127 })
            c.drawText(String.valueOf(r), xRaw(r), top.top - Skin.dpf(4), text);

        // Funnel from the stops to CC4 0 and 127, with the curve's midline.
        path.reset();
        path.moveTo(xo, top.bottom);
        path.lineTo(bottom.left, funnelEnd);
        path.moveTo(xc, top.bottom);
        path.lineTo(bottom.right, funnelEnd);
        c.drawPath(path, dash);

        // Bottom bar: zones.
        fill.setColor(Skin.WELL);
        c.drawRoundRect(bottom, Skin.dpf(4), Skin.dpf(4), fill);
        for (Zone z : zones) {
            fill.setColor(blend(OPEN_FILL, CLOSED_FILL, z.shade));
            float a = xCc(z.lo), b = xCc(Math.min(127, z.hi + 1));
            if (z.hi >= 127) b = bottom.right;
            c.drawRect(a, bottom.top, b, bottom.bottom, fill);
            text.setColor(z.shade > 0.55f ? 0xFFFFFFFF : Skin.INK);
            text.setTextAlign(Paint.Align.CENTER);
            float w = b - a;
            String label = z.label;
            while (label.length() > 1 && text.measureText(label) > w - Skin.dpf(4))
                label = label.substring(0, label.length() - 1);
            if (w > Skin.dpf(14)) c.drawText(label, (a + b) / 2, bottom.centerY() + Skin.dpf(3), text);
        }
        line.setColor(Skin.RULE);
        line.setStrokeWidth(Skin.dpf(1));
        c.drawRoundRect(bottom, Skin.dpf(4), Skin.dpf(4), line);
        c.drawRoundRect(top, Skin.dpf(4), Skin.dpf(4), line);

        // Closed-from marker.
        if (closedFromShown) {
            float x = xCc(closedFrom);
            line.setColor(Skin.INK);
            line.setStrokeWidth(Skin.dpf(2));
            c.drawLine(x, bottom.top - Skin.dpf(10), x, bottom.bottom + Skin.dpf(6), line);
            fill.setColor(Skin.INK);
            path.reset();
            path.moveTo(x - Skin.dpf(6), bottom.bottom + Skin.dpf(12));
            path.lineTo(x + Skin.dpf(6), bottom.bottom + Skin.dpf(12));
            path.lineTo(x, bottom.bottom + Skin.dpf(4));
            path.close();
            c.drawPath(path, fill);
            text.setColor(Skin.INK);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Skin.monoMedium);
            String cf = "CLOSED FROM " + closedFrom;
            float half = text.measureText(cf) / 2;
            c.drawText(cf, Math.max(bottom.left + half, Math.min(bottom.right - half, x)), bottom.bottom + Skin.dpf(28), text);
            text.setTypeface(Skin.mono);
            // Where that is on the pedal.
            if (curve != null) {
                double t = curve.travelFor(closedFrom);
                float xr = (float) (xo + (xc - xo) * t);
                dash.setColor(Skin.INK);
                c.drawLine(xr, top.top, xr, top.bottom, dash);
                dash.setColor(Skin.DASH);
            }
        }

        // Hits: dots above the bottom bar at the CC4 they were played at, newest last and largest.
        int n = hitPedal.length;
        for (int i = 0; i < n; i++) {
            float age = (n - 1 - i) / (float) Math.max(1, n);
            float r = Skin.dpf(i == n - 1 ? 5 : 3.5f);
            fill.setColor(hitClosed[i] ? CLOSED_FILL : Skin.INK);
            fill.setAlpha(Math.round(255 * (1 - 0.7f * age)));
            c.drawCircle(xCc(hitPedal[i]), bottom.top - Skin.dpf(7) - (i % 2) * Skin.dpf(2), r, fill);
        }
        fill.setAlpha(255);

        // Stops (handles).
        drawHandle(c, xo, "OPEN");
        drawHandle(c, xc, "CLOSED");

        // Needle.
        if (raw >= 0 || cc4 >= 0) {
            line.setColor(CLOSED_FILL);
            line.setStrokeWidth(Skin.dpf(2.5f));
            float a = raw >= 0 ? xRaw(raw) : -1, b = cc4 >= 0 ? xCc(cc4) : -1;
            if (a >= 0) c.drawLine(a, top.top - Skin.dpf(2), a, top.bottom + Skin.dpf(2), line);
            if (b >= 0) c.drawLine(b, bottom.top - Skin.dpf(2), b, bottom.bottom + Skin.dpf(2), line);
            if (a >= 0 && b >= 0) {
                line.setStrokeWidth(Skin.dpf(1));
                c.drawLine(a, top.bottom + Skin.dpf(2), b, funnelEnd, line);
            }
        }
    }

    private void drawHandle(Canvas c, float x, String label) {
        fill.setColor(stopsEditable ? Skin.INK : Skin.MUTED);
        c.drawRoundRect(x - Skin.dpf(4), top.top - Skin.dpf(1), x + Skin.dpf(4), top.bottom + Skin.dpf(1),
                Skin.dpf(2), Skin.dpf(2), fill);
        text.setColor(Skin.INK);
        text.setTextAlign(x > top.centerX() ? Paint.Align.RIGHT : Paint.Align.LEFT);
        c.drawText(label, x + (x > top.centerX() ? -Skin.dpf(7) : Skin.dpf(7)), top.bottom + Skin.dpf(12), text);
    }

    private static int blend(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000 | Math.round(ar + (br - ar) * t) << 16 | Math.round(ag + (bg - ag) * t) << 8
                | Math.round(ab + (bb - ab) * t);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float slop = Skin.dpf(24);
                dragging = -1;
                float midY = (top.bottom + bottom.top) / 2;
                if (y < midY && stopsEditable) {
                    float dOpen = Math.abs(x - xRaw(openRaw)), dClosed = Math.abs(x - xRaw(closedRaw));
                    if (Math.min(dOpen, dClosed) < slop) dragging = dOpen <= dClosed ? 0 : 1;
                } else if (y >= midY && closedFromShown && Math.abs(x - xCc(closedFrom)) < slop) {
                    dragging = 2;
                }
                if (dragging < 0) return false;
                reversedDown = reversed();
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragging < 0) return false;
                boolean done = e.getActionMasked() != MotionEvent.ACTION_MOVE;
                if (dragging == 0 || dragging == 1) {
                    // The axis direction is fixed while dragging (worked out from the stops at touch down).
                    float t = Math.max(0, Math.min(1, (x - top.left) / top.width()));
                    int r = Math.round((reversedDown ? 1 - t : t) * 127);
                    if (dragging == 0 && r != closedRaw) openRaw = r;
                    if (dragging == 1 && r != openRaw) closedRaw = r;
                    if (listener != null) {
                        if (dragging == 0) listener.openStopMoved(openRaw, done);
                        else listener.closedStopMoved(closedRaw, done);
                    }
                } else {
                    closedFrom = Math.max(1, ccAt(x));
                    if (listener != null) listener.closedFromMoved(closedFrom, done);
                }
                invalidate();
                if (done) dragging = -1;
                return true;
            }
            default:
                return false;
        }
    }
}
